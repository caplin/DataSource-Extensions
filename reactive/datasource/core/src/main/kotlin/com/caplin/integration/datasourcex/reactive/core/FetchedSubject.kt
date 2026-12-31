package com.caplin.integration.datasourcex.reactive.core

import com.caplin.datasource.Peer
import com.caplin.integration.datasourcex.util.store.Version
import com.caplin.integration.datasourcex.util.store.VersionOrder
import com.caplin.integration.datasourcex.util.store.Versioned
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.time.Duration.Companion.milliseconds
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
    private val lock: ReentrantLock,
    private val outlet: Outlet<T>,
) {
    interface Outlet<T> {
        fun publishToAll(value: T)

        /** Publishes to the peers that have not received a value. */
        fun publishToWaiting(value: T)

        /** Publishes NotFound to all the peers. The Subject is closed. */
        fun fail(cause: Throwable?)

        /** Logs that a fetch failed or found no value. */
        fun logFailedFetch(cause: Throwable?)
    }

    private companion object {
        /** Limits the queries while the source returns a value that is out of date. */
        val PAUSE_BEFORE_NEXT_FETCH = 100.milliseconds
    }

    /** The version of the latest value or removal. */
    var latest: Version? = null
        private set

    /** The version of the removal, until a later value arrives. */
    var removal: Version? = null
        private set

    private var fetch: (suspend () -> Versioned<T>?)? = null

    /** The peers that have a value. */
    private val served = hashSetOf<Peer>()

    /** The peers that have not received a value. */
    private val waiting = hashSetOf<Peer>()

    /** Whether the served peers missed a change. */
    private var isBehind = false

    private var fetching: Job? = null

    private var isClosed = false

    fun onRequest(peer: Peer) {
        if (isClosed) return
        waiting += peer
        startFetch()
    }

    /** Cancels the fetch when it serves no other peer. Returns whether this was the last peer. */
    fun onDiscard(peer: Peer): Boolean {
        served -= peer
        waiting -= peer
        if (!needsFetch()) stopFetch()
        return served.isEmpty() && waiting.isEmpty()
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
        if (current != null && known != null) {
            val order = known.compareWith(current)
            if (order == VersionOrder.NEWER || order == VersionOrder.MIXED) isBehind = true
        }
        startFetch()
    }

    /** Fetches the value again, because the peers can have missed a change. */
    fun refresh(fetch: suspend () -> Versioned<T>?) {
        if (isClosed) return
        this.fetch = fetch
        isBehind = true
        startFetch()
    }

    fun onChange(change: Versioned<T>) {
        if (isClosed) return
        val _ = accept(change)
    }

    /** Stops the fetch. A peer that waits continues to wait for a later upsert. */
    fun onRemoved(version: Version) {
        latest = version
        removal = version
        fetch = null
        isBehind = false
        stopFetch()
    }

    fun fail(cause: Throwable?) {
        if (isClosed) return
        close()
        outlet.fail(cause)
    }

    fun close() {
        isClosed = true
        stopFetch()
    }

    /**
     * Publishes NotFound when every peer waits, or when the served peers missed a change. Otherwise
     * the served peers keep their value. The other peers wait for a change, a later fetch or the
     * request timeout of their Liberator.
     */
    private fun onFailedFetch(cause: Throwable?) {
        fetching = null
        if (served.isEmpty() || isBehind) fail(cause) else outlet.logFailedFetch(cause)
    }

    private fun needsFetch() = isBehind || waiting.isNotEmpty()

    private fun stopFetch() {
        fetching?.cancel()
        fetching = null
    }

    private fun startFetch() {
        val fetch = fetch ?: return
        if (fetching != null || !needsFetch()) return
        val job = scope.launch(start = CoroutineStart.LAZY) { run(fetch) }
        fetching = job
        job.start()
    }

    private suspend fun run(fetch: suspend () -> Versioned<T>?) {
        val self = currentCoroutineContext().job
        try {
            while (true) {
                val value = fetch()
                val isDone = lock.withLock {
                    when {
                        fetching !== self -> true
                        value == null -> {
                            onFailedFetch(null)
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
            lock.withLock { if (fetching === self) onFailedFetch(e) }
        } catch (e: Throwable) {
            lock.withLock { if (fetching === self) onFailedFetch(e) }
        }
    }

    /** Publishes [value] unless it is out of date. Returns whether it was published. */
    private fun accept(value: Versioned<T>): Boolean {
        val order = latest?.let(value.version::compareWith) ?: VersionOrder.NEWER
        when (order) {
            VersionOrder.NEWER -> outlet.publishToAll(value.value)
            VersionOrder.SAME -> if (waiting.isNotEmpty()) outlet.publishToWaiting(value.value)
            VersionOrder.OLDER,
            VersionOrder.MIXED -> return false
        }
        latest = value.version
        removal = null
        served += waiting
        waiting.clear()
        isBehind = false
        stopFetch()
        return true
    }
}
