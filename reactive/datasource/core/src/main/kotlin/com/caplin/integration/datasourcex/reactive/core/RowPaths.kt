package com.caplin.integration.datasourcex.reactive.core

import java.net.URLDecoder
import java.net.URLEncoder

/**
 * Converts between the Subject of a Container and the Subjects of its Rows. The query of a
 * Container goes after the key, because a namespace ignores all the text after the `?`.
 */
internal class RowPaths(private val suffix: String) {
    fun rowPath(containerPath: String, key: String): String {
        val path = containerPath.substringBefore('?')
        return "$path$suffix/${URLEncoder.encode(key, Charsets.UTF_8)}" +
            containerPath.drop(path.length)
    }

    fun containerPath(rowPath: String): String {
        val path = rowPath.substringBefore('?')
        return path.substringBeforeLast('/').removeSuffix(suffix) + rowPath.drop(path.length)
    }

    fun keyOf(rowPath: String): String =
        URLDecoder.decode(
            rowPath.substringBefore('?').substringAfterLast('/'),
            Charsets.UTF_8,
        )
}
