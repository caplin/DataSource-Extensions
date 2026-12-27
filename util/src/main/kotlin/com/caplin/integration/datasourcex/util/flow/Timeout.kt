@file:OptIn(ExperimentalCoroutinesApi::class)

package com.caplin.integration.datasourcex.util.flow

import java.time.Duration
import java.util.concurrent.TimeoutException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.consumeEach
import kotlinx.coroutines.channels.onSuccess
import kotlinx.coroutines.channels.produce
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select

/**
 * Emits the result of [default] when the first element takes longer than [millis] milliseconds to
 * arrive. Then emits all later elements of the upstream.
 */
@Suppress("UNCHECKED_CAST")
fun <T, R> Flow<T>.timeoutFirstOrDefault(millis: Long, default: () -> R): Flow<R> = channelFlow {
    val receiveChannel = produce { collect { send(it) } }

    select {
        receiveChannel.onReceiveCatching { result -> result.onSuccess { send(it as R) } }
        onTimeout(millis) { send(default()) }
    }
    receiveChannel.consumeEach { send(it as R) }
}

/**
 * Emits the result of [default] when the first element takes longer than [duration] to arrive. Then
 * emits all later elements of the upstream.
 */
fun <T, R> Flow<T>.timeoutFirstOrDefault(duration: Duration, default: () -> R): Flow<R> =
    timeoutFirstOrDefault(duration.toMillis(), default)

/**
 * Emits the result of [default] when the first element takes longer than [duration] to arrive. Then
 * emits all later elements of the upstream.
 */
fun <T, R> Flow<T>.timeoutFirstOrDefault(
    duration: kotlin.time.Duration,
    default: () -> R,
): Flow<R> = timeoutFirstOrDefault(duration.inWholeMilliseconds, default)

/**
 * Emits [default] when the first element takes longer than [millis] milliseconds to arrive. Then
 * emits all later elements of the upstream.
 */
fun <T, R> Flow<T>.timeoutFirstOrDefault(millis: Long, default: R): Flow<R> =
    timeoutFirstOrDefault(millis) { default }

/**
 * Emits [default] when the first element takes longer than [duration] to arrive. Then emits all
 * later elements of the upstream.
 */
fun <T, R> Flow<T>.timeoutFirstOrDefault(duration: Duration, default: R): Flow<R> =
    timeoutFirstOrDefault(duration.toMillis(), default)

/**
 * Emits [default] when the first element takes longer than [duration] to arrive. Then emits all
 * later elements of the upstream.
 */
fun <T, R> Flow<T>.timeoutFirstOrDefault(duration: kotlin.time.Duration, default: R): Flow<R> =
    timeoutFirstOrDefault(duration.inWholeMilliseconds, default)

/**
 * Emits `null` when the first element takes longer than [millis] milliseconds to arrive. Then emits
 * all later elements of the upstream.
 */
fun <T> Flow<T>.timeoutFirstOrNull(millis: Long): Flow<T?> = timeoutFirstOrDefault(millis) { null }

/**
 * Emits `null` when the first element takes longer than [duration] to arrive. Then emits all later
 * elements of the upstream.
 */
fun <T> Flow<T>.timeoutFirstOrNull(duration: Duration): Flow<T?> =
    timeoutFirstOrNull(duration.toMillis())

/**
 * Emits `null` when the first element takes longer than [duration] to arrive. Then emits all later
 * elements of the upstream.
 */
fun <T> Flow<T>.timeoutFirstOrNull(duration: kotlin.time.Duration): Flow<T?> =
    timeoutFirstOrNull(duration.inWholeMilliseconds)

/**
 * Fails with a [TimeoutException] when the first element takes longer than [millis] milliseconds to
 * arrive.
 */
fun <T> Flow<T>.timeoutFirst(millis: Long): Flow<T> =
    timeoutFirstOrDefault(millis) { throw TimeoutException("No event received in ${millis}ms") }

/**
 * Fails with a [TimeoutException] when the first element takes longer than [duration] to arrive.
 */
fun <T> Flow<T>.timeoutFirst(duration: Duration): Flow<T> = timeoutFirst(duration.toMillis())

/**
 * Fails with a [TimeoutException] when the first element takes longer than [duration] to arrive.
 */
fun <T> Flow<T>.timeoutFirst(duration: kotlin.time.Duration): Flow<T> =
    timeoutFirst(duration.inWholeMilliseconds)
