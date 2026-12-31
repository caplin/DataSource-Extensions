package com.caplin.integration.datasourcex.reactive.core

import com.caplin.datasource.Peer
import com.caplin.datasource.SubjectStatus
import com.caplin.datasource.publisher.DataProvider
import com.caplin.datasource.publisher.DiscardEvent
import com.caplin.datasource.publisher.Publisher
import com.caplin.datasource.publisher.RequestEvent
import com.caplin.integration.datasourcex.util.LogField
import com.caplin.integration.datasourcex.util.PathAndQuery
import io.github.oshai.kotlinlogging.KotlinLogging
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch

/** The status and the message of an empty structure. */
internal data class Notice(val message: String, val status: SubjectStatus)

/** The Subject of a Row and its position in a structure. */
internal class PlacedRow(val path: RowPath, val position: SortKey)

/**
 * The Rows of a requested structure, in order. It publishes an image to each peer that requests the
 * structure, and the changes to all the peers.
 *
 * A [CachingPublisher][com.caplin.datasource.publisher.CachingPublisher] cannot keep the structure.
 * When an element moves, its cache holds the element two times.
 */
internal class Structure(
    private val lock: ReentrantLock,
    private val publisher: Publisher,
    private val path: PathAndQuery,
) {
    private val rows = mutableListOf<PlacedRow>()
    private val positions = hashMapOf<RowPath, SortKey>()
    private var isOpen = false
    private var isClosed = false
    private var notice: Notice? = null

    /** Publishes the first image. [initial] can have any order. */
    fun open(initial: List<PlacedRow>) {
        lock.withLock {
            if (isClosed) return
            rows += initial
            rows.sortBy { it.position }
            rows.forEach { positions[it.path] = it.position }
            isOpen = true
            publishImage()
        }
    }

    /** Applies the new position of each Row in [changes]. A Row without a position is removed. */
    fun update(changes: Map<RowPath, SortKey?>) {
        lock.withLock {
            if (isClosed) return
            val message by lazy { createMessage(isImage = false) }
            var isChanged = false
            changes.forEach { (path, position) ->
                val previous = positions[path]
                if (previous == position || (previous != null && previous.isSameAs(position)))
                    return@forEach
                val previousIndex = previous?.let(::indexOf)
                if (previousIndex != null) {
                    val _ = rows.removeAt(previousIndex)
                }
                if (position == null) {
                    val _ = positions.remove(path)
                    message.removeElement(path.pathAndQuery.value)
                } else {
                    val index = -(indexOf(position) + 1)
                    rows.add(index, PlacedRow(path, position))
                    positions[path] = position
                    if (index == previousIndex) return@forEach
                    // Liberator moves an element that the structure already has. The index is the
                    // position after the move.
                    if (previousIndex == null && index == rows.lastIndex)
                        message.addElement(path.pathAndQuery.value)
                    else message.insertElement(path.pathAndQuery.value, index)
                }
                isChanged = true
            }
            if (isChanged) publisher.publishToSubscribedPeers(message)
        }
    }

    /** Stops the publication. A cancelled job can still have a change to publish. */
    fun close() {
        lock.withLock { isClosed = true }
    }

    /**
     * Publishes [notice] to the peers, now and after each later image. `null` removes the message.
     */
    fun show(notice: Notice?) {
        lock.withLock {
            if (isClosed || notice == this.notice) return
            this.notice = notice
            publishNotice(notice ?: Notice("", SubjectStatus.Ok))
        }
    }

    fun onRequest() {
        if (isOpen) publishImage()
    }

    private fun publishNotice(notice: Notice) {
        publisher.publishSubjectStatusEvent(
            publisher.messageFactory.createSubjectStatusEvent(
                path.value,
                notice.status,
                notice.message,
            ),
        )
    }

    private fun publishImage() {
        val message = createMessage(isImage = true)
        rows.forEach { message.addElement(it.path.pathAndQuery.value) }
        publisher.publishInitialMessage(message)
        notice?.let(::publishNotice)
    }

    private fun createMessage(isImage: Boolean) =
        publisher.messageFactory.createContainerMessage(path.value).also {
            it.isDoNotAuthenticate = true
            it.isImage = isImage
        }

    // The sequence makes each position different, so the search finds one Row at most.
    private fun indexOf(position: SortKey) = rows.binarySearch { it.position.compareTo(position) }

    private fun SortKey.isSameAs(other: SortKey?) = other != null && compareTo(other) == 0
}

/**
 * Serves the structures of a binding. [serve] fills the structure of a path until the last peer
 * discards the path. When [serve] returns, the peers receive NotFound. When it throws, they receive
 * the error of the exception.
 */
internal class StructureDataProvider(
    private val scope: CoroutineScope,
    private val lock: ReentrantLock,
    private val serve: suspend (path: PathAndQuery, structure: Structure) -> Unit,
) : DataProvider {
    private companion object {
        private val logger = KotlinLogging.logger {}
    }

    private class Entry(val structure: Structure) {
        val peers = hashSetOf<Peer>()
        lateinit var job: Job
    }

    private val entries = hashMapOf<PathAndQuery, Entry>()
    private lateinit var publisher: Publisher

    override fun setPublisher(publisher: Publisher) {
        this.publisher = publisher
    }

    override fun onRequest(requestEvent: RequestEvent) {
        val path = PathAndQuery(requestEvent.subject)
        if (publisher.mapToSortedQuery(path)) return
        val opened: Entry
        lock.withLock {
            val existing = entries[path]
            if (existing != null) {
                existing.peers += requestEvent.peer
                existing.structure.onRequest()
                return
            }
            opened = Entry(Structure(lock, publisher, path))
            opened.peers += requestEvent.peer
            opened.job = scope.launch(start = CoroutineStart.LAZY) { run(path, opened) }
            entries[path] = opened
        }
        val _ = opened.job.start()
    }

    override fun onDiscard(discardEvent: DiscardEvent) {
        lock.withLock {
            val path = PathAndQuery(discardEvent.subject)
            val entry = entries[path] ?: return
            entry.peers -= discardEvent.peer
            if (entry.peers.isNotEmpty()) return
            val _ = entries.remove(path)
            entry.structure.close()
            entry.job.cancel()
        }
    }

    private suspend fun run(path: PathAndQuery, entry: Entry) {
        val self = currentCoroutineContext().job
        var failure: Throwable? = null
        try {
            serve(path, entry.structure)
        } catch (e: CancellationException) {
            self.ensureActive()
            failure = e
            logger.atWarn {
                message = "Unhandled exception in $path"
                cause = e
                payload = mapOf(LogField.PATH to path.toString())
            }
        } catch (e: InvalidRefinementException) {
            failure = e
            logger.atWarn {
                message = "Refused $path: ${e.message}"
                payload = mapOf(LogField.PATH to path.toString(), LogField.REASON to e.message)
            }
        } catch (e: Throwable) {
            failure = e
            logger.atWarn {
                message = "Unhandled exception in $path"
                cause = e
                payload = mapOf(LogField.PATH to path.toString())
            }
        }
        lock.withLock {
            if (entries.remove(path, entry))
                publisher.publishSubjectErrorEvent(
                    publisher.messageFactory.createSubjectErrorEvent(
                        path.value,
                        failure.toSubjectError(),
                    ),
                )
        }
    }
}
