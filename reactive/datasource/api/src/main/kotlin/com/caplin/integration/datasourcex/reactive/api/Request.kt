package com.caplin.integration.datasourcex.reactive.api

import com.caplin.integration.datasourcex.util.PathAndQuery
import com.caplin.integration.datasourcex.util.Subject
import java.util.SortedMap

/**
 * A decomposed subject request passed to a supplier for an active or container bind.
 *
 * @property pathParameters The subject's path parts, in order.
 * @property pathVariables The path variables extracted from the subject, keyed by name, in pattern
 *   order.
 * @property queryParameters The query parameters parsed from the subject's optional trailing
 *   `?a=b&c=d`, or empty when there is no query.
 * @property requestedPath The string by which the peer requests the subject. Its query parameters
 *   are in the order of their names, because the binding maps each other order to this order. For a
 *   container, the string has no filter and no sort.
 */
class Request(
    override val pathParameters: List<String>,
    val pathVariables: Map<String, String>,
    override val queryParameters: SortedMap<String, String>,
    val requestedPath: PathAndQuery,
) : Subject
