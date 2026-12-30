package com.caplin.integration.datasourcex.reactive.core

import com.caplin.datasource.SubjectError
import com.caplin.datasource.publisher.CachingPublisher
import com.caplin.integration.datasourcex.reactive.api.InsertAt
import com.caplin.integration.datasourcex.util.getLogger

private val logger = getLogger<InternalContainerEvent>()

/** Publishes the insertions and removals of the Rows of the Container [path]. */
internal fun CachingPublisher.publishContainerEvents(
    path: String,
    events: List<InternalContainerEvent>,
    insertAt: InsertAt,
) {
    publish(
        cachedMessageFactory.createContainerMessage(path).apply {
            isDoNotAuthenticate = true
            events.forEach { event ->
                when (event) {
                    is InternalContainerEvent.Inserted -> {
                        logger.debug { "Inserted row ${event.path} in $path" }
                        when (insertAt) {
                            InsertAt.HEAD -> insertElement(event.path, 0)
                            InsertAt.TAIL -> addElement(event.path)
                        }
                    }
                    is InternalContainerEvent.Removed -> {
                        logger.debug { "Removed row ${event.path} in $path" }
                        removeElement(event.path)
                    }
                }
            }
        },
    )
}

internal fun CachingPublisher.publishNotFound(path: String) {
    publishSubjectErrorEvent(
        cachedMessageFactory.createSubjectErrorEvent(path, SubjectError.NotFound),
    )
}
