package com.caplin.integration.datasourcex.reactive.core

import java.math.BigDecimal

/** The value of one key of an order, in a form that is fast to compare. */
internal class SortValue
private constructor(private val rank: Int, private val value: Comparable<Any>?) {
    constructor(value: Comparable<Any>) : this(2, value)

    // Most decimals differ as a `double`, which is faster to compare. For all other types this is
    // NaN, which is not less and not greater than any number.
    private val approximation = (value as? BigDecimal)?.toDouble() ?: Double.NaN

    /** Returns -1, 0 or 1. */
    fun compare(other: SortValue): Int {
        if (approximation < other.approximation) return -1
        if (approximation > other.approximation) return 1
        if (rank != other.rank) return if (rank < other.rank) -1 else 1
        if (value == null || value === other.value) return 0
        return value.compareTo(other.value!!).coerceIn(-1, 1)
    }

    companion object {
        /** A Row without the field goes first. */
        val MISSING = SortValue(0, null)

        /** A value that is not of the type of the key goes second. */
        val OTHER_TYPE = SortValue(1, null)
    }
}
