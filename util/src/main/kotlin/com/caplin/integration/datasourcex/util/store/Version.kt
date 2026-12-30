package com.caplin.integration.datasourcex.util.store

/**
 * The position of a value in the history of its sources, as one number for each source.
 *
 * Each part must strictly increase with each write to its source, and must track the same source
 * for the lifetime of the key. A database sequence is a suitable part. A timestamp is not, because
 * two writes can have the same timestamp.
 *
 * Versions have no total order, so this class is not [Comparable]. Of `Version(2, 1)` and
 * `Version(1, 2)`, neither is newer: each has a change that the other does not have.
 */
class Version(vararg parts: Long) {
    private val parts: LongArray = parts.copyOf()

    init {
        require(parts.isNotEmpty()) { "A version must have at least one part" }
    }

    /** The order of this version relative to [other], which must have the same number of parts. */
    fun compareWith(other: Version): VersionOrder {
        require(parts.size == other.parts.size) {
            "Versions of the same key must have the same number of parts: $this and $other"
        }
        var isAhead = false
        var isBehind = false
        for (i in parts.indices) {
            if (parts[i] > other.parts[i]) isAhead = true
            if (parts[i] < other.parts[i]) isBehind = true
        }
        return when {
            isAhead && isBehind -> VersionOrder.MIXED
            isAhead -> VersionOrder.NEWER
            isBehind -> VersionOrder.OLDER
            else -> VersionOrder.SAME
        }
    }

    /** Whether every part is equal to or higher than in [other], and at least one is higher. */
    fun isNewerThan(other: Version): Boolean = compareWith(other) == VersionOrder.NEWER

    fun toLongArray(): LongArray = parts.copyOf()

    override fun equals(other: Any?): Boolean =
        this === other || (other is Version && parts.contentEquals(other.parts))

    override fun hashCode(): Int = parts.contentHashCode()

    override fun toString(): String = parts.joinToString(prefix = "Version(", postfix = ")")
}

/** The order of one [Version] relative to another. */
enum class VersionOrder {
    /** At least one part is higher and the others are equal. */
    NEWER,

    /** All parts are equal. */
    SAME,

    /** At least one part is lower and the others are equal. */
    OLDER,

    /** At least one part is higher and at least one is lower. */
    MIXED,
}
