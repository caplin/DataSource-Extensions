package com.caplin.integration.datasourcex.reactive.api

import java.math.BigDecimal
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.function.BiPredicate
import java.util.function.Function

/**
 * The type that a comparison of the values of a field uses.
 *
 * A request can name [TEXT] or [NUMBER]. When [ActiveContainerConfig.fieldTypes] declares another
 * type for a field, the library ignores the type that the request names. A sort by a type that the
 * library does not know compares the values as text.
 *
 * @property name the name of the type, for example `tenor`.
 */
class FieldType
private constructor(
    val name: String,
    /** The rule of [matching], or `null` when `=` and `!=` do not use this type. */
    val matcher: BiPredicate<String, String>? = null,
    private val parser: Function<String, out Comparable<*>?>,
) {
    /**
     * Returns a type with the same name and order that also decides the operators `=` and `!=` of a
     * filter that names the type, such as `currency_pair:Pair=EUR/USD`. Without the name, these
     * operators compare the exact text. The [matcher] receives the value of the field, then the
     * value in the request. For example, a type for currency pairs can match `EURUSD` with
     * `EUR/USD`.
     *
     * The library calls the [matcher] for each Row, and it can hold a lock. The [matcher] must be
     * fast.
     */
    fun matching(matcher: BiPredicate<String, String>): FieldType = FieldType(name, matcher, parser)

    /**
     * Returns [text] in a form that sorts in the order of this type, or `null` when [text] is not
     * of this type.
     */
    fun parse(text: String): Comparable<Any>? {
        val parsed =
            try {
                parser.apply(text)
            } catch (_: IllegalArgumentException) {
                null
            } catch (_: java.time.DateTimeException) {
                null
            } catch (_: ArithmeticException) {
                null
            }
        @Suppress("UNCHECKED_CAST")
        return parsed as Comparable<Any>?
    }

    override fun toString(): String = name

    companion object {
        // The number that a sort of the Refiner accepts.
        private val NUMBER_PATTERN = Regex("""\s*[-+]?[0-9]*\.?[0-9]+([eE][-+]?[0-9]+)?\s*""")

        // "uuuuMMddHHmmss" as one pattern would read all the digits as the year.
        private val COMPACT_DATE = DateTimeFormatter.BASIC_ISO_DATE
        private val COMPACT_TIME = DateTimeFormatter.ofPattern("HHmmss")

        private val PAIR_SEPARATORS = Regex("[_:./]")

        /** Compared as text, by UTF-16 code unit. */
        @JvmField val TEXT = FieldType("text") { it }

        /** Compared as a number. */
        @JvmField val NUMBER = FieldType("number", parser = ::parseNumber)

        /** Compared as an exact decimal number. */
        @JvmField val DECIMAL = FieldType("decimal", parser = ::parseNumber)

        /** An ISO-8601 instant, or the digits `yyyyMMddHHmmss` in UTC. */
        @JvmField
        val INSTANT =
            FieldType("instant") {
                if (it.isDigits(14))
                    LocalDateTime.of(
                            LocalDate.parse(it.take(8), COMPACT_DATE),
                            LocalTime.parse(it.drop(8), COMPACT_TIME),
                        )
                        .toInstant(ZoneOffset.UTC)
                else Instant.from(DateTimeFormatter.ISO_OFFSET_DATE_TIME.parse(it))
            }

        /** An ISO-8601 date, or the digits `yyyyMMdd`. */
        @JvmField
        val LOCAL_DATE =
            FieldType("local-date") {
                if (it.isDigits(8)) LocalDate.parse(it, COMPACT_DATE) else LocalDate.parse(it)
            }

        /** An ISO-8601 time, or the digits `HHmmss`. */
        @JvmField
        val LOCAL_TIME =
            FieldType("local-time") {
                if (it.isDigits(6)) LocalTime.parse(it, COMPACT_TIME) else LocalTime.parse(it)
            }

        /** An ISO-8601 date and time without an offset. */
        @JvmField val LOCAL_DATE_TIME = FieldType("local-date-time") { LocalDateTime.parse(it) }

        /** An ISO-8601 duration. */
        @JvmField val DURATION = FieldType("duration") { Duration.parse(it) }

        /**
         * A currency pair, with or without one of the separators `_`, `:`, `.` and `/`.
         *
         * When the value in the request has a separator, the text before it is the base currency,
         * and the text after it starts the term currency. `EUR/USD` matches `EURUSD`, and `EUR/`
         * matches each pair with the base currency EUR. Without a separator, the pair contains the
         * value: `USD` matches `EUR/USD` and `USDJPY`.
         *
         * A sort ignores the separators.
         */
        @JvmField
        val CURRENCY_PAIR =
            FieldType("currency_pair", ::isCurrencyPair) { it.replace(PAIR_SEPARATORS, "") }

        private fun isCurrencyPair(value: String, requested: String): Boolean {
            if (!requested.contains(PAIR_SEPARATORS))
                return value.replace(PAIR_SEPARATORS, "").contains(requested)
            val (base, term) =
                when {
                    value.contains(PAIR_SEPARATORS) -> value.split(PAIR_SEPARATORS)
                    value.length >= 3 -> listOf(value.take(3), value.drop(3))
                    else -> return false
                }
            val (requestedBase, requestedTerm) = requested.split(PAIR_SEPARATORS)
            return base == requestedBase && term.startsWith(requestedTerm)
        }

        /**
         * Creates a type that sorts by the result of [parser], for example the number of days in a
         * tenor.
         *
         * The [parser] returns `null`, or throws an [IllegalArgumentException], for a value that is
         * not of the type. An ascending sort puts such a value before the values of the type. All
         * the results of one [parser] must be comparable with each other.
         */
        @JvmStatic
        fun custom(name: String, parser: Function<String, out Comparable<*>?>): FieldType =
            FieldType(name, parser = parser)

        /**
         * Creates a type that sorts in the order of [values], for example the states of an order.
         * An ascending sort puts a value that is not in the list before the values in the list.
         */
        @JvmStatic
        fun ordered(name: String, vararg values: String): FieldType {
            val positions = values.withIndex().associate { (index, value) -> value to index }
            require(positions.size == values.size) { "The values of $name are not all different" }
            return FieldType(name) { positions[it] }
        }

        private fun parseNumber(text: String): BigDecimal? =
            parseShortNumber(text)
                ?: if (NUMBER_PATTERN.matches(text)) BigDecimal(text.trim()) else null

        /**
         * Returns the number, or `null` when only [NUMBER_PATTERN] can decide. Most numbers are
         * short and have no exponent. A sort of many Rows is much faster without the expression.
         */
        private fun parseShortNumber(text: String): BigDecimal? {
            if (text.length !in 1..18 || text.last() !in '0'..'9') return null
            var digits = 0L
            var scale = -1
            for (index in text.indices) {
                val char = text[index]
                when {
                    char in '0'..'9' -> {
                        digits = digits * 10 + (char - '0')
                        if (scale >= 0) scale++
                    }
                    char == '.' && scale < 0 -> scale = 0
                    index > 0 || (char != '-' && char != '+') -> return null
                }
            }
            return BigDecimal.valueOf(if (text[0] == '-') -digits else digits, maxOf(scale, 0))
        }

        private fun String.isDigits(length: Int) = this.length == length && all { it in '0'..'9' }
    }
}
