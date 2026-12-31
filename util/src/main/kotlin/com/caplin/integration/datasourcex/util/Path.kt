package com.caplin.integration.datasourcex.util

/**
 * The part of a subject before the `?`, for example `/fx/gbpusd`. A namespace matches this part.
 */
class Path(val value: String) {
    init {
        require('?' !in value) { "$value has a query" }
    }

    override fun equals(other: Any?): Boolean =
        this === other || (other is Path && value == other.value)

    override fun hashCode(): Int = value.hashCode()

    /** Returns [value]. */
    override fun toString(): String = value
}
