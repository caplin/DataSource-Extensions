package com.caplin.integration.datasourcex.reactive.core

import com.caplin.integration.datasourcex.reactive.api.ActiveContainerConfig
import com.caplin.integration.datasourcex.reactive.api.ContainerEvent
import com.caplin.integration.datasourcex.reactive.api.InsertAt
import com.caplin.integration.datasourcex.util.LogField
import com.caplin.integration.datasourcex.util.PathAndQuery
import com.caplin.integration.datasourcex.util.flow.bufferingDebounce
import io.github.oshai.kotlinlogging.KotlinLogging
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlinx.collections.immutable.PersistentMap
import kotlinx.collections.immutable.mutate
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.transformWhile
import kotlinx.coroutines.job
import kotlinx.coroutines.time.withTimeoutOrNull

/** The Rows of a Cached Container. All its structures share the Rows. */
internal class Container<T : Any>(
    private val containerPath: ContainerPath,
    private val config: ActiveContainerConfig,
    private val supplier: suspend (ContainerPath) -> Flow<ContainerEvent<T>>,
    private val readerOf: (T) -> FieldReader,
    internal val scope: CoroutineScope,
) {
    private companion object {
        val logger = KotlinLogging.logger {}
    }

    private class Row<T>(val sequence: Long, val value: MutableStateFlow<T>)

    private sealed interface ContainerState<out T> {
        data object Initialising : ContainerState<Nothing>

        /** [changed] holds the Subjects of the Rows that differ from the previous content. */
        class Content<T>(
            val rows: PersistentMap<RowPath, Row<T>>,
            val changed: Set<RowPath>,
            val notice: Notice? = null,
        ) : ContainerState<T>

        class Completed(val failure: Throwable? = null) : ContainerState<Nothing>
    }

    private val containerState: Flow<ContainerState<T>> = flow {
        logger.atInfo {
            message = "Creating container $containerPath"
            payload = mapOf(LogField.CONTAINER_PATH to containerPath.toString())
        }
        emit(ContainerState.Initialising)
        var rows = persistentMapOf<RowPath, Row<T>>()
        var inserted = 0L
        var notice: Notice? = null

        flowWithPath(containerPath.pathAndQuery) { supplier(containerPath) }
            .onStart { emit(ContainerEvent.Bulk(emptyList())) }
            .bufferingDebounce(config.structureDebounce)
            .collect { containerEvents ->
                val changed = linkedSetOf<RowPath>()
                // A Row that is removed and inserted in one batch keeps its position and its peers.
                val removed = hashMapOf<RowPath, Row<T>>()
                rows = rows.mutate { mutableRows ->
                    fun handleEvent(event: ContainerEvent.RowEvent<T>) {
                        val rowPath = containerPath.rowPath(event.key, config.rowPathSuffix)
                        changed += rowPath
                        when (event) {
                            is ContainerEvent.RowEvent.Remove ->
                                mutableRows.remove(rowPath)?.let { removed[rowPath] = it }
                            is ContainerEvent.RowEvent.Upsert -> {
                                val row = mutableRows[rowPath] ?: removed.remove(rowPath)
                                if (row != null) {
                                    row.value.value = event.value
                                    mutableRows[rowPath] = row
                                } else {
                                    val position = inserted++
                                    mutableRows[rowPath] =
                                        Row(
                                            if (config.insertAt == InsertAt.HEAD) -position
                                            else position,
                                            MutableStateFlow(event.value),
                                        )
                                }
                            }
                        }
                    }

                    containerEvents.forEach { event ->
                        when (event) {
                            is ContainerEvent.Bulk -> event.events.forEach(::handleEvent)
                            is ContainerEvent.RowEvent<T> -> handleEvent(event)
                            is ContainerEvent.Empty -> {
                                changed += mutableRows.keys
                                mutableRows.clear()
                                removed.clear()
                                notice = Notice(event.message, event.status)
                            }
                        }
                    }
                }

                if (rows.isNotEmpty()) notice = null
                emit(ContainerState.Content(rows, changed, notice))
            }
        emit(ContainerState.Content(persistentMapOf(), rows.keys))
    }
        .onCompletion {
            if (it == null) {
                logger.atInfo {
                    message = "Completing container $containerPath"
                    payload = mapOf(LogField.CONTAINER_PATH to containerPath.toString())
                }
                emit(ContainerState.Completed())
            } else if (it is CancellationException) {
                logger.atInfo {
                    message = "Cancelling container $containerPath"
                    payload = mapOf(LogField.CONTAINER_PATH to containerPath.toString())
                }
            }
        }
    // Each structure reports the failure.
    .catch { e -> emit(ContainerState.Completed(e)) }
        .shareIn(
            scope = scope,
            started = SharingStarted.WhileSubscribed(0, 0),
            replay = 1,
        )

    /** Fills [structure] with the Rows of [view]. Returns when the Container completes. */
    suspend fun serve(view: StructureView, structure: Structure) {
        var isOpen = false
        // The Container is empty until the supplier emits. The limit applies to the first Rows.
        var isLimited = false
        contents(isRow = false).collect { content ->
            fun place(path: RowPath) =
                content.rows[path]?.let { row ->
                    view.place(readerOf(row.value.value), row.sequence)
                }
            if (isLimited) {
                structure.update(content.changed.associateWith(::place))
                structure.show(content.notice)
                // The next Rows are the first Rows again.
                if (content.notice != null) isLimited = false
                return@collect
            }
            isLimited = content.rows.isNotEmpty()
            val rows =
                content.rows.keys.mapNotNull { path -> place(path)?.let { PlacedRow(path, it) } }
            val limit = config.limit()
            val listed = if (limit == null) rows else rows.sortedBy { it.position }.take(limit)
            if (isOpen) structure.update(listed.associate { it.path to it.position })
            else {
                isOpen = true
                structure.open(listed)
            }
            structure.show(content.notice)
        }
    }

    /**
     * Ends with the Container. For a structure, a failure of the supplier ends it with a failure.
     */
    private fun contents(isRow: Boolean): Flow<ContainerState.Content<T>> =
        containerState.transformWhile { state ->
            when (state) {
                is ContainerState.Content -> emit(state)
                is ContainerState.Completed -> if (!isRow) state.failure?.let { throw it }
                ContainerState.Initialising -> {}
            }
            state !is ContainerState.Completed
        }

    fun getRowFlow(rowPath: RowPath): Flow<T> = flow {
        val row =
            withTimeoutOrNull(config.rowRequestTimeout) {
                contents(isRow = true).mapNotNull { content -> content.rows[rowPath] }.first()
            }
        row?.let { emitAll(it.value) }
    }
}

