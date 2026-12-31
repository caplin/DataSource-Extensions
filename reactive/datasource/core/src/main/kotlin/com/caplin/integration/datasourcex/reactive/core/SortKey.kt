package com.caplin.integration.datasourcex.reactive.core

import com.caplin.integration.datasourcex.reactive.api.RowOrder

/**
 * The position of a Row in a structure. When the sorts do not decide the order, [place] does. A Row
 * without a [place] goes after the Rows that have it. [sequence] is the position of the Row in the
 * Container. It is different for each Row, so two Rows are never equal.
 */
internal class SortKey(
    private val order: SortOrder,
    row: FieldReader,
    val sequence: Long,
    private val place: RowOrder? = null,
) : Comparable<SortKey> {
    // The values are parsed once, because a sort compares each Row many times.
    private val values = if (order.size == 0) NONE else Array(order.size) { order.read(row, it) }

    /** The place and the sequence follow the direction of the last sort. */
    override fun compareTo(other: SortKey): Int {
        for (i in values.indices) {
            val result = values[i].compare(other.values[i])
            if (result != 0) return if (order.isDescending(i)) -result else result
        }
        val result = comparePlaces(other)
        return if (order.isTieDescending) -result else result
    }

    private fun comparePlaces(other: SortKey): Int {
        if (place !== other.place) {
            if (place == null) return 1
            if (other.place == null) return -1
            val result = place.compareTo(other.place).coerceIn(-1, 1)
            if (result != 0) return result
        }
        return sequence.compareTo(other.sequence)
    }

    private companion object {
        val NONE = emptyArray<SortValue>()
    }
}
