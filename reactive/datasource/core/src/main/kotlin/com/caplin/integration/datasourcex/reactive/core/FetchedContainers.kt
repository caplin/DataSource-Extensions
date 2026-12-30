package com.caplin.integration.datasourcex.reactive.core

import com.caplin.datasource.messaging.Message
import com.caplin.datasource.messaging.MessageFactory
import com.caplin.datasource.publisher.CachingDataProvider
import com.caplin.datasource.publisher.CachingPublisher
import com.caplin.datasource.publisher.DataProvider
import com.caplin.datasource.publisher.DiscardEvent
import com.caplin.datasource.publisher.Publisher
import com.caplin.datasource.publisher.RequestEvent
import com.caplin.integration.datasourcex.reactive.api.ActiveContainerConfig
import com.caplin.integration.datasourcex.reactive.api.ContainerEvent.RowEvent
import com.caplin.integration.datasourcex.reactive.api.FetchedContainer
import com.caplin.integration.datasourcex.util.flow.bufferingDebounce
import com.caplin.integration.datasourcex.util.getLogger
import com.caplin.integration.datasourcex.util.store.Version
import com.caplin.integration.datasourcex.util.store.Versioned
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.concurrent.TimeoutException
import kotlin.time.toKotlinDuration
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.consumeAsFlow
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Serves the Containers of a Fetched binding and their Rows. It keeps the key and the version of
 * each Row of a requested Container.
 */
