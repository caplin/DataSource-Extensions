package com.caplin.integration.datasourcex.reactive.core

import com.caplin.integration.datasourcex.reactive.api.ContainerConfig
import com.caplin.integration.datasourcex.reactive.api.Filter
import com.caplin.integration.datasourcex.util.PathAndQuery

/** The filter and the order of one requested structure. */
internal class StructureView(val request: StructureRequest) {
    private val matcher = request.filter.toMatcher()
    private val order = SortOrder(request.sorts)

    /** Whether every Row of the Container is in the structure. */
    val isComplete = request.filter == Filter.All

    /** Returns the position of the Row, or `null` when the filter excludes the Row. */
    fun place(row: FieldReader, sequence: Long): SortKey? =
        if (matcher.matches(row)) SortKey(order, row, sequence) else null
}

internal class InvalidRefinementException(cause: IllegalArgumentException) :
    RuntimeException(cause.message, cause)

/** Returns the view that [path] requests. */
internal fun ContainerConfig.viewOf(path: PathAndQuery): StructureView {
    val refinement = refinement?.takeIf { StructureRequest.isRefined(path) }
    return if (refinement == null)
        StructureView(StructureRequest(ContainerPath(path), Filter.All, emptyList()))
    else
        try {
            StructureView(
                StructureRequest.parse(path, refinement.fieldTypes, refinement.defaultOrder),
            )
        } catch (e: IllegalArgumentException) {
            throw InvalidRefinementException(e)
        }
}
