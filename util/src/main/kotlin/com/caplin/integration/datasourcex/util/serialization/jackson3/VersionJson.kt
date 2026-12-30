package com.caplin.integration.datasourcex.util.serialization.jackson3

import com.caplin.integration.datasourcex.util.store.Version
import tools.jackson.core.JsonGenerator
import tools.jackson.databind.JsonNode

/** Writes a version with one part as a number, and any other version as an array of numbers. */
internal fun JsonGenerator.writeVersion(version: Version) {
    val parts = version.toLongArray()
    if (parts.size == 1) writeNumber(parts.single()) else writeArray(parts, 0, parts.size)
}

internal fun JsonNode.toVersionOrNull(): Version? =
    when {
        isIntegralNumber -> Version(asLong())
        isArray && !isEmpty && (0 until size()).all { get(it).isIntegralNumber } ->
            Version(*LongArray(size()) { get(it).asLong() })
        else -> null
    }
