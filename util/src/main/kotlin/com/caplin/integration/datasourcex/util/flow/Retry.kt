package com.caplin.integration.datasourcex.util.flow

import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.retry

/**
 * Retries the upstream after an error. The first delay is [minMillis]. Each later delay is twice
 * the previous delay, up to [maxMillis]. An emission resets the delay to [minMillis].
 *
 * When [onRetry] returns `false`, the retries stop and the downstream receives the error.
 */
fun <T> Flow<T>.retryWithExponentialBackoff(
    minMillis: Long = 100L,
    maxMillis: Long = 60000L,
    onRetry: (suspend (Throwable, Long) -> Boolean) = { _, _ -> true },
): Flow<T> {
    check(minMillis < maxMillis) {
        "Min millis $minMillis should be less than max millis $maxMillis"
    }
    return flow {
        var nextDelay = minMillis
        emitAll(
            retry {
                if (onRetry(it, nextDelay)) {
                    delay(nextDelay)
                    nextDelay = minOf(maxMillis, nextDelay * 2)
                    true
                } else false
            }
                .onEach { nextDelay = minMillis },
        )
    }
}

/**
 * Retries the upstream after an error. The first delay is [minDelay]. Each later delay is twice the
 * previous delay, up to [maxDelay]. An emission resets the delay to [minDelay].
 *
 * When [onRetry] returns `false`, the retries stop and the downstream receives the error.
 */
fun <T> Flow<T>.retryWithExponentialBackoff(
    minDelay: Duration = 100.milliseconds,
    maxDelay: Duration,
    onRetry: (suspend (Throwable, Duration) -> Boolean) = { _, _ -> true },
): Flow<T> =
    retryWithExponentialBackoff(
        minDelay.inWholeMilliseconds,
        maxDelay.inWholeMilliseconds,
    ) { throwable, nextDelay ->
        onRetry(throwable, nextDelay.milliseconds)
    }
