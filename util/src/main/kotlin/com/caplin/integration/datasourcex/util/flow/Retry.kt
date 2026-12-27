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
 * On an error, Retry on the upstream with an exponential delay between each attempt. Behaviour can
 * be modified by proving [onRetry] - if a call to this returns `false` it will stop retrying and
 * propagate the error downstream.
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
 * On an error, retries the upstream after a delay that starts at [minDelay] and doubles after each
 * attempt, up to [maxDelay]. An emission resets the delay. When [onRetry] returns `false`, the
 * error goes downstream.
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
