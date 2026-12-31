package com.caplin.integration.datasourcex.reactive.api

import java.util.Arrays

/**
 * The place of a Row in its Container, as one or more numbers. The lowest Row is first. The parts
 * are compared one after the other. To put the highest value first, negate it. For example,
 * `RowOrder(-createdMicros, leg)` puts the newest trade first, with its legs in ascending order.
 *
 * It replaces the order in which the Rows arrive, and [ContainerConfig.insertAt]. A sort of a
 * request comes first. When the last key of that sort is descending, this order is reversed.
 *
 * State it for each Row of a Container. For a Fetched Container, state it in `keys` and in
 * `changes`. A Row without it goes after the Rows that have it. When a change states another value,
 * the Row moves. When a change does not state it, the Row keeps its last value.
 */
class RowOrder(vararg parts: Long) : Comparable<RowOrder> {
    private val parts: LongArray = parts.copyOf()

    init {
        require(parts.isNotEmpty()) { "An order must have at least one part" }
    }

    override fun compareTo(other: RowOrder): Int = Arrays.compare(parts, other.parts)

    override fun equals(other: Any?): Boolean =
        this === other || (other is RowOrder && parts.contentEquals(other.parts))

    override fun hashCode(): Int = parts.contentHashCode()

    override fun toString(): String = parts.joinToString(prefix = "RowOrder(", postfix = ")")
}
