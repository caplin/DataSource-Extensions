package com.caplin.integration.datasourcex.spring.internal

import com.caplin.integration.datasourcex.reactive.api.ChannelType
import com.caplin.integration.datasourcex.reactive.api.ContainerEvent
import com.caplin.integration.datasourcex.reactive.api.Fetched
import com.caplin.integration.datasourcex.reactive.api.FetchedContainer
import com.caplin.integration.datasourcex.spring.annotations.DataMessageMapping
import com.caplin.integration.datasourcex.spring.annotations.DataMessageMapping.Type.JSON
import com.caplin.integration.datasourcex.spring.annotations.DataMessageMapping.Type.MAPPING
import com.caplin.integration.datasourcex.spring.annotations.DataMessageMapping.Type.RECORD_GENERIC
import com.caplin.integration.datasourcex.spring.annotations.DataMessageMapping.Type.RECORD_TYPE1
import com.caplin.integration.datasourcex.spring.annotations.IngressDestinationVariable
import com.caplin.integration.datasourcex.util.PathAndQuery
import com.caplin.integration.datasourcex.util.Subject
import java.lang.reflect.AnnotatedElement
import java.lang.reflect.Method
import java.util.concurrent.atomic.AtomicReference
import kotlin.reflect.full.isSuperclassOf
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.reactor.awaitSingleOrNull
import org.springframework.context.EmbeddedValueResolverAware
import org.springframework.core.KotlinDetector
import org.springframework.core.MethodParameter
import org.springframework.core.annotation.AnnotatedElementUtils
import org.springframework.core.convert.ConversionService
import org.springframework.format.support.DefaultFormattingConversionService
import org.springframework.messaging.Message
import org.springframework.messaging.handler.DestinationPatternsMessageCondition
import org.springframework.messaging.handler.HandlerMethod
import org.springframework.messaging.handler.annotation.DestinationVariable
import org.springframework.messaging.handler.annotation.MessageMapping
import org.springframework.messaging.handler.annotation.ValueConstants
import org.springframework.messaging.handler.annotation.reactive.ContinuationHandlerMethodArgumentResolver
import org.springframework.messaging.handler.annotation.reactive.DestinationVariableMethodArgumentResolver
import org.springframework.messaging.handler.annotation.reactive.HeaderMethodArgumentResolver
import org.springframework.messaging.handler.annotation.reactive.HeadersMethodArgumentResolver
import org.springframework.messaging.handler.annotation.support.AnnotationExceptionHandlerMethodResolver
import org.springframework.messaging.handler.invocation.AbstractExceptionHandlerMethodResolver
import org.springframework.messaging.handler.invocation.reactive.AbstractMethodMessageHandler
import org.springframework.messaging.handler.invocation.reactive.HandlerMethodArgumentResolver
import org.springframework.messaging.handler.invocation.reactive.HandlerMethodReturnValueHandler
import org.springframework.messaging.support.MessageBuilder
import org.springframework.messaging.support.MessageHeaderAccessor
import org.springframework.stereotype.Controller
import org.springframework.util.AntPathMatcher
import org.springframework.util.RouteMatcher
import org.springframework.util.SimpleRouteMatcher
import org.springframework.util.StringValueResolver

