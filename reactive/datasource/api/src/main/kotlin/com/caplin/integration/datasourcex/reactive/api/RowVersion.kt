package com.caplin.integration.datasourcex.reactive.api

import com.caplin.integration.datasourcex.util.store.Version

/**
 * The version of a Row of a Fetched Container, with the values that decide its position.
 *
 * @property version the version of the Row.
 * @property fields the value of each field in [ContainerQuery.fields], by the name in the query. A
 *   field without a value is absent or `null`.
 * @property order the place of the Row, or `null` to use the order of `keys`.
 */
class RowVersion
@JvmOverloads
constructor(
    val version: Version,
    val fields: Map<String, FieldValue?> = emptyMap(),
    val order: RowOrder? = null,
) {
    /** A Row whose version has one part. */
    @JvmOverloads
    constructor(
        version: Long,
        fields: Map<String, FieldValue?> = emptyMap(),
        order: RowOrder? = null,
    ) : this(Version(version), fields, order)

    override fun equals(other: Any?): Boolean =
        this === other ||
            (other is RowVersion &&
                version == other.version &&
                fields == other.fields &&
                order == other.order)

    override fun hashCode(): Int =
        31 * (31 * version.hashCode() + fields.hashCode()) + order.hashCode()

    override fun toString(): String = "RowVersion(version=$version, fields=$fields, order=$order)"
}
