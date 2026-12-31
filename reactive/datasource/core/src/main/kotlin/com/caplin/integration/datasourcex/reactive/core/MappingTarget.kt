package com.caplin.integration.datasourcex.reactive.core

import com.caplin.datasource.publisher.Publisher
import com.caplin.integration.datasourcex.util.PathAndQuery
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** The target of the mapped Subject [source], which can change. */
internal class MappingTarget(
    private val publisher: Publisher,
    private val source: PathAndQuery,
    private val isContainer: (PathAndQuery) -> Boolean,
) {
    private val lock = ReentrantLock()
    private var target: PathAndQuery? = null

    fun set(target: PathAndQuery) {
        lock.withLock { change(target) }
    }

    /** Publishes the mapping. Does nothing before the first target. */
    fun publish() {
        lock.withLock { target?.let(::publishMapping) }
    }

    private fun change(target: PathAndQuery) {
        val previous = this.target
        if (previous == target) return
        this.target = target
        // When Liberator has the new Container, it adds the Rows to those of the previous
        // Container. An empty image of the source removes them for the peers of the source only.
        if (previous != null && isContainer(target)) publishEmptyContainer()
        publishMapping(target)
    }

    private fun publishMapping(target: PathAndQuery) {
        publisher.publishMappingMessage(
            publisher.messageFactory.createMappingMessage(source.value, target.value),
        )
    }

    private fun publishEmptyContainer() {
        val message = publisher.messageFactory.createContainerMessage(source.value)
        message.isImage = true
        message.isDoNotAuthenticate = true
        publisher.publishToSubscribedPeers(message)
    }
}
