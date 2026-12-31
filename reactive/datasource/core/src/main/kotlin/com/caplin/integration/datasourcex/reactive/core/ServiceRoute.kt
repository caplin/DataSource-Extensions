package com.caplin.integration.datasourcex.reactive.core

import com.caplin.datasource.Service
import com.caplin.integration.datasourcex.reactive.api.ActiveConfig
import com.caplin.integration.datasourcex.reactive.api.ContainerConfig
import com.caplin.integration.datasourcex.reactive.api.SubjectConfig
import com.caplin.integration.datasourcex.util.AntPatternNamespace
import com.caplin.integration.datasourcex.util.AntPatternNamespace.Companion.addIncludeNamespace
import com.caplin.integration.datasourcex.util.AntPatternNamespace.ObjectMap

/** A namespace that the Liberator must route to a binding, and the object map of its Subjects. */
class ServiceRoute
internal constructor(
    val namespace: AntPatternNamespace,
    /** Whether the binding also serves the Subjects of [namespace] with a query. */
    private val hasQueries: Boolean,
    private val isMapped: Boolean,
) {
    /** Adds the include patterns of this route. */
    fun includeIn(service: Service) {
        service.addIncludeNamespace(namespace)
        // The include pattern of a namespace matches only a Subject without a query.
        if (hasQueries)
            service.addIncludePattern(
                namespace.posixExtendedPattern.removeSuffix("$") + "[?].*$",
            )
    }

    /** Returns the object maps of this route, with one more for the Subjects with a query. */
    fun objectMaps(config: SubjectConfig): List<ObjectMap> {
        val mappings = config.objectMappings.orEmpty()
        if (!isMapped || mappings.isEmpty()) return emptyList()
        val map = namespace.getObjectMap(mappings)
        val wildcards = WILDCARD.findAll(map.fromPattern).count()
        // The Liberator has nine wildcards.
        if (!hasQueries || wildcards == MAX_WILDCARDS) return listOf(map)
        val query = "?%${wildcards + 1}"
        return listOf(map, ObjectMap(map.fromPattern + query, map.toPattern + query))
    }

    companion object {
        private const val MAX_WILDCARDS = 9
        private val WILDCARD = "%[0-9]".toRegex()

        /**
         * Returns the routes of a binding, first the route of its [namespace]. [isRowMapped] adds
         * an object map for a client that requests a Row without the path of the structure.
         */
        fun of(
            namespace: AntPatternNamespace,
            config: SubjectConfig,
            isRowMapped: Boolean = false,
        ): List<ServiceRoute> {
            val isRefined = config is ContainerConfig && config.refinement != null
            val refinerPrefix =
                when (config) {
                    is ContainerConfig -> config.refinement?.refinerPrefix
                    is ActiveConfig.Mapping -> config.refinerPrefix
                    else -> null
                }
            return buildList {
                add(
                    ServiceRoute(
                        namespace,
                        hasQueries = isRefined || config is ActiveConfig.Mapping,
                        isMapped = true,
                    ),
                )
                if (config is ContainerConfig)
                    add(ServiceRoute(config.rowNamespace(namespace), isRefined, isRowMapped))
                if (refinerPrefix != null)
                    add(ServiceRoute(refinerNamespace(refinerPrefix, namespace), true, true))
            }
        }

        internal fun ContainerConfig.rowNamespace(container: AntPatternNamespace) =
            AntPatternNamespace("${container.pattern}$rowPathSuffix/{itemId}")

        internal fun refinerNamespace(prefix: String, container: AntPatternNamespace) =
            AntPatternNamespace("$prefix${container.pattern}")
    }
}
