package com.caplin.integration.datasourcex.reactive.core

/** A sorted list of the Rows of a structure. The methods find a Row with a binary search. */
internal class PlacedRows {
    private var rows = arrayOfNulls<PlacedRow>(16)

    var size = 0
        private set

    operator fun get(index: Int): PlacedRow = rows[index]!!

    /** Replaces all the Rows. [replacement] can have any order. */
    fun replaceAll(replacement: Collection<PlacedRow>) {
        rows = replacement.toTypedArray()
        size = replacement.size
        rows.sort(0, size)
    }

    /** Returns the index of the new Row. */
    fun insert(row: PlacedRow): Int {
        if (size == rows.size) rows = rows.copyOf(maxOf(16, size + size / 2))
        val index = insertionIndex(row.position, 0, size)
        rows.copyInto(rows, index + 1, index, size)
        rows[index] = row
        size++
        return index
    }

    fun remove(position: SortKey) {
        val index = indexOf(position)
        rows.copyInto(rows, index, index + 1, size)
        rows[--size] = null
    }

    /**
     * Replaces the Row at [previous] with [row]. Returns the new index, or `null` when the index is
     * the same.
     */
    fun move(previous: SortKey, row: PlacedRow): Int? {
        val from = indexOf(previous)
        val position = row.position
        val to =
            when {
                // The Rows between the two places move by one place. The other Rows do not move.
                from > 0 && rows[from - 1]!!.position > position ->
                    insertionIndex(position, 0, from - 1).also {
                        rows.copyInto(rows, it + 1, it, from)
                    }
                from < size - 1 && rows[from + 1]!!.position < position ->
                    (insertionIndex(position, from + 2, size) - 1).also {
                        rows.copyInto(rows, from, from + 1, it + 1)
                    }
                else -> from
            }
        rows[to] = row
        return to.takeIf { it != from }
    }

    // The sequence makes each position different, so the search finds one Row at most.
    private fun indexOf(position: SortKey): Int {
        val index = insertionIndex(position, 0, size)
        check(index < size && rows[index]!!.position.compareTo(position) == 0) {
            "The structure does not have the Row"
        }
        return index
    }

    /** Returns the index of the first Row in the range that is not before [position]. */
    private fun insertionIndex(position: SortKey, fromIndex: Int, toIndex: Int): Int {
        var low = fromIndex
        var high = toIndex
        while (low < high) {
            val middle = (low + high) ushr 1
            if (rows[middle]!!.position < position) low = middle + 1 else high = middle
        }
        return low
    }
}
