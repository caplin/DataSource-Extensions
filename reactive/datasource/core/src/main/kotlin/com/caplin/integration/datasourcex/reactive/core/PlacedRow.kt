package com.caplin.integration.datasourcex.reactive.core

/** The Subject of a Row and its position in a structure. */
internal class PlacedRow(val path: RowPath, val position: SortKey) : Comparable<PlacedRow> {
    override fun compareTo(other: PlacedRow): Int = position.compareTo(other.position)
}
