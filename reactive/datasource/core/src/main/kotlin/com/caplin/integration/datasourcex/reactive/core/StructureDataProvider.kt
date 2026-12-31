package com.caplin.integration.datasourcex.reactive.core

import com.caplin.datasource.Peer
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
