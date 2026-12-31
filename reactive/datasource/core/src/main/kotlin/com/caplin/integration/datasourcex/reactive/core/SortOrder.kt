package com.caplin.integration.datasourcex.reactive.core

import com.caplin.integration.datasourcex.reactive.api.FieldType
import com.caplin.integration.datasourcex.reactive.api.Sort

/** The keys of an order, most significant key first. */
internal class SortOrder(sorts: List<Sort>) {
    private class Key(val field: Field, val type: FieldType, val isDescending: Boolean)

    // An array, because a sort reads the keys for each comparison.
    private val keys =
        Array(sorts.size) { Key(Field(sorts[it].field), sorts[it].type, sorts[it].isDescending) }

    /** The number of keys. */
    val size
        get() = keys.size

    /** Whether the order of equal Rows is reversed. It follows the direction of the last key. */
    val isTieDescending = keys.lastOrNull()?.isDescending == true

    fun isDescending(index: Int) = keys[index].isDescending

    fun read(row: FieldReader, index: Int): SortValue {
        val key = keys[index]
        val value = row.read(key.field) ?: return SortValue.MISSING
        return key.type.parseValue(value)?.let(::SortValue) ?: SortValue.OTHER_TYPE
    }
}
