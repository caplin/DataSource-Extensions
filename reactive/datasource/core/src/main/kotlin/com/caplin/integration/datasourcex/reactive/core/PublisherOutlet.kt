package com.caplin.integration.datasourcex.reactive.core

import com.caplin.datasource.messaging.Message
import com.caplin.datasource.messaging.MessageFactory
import com.caplin.datasource.publisher.Publisher
import com.caplin.integration.datasourcex.util.LogField
import com.caplin.integration.datasourcex.util.PathAndQuery
import io.github.oshai.kotlinlogging.KotlinLogging

/** Publishes the values of the Subject [path]. */
internal class PublisherOutlet<T : Any>(
    private val publisher: Publisher,
    private val path: PathAndQuery,
    private val createImage: MessageFactory.(path: PathAndQuery, value: T) -> Message,
    private val onFail: () -> Unit,
) : FetchedSubject.Outlet<T> {

    private companion object {
        private val logger = KotlinLogging.logger {}
    }

    override fun publishToAll(value: T) {
        publisher.publishToSubscribedPeers(publisher.messageFactory.createImage(path, value))
    }

    override fun publishToWaiting(value: T) {
        publisher.publishInitialMessage(publisher.messageFactory.createImage(path, value))
    }

    override fun fail(cause: Throwable?) {
        logFailedFetch(cause)
        onFail()
        publisher.publishSubjectErrorEvent(
            publisher.messageFactory.createSubjectErrorEvent(path.value, cause.toSubjectError()),
        )
    }

    override fun logFailedFetch(cause: Throwable?) {
        if (cause != null)
            logger.atWarn {
                message = "Unhandled exception in $path"
                this.cause = cause
                payload = mapOf(LogField.PATH to path.toString())
            }
        else
            logger.atWarn {
                message = "Found no value for $path"
                payload = mapOf(LogField.PATH to path.toString())
            }
    }
}
