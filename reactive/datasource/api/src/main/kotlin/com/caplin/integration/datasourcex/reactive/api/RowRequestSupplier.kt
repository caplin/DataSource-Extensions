package com.caplin.integration.datasourcex.reactive.api

/** Supplies a value for the Row with the given key, in the Container of the [Request]. */
fun interface RowRequestSupplier<T> {
    operator fun Request.invoke(key: String): T
}
