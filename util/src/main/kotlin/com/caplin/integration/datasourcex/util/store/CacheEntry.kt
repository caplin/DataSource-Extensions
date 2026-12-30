package com.caplin.integration.datasourcex.util.store

/**
 * A versioned cache entry. [Live] holds a present value; [Tombstone] marks a removed key so a
 * stale, older read-through is rejected by version instead of silently repopulating the value.
 */
internal sealed interface CacheEntry<out V> {
    val version: Version
}

internal data class Live<out V>(val value: V, override val version: Version) : CacheEntry<V>

internal data class Tombstone(override val version: Version) : CacheEntry<Nothing>
