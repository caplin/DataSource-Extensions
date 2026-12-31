package com.caplin.integration.datasourcex.reactive.api

import com.caplin.integration.datasourcex.util.store.Versioned
import kotlinx.coroutines.flow.Flow

/**
 * The source of one Subject of a Fetched binding. The library calls [fetch] many times: for the
 * first peer, and again for each late peer. Between the calls, it keeps the version of the value
 * and discards the value.
 *
 * @property fetch reads the current value. It returns `null` when the value does not exist.
 *
 *   When every peer waits for a value, `null` sends NotFound to the peers, and an exception sends
 *   Unavailable. [fetch] can throw a [SubjectException] to name another error. When a peer already
 *   has a value, that peer keeps the value. A peer that waits then receives an error from its
 *   Liberator at the request timeout of the Liberator.
 *
 *   The library cancels [fetch] when the last peer that waits discards the Subject.
 *
 * @property changes returns the changes of the value. Each change holds the full value. The library
 *   starts to collect the Flow before it calls [fetch], and collects it until the last peer
 *   discards the Subject. The Flow must subscribe to its source before it first suspends. A Flow
 *   that subscribes in another coroutine, for example after `flowOn`, can lose a change.
 */
class Fetched<out T : Any>(
    val fetch: suspend () -> Versioned<T>?,
    val changes: () -> Flow<Versioned<T>>,
)
