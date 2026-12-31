package com.caplin.integration.datasourcex.reactive.core

import com.caplin.integration.datasourcex.util.PathAndQuery
import java.net.URLDecoder

/** The path of a Row that a structure lists. */
@JvmInline
internal value class RowPath(val pathAndQuery: PathAndQuery) {
    val key: String
        get() = URLDecoder.decode(pathAndQuery.path.value.substringAfterLast('/'), Charsets.UTF_8)

    fun containerPath(suffix: String): ContainerPath {
        val path = pathAndQuery.path.value
        return ContainerPath(
            PathAndQuery(
                path.substringBeforeLast('/').removeSuffix(suffix) +
                    pathAndQuery.value.drop(path.length),
            ),
        )
    }

    override fun toString(): String = pathAndQuery.value
}
