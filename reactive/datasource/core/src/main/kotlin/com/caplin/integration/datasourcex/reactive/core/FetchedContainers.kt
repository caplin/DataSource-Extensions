package com.caplin.integration.datasourcex.reactive.core

import com.caplin.datasource.messaging.Message
import com.caplin.datasource.messaging.MessageFactory
import com.caplin.datasource.publisher.DataProvider
import com.caplin.datasource.publisher.DiscardEvent
import com.caplin.datasource.publisher.Publisher
import com.caplin.datasource.publisher.RequestEvent
import com.caplin.integration.datasourcex.reactive.api.ContainerEvent.RowEvent
import com.caplin.integration.datasourcex.reactive.api.ContainerKeys
import com.caplin.integration.datasourcex.reactive.api.ContainerQuery
import com.caplin.integration.datasourcex.reactive.api.FetchedContainer
import com.caplin.integration.datasourcex.reactive.api.FetchedContainerConfig
import com.caplin.integration.datasourcex.reactive.api.InsertAt
import com.caplin.integration.datasourcex.reactive.api.RowOrder
import com.caplin.integration.datasourcex.reactive.api.RowVersion
import com.caplin.integration.datasourcex.util.PathAndQuery
import com.caplin.integration.datasourcex.util.store.Version
import com.caplin.integration.datasourcex.util.store.Versioned
import java.util.concurrent.TimeoutException
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.time.toKotlinDuration
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.consumeAsFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Serves the Containers of a Fetched binding and their Rows. It keeps the key and the version of
 * each Row that a requested structure read.
 */
