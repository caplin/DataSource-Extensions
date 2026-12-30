package com.caplin.integration.datasourcex.reactive.core

import com.caplin.integration.datasourcex.util.store.Version
import com.caplin.integration.datasourcex.util.store.VersionOrder
import com.caplin.integration.datasourcex.util.store.Versioned
import java.time.Duration
import java.util.concurrent.TimeoutException
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.toKotlinDuration
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch

/**
 * One requested Subject of a Fetched binding. It decides which values to publish, and keeps only
 * the [Version] of the latest value.
 *
 * Hold [lock] to call a function of this class. Each publication also holds the lock. The values
 * then reach the peers in the order of their versions.
 */
internal class FetchedSubject<T : Any>(
    private val scope: CoroutineScope,
    private val timeout: Duration,
    private val lock: Any,
    private val outlet: Outlet<T>,
) {
    interface Outlet<T> {
        fun publishToAll(value: T)

        /** Publishes to the peers that have not received a value. */
        fun publishToWaiting(value: T)

        /** Publishes NotFound. The Subject is closed. */
        fun fail(cause: Throwable?)
    }

    private companion object {
        /** Limits the queries while the source returns a value that is out of date. */
        val PAUSE_BEFORE_NEXT_FETCH = 100.milliseconds
    }

    /** The version of the latest value or removal. */
    var latest: Version? = null
        private set

    private var fetch: (suspend () -> Versioned<T>?)? = null

    /** The timeout of the peers that wait. Active while a peer waits. */
    private var waiting: Job? = null

    private var fetching: Job? = null

    private var isClosed = false

    fun onRequest() {
        if (isClosed || waiting != null) return
        waiting = scope.launch {
            delay(timeout.toKotlinDuration())
            val self = coroutineContext.job
            synchronized(lock) {
                if (waiting === self) fail(TimeoutException("Found no value in $timeout"))
            }
        }
        startFetch()
    }

    /**
     * Sets the function that reads the value. [known] is a version that the source has reached. The
     * value is fetched when a peer waits, or when [known] shows that the peers missed a change.
     */
    fun attach(known: Version?, fetch: suspend () -> Versioned<T>?) {
        if (isClosed) return
        val current = latest
        this.fetch = fetch
        if (current == null) latest = known
        val isBehind =
            current != null &&
                known != null &&
                known.compareWith(current).let {
                    it == VersionOrder.NEWER || it == VersionOrder.MIXED
                }
        if (isBehind) onRequest()
        if (waiting != null) startFetch()
    }

    fun onChange(change: Versioned<T>) {
        if (isClosed) return
        val _ = accept(change)
    }

    /** Stops the fetch. A peer that waits continues to wait for the timeout or a later upsert. */
    fun onRemoved(version: Version) {
        latest = version
        fetch = null
        fetching?.cancel()
        fetching = null
    }

    fun fail(cause: Throwable?) {
        if (isClosed) return
        close()
        outlet.fail(cause)
    }

    fun close() {
        isClosed = true
        stopWaiting()
    }

    private fun stopWaiting() {
        fetching?.cancel()
        fetching = null
        waiting?.cancel()
        waiting = null
    }

    private fun startFetch() {
        val fetch = fetch ?: return
        if (fetching != null) return
        val job = scope.launch(start = CoroutineStart.LAZY) { run(fetch) }
        fetching = job
        job.start()
    }

    private suspend fun run(fetch: suspend () -> Versioned<T>?) {
        val self = currentCoroutineContext().job
        try {
            while (true) {
                val value = fetch()
                val isDone =
                    synchronized(lock) {
                        when {
                            fetching !== self -> true
                            value == null -> {
                                fail(null)
                                true
                            }
                            else -> accept(value)
                        }
                    }
                if (isDone) return
                delay(PAUSE_BEFORE_NEXT_FETCH)
            }
        } catch (e: CancellationException) {
            // Only the fetch was cancelled, for example by a timeout of the source.
            self.ensureActive()
            synchronized(lock) { if (fetching === self) fail(e) }
        } catch (e: Throwable) {
            synchronized(lock) { if (fetching === self) fail(e) }
        }
    }

    /** Publishes [value] unless it is out of date. Returns whether it was published. */
    private fun accept(value: Versioned<T>): Boolean {
        val order = latest?.let(value.version::compareWith) ?: VersionOrder.NEWER
        when (order) {
            VersionOrder.NEWER -> outlet.publishToAll(value.value)
            VersionOrder.SAME -> if (waiting != null) outlet.publishToWaiting(value.value)
            VersionOrder.OLDER,
            VersionOrder.MIXED -> return false
        }
        latest = value.version
        stopWaiting()
        return true
    }
}
