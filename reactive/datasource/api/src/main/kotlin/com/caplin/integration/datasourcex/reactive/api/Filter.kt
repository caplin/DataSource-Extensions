package com.caplin.integration.datasourcex.reactive.api

/** Which Rows a Container lists. */
sealed interface Filter {
    /** Every Row. */
    data object All : Filter

    /** The Rows that match both filters. */
    class And(val first: Filter, val second: Filter) : Filter {
        override fun toString(): String = "($first & $second)"
    }

    /** The Rows that match one of the filters or both. */
    class Or(val first: Filter, val second: Filter) : Filter {
        override fun toString(): String = "($first | $second)"
    }

    /** The Rows without a value for [field]. An empty text is a value. */
    class Missing(val field: String) : Filter {
        override fun toString(): String = "$field is missing"
    }

    /**
     * The Rows with a value for [field] that satisfies [comparison]. When the value is a JSON
     * array, one element that satisfies the comparison is sufficient.
     */
    class Term(val field: String, val comparison: Comparison) : Filter {
        override fun toString(): String = "$field $comparison"
    }
}
