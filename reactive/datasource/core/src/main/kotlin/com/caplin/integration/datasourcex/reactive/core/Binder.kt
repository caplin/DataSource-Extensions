@file:OptIn(ExperimentalCoroutinesApi::class)

package com.caplin.integration.datasourcex.reactive.core

import com.caplin.datasource.ConnectionListener
import com.caplin.datasource.DataSource
import com.caplin.datasource.Peer
import com.caplin.datasource.PeerStatus
import com.caplin.datasource.Service
import com.caplin.datasource.Service.Type.CONTRIB
import com.caplin.datasource.SubjectError
import com.caplin.datasource.channel.ChannelListener
import com.caplin.datasource.channel.JsonChannel
import com.caplin.datasource.channel.JsonChannelListener
import com.caplin.datasource.internal.configuration.AttributeConfiguration.DATASRC_LOCAL_LABEL
import com.caplin.datasource.messaging.CachedMessageFactory
import com.caplin.datasource.messaging.Message
import com.caplin.datasource.messaging.MessageFactory
import com.caplin.datasource.messaging.json.JsonChannelMessage
import com.caplin.datasource.messaging.mapping.MappingMessage
import com.caplin.datasource.messaging.record.RecordMessage
import com.caplin.datasource.publisher.CachingDataProvider
import com.caplin.datasource.publisher.CachingPublisher
import com.caplin.datasource.publisher.DataProvider
import com.caplin.datasource.publisher.DiscardEvent
import com.caplin.datasource.publisher.Publisher
import com.caplin.datasource.publisher.RequestEvent
import com.caplin.integration.datasourcex.reactive.api.ActiveConfig
import com.caplin.integration.datasourcex.reactive.api.ActiveContainerConfig
import com.caplin.integration.datasourcex.reactive.api.BroadcastConfig
import com.caplin.integration.datasourcex.reactive.api.BroadcastEvent
import com.caplin.integration.datasourcex.reactive.api.ChannelConfig
import com.caplin.integration.datasourcex.reactive.api.ChannelRequest
import com.caplin.integration.datasourcex.reactive.api.ChannelType
import com.caplin.integration.datasourcex.reactive.api.ConfigBlock
import com.caplin.integration.datasourcex.reactive.api.ContainerEvent
import com.caplin.integration.datasourcex.reactive.api.DataSourceSettings
import com.caplin.integration.datasourcex.reactive.api.Fetched
import com.caplin.integration.datasourcex.reactive.api.FetchedContainer
import com.caplin.integration.datasourcex.reactive.api.RecordType
import com.caplin.integration.datasourcex.reactive.api.Request
import com.caplin.integration.datasourcex.reactive.api.ServiceConfig
import com.caplin.integration.datasourcex.util.AntPatternNamespace
import com.caplin.integration.datasourcex.util.AntPatternNamespace.Companion.addIncludeNamespace
import com.caplin.integration.datasourcex.util.AntPatternNamespace.ObjectMap
import com.caplin.integration.datasourcex.util.Subject
import com.caplin.integration.datasourcex.util.Subject.Companion.path
import com.caplin.integration.datasourcex.util.getLogger
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.channels.onSuccess
import kotlinx.coroutines.channels.produce
import kotlinx.coroutines.channels.trySendBlocking
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.consumeAsFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.whileSelect

