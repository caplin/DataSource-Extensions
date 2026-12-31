package com.caplin.integration.datasourcex.reactive.core

import com.caplin.integration.datasourcex.reactive.api.FieldValue

/** Reads the fields of one Row. */
internal fun interface FieldReader {
    /**
     * Returns a value of a type that [FieldValue] accepts, or `null` for a missing field. The value
     * of a JSON array is a [List].
     */
    fun read(field: Field): Any?
}

/** The text of a value in the form that a peer receives. */
internal fun textOf(value: Any): String =
    if (value is java.math.BigDecimal) value.toPlainString() else value.toString()