internal class FetchedContainers<T : Any>(
    private val scope: CoroutineScope,
    private val config: FetchedContainerConfig,
    private val supplier: suspend (path: ContainerPath) -> FetchedContainer<T>,
    private val readerOf: (T) -> FieldReader,
    private val createImage: MessageFactory.(path: PathAndQuery, value: T) -> Message,
) {
    /** A change of a Row, with a reader that all the structures share. */
    private class RowChange<T : Any>(
        val version: Version,
        val event: RowEvent<T>,
        readerOf: (T) -> FieldReader,
    ) {
        val reader = (event as? RowEvent.Upsert)?.let { readerOf(it.value) }
    }

    /** What a structure last read for a Row. */
    private class KnownRow(
        var version: Version,
        val sequence: Long,
        var position: SortKey?,
        var order: RowOrder?,
    ) {
        var isRemoved = false
    }

    /** One requested structure of a [Container]. */
    private inner class OpenStructure(val containerPath: ContainerPath, val view: StructureView) {
        /** The new positions, by the Subject of the Row. */
        val changes = Channel<Pair<RowPath, SortKey?>>(Channel.UNLIMITED)

        /** The changes that arrive before the keys are read. */
        private var early: MutableList<RowChange<T>>? = mutableListOf()
        private val rows = hashMapOf<String, KnownRow>()
        private var inserted = 0L

        val keys: Set<String>
            get() = rows.keys

        fun versionOf(key: String): Version? = rows[key]?.takeUnless { it.isRemoved }?.version

        /** Returns the Rows to list. */
        fun onKeys(keys: Map<String, RowVersion>, limit: Int?): List<PlacedRow> {
            val listed = mutableListOf<PlacedRow>()
            var sequence = 0L
            keys.forEach { (key, row) ->
                val position =
                    if (limit != null && listed.size >= limit) null
                    else view.place({ row.fields[it.name]?.value }, sequence, row.order)
                rows[key] = KnownRow(row.version, sequence++, position, row.order)
                if (position != null)
                    listed +=
                        PlacedRow(
                            containerPath.rowPath(key, config.rowPathSuffix),
                            position,
                        )
            }
            inserted = sequence
            return listed
        }

        fun replayEarlyChanges() {
            val changes = early.orEmpty()
            early = null
            changes.forEach { onChange(it) }
        }

        fun onChange(change: RowChange<T>) {
            early?.let {
                it += change
                return
            }
            val event = change.event
            val key = event.key
            val rowPath = containerPath.rowPath(key, config.rowPathSuffix)
            val known = rows[key]
            // The Row keeps the version of its removal for as long as a peer requests it.
            val latest = known?.version ?: rowsByContainer[containerPath]?.get(rowPath)?.removal
            if (latest != null && !change.version.isNewerThan(latest)) return
            val previous = known?.position
            val position =
                when (event) {
                    is RowEvent.Remove -> null
                    is RowEvent.Upsert -> {
                        val sequence = known?.sequence ?: nextSequence()
                        val order = event.order ?: known?.order
                        known?.order = order
                        view.place(change.reader!!, sequence, order).also { position ->
                            if (known == null)
                                rows[key] = KnownRow(change.version, sequence, position, order)
                        }
                    }
                }
            if (known != null) {
                known.version = change.version
                known.position = position
                known.isRemoved = event is RowEvent.Remove
                // A Row that is inserted again before the publication keeps its position.
                if (known.isRemoved && previous == null) forgetRemoved(key)
            }
            if (previous == null && position == null) return
            if (previous != null && position != null && previous.compareTo(position) == 0) return
            val _ = changes.trySend(rowPath to position)
        }

        fun forgetRemoved(key: String) {
            if (rows[key]?.isRemoved == true) rows.remove(key)
        }

        private fun nextSequence() =
            when (config.insertAt) {
                InsertAt.HEAD -> -(++inserted)
                InsertAt.TAIL -> inserted++
            }
    }

    /** The source of a Container, which all its structures share. */
    private inner class Container(val path: ContainerPath) {
        val source = CompletableDeferred<FetchedContainer<T>>()
        lateinit var job: Job
        var users = 0
        private val structures = linkedSetOf<OpenStructure>()
        private var isEnded = false
        private var failure: Throwable? = null

        /** Whether a structure has read its keys. Before that, the Rows can have missed changes. */
        private var isCurrent = false

        suspend fun collectChanges() {
            val self = currentCoroutineContext().job
            val failure =
                try {
                    val source = withPath(path.pathAndQuery) { supplier(path) }
                    coroutineScope {
                        // The start is undispatched, because the changes must have a subscriber
                        // before the keys are read.
                        launch(start = CoroutineStart.UNDISPATCHED) {
                            flowWithPath(path.pathAndQuery) { source.changes() }
                                .collect { lock.withLock { onChange(it) } }
                        }
                        val _ = this@Container.source.complete(source)
                    }
                    null
                } catch (e: CancellationException) {
                    self.ensureActive()
                    e
                } catch (e: Throwable) {
                    e
                }
            val _ = source.completeExceptionally(failure ?: IllegalStateException("No source"))
            lock.withLock {
                val _ = containers.remove(path, this)
                isEnded = true
                this.failure = failure
                structures.forEach { it.changes.close(failure) }
            }
        }

        fun add(structure: OpenStructure) {
            structures += structure
            if (isEnded) structure.changes.close(failure)
        }

        fun remove(structure: OpenStructure) {
            structures -= structure
        }

        /** Gives the requested Rows the versions that [structure] read. */
        fun onOpened(
            structure: OpenStructure,
            source: FetchedContainer<T>,
            isKeySetComplete: Boolean,
        ) {
            val wasCurrent = isCurrent
            isCurrent = true
            rowsByContainer[path]?.toMap()?.forEach { (rowPath, row) ->
                val key = rowPath.key
                val version = structure.versionOf(key)
                when {
                    version != null -> attach(rowPath, row)
                    // The Row waits for an insertion.
                    row.latest == null || row.removal != null && wasCurrent -> {}
                    // The Row was removed while the Container was closed.
                    isKeySetComplete -> row.fail(null)
                    !wasCurrent ->
                        row.refresh {
                            withPath(rowPath.pathAndQuery) { source.fetch(key) }
                        }
                }
            }
        }

        @OptIn(ExperimentalCoroutinesApi::class)
        fun attach(rowPath: RowPath, row: FetchedSubject<T>) {
            if (!source.isCompleted || source.getCompletionExceptionOrNull() != null) return
            val source = source.getCompleted()
            val key = rowPath.key
            if (path.rowPath(key, config.rowPathSuffix) != rowPath) return
            structures
                .mapNotNull { it.versionOf(key) }
                .reduceOrNull { first, second -> if (second.isNewerThan(first)) second else first }
                ?.let { version ->
                    row.attach(version) {
                        withPath(rowPath.pathAndQuery) { source.fetch(key) }
                    }
                }
        }

        private fun onChange(change: Versioned<RowEvent<T>>) {
            val rowChange = RowChange(change.version, change.value, readerOf)
            structures.forEach { it.onChange(rowChange) }
            val rowPath = path.rowPath(change.value.key, config.rowPathSuffix)
            val row = rowsByContainer[path]?.get(rowPath) ?: return
            when (val event = change.value) {
                is RowEvent.Upsert -> {
                    row.onChange(Versioned(event.value, change.version))
                    if (row.removal == null) attach(rowPath, row)
                }
                is RowEvent.Remove -> {
                    val latest = row.latest
                    if (latest == null || change.version.isNewerThan(latest))
                        row.onRemoved(change.version)
                }
            }
        }
    }

    private val lock = ReentrantLock()
    private val containers = hashMapOf<ContainerPath, Container>()
    private val rowsByContainer = hashMapOf<ContainerPath, MutableMap<RowPath, FetchedSubject<T>>>()

    val rowProvider: DataProvider =
        object : DataProvider {
            private lateinit var publisher: Publisher

            override fun setPublisher(publisher: Publisher) {
                this.publisher = publisher
            }

            override fun onRequest(requestEvent: RequestEvent) {
                val path = RowPath(PathAndQuery(requestEvent.subject))
                if (publisher.mapToSortedQuery(path.pathAndQuery)) return
                val containerPath = path.containerPath(config.rowPathSuffix)
                lock.withLock {
                    val rows = rowsByContainer.getOrPut(containerPath) { hashMapOf() }
                    val row = rows[path] ?: open(containerPath, path).also { rows[path] = it }
                    row.onRequest(requestEvent.peer)
                }
            }

            override fun onDiscard(discardEvent: DiscardEvent) {
                val path = RowPath(PathAndQuery(discardEvent.subject))
                val containerPath = path.containerPath(config.rowPathSuffix)
                lock.withLock {
                    val row = rowsByContainer[containerPath]?.get(path) ?: return
                    if (row.onDiscard(discardEvent.peer)) removeRow(containerPath, path)?.close()
                }
            }

            private fun open(containerPath: ContainerPath, path: RowPath): FetchedSubject<T> {
                val outlet =
                    PublisherOutlet(publisher, path.pathAndQuery, createImage) {
                        val _ = removeRow(containerPath, path)
                    }
                return FetchedSubject(scope, lock, outlet).also {
                    containers[containerPath]?.attach(path, it)
                }
            }
        }

    val structureProvider: DataProvider = StructureDataProvider(scope, lock, ::serve)

    private suspend fun serve(path: PathAndQuery, structure: Structure) {
        val view = config.viewOf(path)
        val container = acquire(view.request.path)
        val open = OpenStructure(container.path, view)
        try {
            val source = container.source.await()
            lock.withLock { container.add(open) }
            val limit = config.limit()
            val query = view.request.toQuery(limit, config.refinement?.fieldTypes.orEmpty())
            val keys =
                when (val result = readKeys(path, source, query)) {
                    is ContainerKeys.Rows -> result.versions
                    is ContainerKeys.Empty -> {
                        structure.open(emptyList())
                        structure.show(Structure.Notice(result.message, result.status))
                        // The changes cannot show which Rows the source left out.
                        awaitCancellation()
                    }
                }
            lock.withLock {
                structure.open(open.onKeys(keys, limit))
                open.replayEarlyChanges()
                val isKeySetComplete = view.isComplete && (limit == null || keys.size < limit)
                container.onOpened(open, source, isKeySetComplete)
            }
            open.changes.consumeAsFlow().batches(config).collect {
                lock.withLock {
                    // The latest position of each Row replaces the earlier positions.
                    val changes = it.toMap()
                    structure.update(changes)
                    changes.forEach { (path, position) ->
                        if (position == null) open.forgetRemoved(path.key)
                    }
                }
            }
        } finally {
            lock.withLock {
                container.remove(open)
                release(container)
            }
        }
    }

    private fun acquire(path: ContainerPath): Container {
        val container: Container
        lock.withLock {
            container =
                containers.getOrPut(path) {
                    Container(path).also {
                        it.job = scope.launch(start = CoroutineStart.LAZY) { it.collectChanges() }
                    }
                }
            container.users++
        }
        val _ = container.job.start()
        return container
    }

    private fun release(container: Container) {
        if (--container.users > 0) return
        val _ = containers.remove(container.path, container)
        container.job.cancel()
    }

    /** Reads in a separate coroutine. A read that blocks then does not delay the timeout. */
    private suspend fun readKeys(
        path: PathAndQuery,
        source: FetchedContainer<T>,
        query: ContainerQuery,
    ): ContainerKeys {
        val keys = scope.async { withPath(path) { source.keys(query) } }
        try {
            return withTimeoutOrNull(config.keysTimeout.toKotlinDuration()) { keys.await() }
                ?: throw TimeoutException("Found no keys in ${config.keysTimeout}")
        } finally {
            keys.cancel()
        }
    }

    private fun removeRow(containerPath: ContainerPath, path: RowPath): FetchedSubject<T>? {
        val rows = rowsByContainer[containerPath] ?: return null
        val row = rows.remove(path)
        if (rows.isEmpty()) rowsByContainer.remove(containerPath, rows)
        return row
    }
}
