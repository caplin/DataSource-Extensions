package com.caplin.integration.datasourcex.reactive.core

import com.caplin.integration.datasourcex.reactive.api.Comparison
import com.caplin.integration.datasourcex.reactive.api.Comparison.Operator
import com.caplin.integration.datasourcex.reactive.api.ContainerQuery
import com.caplin.integration.datasourcex.reactive.api.FieldType
import com.caplin.integration.datasourcex.reactive.api.Filter
import com.caplin.integration.datasourcex.reactive.api.Sort
import com.caplin.integration.datasourcex.util.PathAndQuery
import java.net.URLDecoder
import java.util.regex.Pattern

/** A request for the structure of the Container at [path]. */
internal class StructureRequest(
    val path: ContainerPath,
    val filter: Filter,
    val sorts: List<Sort>,
) {
    fun toQuery(limit: Int?, fieldTypes: Map<String, FieldType>): ContainerQuery {
        val fields = ContainerQuery(filter, sorts, limit, emptyMap()).fields
        return ContainerQuery(filter, sorts, limit, fieldTypes.filterKeys(fields::contains))
    }

    override fun toString() = "$path filtered by $filter and sorted by $sorts"

    companion object {
        private const val FILTER = "filter"
        private const val SORT = "sort"
        private val REQUEST_TYPES =
            listOf(FieldType.TEXT, FieldType.NUMBER).associateBy(FieldType::name)

        /** Returns whether [path] has a filter or a sort. */
        fun isRefined(path: PathAndQuery): Boolean =
            queryOf(path).any { nameOf(it) == FILTER || nameOf(it) == SORT }

        /** @throws IllegalArgumentException when the filter or the sort is not valid. */
        fun parse(
            path: PathAndQuery,
            fieldTypes: Map<String, FieldType>,
            defaultOrder: List<Sort>,
        ): StructureRequest {
            val (refinement, others) =
                queryOf(path).partition { nameOf(it) == FILTER || nameOf(it) == SORT }
            fun valueOf(name: String) =
                refinement
                    .lastOrNull { nameOf(it) == name }
                    ?.let { URLDecoder.decode(it.substringAfter('=', ""), Charsets.UTF_8) }
                    .orEmpty()
            val sorts =
                valueOf(SORT).split(',').filter(String::isNotEmpty).map {
                    parseSort(it, fieldTypes)
                }
            return StructureRequest(
                ContainerPath(
                    PathAndQuery(
                        "${path.path}" +
                            if (others.isEmpty()) "" else others.joinToString("&", prefix = "?"),
                    ),
                ),
                FilterParser(fieldTypes).parse(valueOf(FILTER)),
                sorts + defaultOrder.filter { order -> sorts.none { it.field == order.field } },
            )
        }

        private fun queryOf(path: PathAndQuery) = path.query.split('&').filter(String::isNotEmpty)

        private fun nameOf(parameter: String) =
            URLDecoder.decode(parameter.substringBefore('='), Charsets.UTF_8)

        private fun parseSort(sort: String, fieldTypes: Map<String, FieldType>): Sort {
            val parts = sort.split(':')
            require(parts.size == 3) { "\"$sort\" is not a sort" }
            val field = decodeField(parts[0])
            val type =
                fieldTypes[field]?.takeIf { it.isDeclared }
                    ?: requireNotNull(REQUEST_TYPES[parts[1]]) {
                        "\"${parts[1]}\" is not a sort type, and $field has no declared type"
                    }
            require(parts[2] == "ascending" || parts[2] == "descending") {
                "\"${parts[2]}\" is not a sort order"
            }
            return Sort(field, type, isDescending = parts[2] == "descending")
        }
    }
}

private class FilterParser(private val fieldTypes: Map<String, FieldType>) {
    private companion object {
        val FILTER_TYPES = setOf("text", "number")
        val TERM = Regex("([^=!><~#()&|]+)(>=|>|<=|<|!==|!=|==|=|~|#|!)([^=!><~#()&|]*)")
    }

    /**
     * Splits at the first `&` or `|` outside brackets. The two operators have equal precedence, and
     * group from the right.
     */
    fun parse(expression: String): Filter {
        if (expression.isEmpty()) return Filter.All
        val unwrapped = unwrap(expression)
        val split = firstOperator(unwrapped)
        if (split == -1) return parseTerm(unwrapped)
        val first = parse(unwrapped.substring(0, split))
        val second = parse(unwrapped.substring(split + 1))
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
                val declared = fieldTypes[field]?.takeIf { it.matcher != null }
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

private fun decodeField(encoded: String): String =
    decode(encoded).also {
        val _ = Field(it)
    }
