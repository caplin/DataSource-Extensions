package com.caplin.integration.datasourcex.reactive.api

import com.caplin.integration.datasourcex.util.store.Versioned
import kotlinx.coroutines.flow.Flow

/**
 * The source of one Subject of a Fetched binding. The library keeps the version of the value and
 * discards the value. When a late peer requests the Subject, the library calls [fetch] again.
 *
 * @property changes returns the changes of the value. Each change holds the full value. The library
 *   starts to collect the Flow before it calls [fetch], and collects it until the last peer
 *   discards the Subject. The Flow must subscribe to its source before it first suspends. A Flow
 *   that subscribes in another coroutine, for example after `flowOn`, can lose a change.
 * @property fetch reads the current value. It returns `null` when the value does not exist. The
 *   library then publishes NotFound. It also publishes NotFound when [fetch] throws or passes the
 *   timeout.
 */
class Fetched<out T : Any>(
    val changes: () -> Flow<Versioned<T>>,
    val fetch: suspend () -> Versioned<T>?,
)
