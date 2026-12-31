package com.caplin.integration.datasourcex.reactive.core

import com.caplin.datasource.SubjectError
import com.caplin.datasource.messaging.Message
import com.caplin.datasource.messaging.MessageFactory
import com.caplin.datasource.publisher.DataProvider
import com.caplin.datasource.publisher.DiscardEvent
import com.caplin.datasource.publisher.Publisher
import com.caplin.datasource.publisher.RequestEvent
import com.caplin.integration.datasourcex.reactive.api.Fetched
import com.caplin.integration.datasourcex.util.LogField
import com.caplin.integration.datasourcex.util.PathAndQuery
import io.github.oshai.kotlinlogging.KotlinLogging
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch

/** Serves the Subjects of a Fetched binding, each from the source that [supplier] returns. */
internal class FetchedDataProvider<T : Any>(
    private val scope: CoroutineScope,
    private val supplier: suspend (path: PathAndQuery) -> Fetched<T>,
    private val createImage: MessageFactory.(path: PathAndQuery, value: T) -> Message,
) : DataProvider {

    private class Entry<T : Any>(val subject: FetchedSubject<T>, var job: Job? = null)

    private val lock = ReentrantLock()
    private val entries = hashMapOf<PathAndQuery, Entry<T>>()
    private lateinit var publisher: Publisher

    override fun setPublisher(publisher: Publisher) {
        this.publisher = publisher
    }

    override fun onRequest(requestEvent: RequestEvent) {
        val path = PathAndQuery(requestEvent.subject)
        if (publisher.mapToSortedQuery(path)) return
        lock.withLock {
            entries.getOrPut(path) { open(path) }.subject.onRequest(requestEvent.peer)
        }
    }

    override fun onDiscard(discardEvent: DiscardEvent) {
        val path = PathAndQuery(discardEvent.subject)
        lock.withLock {
            val entry = entries[path] ?: return
            if (entry.subject.onDiscard(discardEvent.peer)) {
                entries.remove(path)
                entry.close()
            }
        }
    }

    private fun open(path: PathAndQuery): Entry<T> {
        lateinit var entry: Entry<T>
        val outlet =
            PublisherOutlet(publisher, path, createImage) {
                entries.remove(path, entry)
                entry.job?.cancel()
            }
        entry = Entry(FetchedSubject(scope, lock, outlet))
        entry.job = scope.launch { collectChanges(path, entry.subject) }
        return entry
    }

    private fun Entry<T>.close() {
        subject.close()
        job?.cancel()
    }

    private suspend fun collectChanges(path: PathAndQuery, subject: FetchedSubject<T>) {
        val self = currentCoroutineContext().job
        val failure: Throwable? =
            try {
                val source = withPath(path) { supplier(path) }
                coroutineScope {
                    // The start is undispatched, because the changes must have a subscriber before
                    // the fetch starts.
                    launch(start = CoroutineStart.UNDISPATCHED) {
                        flowWithPath(path) { source.changes() }
                            .collect { lock.withLock { subject.onChange(it) } }
                    }
                    lock.withLock { subject.attach(null) { withPath(path, source.fetch) } }
                }
                null
            } catch (e: CancellationException) {
                self.ensureActive()
                e
            } catch (e: Throwable) {
                e
            }
        lock.withLock { subject.fail(failure) }
    }
}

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
            publisher.messageFactory.createSubjectErrorEvent(path.value, SubjectError.NotFound),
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
