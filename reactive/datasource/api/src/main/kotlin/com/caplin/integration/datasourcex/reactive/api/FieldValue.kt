package com.caplin.integration.datasourcex.reactive.api

import java.math.BigDecimal
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

/**
 * A value that the library can compare with a [Filter] and sort.
 *
 * The filter operators `=`, `!=`, `~` and `#` compare text. For these operators, the text of the
 * value must be the same as in the Row. A date or a time has its ISO-8601 text. When the Row has a
 * different text, for example the digits `20261012`, give the text of the Row.
 *
 * @property value the text, the number, the boolean, the date, the time or the duration. It is a
 *   [List] for a JSON array.
 */
class FieldValue private constructor(val value: Any) {
    override fun equals(other: Any?): Boolean =
        this === other || (other is FieldValue && value == other.value)

    override fun hashCode(): Int = value.hashCode()

    override fun toString(): String = value.toString()

    companion object {
        @JvmStatic fun of(value: String): FieldValue = FieldValue(value)

        @JvmStatic fun of(value: Boolean): FieldValue = FieldValue(value)

        @JvmStatic fun of(value: Int): FieldValue = FieldValue(value)

        @JvmStatic fun of(value: Long): FieldValue = FieldValue(value)

        @JvmStatic fun of(value: Double): FieldValue = FieldValue(value)

        @JvmStatic fun of(value: BigDecimal): FieldValue = FieldValue(value)

        @JvmStatic fun of(value: Instant): FieldValue = FieldValue(value)

        @JvmStatic fun of(value: LocalDate): FieldValue = FieldValue(value)

        @JvmStatic fun of(value: LocalTime): FieldValue = FieldValue(value)

        @JvmStatic fun of(value: LocalDateTime): FieldValue = FieldValue(value)

        @JvmStatic fun of(value: Duration): FieldValue = FieldValue(value)

        /** The elements of a JSON array. */
        @JvmStatic
        fun of(values: List<FieldValue>): FieldValue = FieldValue(values.map { it.value })
    }
}
