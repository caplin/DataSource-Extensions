package com.caplin.integration.datasourcex.reactive.api

/** Supplies a value for a [ContainerQuery] on the Container of the [Request]. */
fun interface ContainerQuerySupplier<T> {
    operator fun Request.invoke(query: ContainerQuery): T
}
