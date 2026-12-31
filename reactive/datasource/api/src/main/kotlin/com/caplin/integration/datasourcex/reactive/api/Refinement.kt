package com.caplin.integration.datasourcex.reactive.api

/**
 * The settings of a Refined Container.
 *
 * A peer can request the Container with a filter and an order. The request has the query parameters
 * `filter` and `sort`, for example `/TRADES/X?filter=price%3E5&sort=price:number:descending`. Their
 * values are URL-encoded. A comma separates the keys of the sort. The structure lists the same Row
 * Subjects as `/TRADES/X`.
 *
 * The filter and each key of the sort have the syntax of the Refiner module.
 */
class Refinement {
    /**
     * The prefix of the Subjects of the Refiner module that the binding also serves, or `null`.
     * When the prefix is `/FILTER`, the binding maps `/FILTER/TRADES/X?filter=(price>5)` to
     * `/TRADES/X?filter=%28price%3E5%29`. A request that groups, aggregates or maps Rows receives
     * NotFound.
     */
    var refinerPrefix: String? = null

    /**
     * The order of the Rows that the request does not decide. The library adds these keys to the
     * keys of the request.
     */
    var defaultOrder: List<Sort> = emptyList()

    /**
     * The types of the fields, by the name that a request uses. A sort, and the operators `<`,
     * `<=`, `>` and `>=`, compare the values of these fields by type. An adapter can declare its
     * own type with [FieldType.custom] or [FieldType.ordered].
     */
    var fieldTypes: Map<String, FieldType> = emptyMap()
}
