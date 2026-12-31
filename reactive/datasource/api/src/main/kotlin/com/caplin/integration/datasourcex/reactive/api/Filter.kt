package com.caplin.integration.datasourcex.reactive.api

import java.util.regex.Pattern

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

/** A comparison of the value of a field with the value in a request. */
sealed interface Comparison {
    /**
     * The value is equal to [value], or different when [isNegated] is `true`.
     *
     * @property type [FieldType.TEXT], [FieldType.NUMBER], or a declared type with a
     *   [matcher][FieldType.matcher]. Two numbers are equal when their difference is less than
     *   0.00001.
     */
    class Equal(val type: FieldType, val value: String, val isNegated: Boolean) : Comparison {
        override fun toString(): String = "${if (isNegated) "!=" else "="} $type '$value'"
    }

    /** The value is before or after [value] in the order of [type]. */
    class Ordered(val type: FieldType, val operator: Operator, val value: String) : Comparison {
        override fun toString(): String = "${operator.symbol} $type '$value'"
    }

    /** The regular expression [pattern] matches a part of the value. */
    class Matches(val pattern: Pattern) : Comparison {
        override fun toString(): String = "~ '$pattern'"
    }

    enum class Operator(val symbol: String) {
        LESS("<"),
        LESS_OR_EQUAL("<="),
        GREATER(">"),
        GREATER_OR_EQUAL(">="),
    }
}
