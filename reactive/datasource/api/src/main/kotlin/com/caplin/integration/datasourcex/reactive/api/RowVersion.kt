package com.caplin.integration.datasourcex.reactive.api

import com.caplin.integration.datasourcex.util.store.Version

/**
 * The version of a Row of a Fetched Container, with the values that decide its position.
 *
 * @property version the version of the Row.
 * @property fields the value of each field in [ContainerQuery.fields], by the name in the query. A
 *   field without a value is absent or `null`.
 */
class RowVersion
@JvmOverloads
constructor(val version: Version, val fields: Map<String, FieldValue?> = emptyMap()) {
    /** A Row whose version has one part. */
    @JvmOverloads
    constructor(
        version: Long,
        fields: Map<String, FieldValue?> = emptyMap(),
    ) : this(Version(version), fields)

    override fun equals(other: Any?): Boolean =
        this === other ||
            (other is RowVersion && version == other.version && fields == other.fields)

    override fun hashCode(): Int = 31 * version.hashCode() + fields.hashCode()

    override fun toString(): String = "RowVersion(version=$version, fields=$fields)"
}
