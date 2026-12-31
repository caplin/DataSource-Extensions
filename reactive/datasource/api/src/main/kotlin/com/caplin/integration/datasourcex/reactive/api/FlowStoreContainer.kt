package com.caplin.integration.datasourcex.reactive.api

import com.caplin.integration.datasourcex.reactive.api.ContainerEvent.RowEvent
import com.caplin.integration.datasourcex.util.flow.VersionedMapEvent
import com.caplin.integration.datasourcex.util.store.FlowStore
import com.caplin.integration.datasourcex.util.store.Versioned
import kotlinx.coroutines.flow.map

/**
 * Returns a Fetched Container whose Rows are the values of this store that match [predicate].
 *
 * The store reads each value again when its cache does not have the value. When an update no longer
 * matches [predicate], the Row leaves the Container.
 *
 * @param keys reads the keys that match [predicate], with their versions, because a store has no
 *   list of its keys. [FetchedContainer.keys] gives the rules.
 * @param rowKey returns the key of the Row for a key of the store.
 * @param storeKey returns the key of the store for the key of a Row, or `null` when the text is not
 *   a key. A peer can request each text.
 * @param predicate returns whether a value belongs to the Container. It must agree with [keys]. It
 *   also applies to a single Row, so that a peer cannot read a Row of another Container.
 * @param transform returns the value to publish.
 * @sample samples.Samples.fetchedFromStore
 */
fun <K : Any, V : Any, T : Any> FlowStore<K, V>.fetchedContainer(
    keys: suspend (query: ContainerQuery) -> Map<K, RowVersion>,
    rowKey: (K) -> String,
    storeKey: (String) -> K?,
    predicate: (K, V) -> Boolean = { _, _ -> true },
    transform: (V) -> T,
): FetchedContainer<T> =
    FetchedContainer(
        keys = { query -> ContainerKeys.Rows(keys(query).mapKeys { rowKey(it.key) }) },
        fetch = { text ->
            storeKey(text)?.let { key ->
                async
                    .getVersioned(key)
                    ?.takeIf { predicate(key, it.value) }
                    ?.let { Versioned(transform(it.value), it.version) }
            }
        },
        changes = {
            asFlow().map { event ->
                val key = rowKey(event.key)
                val row =
                    if (event is VersionedMapEvent.Upsert && predicate(event.key, event.value))
                        RowEvent.Upsert(key, transform(event.value))
                    else RowEvent.Remove(key)
                Versioned(row, event.version)
            }
        },
    )
