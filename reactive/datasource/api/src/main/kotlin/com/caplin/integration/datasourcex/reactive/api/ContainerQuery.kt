package com.caplin.integration.datasourcex.reactive.api

/**
 * The Rows that a Fetched Container needs when a peer opens its structure.
 *
 * The library checks the filter again for each Row, and sorts the Rows. A source can therefore
 * return Rows that do not match [filter], but must return each Row that does.
 *
 * @property filter the Rows to list. It is [Filter.All] for a Container without a refinement.
 * @property sorts the order of the Rows, most significant key first. It is empty for a Container
 *   without a refinement.
 * @property limit the highest number of Rows that the structure lists when it opens, or `null` for
 *   no limit. The library lists the first Rows that match, in the order in which the source returns
 *   them. A source that can return Rows that do not match must read more Rows than the limit.
 * @property fieldTypes the declared types of the [fields].
 */
class ContainerQuery(
    val filter: Filter,
    val sorts: List<Sort>,
    val limit: Int?,
    val fieldTypes: Map<String, FieldType>,
) {
    /** The fields that [filter] and [sorts] use. The source returns their values for each Row. */
    val fields: Set<String> = buildSet {
        fun collect(filter: Filter) {
            when (filter) {
                Filter.All -> {}
                is Filter.And -> {
                    collect(filter.first)
                    collect(filter.second)
                }
                is Filter.Or -> {
                    collect(filter.first)
                    collect(filter.second)
                }
                is Filter.Missing -> add(filter.field)
                is Filter.Term -> add(filter.field)
            }
        }
        collect(filter)
        sorts.forEach { add(it.field) }
    }

    override fun toString(): String =
        "ContainerQuery(filter=$filter, sorts=$sorts, limit=$limit, fieldTypes=$fieldTypes)"
}
