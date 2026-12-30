@file:JvmName("FetchedSources")

package com.caplin.integration.datasourcex.spring

import com.caplin.integration.datasourcex.reactive.api.ContainerEvent.RowEvent
import com.caplin.integration.datasourcex.reactive.api.Fetched
import com.caplin.integration.datasourcex.reactive.api.FetchedContainer
import com.caplin.integration.datasourcex.util.store.Version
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
 * @param changes provides the changes. Each change holds the full value and its version.
 * @param fetch reads the current value. An empty publisher means that the value does not exist.
 */
fun <T : Any> fetched(
    changes: Supplier<out Publisher<Versioned<T>>>,
    fetch: Supplier<out Publisher<Versioned<T>>>,
): Fetched<T> =
    Fetched(
        changes = { changes.get().asFlow() },
        fetch = { fetch.get().awaitFirstOrNull() },
    )

/**
 * A [FetchedContainer] that reads with publishers, for a handler method in Java.
 *
 * @param keys reads the keys of the Container, with their versions.
 * @param changes provides the changes of the Rows, with their versions. Each upsert holds the full
 *   value of the Row.
 * @param fetch reads the current value of the Row with the given key. An empty publisher means that
 *   the Row does not exist.
 */
fun <T : Any> fetchedContainer(
    keys: Supplier<out Publisher<Map<String, Version>>>,
    changes: Supplier<out Publisher<Versioned<RowEvent<T>>>>,
    fetch: Function<String, out Publisher<Versioned<T>>>,
): FetchedContainer<T> =
    FetchedContainer(
        keys = { keys.get().awaitFirst() },
        changes = { changes.get().asFlow() },
        fetch = { key -> fetch.apply(key).awaitFirstOrNull() },
    )
