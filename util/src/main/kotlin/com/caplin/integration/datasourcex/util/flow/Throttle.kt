@file:OptIn(ExperimentalCoroutinesApi::class)

package com.caplin.integration.datasourcex.util.flow

import kotlin.time.Duration
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.onFailure
import kotlinx.coroutines.channels.onSuccess
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.whileSelect

/**
 * Emits the first element immediately. Then emits at most one element in each period of
 * [timeMillis] milliseconds. When several elements arrive in a period, emits the latest element and
 * drops the others.
 *
 * When the upstream completes, emits the latest waiting element immediately.
 */
@Suppress("UNCHECKED_CAST")
fun <T : Any> Flow<T>.throttleLatest(timeMillis: Long): Flow<T> = flow {
    coroutineScope {
        val receiveChannel = produceIn(this)

        emit(receiveChannel.receiveCatching().getOrNull() ?: return@coroutineScope)

        var delayJob: Job? = launch { delay(timeMillis) }

        var queuedEvent: Any? = UNSET
        whileSelect {
            receiveChannel.onReceiveCatching { channelResult ->
                channelResult
                    .onSuccess { event ->
                        if (delayJob == null) {
                            emit(event)
                            delayJob = launch { delay(timeMillis) }
                        } else queuedEvent = event
                    }
                    .onFailure {
                        if (queuedEvent !== UNSET) {
                            emit(queuedEvent as T)
                        }
                    }
                    .isSuccess
            }
            delayJob?.onJoin?.invoke {
                delayJob =
                    if (queuedEvent === UNSET) null
                    else {
                        emit(queuedEvent as T)
                        queuedEvent = UNSET
                        launch { delay(timeMillis) }
                    }
                true
            }
        }
    }
}

/**
 * Emits the first element immediately. Then emits at most one element in each period of [period].
 * When several elements arrive in a period, emits the latest element and drops the others.
 *
 * When the upstream completes, emits the latest waiting element immediately.
 */
fun <T : Any> Flow<T>.throttleLatest(period: Duration): Flow<T> =
    throttleLatest(period.inWholeMilliseconds)
