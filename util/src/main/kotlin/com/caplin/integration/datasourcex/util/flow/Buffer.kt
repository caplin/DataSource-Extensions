@file:OptIn(ExperimentalCoroutinesApi::class)

package com.caplin.integration.datasourcex.util.flow

import java.time.Duration
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.onFailure
import kotlinx.coroutines.channels.onSuccess
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.whileSelect
import kotlinx.coroutines.yield

/**
 * Collects elements until the upstream is silent for longer than [timeoutMillis] milliseconds. Then
 * emits the collected elements as a [List].
 *
 * When the upstream completes, emits the remaining elements immediately.
 */
fun <T> Flow<T>.bufferingDebounce(timeoutMillis: Long): Flow<List<T>> = channelFlow {
    val itemChannel = produceIn(this)
    var bufferedItems = mutableListOf<T>()
    whileSelect {
        if (bufferedItems.isNotEmpty())
            onTimeout(timeoutMillis) {
                send(bufferedItems)
                bufferedItems = mutableListOf()
                true
            }
        itemChannel.onReceiveCatching { result ->
            result
                .onSuccess { item -> bufferedItems += item }
                .onFailure {
                    if (bufferedItems.isNotEmpty()) {
                        send(bufferedItems)
                        bufferedItems = mutableListOf()
                        yield()
                    }
                    it?.let { throw it }
                }
                .isSuccess
        }
    }
}

/**
 * Collects elements until the upstream is silent for longer than [timeout]. Then emits the
 * collected elements as a [List].
 *
 * When the upstream completes, emits the remaining elements immediately.
 */
fun <T> Flow<T>.bufferingDebounce(timeout: Duration): Flow<List<T>> =
    bufferingDebounce(timeout.toMillis())

/**
 * Collects elements until the upstream is silent for longer than [timeout]. Then emits the
 * collected elements as a [List].
 *
 * When the upstream completes, emits the remaining elements immediately.
 */
fun <T> Flow<T>.bufferingDebounce(timeout: kotlin.time.Duration): Flow<List<T>> =
    bufferingDebounce(timeout.inWholeMilliseconds)
