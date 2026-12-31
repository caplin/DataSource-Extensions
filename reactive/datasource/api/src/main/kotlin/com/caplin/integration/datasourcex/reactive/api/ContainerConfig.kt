package com.caplin.integration.datasourcex.reactive.api

import java.time.Duration

/** The settings that all Active containers share. */
sealed class ContainerConfig : SubjectConfig() {

    /**
     * Whether rows should be inserted at the head or the tail of the container.
     *
     * In a Fetched binding, the Rows of [FetchedContainer.keys] keep the order of the source. This
     * setting applies to the Rows that a change inserts. It does not apply to a Row that has a
     * [RowOrder].
     */
    var insertAt: InsertAt = InsertAt.TAIL

    /**
     * Changes to the container structure are debounced and conflated. A change waits for a pause of
     * this length, for one second at most. A longer [structureDebounce] is also the longest wait.
     */
    var structureDebounce: Duration =
        Duration.ofMillis(ActiveContainerConfig.STRUCTURE_DEBOUNCE_DEFAULT)

    /**
     * Suffix that will be appended to the container paths to produce the row paths.
     *
     * For example, a [rowPathSuffix] of `-items` and a container path of `container/a` will produce
     * items with the paths `/container/a-items/{rowKey}` where `{rowKey}` is provided by
     * [ContainerEvent.RowEvent.key].
     */
    var rowPathSuffix: String = ActiveContainerConfig.ITEMS_SUFFIX_DEFAULT

    /**
     * Returns the highest number of Rows that a structure lists when it opens, or `null` for no
     * limit. The library calls the function each time that a structure opens. A change can then
     * insert more Rows.
     */
    var limit: () -> Int? = { null }

    /**
     * The settings of a Refined Container, or `null` when a peer cannot request a filter or an
     * order.
     */
    var refinement: Refinement? = null

    /**
     * Makes the Container Refined and changes its settings. A second call keeps the settings that
     * it does not change.
     */
    fun refine(configure: ConfigBlock<Refinement>) {
        val refinement = refinement ?: Refinement().also { refinement = it }
        with(configure) { refinement.invoke() }
    }
}
