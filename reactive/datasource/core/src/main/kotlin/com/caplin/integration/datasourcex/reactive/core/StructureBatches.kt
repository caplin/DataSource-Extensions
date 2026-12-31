package com.caplin.integration.datasourcex.reactive.core

import com.caplin.integration.datasourcex.reactive.api.ContainerConfig
import com.caplin.integration.datasourcex.util.flow.bufferingDebounce
import kotlin.time.Duration.Companion.seconds
import kotlin.time.toKotlinDuration
import kotlinx.coroutines.flow.Flow

/** The longest time that a change waits for a pause. */
private val MAX_WAIT = 1.seconds

/**
 * Collects the changes of a Container into batches. The first Rows arrive in one batch, because the
 * batch waits for a pause. Changes that never pause are published at each [MAX_WAIT].
 */
internal fun <T> Flow<T>.batches(config: ContainerConfig): Flow<List<T>> {
    val debounce = config.structureDebounce.toKotlinDuration()
    return bufferingDebounce(debounce, maxWait = maxOf(debounce, MAX_WAIT))
}
