package com.caplin.integration.datasourcex.reactive.api

import com.caplin.integration.datasourcex.util.ObjectMappingToken
import java.time.Duration

sealed class ActiveContainerConfig {

    companion object {
        const val STRUCTURE_DEBOUNCE_DEFAULT: Long = 100L
        const val ROW_REQUEST_TIMEOUT_DEFAULT: Long = 10000L
        const val ITEMS_SUFFIX_DEFAULT = "-items"
    }

    /**
     * Object mappings to be applied by Liberator.
     *
     * For a patten `/{username}/my-subject` you could provide a map of `{ "username": "%u" }` to
     * have Liberator map the username into the `{username}` placeholder.
     *
     * A request of `/my-subject` by a user named `john.connor` would be made as
     * `/john.connor/my-subject`.
     *
     * Please ensure that usernames provided to Liberator are appropriately URL Encoded if they are
     * to contain special characters - especially the `/` path separator.
     */
    var objectMappings: Map<String, ObjectMappingToken>? = null

    /**
     * Whether rows should be inserted at the head or the tail of the container.
     *
     * In a Fetched binding, the Rows of [FetchedContainer.keys] keep the order of the source. This
     * setting applies to the Rows that a change inserts.
     */
    var insertAt: InsertAt = InsertAt.TAIL

    /** Changes to the container structure are debounced and conflated. */
    var structureDebounce: Duration = Duration.ofMillis(STRUCTURE_DEBOUNCE_DEFAULT)

    /**
     * How long to wait for a row request before timing out.
     *
     * This typically only matters for recovery scenarios where the rows may be re-requested before
     * the container.
     *
     * In a Fetched binding, this is the time in which the binding must read the keys of the
     * Container. The request timeout of the Liberator applies to each Row.
     */
    var rowRequestTimeout: Duration = Duration.ofMillis(ROW_REQUEST_TIMEOUT_DEFAULT)

    /**
     * Suffix that will be appended to the container paths to produce the row paths.
     *
     * For example, a [rowPathSuffix] of `-items` and a container path of `container/a` will produce
     * items with the paths `/container/a-items/{rowKey}` where `{rowKey}` is provided by
     * [ContainerEvent.RowEvent.key].
     */
    var rowPathSuffix: String = ITEMS_SUFFIX_DEFAULT

    /**
     * Whether a peer can request the Container with a filter and an order. The request has the
     * query parameters `filter` and `sort`, for example
     * `/TRADES/X?filter=price%3E5&sort=price:number:descending`. Their values are URL-encoded. A
     * comma separates the keys of the sort. The structure lists the same Row Subjects as
     * `/TRADES/X`.
     *
     * The filter and each key of the sort have the syntax of the Refiner module.
     */
    var isRefined: Boolean = false

    /**
     * The prefix of the Subjects of the Refiner module that the binding also serves, or `null`.
     * When the prefix is `/FILTER`, the binding maps `/FILTER/TRADES/X?filter=(price>5)` to
     * `/TRADES/X?filter=%28price%3E5%29`. A request that groups, aggregates or maps Rows receives
     * NotFound. The setting applies when [isRefined] is `true`.
     */
    var refinerPrefix: String? = null

    /**
     * Returns the highest number of Rows that a structure lists when it opens, or `null` for no
     * limit. The library calls the function each time that a structure opens. A change can then
     * insert more Rows.
     */
    var limit: () -> Int? = { null }

    /**
     * The order of the Rows of a Refined Container that the request does not decide. The library
     * adds these keys to the keys of the request.
     */
    var defaultOrder: List<Sort> = emptyList()

    /**
     * The types of the fields, by the name that a request uses. A sort, and the operators `<`,
     * `<=`, `>` and `>=`, compare the values of these fields by type. An adapter can declare its
     * own type with [FieldType.custom] or [FieldType.ordered].
     */
    var fieldTypes: Map<String, FieldType> = emptyMap()

    class Json : ActiveContainerConfig()

    class Record : ActiveContainerConfig() {
        /**
         * Whether each Row update is an image. The updates of a Fetched binding are always images.
         */
        var rowImages: Boolean = false
        var rowRecordType: RecordType = RecordType.GENERIC
    }
}
