package com.caplin.integration.datasourcex.reactive.core

import com.caplin.integration.datasourcex.reactive.api.ContainerQuery
import com.caplin.integration.datasourcex.reactive.api.FieldType
import com.caplin.integration.datasourcex.reactive.api.Filter
import com.caplin.integration.datasourcex.reactive.api.Sort
import com.caplin.integration.datasourcex.util.PathAndQuery
import io.github.oshai.kotlinlogging.KotlinLogging
import java.net.URLDecoder

/** A request for the structure of the Container at [path]. */
internal class StructureRequest(
    val path: ContainerPath,
    val filter: Filter,
    val sorts: List<Sort>,
) {
    fun toQuery(limit: Int?, fieldTypes: Map<String, FieldType>): ContainerQuery {
        val fields = ContainerQuery(filter, sorts, limit, emptyMap()).fields
        return ContainerQuery(filter, sorts, limit, fieldTypes.filterKeys(fields::contains))
    }

    override fun toString() = "$path filtered by $filter and sorted by $sorts"

    companion object {
        private val logger = KotlinLogging.logger {}
        private const val FILTER = "filter"
        private const val SORT = "sort"
        private val REQUEST_TYPES =
            listOf(FieldType.TEXT, FieldType.NUMBER).associateBy(FieldType::name)

        /** Returns whether [path] has a filter or a sort. */
        fun isRefined(path: PathAndQuery): Boolean =
            queryOf(path).any { nameOf(it) == FILTER || nameOf(it) == SORT }

        /** @throws IllegalArgumentException when the filter or the sort is not valid. */
        fun parse(
            path: PathAndQuery,
            fieldTypes: Map<String, FieldType>,
            defaultOrder: List<Sort>,
        ): StructureRequest {
            val (refinement, others) =
                queryOf(path).partition { nameOf(it) == FILTER || nameOf(it) == SORT }
            fun valueOf(name: String) =
                refinement
                    .lastOrNull { nameOf(it) == name }
                    ?.let { URLDecoder.decode(it.substringAfter('=', ""), Charsets.UTF_8) }
                    .orEmpty()
            val sorts =
                valueOf(SORT).split(',').filter(String::isNotEmpty).map {
                    parseSort(it, fieldTypes)
                }
            return StructureRequest(
                ContainerPath(
                    PathAndQuery(
                        "${path.path}" +
                            if (others.isEmpty()) "" else others.joinToString("&", prefix = "?"),
                    ),
                ),
                FilterParser(fieldTypes).parse(valueOf(FILTER)),
                sorts + defaultOrder.filter { order -> sorts.none { it.field == order.field } },
            )
        }

        private fun queryOf(path: PathAndQuery) = path.query.split('&').filter(String::isNotEmpty)

        private fun nameOf(parameter: String) =
            URLDecoder.decode(parameter.substringBefore('='), Charsets.UTF_8)

        private fun parseSort(sort: String, fieldTypes: Map<String, FieldType>): Sort {
            val parts = sort.split(':')
            require(parts.size == 3) { "\"$sort\" is not a sort" }
            val field = decodeField(parts[0])
            val type =
                fieldTypes[field]?.takeIf { it.isDeclared }
                    ?: REQUEST_TYPES[parts[1]]
                    ?: FieldType.TEXT.also {
                        logger.atWarn {
                            message =
                                "Unknown sort type \"${parts[1]}\" for $field. Sorting it as text"
                        }
                    }
            require(parts[2] == "ascending" || parts[2] == "descending") {
                "\"${parts[2]}\" is not a sort order"
            }
            return Sort(field, type, isDescending = parts[2] == "descending")
        }
    }
}