internal class FetchedContainers<T : Any>(
    private val scope: CoroutineScope,
    private val config: ActiveContainerConfig,
    private val supplier: suspend (path: String) -> FetchedContainer<T>,
    private val createImage: MessageFactory.(path: String, value: T) -> Message,
) {
    private companion object {
        private val logger = getLogger<FetchedContainers<*>>()
    }

    private inner class Container(val path: String) {
        var job: Job? = null
        private var source: FetchedContainer<T>? = null

        /** The version of each Row, or `null` until the keys are read. */
        private var versions: HashMap<String, Version>? = null

        fun onKeys(source: FetchedContainer<T>, keys: Map<String, Version>) {
            this.source = source
            versions = HashMap(keys)
            val rows = rowsByContainer[path]?.toMap().orEmpty()
            if (rows.isEmpty()) return
            val lost = rows.toMutableMap()
            keys.forEach { (key, version) ->
                lost.remove(rowPath(path, key))?.attach(version) { source.fetch(key) }
            }
            // The Rows with a version were removed while the Container was closed. The other Rows
            // wait for an insertion.
            lost.values.filter { it.latest != null }.forEach { it.fail(null) }
        }

        fun attach(rowPath: String, row: FetchedSubject<T>) {
            val source = source ?: return
            val key = URLDecoder.decode(rowPath.substringAfterLast('/'), Charsets.UTF_8)
            val version = versions?.get(key) ?: return
            if (rowPath(path, key) == rowPath) row.attach(version) { source.fetch(key) }
        }

        /** Applies [change]. Returns the change of the structure, if there is one. */
        fun onChange(
            source: FetchedContainer<T>,
            change: Versioned<RowEvent<T>>,
        ): InternalContainerEvent? {
            val versions = checkNotNull(versions)
            val event = change.value
            val key = event.key
            val rowPath = rowPath(path, key)
            val row = rowsByContainer[path]?.get(rowPath)
            val known = versions[key]
            when (event) {
                is RowEvent.Upsert -> {
                    // The Row keeps the version of its removal for as long as a peer requests it.
                    val latest = known ?: row?.latest
                    val isNewer = latest == null || change.version.isNewerThan(latest)
                    row?.onChange(Versioned(event.value, change.version))
                    if (!isNewer) return null
                    versions[key] = change.version
                    if (known != null) return null
                    row?.attach(change.version) { source.fetch(key) }
                    return InternalContainerEvent.Inserted(rowPath)
                }
                is RowEvent.Remove -> {
                    if (known == null || !change.version.isNewerThan(known)) return null
                    val _ = versions.remove(key)
                    row?.onRemoved(change.version)
                    return InternalContainerEvent.Removed(rowPath)
                }
            }
        }
    }

    private val lock = Any()
    private val containers = HashMap<String, Container>()
    private val rowsByContainer = HashMap<String, HashMap<String, FetchedSubject<T>>>()

    val rowProvider: DataProvider =
        object : DataProvider {
            private lateinit var publisher: Publisher

            override fun setPublisher(publisher: Publisher) {
                this.publisher = publisher
            }

            override fun onRequest(requestEvent: RequestEvent) {
                val path = requestEvent.subject
                val containerPath = containerPath(path)
                synchronized(lock) {
                    val rows = rowsByContainer.getOrPut(containerPath) { HashMap() }
                    val row = rows[path] ?: open(containerPath, path).also { rows[path] = it }
                    row.onRequest(requestEvent.peer)
                }
            }

            override fun onDiscard(discardEvent: DiscardEvent) {
                val path = discardEvent.subject
                val containerPath = containerPath(path)
                synchronized(lock) {
                    val row = rowsByContainer[containerPath]?.get(path) ?: return
                    if (row.onDiscard(discardEvent.peer)) removeRow(containerPath, path)?.close()
                }
            }

            private fun open(containerPath: String, path: String): FetchedSubject<T> {
                val outlet =
                    PublisherOutlet(publisher, path, createImage) {
                        val _ = removeRow(containerPath, path)
                    }
                return FetchedSubject(scope, lock, outlet).also {
                    containers[containerPath]?.attach(path, it)
                }
            }
        }

    val containerProvider: CachingDataProvider =
        object : CachingDataProvider {
            private lateinit var publisher: CachingPublisher

            override fun setPublisher(cachingPublisher: CachingPublisher) {
                publisher = cachingPublisher
            }

            override fun onRequest(path: String) {
                val container = Container(path)
                synchronized(lock) {
                    containers.put(path, container)?.job?.cancel()
                    container.job = scope.launch { serve(container) }
                }
            }

            override fun onDiscard(path: String) {
                synchronized(lock) { containers.remove(path)?.job?.cancel() }
            }

            private suspend fun serve(container: Container) {
                val self = currentCoroutineContext().job
                val path = container.path
                try {
                    publishChanges(publisher, container)
                } catch (e: CancellationException) {
                    self.ensureActive()
                    logger.warn(e) { "Unhandled exception in $path" }
                } catch (e: Throwable) {
                    logger.warn(e) { "Unhandled exception in $path" }
                }
                synchronized(lock) {
                    if (containers.remove(path, container)) publisher.publishNotFound(path)
                }
            }
        }

    private suspend fun publishChanges(publisher: CachingPublisher, container: Container) =
        coroutineScope {
            val path = container.path
            val source = supplier(path)
            val changes = Channel<Versioned<RowEvent<T>>>(Channel.UNLIMITED)
            // The start is undispatched, because the changes must have a subscriber before the keys
            // are read.
            launch(start = CoroutineStart.UNDISPATCHED) {
                try {
                    source.changes().collect { changes.send(it) }
                    changes.close()
                } catch (e: Throwable) {
                    changes.close(e)
                }
            }

            val keys = readKeys(source)
            synchronized(lock) { container.onKeys(source, keys) }
            publisher.publishContainerEvents(
                path,
                keys.keys.map { InternalContainerEvent.Inserted(rowPath(path, it)) },
                config.insertAt,
            )

            changes
                .consumeAsFlow()
                .mapNotNull { synchronized(lock) { container.onChange(source, it) } }
                .bufferingDebounce(config.structureDebounce)
                .collect { events ->
                    val net = netEvents(events)
                    if (net.isNotEmpty())
                        publisher.publishContainerEvents(path, net, config.insertAt)
                }
        }

    /** Reads in a separate coroutine. A read that blocks then does not delay the timeout. */
    private suspend fun readKeys(source: FetchedContainer<T>): Map<String, Version> {
        val keys = scope.async { source.keys() }
        try {
            return withTimeoutOrNull(config.rowRequestTimeout.toKotlinDuration()) { keys.await() }
                ?: throw TimeoutException("Found no keys in ${config.rowRequestTimeout}")
        } finally {
            keys.cancel()
        }
    }

    private fun removeRow(containerPath: String, path: String): FetchedSubject<T>? {
        val rows = rowsByContainer[containerPath] ?: return null
        val row = rows.remove(path)
        if (rows.isEmpty()) rowsByContainer.remove(containerPath, rows)
        return row
    }

    private fun rowPath(containerPath: String, key: String) =
        "$containerPath${config.rowPathSuffix}/${URLEncoder.encode(key, Charsets.UTF_8)}"

    private fun containerPath(rowPath: String) =
        rowPath.substringBeforeLast('/').removeSuffix(config.rowPathSuffix)
}

/**
 * Leaves out each insertion that a removal reverses, and each removal that an insertion reverses.
 */
private fun netEvents(events: List<InternalContainerEvent>): List<InternalContainerEvent> {
    val net = LinkedHashMap<String, InternalContainerEvent>()
    events.forEach { if (net.remove(it.path) == null) net[it.path] = it }
    return net.values.toList()
}
