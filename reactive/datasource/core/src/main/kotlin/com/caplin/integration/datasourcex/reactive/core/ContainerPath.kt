package com.caplin.integration.datasourcex.reactive.core

import com.caplin.integration.datasourcex.util.PathAndQuery
import java.net.URLDecoder
import java.net.URLEncoder

/**
 * The identity of a Container. It has no filter and no sort, and its query parameters are in the
 * order of their names. Create it with [of].
 */
@JvmInline
internal value class ContainerPath private constructor(val pathAndQuery: PathAndQuery) {
    /**
     * Returns the path of the Row with the given [key]. The query of the Container goes after the
     * key, because a namespace ignores all the text after the `?`.
     */
    fun rowPath(key: String, suffix: String): RowPath {
        val path = pathAndQuery.path.value
        return RowPath(
            PathAndQuery(
                "$path$suffix/${URLEncoder.encode(key, Charsets.UTF_8)}" +
                    pathAndQuery.value.drop(path.length),
            ),
        )
    }

    override fun toString(): String = pathAndQuery.value

    companion object {
        /** Returns the Container that a peer requests with [path], which has no filter or sort. */
        fun of(path: PathAndQuery) = ContainerPath(path.sortedByQuery())
    }
}

/** The path of a Row that a structure lists. */
@JvmInline
internal value class RowPath(val pathAndQuery: PathAndQuery) {
    val key: String
        get() = URLDecoder.decode(pathAndQuery.path.value.substringAfterLast('/'), Charsets.UTF_8)

    fun containerPath(suffix: String): ContainerPath {
        val path = pathAndQuery.path.value
        return ContainerPath.of(
            PathAndQuery(
                path.substringBeforeLast('/').removeSuffix(suffix) +
                    pathAndQuery.value.drop(path.length),
            ),
        )
    }

    override fun toString(): String = pathAndQuery.value
}
