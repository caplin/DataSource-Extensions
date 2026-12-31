package com.caplin.integration.datasourcex.reactive.core

import com.caplin.datasource.SubjectError
import com.caplin.datasource.publisher.DataProvider
import com.caplin.datasource.publisher.DiscardEvent
import com.caplin.datasource.publisher.Publisher
import com.caplin.datasource.publisher.RequestEvent
import com.caplin.integration.datasourcex.util.LogField
import com.caplin.integration.datasourcex.util.PathAndQuery
import io.github.oshai.kotlinlogging.KotlinLogging
import java.net.URLEncoder

/** Maps each Subject of the Refiner module to the Subject of a Refined Container. */
internal class RefinerMapping(private val prefix: String) : DataProvider {
    private lateinit var publisher: Publisher

    override fun setPublisher(publisher: Publisher) {
        this.publisher = publisher
    }

    override fun onRequest(requestEvent: RequestEvent) {
        val path = requestEvent.subject
        val factory = publisher.messageFactory
        val target =
            try {
                toRefinedPath(path.removePrefix(prefix))
            } catch (e: IllegalArgumentException) {
                logger.atWarn {
                    message = "Refused $path: ${e.message}"
                    payload = mapOf(LogField.PATH to path, LogField.REASON to e.message)
                }
                publisher.publishSubjectErrorEvent(
                    factory.createSubjectErrorEvent(path, SubjectError.NotFound),
                )
                return
            }
        publisher.publishMappingMessage(factory.createMappingMessage(path, target.value))
    }

    override fun onDiscard(discardEvent: DiscardEvent) {
        // A mapping has no state.
    }

    companion object {
        private val logger = KotlinLogging.logger {}

        // The Refiner starts a parameter at a `;` or a `?`. Another parameter belongs to the
        // Container.
        private val PARAMETER =
            Regex(
                "[;?](mode|cache[bB]uster|filter|sort|groupby|aggregate|having|map[pP]refix|" +
                    "map[sS]uffix)=([^;?]*)",
            )
        private val IGNORED = Regex("mode|cache[bB]uster")

        /**
         * Rewrites the parameters of the Refiner as a URL-encoded query, in the order of their
         * names. The last filter applies. When one sort does not have three parts, the Refiner
         * ignores every sort.
         *
         * @throws IllegalArgumentException when the request has a parameter without an equivalent.
         */
        fun toRefinedPath(refinerPath: String): PathAndQuery {
            val parameters =
                PARAMETER.findAll(refinerPath)
                    .map { it.groupValues[1] to it.groupValues[2] }
                    .filterNot { IGNORED.matches(it.first) }
                    .groupBy({ it.first }, { it.second })
            (parameters.keys - "filter" - "sort").firstOrNull()?.let {
                throw IllegalArgumentException("$it is not supported")
            }
            val sorts =
                parameters["sort"].orEmpty().takeIf { all ->
                    all.all { it.count(':'::equals) == 2 }
                }
            // The first parameter that remains can have lost its `?` with a parameter before it.
            val path = refinerPath.substringBefore('?').substringBefore(';')
            val others = refinerPath.drop(path.length).replace(PARAMETER, "").drop(1)
            val query =
                listOfNotNull(
                    others.takeIf(String::isNotEmpty),
                    // An empty filter makes the Subject a refined Subject with the default order.
                    "filter=${encode(parameters["filter"]?.last().orEmpty())}",
                    sorts?.takeIf(List<String>::isNotEmpty)?.let { all ->
                        "sort=${encode(all.joinToString(",") { it.escapeComma() })}"
                    },
                )
            return PathAndQuery("$path?${query.joinToString("&")}").sortedByQuery()
        }

        private fun String.escapeComma() = replace(",", "@c")

        private fun encode(value: String) =
            URLEncoder.encode(value, Charsets.UTF_8).replace("+", "%20")
    }
}
