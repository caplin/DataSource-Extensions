@file:OptIn(ExperimentalCoroutinesApi::class)

package com.caplin.integration.datasourcex.util.flow

import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.toKotlinDuration
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.onFailure
import kotlinx.coroutines.channels.onSuccess
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.whileSelect
import kotlinx.coroutines.yield

/**
 * Collects elements until the upstream is silent for longer than [timeoutMillis] milliseconds. Then
 * emits the collected elements as a [List].
 *
 * When the upstream completes, emits the remaining elements immediately.
 */
fun <T> Flow<T>.bufferingDebounce(timeoutMillis: Long): Flow<List<T>> =
    bufferingDebounce(timeoutMillis.milliseconds)

/**
 * Collects elements until the upstream is silent for longer than [timeout]. Then emits the
 * collected elements as a [List].
 *
 * When the upstream completes, emits the remaining elements immediately.
 */
fun <T> Flow<T>.bufferingDebounce(timeout: java.time.Duration): Flow<List<T>> =
    bufferingDebounce(timeout.toKotlinDuration())

/**
 * Collects elements until the upstream is silent for longer than [timeout]. Then emits the
 * collected elements as a [List].
 *
 * When the upstream completes, emits the remaining elements immediately.
 */
fun <T> Flow<T>.bufferingDebounce(timeout: Duration): Flow<List<T>> =
    bufferingDebounce(timeout, Duration.INFINITE)

/**
 * Collects elements until the upstream is silent for longer than [timeout], or until the first
 * collected element has waited for [maxWait]. Then emits the collected elements as a [List].
 *
 * An upstream that is never silent emits a list at each [maxWait]. When the upstream completes,
 * emits the remaining elements immediately.
 */
fun <T> Flow<T>.bufferingDebounce(timeout: Duration, maxWait: Duration): Flow<List<T>> =
    channelFlow {
        val itemChannel = produceIn(this)
        var bufferedItems = mutableListOf<T>()
        var longestWait: Job? = null

        suspend fun sendBufferedItems() {
            longestWait?.cancel()
            longestWait = null
            val items = bufferedItems
            bufferedItems = mutableListOf()
            if (items.isNotEmpty()) send(items)
        }

        whileSelect {
            // When several clauses are ready, `select` takes the first.
            longestWait?.onJoin {
                sendBufferedItems()
                true
            }
            if (bufferedItems.isNotEmpty())
                onTimeout(timeout) {
                    sendBufferedItems()
                    true
                }
            itemChannel.onReceiveCatching { result ->
                result
                    .onSuccess { item ->
                        if (bufferedItems.isEmpty() && maxWait.isFinite())
                            longestWait = launch { delay(maxWait) }
                        bufferedItems += item
                    }
                    .onFailure {
                        sendBufferedItems()
                        yield()
                        it?.let { throw it }
                    }
                    .isSuccess
            }
        }
    }
