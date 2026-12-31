@file:JvmName("FetchedSources")

package com.caplin.integration.datasourcex.spring

import com.caplin.integration.datasourcex.reactive.api.ContainerEvent.RowEvent
import com.caplin.integration.datasourcex.reactive.api.ContainerQuery
import com.caplin.integration.datasourcex.reactive.api.Fetched
import com.caplin.integration.datasourcex.reactive.api.FetchedContainer
import com.caplin.integration.datasourcex.reactive.api.RowVersion
import com.caplin.integration.datasourcex.util.store.Versioned
import java.util.function.Function
import java.util.function.Supplier
import kotlinx.coroutines.reactive.asFlow
import kotlinx.coroutines.reactive.awaitFirst
import kotlinx.coroutines.reactive.awaitFirstOrNull
import org.reactivestreams.Publisher

/**
 * A [Fetched] that reads with publishers, for a handler method in Java.
 *
 * @param fetch reads the current value. An empty publisher means that the value does not exist.
 * @param changes provides the changes. Each change holds the full value and its version.
 */
fun <T : Any> fetched(
    fetch: Supplier<out Publisher<Versioned<T>>>,
    changes: Supplier<out Publisher<Versioned<T>>>,
): Fetched<T> =
    Fetched(
        fetch = { fetch.get().awaitFirstOrNull() },
        changes = { changes.get().asFlow() },
    )

/**
 * A [FetchedContainer] that reads with publishers, for a handler method in Java.
 *
 * @param keys reads the keys that the query needs, with their versions.
 * @param fetch reads the current value of the Row with the given key. An empty publisher means that
 *   the Row does not exist.
 * @param changes provides the changes of the Rows, with their versions. Each upsert holds the full
 *   value of the Row.
 */
fun <T : Any> fetchedContainer(
    keys: Function<ContainerQuery, out Publisher<Map<String, RowVersion>>>,
    fetch: Function<String, out Publisher<Versioned<T>>>,
    changes: Supplier<out Publisher<Versioned<RowEvent<T>>>>,
): FetchedContainer<T> =
    FetchedContainer(
        keys = { query -> keys.apply(query).awaitFirst() },
        fetch = { key -> fetch.apply(key).awaitFirstOrNull() },
        changes = { changes.get().asFlow() },
    )
