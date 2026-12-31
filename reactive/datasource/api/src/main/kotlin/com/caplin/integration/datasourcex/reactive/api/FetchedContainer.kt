package com.caplin.integration.datasourcex.reactive.api

import com.caplin.integration.datasourcex.reactive.api.ContainerEvent.RowEvent
import com.caplin.integration.datasourcex.util.store.Versioned
import kotlinx.coroutines.flow.Flow

/**
 * The source of one Container of a Fetched binding. The library keeps the key and the version of
 * each Row, and discards the values. When a peer requests a Row, the library calls [fetch].
 *
 * @property keys reads the keys of the Container, with their versions, or returns
 *   [ContainerKeys.Empty] to show a message. When the Container is Refined, the [ContainerQuery]
 *   holds a filter and an order. The library calls the function once for each structure that a peer
 *   opens. The order of the map decides which Rows the limit keeps. The library sorts the Rows of a
 *   Refined Container.
 * @property fetch reads the current value of the Row with the given key. It returns `null` when the
 *   Row does not exist. A Row follows the rules of [Fetched.fetch] when [fetch] throws, returns
 *   `null` or continues for too long.
 * @property changes returns the changes of the Rows, with their versions. Each upsert holds the
 *   full value of the Row. The library starts to collect the Flow before it calls [keys]. The Flow
 *   must subscribe to its source before it first suspends. A Flow that subscribes in another
 *   coroutine, for example after `flowOn`, can lose a change.
 */
class FetchedContainer<out T : Any>(
    val keys: suspend (query: ContainerQuery) -> ContainerKeys,
    val fetch: suspend (key: String) -> Versioned<T>?,
    val changes: () -> Flow<Versioned<RowEvent<T>>>,
)