internal open class DataSourceMessageHandler :
    EmbeddedValueResolverAware, AbstractMethodMessageHandler<DataSourceMapping>() {

    var conversionService: ConversionService = DefaultFormattingConversionService()

    private var valueResolver: StringValueResolver? = null

    private val routeMatcher = SimpleRouteMatcher(AntPathMatcher())

    init {
        setHandlerPredicate { AnnotatedElementUtils.hasAnnotation(it, Controller::class.java) }
    }

    override fun setEmbeddedValueResolver(resolver: StringValueResolver) {
        valueResolver = resolver
    }

    override fun initArgumentResolvers(): List<HandlerMethodArgumentResolver> = buildList {

        // Annotation-based resolvers
        add(
            object : DestinationVariableMethodArgumentResolver(conversionService) {
                override fun supportsParameter(parameter: MethodParameter): Boolean {
                    return super.supportsParameter(parameter) ||
                        parameter.hasParameterAnnotation(IngressDestinationVariable::class.java)
                }

                override fun createNamedValueInfo(parameter: MethodParameter): NamedValueInfo {
                    val annot =
                        parameter.getParameterAnnotation(DestinationVariable::class.java)?.value
                            ?: parameter
                                .getParameterAnnotation(IngressDestinationVariable::class.java)
                                ?.value
                    checkNotNull(annot) {
                        "No DestinationVariable or IngressDestinationVariable annotation"
                    }
                    return object : NamedValueInfo(annot, true, ValueConstants.DEFAULT_NONE) {}
                }
            },
        )
        add(HeaderMethodArgumentResolver(conversionService, null))
        add(HeadersMethodArgumentResolver())

        // Type-based...
        if (KotlinDetector.isKotlinPresent()) add(ContinuationHandlerMethodArgumentResolver())

        // Custom resolvers
        addAll(argumentResolverConfigurer.customResolvers)

        // Catch-all
        add(DataSourcePayloadMethodArgumentResolver(reactiveAdapterRegistry, true))
    }

    override fun initReturnValueHandlers(): List<HandlerMethodReturnValueHandler> = buildList {
        add(DataSourcePayloadReturnValueHandler(reactiveAdapterRegistry))
        addAll(returnValueHandlerConfigurer.customHandlers)
    }

    override fun getMappingForMethod(method: Method, handlerType: Class<*>): DataSourceMapping? {
        val methodPatterns = getPatterns(method) ?: return null
        val patterns = getPatterns(handlerType)?.combine(methodPatterns) ?: methodPatterns
        return DataSourceMapping(patterns.patterns)
    }

    override fun extendMapping(
        mapping: DataSourceMapping,
        handler: HandlerMethod,
    ): DataSourceMapping = mapping.copy(requestType = getRequestType(handler))

    override fun createExceptionMethodResolverFor(
        beanType: Class<*>,
    ): AbstractExceptionHandlerMethodResolver = AnnotationExceptionHandlerMethodResolver(beanType)

    // DataSource finds the publisher for a subject. The publisher then calls [invoke]. The lookup
    // in Spring is unused. The next four functions exist because Spring requires them.

    override fun getDirectLookupMappings(mapping: DataSourceMapping): Set<String> = emptySet()

    override fun getDestination(message: Message<*>): RouteMatcher.Route? = null

    override fun getMatchingMapping(
        mapping: DataSourceMapping,
        message: Message<*>,
    ): DataSourceMapping? = null

    override fun getMappingComparator(message: Message<*>): Comparator<DataSourceMapping> =
        Comparator { _, _ ->
            0
        }

    /**
     * Calls [handlerMethod] and returns its response. When the method throws, the response comes
     * from its exception handler.
     */
    suspend fun invoke(
        mapping: DataSourceMapping,
        handlerMethod: HandlerMethod,
        path: PathAndQuery,
        pathVariables: Map<String, String>,
        payload: Flow<Any> = emptyFlow(),
    ): Flow<Any> {
        val response = AtomicReference(emptyFlow<Any>())
        val headers =
            MessageHeaderAccessor().apply {
                setLeaveMutable(true)
                setHeader(
                    DestinationPatternsMessageCondition.LOOKUP_DESTINATION_HEADER,
                    routeMatcher.parseRoute(path.value),
                )
                setHeader(
                    DestinationVariableMethodArgumentResolver.DESTINATION_TEMPLATE_VARIABLES_HEADER,
                    pathVariables,
                )
                setHeader(DataSourcePayloadReturnValueHandler.RESPONSE_HEADER, response)
            }
        handleMatch(
                mapping,
                handlerMethod,
                MessageBuilder.createMessage(payload, headers.messageHeaders),
            )
            .awaitSingleOrNull()
        return response.get()
    }

    private fun getPatterns(element: AnnotatedElement): DestinationPatternsMessageCondition? =
        AnnotatedElementUtils.findMergedAnnotation(element, MessageMapping::class.java)
            ?.value
            ?.takeIf { it.isNotEmpty() }
            ?.map { pattern ->
                valueResolver?.let {
                    checkNotNull(it.resolveStringValue(pattern)) { "Destination value was null" }
                } ?: pattern
            }
            ?.let { DestinationPatternsMessageCondition(it.toTypedArray(), routeMatcher) }

    private fun getRequestType(handler: HandlerMethod): RequestType {
        val type = handler.getMethodAnnotation(DataMessageMapping::class.java)?.type ?: JSON
        val returnType = reactiveAdapterRegistry.resolveElementType(handler.returnType)!!.kotlin
        val isFetchedContainer = FetchedContainer::class.isSuperclassOf(returnType)
        val isFetched = isFetchedContainer || Fetched::class.isSuperclassOf(returnType)
        val isContainer = isFetchedContainer || ContainerEvent::class.isSuperclassOf(returnType)
        val annotation = "Methods annotated with @${DataMessageMapping::class.simpleName}"

        when (type) {
            MAPPING ->
                check(Subject::class.isSuperclassOf(returnType)) {
                    "$annotation with a type of $type must return a Subject or stream of Subject"
                }

            RECORD_GENERIC,
            RECORD_TYPE1 ->
                check(isContainer || isFetched || Map::class.isSuperclassOf(returnType)) {
                    "$annotation with a type of $type must return a Map or stream of Maps (or " +
                        "ContainerEvent, Fetched or FetchedContainer)"
                }

            JSON -> {}
        }

        val payload =
            handler.methodParameters.lastOrNull {
                argumentResolvers.getArgumentResolver(it) is DataSourcePayloadMethodArgumentResolver
            }
        val requestCardinality = payload?.let(::getCardinality) ?: 0
        val responseCardinality = getCardinality(handler.returnType)

        if (requestCardinality == 0) {
            require(responseCardinality > 0) {
                "No receive, no response is not supported - ${handler.method}"
            }
            check(!isFetched || responseCardinality == 1) {
                "Methods must return a single ${returnType.simpleName}, and not a stream of them - " +
                    "${handler.method}"
            }
            return RequestType.Stream(
                type,
                isContainer,
                isUpdating = responseCardinality > 1,
                isFetched = isFetched,
            )
        }

        require(requestCardinality == 1 || responseCardinality > 0) {
            "Multi receive, single/no response is not supported - return an empty stream if " +
                "required - ${handler.method}"
        }
        check(!isContainer && !isFetched) {
            "Methods returning ${returnType.simpleName} are not supported for channels"
        }
        check(type != MAPPING) { "$annotation with a type of $type cannot accept a payload" }
        return RequestType.Channel(
            type,
            if (requestCardinality == 1) ChannelType.UNIDIRECTIONAL_STREAM
            else ChannelType.BIDIRECTIONAL_STREAM,
            payload?.let(reactiveAdapterRegistry::resolveElementType),
            fireAndForget = responseCardinality == 0,
        )
    }

    private fun getCardinality(parameter: MethodParameter): Int {
        val clazz = parameter.parameterType
        val adapter = reactiveAdapterRegistry.getAdapter(clazz)
        return when {
            adapter == null -> if (clazz == Void.TYPE) 0 else 1
            parameter.nested().nestedParameterType == Void::class.java -> 0
            else -> if (adapter.isMultiValue) 2 else 1
        }
    }
}
