package com.caplin.integration.datasourcex.reactive.core

import com.caplin.integration.datasourcex.util.ExactPath
import java.net.URLDecoder
import java.net.URLEncoder

/**
 * The identity of a Container. It has no filter and no sort, and its query parameters are in the
 * order of their names. Create it with [of].
 */
@JvmInline
internal value class ContainerPath private constructor(val exact: ExactPath) {
    /**
     * Returns the path of the Row with the given [key]. The query of the Container goes after the
     * key, because a namespace ignores all the text after the `?`.
     */
    fun rowPath(key: String, suffix: String): RowPath {
        val path = exact.path.value
        return RowPath(
            ExactPath(
                "$path$suffix/${URLEncoder.encode(key, Charsets.UTF_8)}" +
                    exact.value.drop(path.length),
            ),
        )
    }

    override fun toString(): String = exact.value

    companion object {
        /** Returns the Container that a peer requests with [path], which has no filter or sort. */
        fun of(path: ExactPath) = ContainerPath(path.sortedByQuery())
    }
}

/** The path of a Row that a structure lists. */
@JvmInline
internal value class RowPath(val exact: ExactPath) {
    val key: String
        get() = URLDecoder.decode(exact.path.value.substringAfterLast('/'), Charsets.UTF_8)

    fun containerPath(suffix: String): ContainerPath {
        val path = exact.path.value
        return ContainerPath.of(
            ExactPath(
                path.substringBeforeLast('/').removeSuffix(suffix) + exact.value.drop(path.length),
            ),
        )
    }

    override fun toString(): String = exact.value
}
