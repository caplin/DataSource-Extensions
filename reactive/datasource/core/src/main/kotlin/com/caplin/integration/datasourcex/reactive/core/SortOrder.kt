package com.caplin.integration.datasourcex.reactive.core

import com.caplin.integration.datasourcex.reactive.api.Sort

/** The keys of an order, most significant key first. */
internal class SortOrder(val sorts: List<Sort>) {
    val fields = sorts.map { Field(it.field) }
}
