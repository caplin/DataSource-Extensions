package com.caplin.integration.datasourcex.reactive.api

/**
 * One key of the order of a Refined Container.
 *
 * Ascending order starts with the Rows that do not have the field. The Rows with a value that is
 * not of the [type] come next. Descending order reverses the whole order.
 *
 * @property field the name of the field in a record, or its path in a JSON value, for example
 *   `$.client.name`.
 * @property type the type that the comparison of the values uses.
 * @property isDescending whether the highest value comes first.
 */
class Sort
@JvmOverloads
constructor(
    val field: String,
    val type: FieldType,
    val isDescending: Boolean = false,
) {
    override fun equals(other: Any?): Boolean =
        this === other ||
            (other is Sort &&
                field == other.field &&
                type == other.type &&
                isDescending == other.isDescending)

    override fun hashCode(): Int =
        31 * (31 * field.hashCode() + type.hashCode()) + isDescending.hashCode()

    override fun toString(): String = "Sort(field='$field', type=$type, isDescending=$isDescending)"
}
