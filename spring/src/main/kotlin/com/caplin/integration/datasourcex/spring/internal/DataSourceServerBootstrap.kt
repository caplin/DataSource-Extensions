package com.caplin.integration.datasourcex.spring.internal

import com.caplin.datasource.Service
import com.caplin.integration.datasourcex.reactive.api.ActiveConfig
import com.caplin.integration.datasourcex.reactive.api.ActiveContainerConfig
import com.caplin.integration.datasourcex.reactive.api.ChannelConfig
import com.caplin.integration.datasourcex.reactive.api.FetchedConfig
import com.caplin.integration.datasourcex.reactive.api.FetchedContainerConfig
import com.caplin.integration.datasourcex.reactive.api.RecordType
import com.caplin.integration.datasourcex.reactive.api.Request
import com.caplin.integration.datasourcex.reactive.api.SubjectConfig
import com.caplin.integration.datasourcex.reactive.core.ServiceRoute
import com.caplin.integration.datasourcex.reactive.kotlin.Bind
import com.caplin.integration.datasourcex.reactive.kotlin.bind
import com.caplin.integration.datasourcex.spring.BindingSettings
import com.caplin.integration.datasourcex.spring.annotations.DataMessageMapping
import com.caplin.integration.datasourcex.spring.annotations.DataMessageMapping.Type.JSON
import com.caplin.integration.datasourcex.spring.annotations.DataMessageMapping.Type.MAPPING
import com.caplin.integration.datasourcex.spring.annotations.DataMessageMapping.Type.RECORD_GENERIC
import com.caplin.integration.datasourcex.spring.annotations.DataMessageMapping.Type.RECORD_TYPE1
import com.caplin.integration.datasourcex.spring.annotations.DataService
import com.caplin.integration.datasourcex.spring.annotations.IngressDestinationVariable
import com.caplin.integration.datasourcex.util.AntPatternNamespace
import com.caplin.integration.datasourcex.util.LifecycleDataSource
import com.caplin.integration.datasourcex.util.LogField
import com.caplin.integration.datasourcex.util.ObjectMappingToken
import com.caplin.integration.datasourcex.util.PathAndQuery
import com.caplin.integration.datasourcex.util.Subject.Companion.path
import com.caplin.integration.datasourcex.util.flow.cast
import io.github.oshai.kotlinlogging.KotlinLogging
import java.time.Duration
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onStart
import org.springframework.context.ApplicationEventPublisher
import org.springframework.context.ApplicationEventPublisherAware
import org.springframework.context.SmartLifecycle
import org.springframework.core.DefaultParameterNameDiscoverer
import org.springframework.core.annotation.AnnotatedElementUtils
import org.springframework.messaging.handler.HandlerMethod
import org.springframework.util.AntPathMatcher

/**
 * Bootstraps Spring Messaging endpoints annotated with
 * [org.springframework.messaging.handler.annotation.MessageMapping] with DataSource.
 */
