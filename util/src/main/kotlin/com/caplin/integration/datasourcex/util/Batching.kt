package com.caplin.integration.datasourcex.util

import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Returns a function that loads the value of one key, and that collects the keys of concurrent
 * callers into batches. Use it to read many rows in one query.
 *
 * The first caller opens a batch. The batch starts [load] after [window], or as soon as it holds
 * [maxSize] different keys. Batches can overlap. Limit the number of concurrent queries in [load]
 * where the source needs a limit.
 *
 * The returned function gives `null` for a key that [load] leaves out, and throws the exception
 * that [load] throws. When all the callers of a batch stop waiting, the batch is cancelled.
 *
 * @receiver the scope in which the batches run.
 */
fun <K : Any, V : Any> CoroutineScope.batching(
    window: Duration = 10.milliseconds,
    maxSize: Int = 500,
    load: suspend (keys: Set<K>) -> Map<K, V>,
): suspend (key: K) -> V? {
    require(!window.isNegative()) { "The window must not be negative: $window" }
    require(maxSize > 0) { "The maximum size must be positive: $maxSize" }
    return Batcher(this, window, maxSize, load)::load
}

private class Batcher<K : Any, V : Any>(
    private val scope: CoroutineScope,
    private val window: Duration,
    private val maxSize: Int,
    private val loadAll: suspend (Set<K>) -> Map<K, V>,
) {
    private inner class Batch {
        val callersByKey = LinkedHashMap<K, Int>()
        val full = Job()
        val values = CompletableDeferred<Map<K, V>>()
        lateinit var job: Job
    }

    // Guards `open` and the callers of every batch.
    private val lock = Any()
    private var open: Batch? = null

    suspend fun load(key: K): V? {
        val batch = join(key)
        try {
            return batch.values.await()[key]
        } finally {
            leave(batch, key)
        }
    }

    private fun join(key: K): Batch =
        synchronized(lock) {
            val batch = open ?: Batch().also { open = it }
            val isNew = batch.callersByKey.isEmpty()
            batch.callersByKey.merge(key, 1, Int::plus)
            if (isNew) batch.job = start(batch)
            if (batch.callersByKey.size >= maxSize) {
                open = null
                batch.full.complete()
            }
            batch
        }

    private fun leave(batch: Batch, key: K) {
        val isAbandoned =
            synchronized(lock) {
                batch.callersByKey.computeIfPresent(key) { _, callers ->
                    (callers - 1).takeIf { it > 0 }
                }
                batch.callersByKey.isEmpty().also { if (it && open === batch) open = null }
            }
        if (isAbandoned) batch.job.cancel()
    }

    private fun start(batch: Batch): Job =
        scope
            .launch {
                withTimeoutOrNull(window) { batch.full.join() }
                val keys =
                    synchronized(lock) {
                        if (open === batch) open = null
                        batch.callersByKey.keys.toSet()
                    }
                // The last caller can leave just as the window ends.
                if (keys.isEmpty()) return@launch
                try {
                    batch.values.complete(loadAll(keys))
                } catch (e: CancellationException) {
                    ensureActive()
                    // Only the load was cancelled, for example by a timeout. Thrown as it is, the
                    // exception would look like the cancellation of the caller.
                    batch.values.completeExceptionally(
                        IllegalStateException("The load of a batch was cancelled", e),
                    )
                } catch (e: Throwable) {
                    batch.values.completeExceptionally(e)
                }
            }
            .also { job ->
                // Releases the callers when the scope ends before the load does.
                job.invokeOnCompletion { batch.values.cancel() }
            }
}
