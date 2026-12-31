package com.caplin.integration.datasourcex.reactive.core

import com.caplin.datasource.SubjectStatus
import com.caplin.datasource.messaging.container.ContainerMessage
import com.caplin.datasource.publisher.Publisher
import com.caplin.integration.datasourcex.util.PathAndQuery
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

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
    /** The status and the message of an empty structure. */
    data class Notice(val message: String, val status: SubjectStatus)

    private companion object {
        /** A batch with fewer changes is always sent as changes, as in the Refiner. */
        const val MIN_CHANGES_FOR_IMAGE = 1000

        /** Liberator receives no elements from a message with more elements. */
        const val MAX_ELEMENTS = 65_535
    }

    private val rows = PlacedRows()
    private val positions = hashMapOf<RowPath, SortKey>()
    private var isOpen = false
    private var isClosed = false
    private var notice: Notice? = null

    /** Publishes the first image. [initial] can have any order. */
    fun open(initial: List<PlacedRow>) {
        lock.withLock {
            if (isClosed) return
            rows.replaceAll(initial)
            initial.forEach { positions[it.path] = it.position }
            isOpen = true
            publishImage()
        }
    }

    /** Applies the new position of each Row in [changes]. A Row without a position is removed. */
    fun update(changes: Map<RowPath, SortKey?>) {
        lock.withLock {
            if (isClosed) return
            val moved = changes.filter { (path, position) -> !isAt(path, position) }
            if (moved.isEmpty()) return
            // For many changes, one sort and an image cost less than a search for each change.
            if (moved.size >= MIN_CHANGES_FOR_IMAGE && moved.size >= rows.size / 8) replace(moved)
            else move(moved)
        }
    }

    private fun isAt(path: RowPath, position: SortKey?): Boolean {
        val previous = positions[path]
        return if (previous == null || position == null) previous === position
        else previous.compareTo(position) == 0
    }

    private fun replace(changes: Map<RowPath, SortKey?>) {
        changes.forEach { (path, position) ->
            if (position == null) positions.remove(path) else positions[path] = position
        }
        rows.replaceAll(positions.map { (path, position) -> PlacedRow(path, position) })
        createImage().forEach { publisher.publishToSubscribedPeers(it) }
    }

    private fun move(changes: Map<RowPath, SortKey?>) {
        val message by lazy { createMessage(isImage = false) }
        var isChanged = false
        changes.forEach { (path, position) ->
            val element = path.pathAndQuery.value
            val previous = positions[path]
            if (position == null) {
                rows.remove(previous!!)
                val _ = positions.remove(path)
                message.removeElement(element)
            } else {
                positions[path] = position
                val row = PlacedRow(path, position)
                if (previous == null) {
                    val index = rows.insert(row)
                    if (index == rows.size - 1) message.addElement(element)
                    else message.insertElement(element, index)
                } else {
                    // Liberator moves an element that the structure already has. The index is the
                    // position after the move.
                    val index = rows.move(previous, row) ?: return@forEach
                    message.insertElement(element, index)
                }
            }
            isChanged = true
        }
        if (isChanged) publisher.publishToSubscribedPeers(message)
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
        val messages = createImage()
        publisher.publishInitialMessage(messages.first())
        // The other peers also receive these messages. They already have the Rows in this order.
        messages.drop(1).forEach { publisher.publishToSubscribedPeers(it) }
        notice?.let(::publishNotice)
    }

    /** Returns an image, and the messages that add the Rows that the image cannot hold. */
    private fun createImage(): List<ContainerMessage> =
        (0 until maxOf(rows.size, 1) step MAX_ELEMENTS).map { start ->
            val message = createMessage(isImage = start == 0)
            for (index in start until minOf(start + MAX_ELEMENTS, rows.size)) message.addElement(
                rows[index].path.pathAndQuery.value,
            )
            message
        }

    private fun createMessage(isImage: Boolean) =
        publisher.messageFactory.createContainerMessage(path.value).also {
            it.isDoNotAuthenticate = true
            it.isImage = isImage
        }
}