internal class DataSourceServerBootstrap(
    private val dataSource: LifecycleDataSource,
    private val dataSourceMessageHandler: DataSourceMessageHandler,
    private val dataSourceInfo: DataSourceInfo,
    private val decodeUsernameObjectMappings: Boolean = false,
    settings: List<BindingSettings<*>> = emptyList(),
) : ApplicationEventPublisherAware, SmartLifecycle {

    companion object {
        private val logger = KotlinLogging.logger {}
        private val pathVariableRegex = """\{[^{}:/]+}""".toRegex()
        private val fireAndForgetOkResponse = mapOf("Result" to "ok")
    }

    private var running = false
    private var paused = false

    private lateinit var eventPublisher: ApplicationEventPublisher

    override fun setApplicationEventPublisher(
        applicationEventPublisher: ApplicationEventPublisher,
    ) {
        eventPublisher = applicationEventPublisher
    }

    private val settingsByPattern: Map<String, BindingSettings<*>> =
        settings
            .groupBy { it.pattern }
            .mapValues { (pattern, same) ->
                checkNotNull(same.singleOrNull()) {
                    "${same.size} BindingSettings beans have the pattern $pattern"
                }
            }

    override fun start() {
        checkNotNull(dataSource.extraConfiguration.jsonHandler) {
            "No JsonHandler found on DataSource"
        }

        val endpoints = getEndpoints()
        (settingsByPattern.keys - endpoints.map { it.pattern }.toSet()).firstOrNull()?.let {
            error("A BindingSettings bean has the pattern $it, and no handler method has it")
        }
        val services = mutableMapOf<String, Service>()
        endpoints.forEach { endpoint ->
            services
                .getOrPut(endpoint.serviceName) { createService(endpoint) }
                .addNamespaces(endpoint)
        }
        dataSource.bind(decodeUsernameObjectMappings) { endpoints.forEach { bindEndpoint(it) } }

        services.values.forEach(dataSource::createService)

        dataSource.start()
        running = true
        eventPublisher.publishEvent(DataSourceServerInitializedEvent(dataSource))
    }

    override fun stop() {
        dataSource.stop()
        running = false
        paused = false
    }

    override fun isRunning(): Boolean = running

    /**
     * Sets the status of the DataSource to down. The connections to its peers stay open. The
     * DataSource must keep running, because a stopped DataSource cannot start again.
     */
    override fun pause(callback: Runnable) {
        dataSource.setStatusDown()
        paused = true
        running = false
        callback.run()
    }

    override fun restart() {
        if (paused) {
            dataSource.setStatusUp()
            paused = false
            running = true
        } else start()
    }

    /**
     * A handler method and one of its patterns.
     *
     * @property objectMappings The Liberator token for each ingress path variable, by the name of
     *   the variable.
     */
    private inner class Endpoint(
        val pattern: String,
        val mapping: DataSourceMapping,
        val method: HandlerMethod,
    ) {
        val requestType = checkNotNull(mapping.requestType) { "No request type for $method" }

        val dataService: DataService? =
            AnnotatedElementUtils.findMergedAnnotation(method.beanType, DataService::class.java)

        val serviceName: String =
            dataService?.value?.takeIf { it.isNotBlank() }
                ?: "${dataSourceInfo.name}-${method.beanType.canonicalName}"

        val objectMappings: Map<String, ObjectMappingToken> =
            method.methodParameters
                .mapNotNull { parameter ->
                    parameter.initParameterNameDiscovery(DefaultParameterNameDiscoverer())
                    parameter.getParameterAnnotation(IngressDestinationVariable::class.java)?.let {
                        variable ->
                        val name =
                            checkNotNull(
                                variable.value.takeIf { it.isNotEmpty() }
                                    ?: parameter.parameterName,
                            ) {
                                "Unable to resolve name for $parameter"
                            }
                        name to ObjectMappingToken(variable.token)
                    }
                }
                .toMap()

        /** The configuration of the binding, as the bind functions of the DSL also create it. */
        fun createConfig(): SubjectConfig {
            val isJson = requestType.type == JSON
            val stream = requestType as? RequestType.Stream
            val config =
                when {
                    stream == null -> if (isJson) ChannelConfig.Json() else ChannelConfig.Record()
                    stream.isFetched && stream.isContainer ->
                        if (isJson) FetchedContainerConfig.Json()
                        else FetchedContainerConfig.Record()
                    stream.isContainer ->
                        if (isJson) ActiveContainerConfig.Json() else ActiveContainerConfig.Record()
                    stream.isFetched -> if (isJson) FetchedConfig.Json() else FetchedConfig.Record()
                    stream.type == MAPPING -> ActiveConfig.Mapping()
                    else -> if (isJson) ActiveConfig.Json() else ActiveConfig.Record()
                }
            return config.also(::configure)
        }

        /** Applies the settings of the application, then the settings of the annotations. */
        fun configure(config: SubjectConfig) {
            settingsByPattern[pattern]?.applyTo(config)
            config.objectMappings = objectMappings
        }

        /** Calls the method for the subject at [path] and returns its response. */
        fun respond(
            path: PathAndQuery,
            pathVariables: Map<String, String>,
            payload: Flow<Any> = emptyFlow(),
        ): Flow<Any> = flow {
            val response =
                dataSourceMessageHandler.invoke(mapping, method, path, pathVariables, payload)
            when (requestType) {
                is RequestType.Channel ->
                    if (requestType.fireAndForget) emit(fireAndForgetOkResponse)
                    else emitAll(response)

                is RequestType.Stream -> {
                    emitAll(response)
                    if (!requestType.isUpdating) awaitCancellation()
                }
            }
        }
            .onStart {
                logger.atInfo {
                    message = "$path matching $pattern started"
                    this.payload =
                        mapOf(LogField.PATH to path.toString(), LogField.PATTERN to pattern)
                }
            }
            .onCompletion {
                logger.atInfo {
                    message = "$path matching $pattern completed"
                    this.payload =
                        mapOf(LogField.PATH to path.toString(), LogField.PATTERN to pattern)
                }
            }

        /** Calls the method for the subject of [request] and returns the source of its values. */
        @Suppress("UNCHECKED_CAST")
        suspend fun <S : Any> source(request: Request): S {
            logger.atInfo {
                message = "${request.path} matching $pattern requested"
                payload =
                    mapOf(LogField.PATH to request.path.toString(), LogField.PATTERN to pattern)
            }
            return dataSourceMessageHandler
                .invoke(mapping, method, request.path, request.pathVariables)
                .first() as S
        }
    }

    /**
     * Returns the endpoints with the most specific pattern first. DataSource gives each request to
     * the first publisher whose namespace matches the subject. Streams and channels are both
     * publishers. Each subject must therefore have a single method.
     */
    private fun getEndpoints(): List<Endpoint> {
        val endpoints =
            dataSourceMessageHandler.handlerMethods
                .flatMap { (mapping, method) ->
                    mapping.patterns.map { Endpoint(it, mapping, method) }
                }
                .sortedWith(compareBy(AntPathMatcher().getPatternComparator("")) { it.pattern })
        endpoints
            .groupBy { it.pattern.replace(pathVariableRegex, "{}") }
            .values
            .forEach { same ->
                check(same.size == 1) {
                    "Each subject must have a single method. These methods serve the same subjects: " +
                        same.joinToString { "${it.pattern} (${it.method.shortLogMessage})" }
                }
            }
        return endpoints
    }

    private fun createService(endpoint: Endpoint): Service {
        val dataService = endpoint.dataService
        val remoteLabelPattern =
            dataService?.remoteLabelPattern?.takeIf { it.isNotEmpty() }
                ?: dataSourceInfo.remoteLabelPattern
        logger.info {
            "Service ${endpoint.serviceName}: created with remote label pattern $remoteLabelPattern"
        }
        return Service.named(endpoint.serviceName)
            .setRemoteLabelPattern(remoteLabelPattern)
            .setDiscardTimeout(
                dataService?.let { Duration.of(it.discardTimeout, it.timeUnit.toChronoUnit()) }
                    ?: Duration.ofMinutes(1),
            )
    }

    private fun Service.addNamespaces(endpoint: Endpoint) {
        val config = endpoint.createConfig()
        val container = AntPatternNamespace(endpoint.pattern)
        if (config.objectMappings.orEmpty().isNotEmpty() && "/**/" in container.pattern) {
            logger.atWarn {
                message =
                    "Multi-directory wildcard with suffix (e.g. `prefix/**/suffix`) used in " +
                        "pattern ${container.pattern}. Object mapping can only by " +
                        "automatically configured for the first directory level (e.g. " +
                        "`prefix/*/suffix`)."
                payload = mapOf(LogField.PATTERN to container.pattern)
            }
        }
        ServiceRoute.of(container, config, isRowMapped = true).forEach { route ->
            route.includeIn(this)
            logger.info {
                "Service ${endpoint.serviceName}: Adding include namespace ${route.namespace}"
            }
            route.objectMaps(config).forEach { (fromPattern, toPattern) ->
                addObjectMap(fromPattern, toPattern)
                logger.info {
                    "Service ${endpoint.serviceName}: Adding object mapping " +
                        "$fromPattern -> $toPattern"
                }
            }
        }
    }

    private fun Bind.bindEndpoint(endpoint: Endpoint) {
        logger.atInfo {
            message = "Registering ${endpoint.pattern} as ${endpoint.requestType}"
            payload = mapOf(LogField.PATTERN to endpoint.pattern)
        }
        when (val requestType = endpoint.requestType) {
            is RequestType.Channel -> bindChannel(endpoint, requestType)
            is RequestType.Stream ->
                when {
                    requestType.isFetched && requestType.isContainer ->
                        bindFetchedContainer(endpoint)
                    requestType.isFetched -> bindFetched(endpoint)
                    requestType.isContainer -> bindContainer(endpoint)
                    else -> bindStream(endpoint)
                }
        }
    }

    private fun Bind.bindChannel(endpoint: Endpoint, requestType: RequestType.Channel) = channel {
        if (requestType.type == JSON)
            json {
                val payloadType =
                    checkNotNull(requestType.payloadType) {
                        "Unable to resolve the payload type of ${endpoint.method}"
                    }
                pattern(
                    endpoint.pattern,
                    payloadType,
                    {
                        channelType = requestType.channelType
                        endpoint.configure(this)
                    },
                ) {
                    endpoint.respond(path, pathVariables, receive)
                }
            }
        else
            record {
                pattern(
                    endpoint.pattern,
                    {
                        channelType = requestType.channelType
                        endpoint.configure(this)
                        recordType = getRecordType(requestType.type)
                    },
                ) {
                    endpoint.respond(path, pathVariables, receive).cast()
                }
            }
    }

    private fun Bind.bindStream(endpoint: Endpoint) = active {
        when (val type = endpoint.requestType.type) {
            MAPPING ->
                mapping {
                    pattern(endpoint.pattern, { endpoint.configure(this) }) {
                        endpoint.respond(path, pathVariables).cast()
                    }
                }

            JSON ->
                json {
                    pattern(endpoint.pattern, { endpoint.configure(this) }) {
                        endpoint.respond(path, pathVariables)
                    }
                }

            RECORD_GENERIC,
            RECORD_TYPE1 ->
                record {
                    pattern(
                        endpoint.pattern,
                        {
                            endpoint.configure(this)
                            recordType = getRecordType(type)
                        },
                    ) {
                        endpoint.respond(path, pathVariables).cast()
                    }
                }
        }
    }

    private fun Bind.bindContainer(endpoint: Endpoint) = activeContainer {
        val type = endpoint.requestType.type
        if (type == JSON)
            json {
                pattern(endpoint.pattern, { endpoint.configure(this) }) {
                    endpoint.respond(path, pathVariables).cast()
                }
            }
        else
            record {
                pattern(
                    endpoint.pattern,
                    {
                        endpoint.configure(this)
                        rowRecordType = getRecordType(type)
                    },
                ) {
                    endpoint.respond(path, pathVariables).cast()
                }
            }
    }

    private fun Bind.bindFetched(endpoint: Endpoint) = fetched {
        val type = endpoint.requestType.type
        if (type == JSON)
            json {
                pattern(endpoint.pattern, { endpoint.configure(this) }) {
                    endpoint.source(this)
                }
            }
        else
            record {
                pattern(
                    endpoint.pattern,
                    {
                        endpoint.configure(this)
                        recordType = getRecordType(type)
                    },
                ) {
                    endpoint.source(this)
                }
            }
    }

    private fun Bind.bindFetchedContainer(endpoint: Endpoint) = fetchedContainer {
        val type = endpoint.requestType.type
        if (type == JSON)
            json {
                pattern(endpoint.pattern, { endpoint.configure(this) }) {
                    endpoint.source(this)
                }
            }
        else
            record {
                pattern(
                    endpoint.pattern,
                    {
                        endpoint.configure(this)
                        rowRecordType = getRecordType(type)
                    },
                ) {
                    endpoint.source(this)
                }
            }
    }

    private fun getRecordType(type: DataMessageMapping.Type): RecordType =
        if (type == RECORD_TYPE1) RecordType.TYPE1 else RecordType.GENERIC
}
