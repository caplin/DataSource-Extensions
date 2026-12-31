package com.caplin.integration.datasourcex.reactive.core

import com.caplin.datasource.publisher.CachingPublisher
import com.caplin.datasource.publisher.Publisher
import com.caplin.integration.datasourcex.util.PathAndQuery

/**
 * Maps [path] to the same path with its query parameters in the order of their names. Returns
 * `false`, and publishes nothing, when the parameters already have this order.
 *
 * Two orders of the same parameters are two requests. After the mapping, they share one Subject.
 */
internal fun Publisher.mapToSortedQuery(path: PathAndQuery): Boolean {
    val sorted = path.sortedByQuery()
    if (sorted == path) return false
    publishMappingMessage(messageFactory.createMappingMessage(path.value, sorted.value))
    return true
}

/** Does the same as the function of a [Publisher]. */
internal fun CachingPublisher.mapToSortedQuery(path: PathAndQuery): Boolean {
    val sorted = path.sortedByQuery()
    if (sorted == path) return false
    publish(cachedMessageFactory.createMappingMessage(path.value, sorted.value))
    return true
}