class Binder
private constructor(val dataSource: ScopedDataSource, private val serviceInfo: ServiceInfo?) {

    constructor(dataSource: ScopedDataSource) : this(dataSource, null)

    private companion object {
        private val logger = getLogger<Binder>()
        private val WILDCARD = "%[0-9]+".toRegex()

        /** Liberator object-map tokens that inject the requesting user's (un-encoded) name. */
        private val USERNAME_OBJECT_MAP_TOKENS = setOf("%u", "%U")
    }

    /**
     * Returns a copy of this namespace that leaves username object-mapping path variables
     * (`%u`/`%U`) un-decoded when [DataSourceSettings.decodeUsernameObjectMappings] is disabled,
     * since Liberator injects them without URL-encoding. Any explicitly-provided rawPathVariables
     * are preserved. Returns the namespace unchanged otherwise.
     */
    private fun AntPatternNamespace.withUsernameDecoding(
        objectMappings: Map<String, String>?,
    ): AntPatternNamespace =
        if (DataSourceSettings.decodeUsernameObjectMappings || objectMappings.isNullOrEmpty()) this
        else
            copy(
                rawPathVariables =
                    rawPathVariables +
                        objectMappings.filterValues { it in USERNAME_OBJECT_MAP_TOKENS }.keys,
            )

    /** Decomposes [path] into a [Request] using this namespace's extraction rules. */
    private fun AntPatternNamespace.request(path: String): Request =
        Request(
            extractPathParameters(path),
            extractPathVariables(path),
            extractQueryParameters(path),
        )

    private data class ServiceInfo(
        val service: Service,
        val serviceConfig: ServiceConfig,
        val objectMaps: MutableList<ObjectMap> = mutableListOf(),
    )

    private data class MappingInfo(val state: StateFlow<Subject?>, val job: Job)

    private data class ChannelInfo<R : Any>(val job: Job, val fromClientChannel: Channel<R>) {
        fun cancel() {
            job.cancel()
            fromClientChannel.close()
        }
    }

    fun withServiceConfig(serviceConfig: ServiceConfig, block: (Binder) -> Unit) {
        check(this.serviceInfo == null) {
            "Nested services are not supported, `${this.serviceInfo?.serviceConfig?.name.orEmpty()}` " +
                "is currently being configured."
        }
        val serviceInfo = ServiceInfo(Service.named(serviceConfig.name), serviceConfig)
        block(Binder(dataSource, serviceInfo))
        serviceInfo.finalise(dataSource)
    }

    fun bindActiveMapping(
        configure: ConfigBlock<ActiveConfig.Mapping>,
        namespace: AntPatternNamespace,
        supplier: (Request) -> Flow<Subject>,
    ) {
        val config = with(configure) { ActiveConfig.Mapping().apply { invoke() } }
        val namespace = namespace.withUsernameDecoding(config.objectMappings)
        logBind("active mapping", namespace, config.objectMappings)
        serviceInfo?.registerNamespace(namespace, config.objectMappings)

        dataSource.createActivePublisher(
            namespace,
            object : DataProvider {

                private val subscriptions = ConcurrentHashMap<String, MappingInfo>()

                private lateinit var publisher: Publisher

                override fun setPublisher(publisher: Publisher) {
                    this.publisher = publisher
                }

                override fun onRequest(request: RequestEvent) {
                    fun publishMapping(value: Subject) {
                        publisher.publishMappingMessage(
                            publisher.messageFactory.createMappingMessage(
                                request.subject,
                                value.path,
                            ),
                        )
                    }

                    subscriptions
                        .computeIfAbsent(request.subject) { path ->
                            val state =
                                supplier(namespace.request(path))
                                    .catch {
                                        subscriptions.remove(path)
                                        publisher.publishNotFound(path)
                                    }
                                    .stateIn(
                                        dataSource,
                                        started = SharingStarted.WhileSubscribed(),
                                        null,
                                    )
                            val job =
                                state.filterNotNull().onEach(::publishMapping).launchIn(dataSource)

                            MappingInfo(state, job)
                        }
                        .state
                        .value
                        ?.let(::publishMapping)
                }

                override fun onDiscard(discard: DiscardEvent) {
                    subscriptions.remove(discard.subject)?.job?.cancel()
                }
            },
        )
    }

    fun bindActiveJson(
        configure: ConfigBlock<ActiveConfig.Json>,
        namespace: AntPatternNamespace,
        supplier: (Request) -> Flow<Any>,
    ) {
        val config = with(configure) { ActiveConfig.Json().apply { invoke() } }
        val namespace = namespace.withUsernameDecoding(config.objectMappings)
        logBind("active JSON", namespace, config.objectMappings)
        serviceInfo?.registerNamespace(namespace, config.objectMappings)

        with(JsonContext(dataSource)) {
            bindActiveSubjects(namespace, { supplier(namespace.request(it)) }) { path, value ->
                createMessage(path, value)
            }
        }
    }

    fun bindActiveRecord(
        configure: ConfigBlock<ActiveConfig.Record>,
        namespace: AntPatternNamespace,
        supplier: (Request) -> Flow<Map<String, String>>,
    ) {
        val config = with(configure) { ActiveConfig.Record().apply { invoke() } }
        val namespace = namespace.withUsernameDecoding(config.objectMappings)
        logBind("active record", namespace, config.objectMappings)
        serviceInfo?.registerNamespace(namespace, config.objectMappings)

        with(RecordContext(config.images, config.recordType)) {
            bindActiveSubjects(namespace, { supplier(namespace.request(it)) }) { path, value ->
                createMessage(path, value)
            }
        }
    }

    fun bindFetchedActiveJson(
        configure: ConfigBlock<ActiveConfig.Json>,
        namespace: AntPatternNamespace,
        supplier: suspend (Request) -> Fetched<Any>,
    ) {
        val config = with(configure) { ActiveConfig.Json().apply { invoke() } }
        with(JsonContext(dataSource)) {
            bindFetchedActive(
                "fetched JSON",
                namespace,
                config,
                config.fetchTimeout,
                supplier,
            ) { path, value ->
                createImage(path, value)
            }
        }
    }

    fun bindFetchedActiveRecord(
        configure: ConfigBlock<ActiveConfig.Record>,
        namespace: AntPatternNamespace,
        supplier: suspend (Request) -> Fetched<Map<String, String>>,
    ) {
        val config = with(configure) { ActiveConfig.Record().apply { invoke() } }
        with(RecordContext(images = true, config.recordType)) {
            bindFetchedActive(
                "fetched record",
                namespace,
                config,
                config.fetchTimeout,
                supplier,
            ) { path, value ->
                createMessage(path, value)
            }
        }
    }

    private fun <T : Any> bindFetchedActive(
        description: String,
        namespace: AntPatternNamespace,
        config: ActiveConfig,
        fetchTimeout: Duration,
        supplier: suspend (Request) -> Fetched<T>,
        createImage: MessageFactory.(path: String, value: T) -> Message,
    ) {
        val namespace = namespace.withUsernameDecoding(config.objectMappings)
        logBind(description, namespace, config.objectMappings)
        serviceInfo?.registerNamespace(namespace, config.objectMappings)
        dataSource.createActivePublisher(
            namespace,
            FetchedDataProvider(
                dataSource,
                fetchTimeout,
                { supplier(namespace.request(it)) },
                createImage,
            ),
        )
    }

    fun bindActiveContainerJson(
        configure: ConfigBlock<ActiveContainerConfig.Json>,
        namespace: AntPatternNamespace,
        supplier: (Request) -> Flow<ContainerEvent<Any>>,
    ) {
        val config = with(configure) { ActiveContainerConfig.Json().apply { invoke() } }
        val namespace = namespace.withUsernameDecoding(config.objectMappings)
        with(JsonContext(dataSource)) {
            bindContainers(
                namespace,
                config,
                { supplier(namespace.request(it)) },
            ) { path, value ->
                createMessage(path, value)
            }
        }
    }

    fun bindActiveContainerRecord(
        configure: ConfigBlock<ActiveContainerConfig.Record>,
        namespace: AntPatternNamespace,
        supplier: (Request) -> Flow<ContainerEvent<Map<String, String>>>,
    ) {
        val config = with(configure) { ActiveContainerConfig.Record().apply { invoke() } }
        val namespace = namespace.withUsernameDecoding(config.objectMappings)
        with(RecordContext(config.rowImages, config.rowRecordType)) {
            bindContainers(
                namespace,
                config,
                { supplier(namespace.request(it)) },
            ) { path, value ->
                createMessage(path, value)
            }
        }
    }

    fun bindFetchedActiveContainerJson(
        configure: ConfigBlock<ActiveContainerConfig.Json>,
        namespace: AntPatternNamespace,
        supplier: suspend (Request) -> FetchedContainer<Any>,
    ) {
        val config = with(configure) { ActiveContainerConfig.Json().apply { invoke() } }
        val namespace = namespace.withUsernameDecoding(config.objectMappings)
        with(JsonContext(dataSource)) {
            bindFetchedContainers(namespace, config, supplier) { path, value ->
                createImage(path, value)
            }
        }
    }

    fun bindFetchedActiveContainerRecord(
        configure: ConfigBlock<ActiveContainerConfig.Record>,
        namespace: AntPatternNamespace,
        supplier: suspend (Request) -> FetchedContainer<Map<String, String>>,
    ) {
        val config = with(configure) { ActiveContainerConfig.Record().apply { invoke() } }
        val namespace = namespace.withUsernameDecoding(config.objectMappings)
        with(RecordContext(images = true, config.rowRecordType)) {
            bindFetchedContainers(namespace, config, supplier) { path, value ->
                createMessage(path, value)
            }
        }
    }

    private fun <T : Any> bindFetchedContainers(
        namespace: AntPatternNamespace,
        config: ActiveContainerConfig,
        supplier: suspend (Request) -> FetchedContainer<T>,
        createImage: MessageFactory.(path: String, value: T) -> Message,
    ) {
        val rowNamespace = registerContainer("fetched container", namespace, config)
        val containers =
            FetchedContainers(
                dataSource,
                config,
                { supplier(namespace.request(it)) },
                createImage,
            )
        dataSource.createActivePublisher(rowNamespace, containers.rowProvider)
        dataSource.createCachingPublisher(namespace, containers.containerProvider)
    }

    /** Registers a Container and its Rows with the service. Returns the namespace of the Rows. */
    private fun registerContainer(
        what: String,
        namespace: AntPatternNamespace,
        config: ActiveContainerConfig,
    ): AntPatternNamespace {
        val rowNamespace =
            AntPatternNamespace("${namespace.pattern}${config.rowPathSuffix}/{itemId}")
        logBind(what, namespace, config.objectMappings)
        logBind("container row", rowNamespace)

        serviceInfo?.registerNamespace(namespace, config.objectMappings)
        serviceInfo?.registerNamespace(rowNamespace, emptyMap())
        return rowNamespace
    }

    fun bindChannelRecord(
        configure: ConfigBlock<ChannelConfig.Record>,
        namespace: AntPatternNamespace,
        supplier: (ChannelRequest<Flow<Map<String, String>>>) -> Flow<Map<String, String>>,
    ) {
        val config = with(configure) { ChannelConfig.Record().apply { invoke() } }
        val namespace = namespace.withUsernameDecoding(config.objectMappings)
        logBind("record channel", namespace, config.objectMappings)
        serviceInfo?.registerNamespace(namespace, config.objectMappings)

        val type = config.channelType

        val bindFunction =
            if (config.recordType == RecordType.GENERIC) dataSource::addGenericChannelListener
            else dataSource::addChannelListener

        with(RecordContext(config.images, config.recordType)) {
            bindFunction(
                namespace,
                object : ChannelListener {
                    private val openChannels = mutableSetOf<String>()
                    private val channelInfos =
                        ConcurrentHashMap<String, ChannelInfo<Map<String, String>>>()

                    override fun onChannelOpen(
                        channel: com.caplin.datasource.channel.Channel,
                    ): Boolean =
                        openChannels.add(channel.subject).also { opened ->
                            if (opened) logger.info { "Opening channel for ${channel.subject}" }
                            if (type == ChannelType.BIDIRECTIONAL_STREAM) getOrInitChannel(channel)
                        }

                    override fun onChannelClose(channel: com.caplin.datasource.channel.Channel) {
                        logger.info { "Closing channel for ${channel.subject}" }
                        openChannels.remove(channel.subject)
                        channelInfos.remove(channel.subject)?.cancel()
                    }

                    override fun onMessageReceived(
                        channel: com.caplin.datasource.channel.Channel,
                        message: RecordMessage,
                    ) {
                        val channelInfo = getOrInitChannel(channel)
                        channelInfo.fromClientChannel.trySendBlocking(
                            message.fields.associateBy({ it.name }) { it.value },
                        )
                    }

                    @IgnorableReturnValue
                    private fun getOrInitChannel(
                        channel: com.caplin.datasource.channel.Channel,
                    ): ChannelInfo<Map<String, String>> {
                        var channelInfo = channelInfos[channel.subject]

                        if (channelInfo != null && type == ChannelType.UNIDIRECTIONAL_STREAM) {
                            logger.warn {
                                "Cancelling previous stream request on ${channel.subject}"
                            }
                            channelInfo.cancel()
                            channelInfo = null
                        }

                        if (channelInfo == null) {
                            val fromClientChannel =
                                Channel<Map<String, String>>(
                                    when (type) {
                                        ChannelType.BIDIRECTIONAL_STREAM -> Channel.BUFFERED
                                        ChannelType.UNIDIRECTIONAL_STREAM -> 1
                                    },
                                )

                            val sendToClientJob =
                                supplier(
                                        ChannelRequest(
                                            namespace.extractPathParameters(channel.subject),
                                            namespace.extractPathVariables(channel.subject),
                                            namespace.extractQueryParameters(channel.subject),
                                            fromClientChannel.consumeAsFlow(),
                                        ),
                                    )
                                    .onEach { value ->
                                        channel.sendMessage(channel.createMessage(value))
                                    }
                                    .onCompletion { throwable ->
                                        // Server flow completed, i.e. Server closed channel
                                        fromClientChannel.close()
                                        if (throwable == null)
                                            channel.sendSubjectError(
                                                channel.subject,
                                                SubjectError.NotFound,
                                            )
                                    }
                                    .catch { throwable ->
                                        logger.warn(throwable) {
                                            "Unhandled exception in ${channel.subject}"
                                        }
                                        channel.sendSubjectError(
                                            channel.subject,
                                            SubjectError.NotFound,
                                        )
                                    }
                                    .launchIn(dataSource)

                            channelInfo = ChannelInfo(sendToClientJob, fromClientChannel)
                            channelInfos[channel.subject] = channelInfo
                        }
                        return channelInfo
                    }
                },
            )
        }
    }

    fun <R : Any> bindChannelJson(
        configure: ConfigBlock<ChannelConfig.Json>,
        namespace: AntPatternNamespace,
        receiveType: Class<R>,
        supplier: (ChannelRequest<Flow<R>>) -> Flow<Any>,
    ) {
        val config = with(configure) { ChannelConfig.Json().apply { invoke() } }
        val namespace = namespace.withUsernameDecoding(config.objectMappings)
        logBind("JSON channel", namespace, config.objectMappings)
        serviceInfo?.registerNamespace(namespace, config.objectMappings)

        val type = config.channelType
        with(JsonContext(dataSource)) {
            dataSource.addJsonChannelListener(
                namespace,
                object : JsonChannelListener {
                    private val openChannels = mutableSetOf<String>()
                    private val channelInfos = ConcurrentHashMap<String, ChannelInfo<R>>()

                    override fun onChannelOpen(channel: JsonChannel): Boolean =
                        openChannels.add(channel.subject).also { opened ->
                            if (opened) logger.info { "Opening channel for ${channel.subject}" }
                            if (type == ChannelType.BIDIRECTIONAL_STREAM) getOrInitChannel(channel)
                        }

                    override fun onChannelClose(channel: JsonChannel) {
                        logger.info { "Closing channel for ${channel.subject}" }
                        openChannels.remove(channel.subject)
                        channelInfos.remove(channel.subject)?.cancel()
                    }

                    override fun onMessageReceived(
                        channel: JsonChannel,
                        message: JsonChannelMessage,
                    ) {
                        val channelInfo = getOrInitChannel(channel)
                        channelInfo.fromClientChannel.trySendBlocking(message.decode(receiveType))
                    }

                    @IgnorableReturnValue
                    private fun getOrInitChannel(channel: JsonChannel): ChannelInfo<R> {
                        var channelInfo = channelInfos[channel.subject]

                        if (channelInfo != null && type == ChannelType.UNIDIRECTIONAL_STREAM) {
                            logger.warn {
                                "Cancelling previous stream request on ${channel.subject}"
                            }
                            channelInfo.cancel()
                            channelInfo = null
                        }

                        if (channelInfo == null) {
                            val fromClientChannel =
                                Channel<R>(
                                    when (type) {
                                        ChannelType.BIDIRECTIONAL_STREAM -> Channel.BUFFERED
                                        ChannelType.UNIDIRECTIONAL_STREAM -> 1
                                    },
                                )

                            val sendToClientJob =
                                supplier(
                                        ChannelRequest(
                                            namespace.extractPathParameters(channel.subject),
                                            namespace.extractPathVariables(channel.subject),
                                            namespace.extractQueryParameters(channel.subject),
                                            fromClientChannel.consumeAsFlow(),
                                        ),
                                    )
                                    .onEach { value -> channel.send(toJsonValue(value)) }
                                    .onCompletion { throwable ->
                                        // Server flow completed, i.e. Server closed channel
                                        fromClientChannel.close()
                                        if (throwable == null)
                                            channel.sendSubjectError(
                                                channel.subject,
                                                SubjectError.NotFound,
                                            )
                                    }
                                    .catch { throwable ->
                                        logger.warn(throwable) {
                                            "Unhandled exception in ${channel.subject}"
                                        }
                                        channel.sendSubjectError(
                                            channel.subject,
                                            SubjectError.NotFound,
                                        )
                                    }
                                    .launchIn(dataSource)

                            channelInfo = ChannelInfo(sendToClientJob, fromClientChannel)
                            channelInfos[channel.subject] = channelInfo
                        }
                        return channelInfo
                    }
                },
            )
        }
    }

    fun bindBroadcastMapping(
        configure: ConfigBlock<BroadcastConfig.Mapping>,
        namespace: AntPatternNamespace,
        flow: Flow<BroadcastEvent<Subject>>,
    ) {
        val config = with(configure) { BroadcastConfig.Mapping().apply { invoke() } }
        logBind("broadcast mapping", namespace)
        serviceInfo?.registerNamespace(namespace, emptyMap())

        dataSource.launch {
            val upstreamChannel = flow.produceIn(this)

            val newPeerChannel: ReceiveChannel<Peer>?
            val cachedEvents: MutableMap<String, MappingMessage>?
            if (config.cache) {
                newPeerChannel = produce {
                    val connectionListener = ConnectionListener { peerStatusEvent ->
                        if (peerStatusEvent.peerStatus == PeerStatus.UP)
                            trySendBlocking(peerStatusEvent.peer)
                    }
                    dataSource.addConnectionListener(connectionListener)

                    awaitClose { dataSource.removeConnectionListener(connectionListener) }
                }
                cachedEvents = mutableMapOf()
            } else {
                newPeerChannel = null
                cachedEvents = null
            }

            val publisher = dataSource.createBroadcastPublisher(namespace)

            whileSelect {
                upstreamChannel.onReceiveCatching { result ->
                    result
                        .onSuccess {
                            val message =
                                publisher.messageFactory.createMappingMessage(
                                    it.path,
                                    it.value.path,
                                )
                            cachedEvents?.put(it.path, message)

                            publisher.publishMappingMessage(message)
                        }
                        .isSuccess
                }
                newPeerChannel?.onReceive { peer ->
                    cachedEvents!!.values.forEach { message ->
                        publisher.publishToPeer(peer, message)
                    }
                    true
                }
            }

            newPeerChannel?.cancel()
        }
    }

    fun bindBroadcastRecord(
        configure: ConfigBlock<BroadcastConfig.Record>,
        namespace: AntPatternNamespace,
        flow: Flow<BroadcastEvent<Map<String, String>>>,
    ) {
        val config = with(configure) { BroadcastConfig.Record().apply { invoke() } }
        logBind("broadcast record", namespace)
        serviceInfo?.registerNamespace(namespace, emptyMap())

        with(RecordContext(true, config.recordType)) {
            dataSource.launch {
                val upstreamChannel = flow.produceIn(this)

                val newPeerChannel: ReceiveChannel<Peer>?
                val cachedEvents: MutableMap<String, Message>?
                if (config.cache) {
                    newPeerChannel = produce {
                        val connectionListener = ConnectionListener { peerStatusEvent ->
                            if (peerStatusEvent.peerStatus == PeerStatus.UP)
                                trySendBlocking(peerStatusEvent.peer)
                        }
                        dataSource.addConnectionListener(connectionListener)

                        awaitClose { dataSource.removeConnectionListener(connectionListener) }
                    }
                    cachedEvents = mutableMapOf()
                } else {
                    newPeerChannel = null
                    cachedEvents = null
                }

                val publisher = dataSource.createBroadcastPublisher(namespace)

                whileSelect {
                    upstreamChannel.onReceiveCatching { result ->
                        result
                            .onSuccess {
                                val message =
                                    publisher.messageFactory.createMessage(it.path, it.value)
                                cachedEvents?.put(it.path, message)

                                // Implementation of this appears to set the image flag and publish
                                // to all peers,
                                // so we don't
                                // need to also call publishToSubscribedPeers, however it means that
                                // we should
                                // always publish
                                // with the image flag set.
                                publisher.publishInitialMessage(message)
                            }
                            .isSuccess
                    }
                    newPeerChannel?.onReceive { peer ->
                        cachedEvents!!.values.forEach { message ->
                            publisher.publishToPeer(peer, message)
                        }
                        true
                    }
                }

                newPeerChannel?.cancel()
            }
        }
    }

    private fun <T : Any> bindContainers(
        containerSubjectPattern: AntPatternNamespace,
        config: ActiveContainerConfig,
        createFlow: (containerPath: String) -> Flow<ContainerEvent<T>>,
        createMessage: CachedMessageFactory.(path: String, value: T) -> Message,
    ) {
        val rowPattern = registerContainer("active container", containerSubjectPattern, config)
        val containers = ConcurrentHashMap<String, Container<T>>()

        dataSource.createCachingPublisher(
            rowPattern,
            object : CachingDataProvider {
                private val subscriptions = ConcurrentHashMap<String, Job>()

                private lateinit var publisher: CachingPublisher

                override fun setPublisher(cachingPublisher: CachingPublisher) {
                    publisher = cachingPublisher
                }

                override fun onRequest(path: String): Unit =
                    with(publisher) {
                        val containerPath =
                            path
                                .split("/")
                                .dropLast(1)
                                .joinToString("/")
                                .removeSuffix(config.rowPathSuffix)

                        val container = containers[containerPath]
                        val job =
                            if (container == null) {
                                logger.warn { "Container $containerPath does not exist" }
                                publishNotFound(path)
                                null
                            } else {

                                // We don't want to spam Liberator if the upstream completes or
                                // errors -
                                // we just send "NotFound" for
                                // the container and don't send anything for the records.
                                // When the container removes a record, we also do not send anything
                                // on
                                // the record, as we assume
                                // that the removeElement is enough.
                                container
                                    .getRowFlow(path)
                                    .map { value ->
                                        cachedMessageFactory.createMessage(path, value)
                                    }
                                    .onCompletion { throwable ->
                                        if (throwable == null) {
                                            logger.warn { "Row $path does not exist" }
                                            publishNotFound(path)
                                        }
                                    }
                                    .onEach { message -> publish(message) }
                                    .launchIn(container.scope)
                            }

                        // Register the entry before the completion handler: invokeOnCompletion
                        // fires
                        // immediately for an already-completed job, so registering first would
                        // remove
                        // nothing and then leave a dead job in the map.
                        job?.also { subscriptions[path] = it }
                            ?.apply { invokeOnCompletion { subscriptions.remove(path) } }
                    }

                override fun onDiscard(path: String) {
                    subscriptions.remove(path)?.cancel()
                }
            },
        )

        dataSource.createCachingPublisher(
            containerSubjectPattern,
            object : CachingDataProvider {

                private val subscriptions = ConcurrentHashMap<String, Job>()

                private lateinit var publisher: CachingPublisher

                override fun setPublisher(cachingPublisher: CachingPublisher) {
                    publisher = cachingPublisher
                }

                override fun onRequest(path: String): Unit =
                    with(publisher) {
                        dataSource
                            .launch {
                                val container =
                                    Container(
                                        containerPath = path,
                                        config = config,
                                        supplier = createFlow,
                                        scope = this,
                                    )
                                containers[path] = container
                                try {
                                    container.containerEventsFlow
                                        .onCompletion { throwable ->
                                            if (throwable == null) publishNotFound(path)
                                        }
                                        .catch { throwable ->
                                            publishNotFound(path)
                                            logger.warn(throwable) {
                                                "Unhandled exception in $path"
                                            }
                                        }
                                        .collect { containerEvents ->
                                            publishContainerEvents(
                                                path,
                                                containerEvents,
                                                config.insertAt,
                                            )
                                        }
                                } finally {
                                    containers.remove(path)
                                }
                                cancel()
                            }
                            .also { job -> subscriptions[path] = job }
                            .apply { invokeOnCompletion { subscriptions.remove(path) } }
                    }

                override fun onDiscard(path: String) {
                    subscriptions.remove(path)?.cancel()
                }
            },
        )
    }

    private fun <T : Any> bindActiveSubjects(
        namespace: AntPatternNamespace,
        createFlow: (path: String) -> Flow<T>,
        createMessage: CachedMessageFactory.(path: String, value: T) -> Message,
    ) {
        dataSource.createCachingPublisher(
            namespace,
            object : CachingDataProvider {

                private val subscriptions = ConcurrentHashMap<String, Job>()

                private lateinit var publisher: CachingPublisher

                override fun setPublisher(cachingPublisher: CachingPublisher) {
                    publisher = cachingPublisher
                }

                override fun onRequest(path: String) {
                    check(!subscriptions.containsKey(path)) {
                        "Multiple subscriptions to the same subject ($path)"
                    }
                    flow { emitAll(createFlow(path)) }
                        .map { t -> publisher.cachedMessageFactory.createMessage(path, t) }
                        .onEach { message -> publisher.publish(message) }
                        .onCompletion { throwable ->
                            if (throwable == null) publisher.publishNotFound(path)
                        }
                        .catch { throwable ->
                            logger.warn(throwable) { "Unhandled exception in $path" }
                            publisher.publishNotFound(path)
                        }
                        .launchIn(dataSource)
                        .also { job -> subscriptions[path] = job }
                        .apply { invokeOnCompletion { subscriptions.remove(path) } }
                }

                override fun onDiscard(path: String) {
                    subscriptions.remove(path)?.cancel()
                }
            },
        )
    }

    private fun Publisher.publishNotFound(path: String) {
        publishSubjectErrorEvent(
            messageFactory.createSubjectErrorEvent(path, SubjectError.NotFound),
        )
    }

    private fun logBind(
        what: String,
        namespace: AntPatternNamespace,
        objectMappings: Map<String, String>? = null,
    ) {
        logger.info {
            buildString {
                append(
                    "Binding $what to namespace '${namespace.pattern}' " +
                        "(posix '${namespace.posixExtendedPattern}')",
                )
                serviceInfo?.let { info ->
                    append(" on service '${info.serviceConfig.name}'")
                    objectMappings
                        ?.takeIf(Map<String, String>::isNotEmpty)
                        ?.let(namespace::getObjectMap)
                        ?.let { append(", object map '${it.fromPattern}' -> '${it.toPattern}'") }
                }
            }
        }
    }

    private fun ServiceInfo.registerNamespace(
        antPatternNamespace: AntPatternNamespace,
        mappings: Map<String, String>?,
    ) {
        mappings?.takeIf(Map<String, String>::isNotEmpty)?.let {
            objectMaps += antPatternNamespace.getObjectMap(mappings)
        }
        service.addIncludeNamespace(antPatternNamespace)
    }

    private fun ServiceInfo.finalise(dataSource: DataSource) {
        // Liberator applies the first object map that matches, and a map's wildcards span `/`, so
        // `/A/%1/%2` would take `/A/B/x/y` from `/A/B/%1/%2`: the map with more of its pattern
        // written
        // out goes first. Ties keep the order they were bound in.
        objectMaps
            .sortedByDescending { it.fromPattern.replace(WILDCARD, "").length }
            .forEach { (fromPattern, toPattern) -> service.addObjectMap(fromPattern, toPattern) }

        (serviceConfig.remoteLabelPattern
                ?: dataSource.configuration.getStringValue(DATASRC_LOCAL_LABEL))
            ?.let(service::setRemoteLabelPattern)

        serviceConfig.discardTimeout?.let(service::setDiscardTimeout)
        serviceConfig.throttleTime?.let(service::setThrottleTime)
        serviceConfig.requiredState?.let(service::setRequiredState)
        serviceConfig.ifLabelPatterns?.forEach(service::addIfLabelPattern)
        service.setType(CONTRIB)

        dataSource.createService(service)
        logger.info {
            "Created service '${serviceConfig.name}' " +
                "(remoteLabelPattern=${serviceConfig.remoteLabelPattern}, " +
                "discardTimeout=${serviceConfig.discardTimeout}, " +
                "throttleTime=${serviceConfig.throttleTime}, " +
                "requiredState=${serviceConfig.requiredState}, " +
                "ifLabelPatterns=${serviceConfig.ifLabelPatterns}, type=$CONTRIB)"
        }
    }
}
