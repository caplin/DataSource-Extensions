package com.caplin.integration.datasourcex.reactive.core

import com.caplin.integration.datasourcex.reactive.api.FieldType
import java.math.BigDecimal
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

/** Whether a declared type replaces the type that a request names. */
internal val FieldType.isDeclared
    get() = this != FieldType.TEXT && this != FieldType.NUMBER

private val PARSED_CLASSES =
    mapOf(
        FieldType.NUMBER to BigDecimal::class,
        FieldType.DECIMAL to BigDecimal::class,
        FieldType.INSTANT to Instant::class,
        FieldType.LOCAL_DATE to LocalDate::class,
        FieldType.LOCAL_TIME to LocalTime::class,
        FieldType.LOCAL_DATE_TIME to LocalDateTime::class,
        FieldType.DURATION to Duration::class,
    )

/** Returns [value] in a form that sorts in the order of this type, or `null` for another type. */
internal fun FieldType.parseValue(value: Any): Comparable<Any>? {
    @Suppress("UNCHECKED_CAST")
    if (PARSED_CLASSES[this]?.isInstance(value) == true) return value as Comparable<Any>
    return parse(textOf(value))
}
