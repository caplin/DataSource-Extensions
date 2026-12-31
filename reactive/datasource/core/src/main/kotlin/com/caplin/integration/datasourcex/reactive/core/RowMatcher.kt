package com.caplin.integration.datasourcex.reactive.core

import com.caplin.integration.datasourcex.reactive.api.Comparison
import com.caplin.integration.datasourcex.reactive.api.Comparison.Operator
import com.caplin.integration.datasourcex.reactive.api.FieldType
import com.caplin.integration.datasourcex.reactive.api.Filter
import java.util.function.BiPredicate
import kotlin.math.abs

/** Two numbers are equal when their difference is less than this value. */
private const val NUMERIC_TOLERANCE = 0.00001

internal fun interface RowMatcher {
    fun matches(row: FieldReader): Boolean
}

/** Converts the values of the filter once, because the matcher then reads many Rows. */
internal fun Filter.toMatcher(): RowMatcher =
    when (this) {
        Filter.All -> RowMatcher { true }
        is Filter.And -> {
            val first = first.toMatcher()
            val second = second.toMatcher()
            RowMatcher { first.matches(it) && second.matches(it) }
        }
        is Filter.Or -> {
            val first = first.toMatcher()
            val second = second.toMatcher()
            RowMatcher { first.matches(it) || second.matches(it) }
        }
        is Filter.Missing -> {
            val field = Field(field)
            RowMatcher { it.read(field) == null }
        }
        is Filter.Term -> {
            val field = Field(field)
            val accepts = comparison.toPredicate()
            RowMatcher { row ->
                when (val value = row.read(field)) {
                    null -> false
                    // Most values are text, and this check is faster than the check for a list.
                    is String -> accepts(value)
                    is List<*> -> value.any { it != null && accepts(it) }
                    else -> accepts(value)
                }
            }
        }
    }

private fun Comparison.toPredicate(): (Any) -> Boolean =
    when (this) {
        is Comparison.Equal ->
            if (type == FieldType.NUMBER) {
                val number = value.toDouble();
                { actual ->
                    doubleOf(actual)?.let {
                        if (isNegated) abs(it - number) >= NUMERIC_TOLERANCE
                        else abs(it - number) < NUMERIC_TOLERANCE
                    } ?: false
                }
            } else {
                val matcher =
                    type.matcher
                        ?: BiPredicate<String, String> { first, second -> first == second };
                { actual -> matcher.test(textOf(actual), value) != isNegated }
            }
        is Comparison.Ordered ->
            when (type) {
                FieldType.TEXT -> { actual ->
                    operator.accepts(textOf(actual).compareTo(value))
                }
                FieldType.NUMBER -> {
                    val number = value.toDouble();
                    { actual ->
                        doubleOf(actual)
                            ?.takeUnless { it.isNaN() || number.isNaN() }
                            ?.let {
                                // Adds zero, because `compareTo` puts -0.0 before 0.0.
                                operator.accepts((it + 0.0).compareTo(number + 0.0))
                            } ?: false
                    }
                }
                else -> {
                    val criterion =
                        requireNotNull(type.parse(value)) { "\"$value\" is not of type $type" };
                    { actual ->
                        type.parseValue(actual)?.let { operator.accepts(it.compareTo(criterion)) }
                            ?: false
                    }
                }
            }
        is Comparison.Matches -> {
            val pattern = BoundedPattern(pattern);
            { actual -> pattern.isIn(textOf(actual)) }
        }
    }

/** Accepts the forms that the Refiner accepts, which include a hexadecimal number and `NaN`. */
private fun doubleOf(value: Any): Double? =
    if (value is Number) value.toDouble()
    else {
        val text = textOf(value)
        try {
            if (text.canBeNumber()) java.lang.Double.parseDouble(text) else null
        } catch (_: NumberFormatException) {
            null
        }
    }

/** Whether the first character can start a number. An exception for each Row is slow. */
private fun String.canBeNumber(): Boolean {
    val first = firstOrNull() ?: return false
    return first <= '9' || startsWith("NaN") || startsWith("Infinity")
}

private fun Operator.accepts(order: Int) =
    when (this) {
        Operator.LESS -> order < 0
        Operator.LESS_OR_EQUAL -> order <= 0
        Operator.GREATER -> order > 0
        Operator.GREATER_OR_EQUAL -> order >= 0
    }
