package com.caplin.integration.datasourcex.reactive.core

import com.caplin.integration.datasourcex.reactive.api.RowOrder

/**
 * The position of a Row in a structure. When the sorts do not decide the order, [place] does. A Row
 * without a [place] goes after the Rows that have it. [sequence] is the position of the Row in the
 * Container. It is different for each Row, so two Rows are never equal.
 */
internal class SortKey(
    order: SortOrder,
    row: FieldReader,
    val sequence: Long,
    private val place: RowOrder? = null,
) : Comparable<SortKey> {
    private val sorts = order.sorts

    private class Value(val rank: Int, val value: Comparable<Any>?)

    private companion object {
        val MISSING = Value(0, null)
        val OTHER_TYPE = Value(1, null)
        val NONE = emptyArray<Value>()
    }

    // The values are parsed once, because a sort compares each Row many times.
    private val values =
        if (sorts.isEmpty()) NONE
        else
            Array(sorts.size) { index ->
                val sort = sorts[index]
                val value = row.read(order.fields[index])
                if (value == null) MISSING
                else sort.type.parseValue(value)?.let { Value(2, it) } ?: OTHER_TYPE
            }

    /** The place and the sequence follow the direction of the last sort. */
    override fun compareTo(other: SortKey): Int {
        for (i in sorts.indices) {
            val order = compare(values[i], other.values[i])
            if (order != 0) return if (sorts[i].isDescending) -order else order
        }
        val order =
            compareValuesBy(this, other, nullsLast<RowOrder>()) { it.place }
                .let { if (it != 0) it else sequence.compareTo(other.sequence) }
        return if (sorts.lastOrNull()?.isDescending == true) -order else order
    }

    private fun compare(first: Value, second: Value): Int {
        if (first.rank != second.rank) return first.rank.compareTo(second.rank)
        return first.value?.compareTo(second.value!!)?.coerceIn(-1, 1) ?: 0
    }
}
