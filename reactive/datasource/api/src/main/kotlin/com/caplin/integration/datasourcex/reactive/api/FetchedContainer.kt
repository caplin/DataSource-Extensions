package com.caplin.integration.datasourcex.reactive.api

import com.caplin.integration.datasourcex.reactive.api.ContainerEvent.RowEvent
import com.caplin.integration.datasourcex.util.store.Version
import com.caplin.integration.datasourcex.util.store.Versioned
import kotlinx.coroutines.flow.Flow

/**
 * The source of one Container of a Fetched binding. The library keeps the key and the version of
 * each Row, and discards the values. When a peer requests a Row, the library calls [fetch].
 *
 * @property keys reads the keys of the Container, with their versions.
 * @property changes returns the changes of the Rows, with their versions. Each upsert holds the
 *   full value of the Row. The library starts to collect the Flow before it calls [keys]. The Flow
 *   must subscribe to its source before it first suspends. A Flow that subscribes in another
 *   coroutine, for example after `flowOn`, can lose a change.
 * @property fetch reads the current value of the Row with the given key. It returns `null` when the
 *   Row does not exist. A Row follows the rules of [Fetched.fetch] when [fetch] throws, returns
 *   `null` or continues for too long.
 */
class FetchedContainer<out T : Any>(
    val keys: suspend () -> Map<String, Version>,
    val changes: () -> Flow<Versioned<RowEvent<T>>>,
    val fetch: suspend (key: String) -> Versioned<T>?,
)
