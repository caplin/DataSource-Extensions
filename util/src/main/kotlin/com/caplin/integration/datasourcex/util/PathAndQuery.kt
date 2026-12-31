package com.caplin.integration.datasourcex.util

import java.net.URLDecoder

/**
 * The string by which a peer requests a subject, for example `/fx/gbpusd?tenor=1M`.
 *
 * DataSource identifies a request by this string. A reply must use the string without a change. Two
 * paths with the same query parameters in different orders are therefore different.
 */
class PathAndQuery(val value: String) {
    /** The part before the `?`. */
    val path: Path
        get() = Path(value.substringBefore('?'))

    /** The part after the `?`, without a change, or an empty string. */
    val query: String
        get() = value.substringAfter('?', "")

    /**
     * Returns a path with the query parameters in the order of their decoded names, as
     * [Subject.path] writes them. Parameters with the same name keep their order.
     */
    fun sortedByQuery(): PathAndQuery {
        val parameters = query.split('&').filter(String::isNotEmpty).sortedBy(::nameOf)
        val suffix = if (parameters.isEmpty()) "" else parameters.joinToString("&", prefix = "?")
        return PathAndQuery("$path$suffix")
    }

    private fun nameOf(parameter: String): String {
        val name = parameter.substringBefore('=')
        return try {
            URLDecoder.decode(name, Charsets.UTF_8)
        } catch (_: IllegalArgumentException) {
            name
        }
    }

    override fun equals(other: Any?): Boolean =
        this === other || (other is PathAndQuery && value == other.value)

    override fun hashCode(): Int = value.hashCode()

    /** Returns [value]. */
    override fun toString(): String = value
}
