package com.caplin.integration.datasourcex.reactive.core

import com.caplin.integration.datasourcex.reactive.api.Comparison
import com.caplin.integration.datasourcex.reactive.api.Comparison.Operator
import com.caplin.integration.datasourcex.reactive.api.FieldType
import com.caplin.integration.datasourcex.reactive.api.Filter
import java.util.regex.Pattern

internal class FilterParser(private val fieldTypes: Map<String, FieldType>) {
    private companion object {
        const val MAX_PARTS = 1000
        val FILTER_TYPES = setOf("text", "number")
        val TERM = Regex("([^=!><~#()&|]+)(>=|>|<=|<|!==|!=|==|=|~|#|!)([^=!><~#()&|]*)")
    }

    fun parse(expression: String): Filter {
        if (expression.isEmpty()) return Filter.All
        // The library and the source call themselves for each part of a filter. A filter with too
        // many parts would use all of the stack.
        require(
            maxOf(expression.count { it in "&|" }, expression.count { it == '(' }) < MAX_PARTS,
        ) {
            "The filter has more than $MAX_PARTS terms or brackets"
        }
        return parseExpression(expression)
    }

    /**
     * Splits at the first `&` or `|` outside brackets. The two operators have equal precedence, and
     * group from the right. Only a complete expression can be empty.
     */
    private fun parseExpression(expression: String): Filter {
        val unwrapped = unwrap(expression)
        val split = firstOperator(unwrapped)
        if (split == -1) return parseTerm(unwrapped)
        val first = parseExpression(unwrapped.substring(0, split))
        val second = parseExpression(unwrapped.substring(split + 1))
        return if (unwrapped[split] == '&') Filter.And(first, second) else Filter.Or(first, second)
    }

    private tailrec fun unwrap(expression: String): String =
        if (expression.length > 1 && expression.startsWith("(") && firstOperator(expression) == -1)
            unwrap(expression.substring(1, expression.length - 1))
        else expression

    private fun firstOperator(expression: String): Int {
        var depth = 0
        expression.forEachIndexed { index, char ->
            when (char) {
                '(' -> depth++
                ')' -> require(--depth >= 0) { "\"$expression\" has a bracket without a start" }
                '&',
                '|' -> if (depth == 0) return index
            }
        }
        require(depth == 0) { "\"$expression\" has a bracket without an end" }
        return -1
    }

    private fun parseTerm(expression: String): Filter {
        val (typeAndField, operator, encodedValue) =
            requireNotNull(TERM.matchEntire(expression)) { "\"$expression\" is not a term" }
                .destructured
        val parts = typeAndField.split(':')
        val type = if (parts.size > 1) parts[0] else null
        val field = decodeField(if (parts.size > 1) parts[1] else typeAndField)
        require(
            type == null || type in FILTER_TYPES || type == fieldTypes[field]?.name,
        ) {
            "\"$type\" is not a filter type"
        }
        if (operator == "!") return Filter.Missing(field)
        return Filter.Term(field, comparison(field, type, operator, decode(encodedValue)))
    }

    private fun comparison(
        field: String,
        type: String?,
        operator: String,
        value: String,
    ): Comparison =
        when (operator) {
            "==" -> Comparison.Equal(FieldType.NUMBER, value.asNumber(), isNegated = false)
            "!==" -> Comparison.Equal(FieldType.NUMBER, value.asNumber(), isNegated = true)
            "=",
            "!=" -> {
                val isNegated = operator == "!="
                // A term without the name of the type compares text, as in Refiner.
                val declared = fieldTypes[field]?.takeIf { it.matcher != null && it.name == type }
                when {
                    declared != null -> Comparison.Equal(declared, value, isNegated)
                    type == "number" ->
                        Comparison.Equal(FieldType.NUMBER, value.asNumber(), isNegated)
                    else -> Comparison.Equal(FieldType.TEXT, value, isNegated)
                }
            }
            "~" -> Comparison.Matches(Pattern.compile(value))
            "#" ->
                Comparison.Matches(
                    Pattern.compile(value, Pattern.CASE_INSENSITIVE or Pattern.UNICODE_CASE),
                )
            else -> {
                val order = Operator.entries.single { it.symbol == operator }
                // A value of another type, such as a date for an instant, follows the request.
                val declared =
                    fieldTypes[field]?.takeIf { it.isDeclared && it.parse(value) != null }
                when {
                    declared != null -> Comparison.Ordered(declared, order, value)
                    type == "text" -> Comparison.Ordered(FieldType.TEXT, order, value)
                    else -> Comparison.Ordered(FieldType.NUMBER, order, value.asNumber())
                }
            }
        }

    private fun String.asNumber() = also {
        val _ = it.toDouble()
    }
}

private val ESCAPES = "0@1(2)3&4|5!6=7>8<9~a#b:c,d?e;".chunked(2).associate { it[0] to it[1] }

private val ESCAPE = Regex("@(.|$)")

/** Replaces the escapes of the Refiner, for example `@1` for `(`. */
private fun decode(encoded: String): String =
    ESCAPE.replace(encoded) { escape ->
        val char =
            requireNotNull(escape.groupValues[1].singleOrNull()?.let(ESCAPES::get)) {
                "\"${escape.value}\" is not an escape in \"$encoded\""
            }
        char.toString()
    }

internal fun decodeField(encoded: String): String =
    decode(encoded).also {
        val _ = Field(it)
    }