/** The Cached Containers that have a structure in use. */
internal class Containers<T : Any>(
    private val scope: CoroutineScope,
    private val config: ActiveContainerConfig,
    private val supplier: suspend (ContainerPath) -> Flow<ContainerEvent<T>>,
    private val readerOf: (T) -> FieldReader,
) {
    private class Shared<T : Any>(val container: Container<T>) {
        var structures = 0
    }

    private val lock = ReentrantLock()
    private val shared = hashMapOf<ContainerPath, Shared<T>>()

    operator fun get(path: ContainerPath): Container<T>? = lock.withLock { shared[path]?.container }

    suspend fun serve(path: PathAndQuery, structure: Structure) {
        val view = config.viewOf(path)
        val containerPath = view.request.path
        val container = acquire(containerPath)
        try {
            container.container.serve(view, structure)
        } finally {
            release(containerPath, container)
        }
    }

    private fun acquire(path: ContainerPath): Shared<T> = lock.withLock {
        shared
            .getOrPut(path) {
                val job = SupervisorJob(scope.coroutineContext.job)
                Shared(
                    Container(
                        path,
                        config,
                        supplier,
                        readerOf,
                        CoroutineScope(scope.coroutineContext + job),
                    ),
                )
            }
            .also { it.structures++ }
    }

    private fun release(path: ContainerPath, container: Shared<T>) {
        lock.withLock {
            if (--container.structures > 0) return
            val _ = shared.remove(path, container)
        }
        container.container.scope.cancel()
    }
}
