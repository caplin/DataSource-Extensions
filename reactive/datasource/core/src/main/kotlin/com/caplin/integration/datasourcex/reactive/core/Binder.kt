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
import com.caplin.integration.datasourcex.reactive.api.ContainerConfig
import com.caplin.integration.datasourcex.reactive.api.ContainerEvent
import com.caplin.integration.datasourcex.reactive.api.Fetched
import com.caplin.integration.datasourcex.reactive.api.FetchedConfig
import com.caplin.integration.datasourcex.reactive.api.FetchedContainer
import com.caplin.integration.datasourcex.reactive.api.FetchedContainerConfig
import com.caplin.integration.datasourcex.reactive.api.RecordType
import com.caplin.integration.datasourcex.reactive.api.Request
import com.caplin.integration.datasourcex.reactive.api.ServiceConfig
import com.caplin.integration.datasourcex.reactive.api.SubjectConfig
import com.caplin.integration.datasourcex.util.AntPatternNamespace
import com.caplin.integration.datasourcex.util.AntPatternNamespace.Companion.addIncludeNamespace
import com.caplin.integration.datasourcex.util.AntPatternNamespace.ObjectMap
import com.caplin.integration.datasourcex.util.LogField
import com.caplin.integration.datasourcex.util.ObjectMappingToken
import com.caplin.integration.datasourcex.util.PathAndQuery
import com.caplin.integration.datasourcex.util.Subject
import com.caplin.integration.datasourcex.util.Subject.Companion.path
import io.github.oshai.kotlinlogging.KotlinLogging
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.locks.ReentrantLock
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
private constructor(
    val dataSource: ScopedDataSource,
    private val decodeUsernameObjectMappings: Boolean,
    private val serviceInfo: ServiceInfo?,
) {

    constructor(
        dataSource: ScopedDataSource,
        decodeUsernameObjectMappings: Boolean = false,
    ) : this(dataSource, decodeUsernameObjectMappings, null)

    private companion object {
        private val logger = KotlinLogging.logger {}
        private val WILDCARD = "%[0-9]+".toRegex()
    }

    /**
     * Returns a copy of this namespace that does not decode the path variables that Liberator fills
     * with a username, unless [decodeUsernameObjectMappings] is `true`.
     */
    private fun AntPatternNamespace.withUsernameDecoding(
        config: SubjectConfig,
    ): AntPatternNamespace {
        val usernames = config.objectMappings.orEmpty().filterValues(ObjectMappingToken::isUsername)
        return if (decodeUsernameObjectMappings || usernames.isEmpty()) this
        else copy(rawPathVariables = rawPathVariables + usernames.keys)
    }

    /** Decomposes [path] into a [Request] using this namespace's extraction rules. */
    private fun AntPatternNamespace.request(path: PathAndQuery): Request =
        Request(
            extractPathParameters(path.path),
            extractPathVariables(path.path),
            extractQueryParameters(path),
            path,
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
        block(Binder(dataSource, decodeUsernameObjectMappings, serviceInfo))
        serviceInfo.finalise(dataSource)
    }

    fun bindActiveMapping(
        configure: ConfigBlock<ActiveConfig.Mapping>,
        namespace: AntPatternNamespace,
        supplier: suspend (Request) -> Flow<Subject>,
    ) {
        val config = with(configure) { ActiveConfig.Mapping().apply { invoke() } }
        val namespace = namespace.withUsernameDecoding(config)
        logBind("active mapping", namespace, config.objectMappings)
        serviceInfo?.registerNamespace(namespace, config.objectMappings)
        serviceInfo?.registerQueries(namespace, config.objectMappings)
        config.refinerPrefix?.let { bindRefinerMapping(it, namespace, config.objectMappings) }

        dataSource.createActivePublisher(
            namespace,
            object : DataProvider {

                private val subscriptions = ConcurrentHashMap<PathAndQuery, MappingInfo>()

                private lateinit var publisher: Publisher

                override fun setPublisher(publisher: Publisher) {
                    this.publisher = publisher
                }

                override fun onRequest(request: RequestEvent) {
                    if (publisher.mapToSortedQuery(PathAndQuery(request.subject))) return

                    fun publishMapping(value: Subject) {
                        publisher.publishMappingMessage(
                            publisher.messageFactory.createMappingMessage(
                                request.subject,
                                value.path.value,
                            ),
                        )
                    }

                    subscriptions
                        .computeIfAbsent(PathAndQuery(request.subject)) { path ->
                            val state =
                                flowWithPath(path) { supplier(namespace.request(path)) }
                                    .catch { throwable ->
                                        logger.atWarn {
                                            message = "Unhandled exception in $path"
                                            cause = throwable
                                            payload = mapOf(LogField.PATH to path.toString())
                                        }
                                        subscriptions.remove(path)
                                        publisher.publishError(path, throwable)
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
                    subscriptions.remove(PathAndQuery(discard.subject))?.job?.cancel()
                }
            },
        )
    }

    fun bindActiveJson(
        configure: ConfigBlock<ActiveConfig.Json>,
        namespace: AntPatternNamespace,
        supplier: suspend (Request) -> Flow<Any>,
    ) {
        val config = with(configure) { ActiveConfig.Json().apply { invoke() } }
        val namespace = namespace.withUsernameDecoding(config)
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
        supplier: suspend (Request) -> Flow<Map<String, String>>,
    ) {
        val config = with(configure) { ActiveConfig.Record().apply { invoke() } }
        val namespace = namespace.withUsernameDecoding(config)
        logBind("active record", namespace, config.objectMappings)
        serviceInfo?.registerNamespace(namespace, config.objectMappings)

        with(RecordContext(config.images, config.recordType)) {
            bindActiveSubjects(namespace, { supplier(namespace.request(it)) }) { path, value ->
                createMessage(path, value)
            }
        }
    }

    fun bindFetchedActiveJson(
        configure: ConfigBlock<FetchedConfig.Json>,
        namespace: AntPatternNamespace,
        supplier: suspend (Request) -> Fetched<Any>,
    ) {
        val config = with(configure) { FetchedConfig.Json().apply { invoke() } }
        with(JsonContext(dataSource)) {
            bindFetchedActive(
                "fetched JSON",
                namespace,
                config,
                supplier,
            ) { path, value ->
                createImage(path, value)
            }
        }
    }

    fun bindFetchedActiveRecord(
        configure: ConfigBlock<FetchedConfig.Record>,
        namespace: AntPatternNamespace,
        supplier: suspend (Request) -> Fetched<Map<String, String>>,
    ) {
        val config = with(configure) { FetchedConfig.Record().apply { invoke() } }
        with(RecordContext(images = true, config.recordType)) {
            bindFetchedActive(
                "fetched record",
                namespace,
                config,
                supplier,
            ) { path, value ->
                createMessage(path, value)
            }
        }
    }

    private fun <T : Any> bindFetchedActive(
        description: String,
        namespace: AntPatternNamespace,
        config: FetchedConfig,
        supplier: suspend (Request) -> Fetched<T>,
        createImage: MessageFactory.(path: PathAndQuery, value: T) -> Message,
    ) {
        val namespace = namespace.withUsernameDecoding(config)
        logBind(description, namespace, config.objectMappings)
        serviceInfo?.registerNamespace(namespace, config.objectMappings)
        // This publisher reports the discard of each peer. ActivePublisher reports only the last.
        dataSource.createCompatibilityPublisher(
            namespace,
            FetchedDataProvider(
                dataSource,
                { supplier(namespace.request(it)) },
                createImage,
            ),
        )
    }

    fun bindActiveContainerJson(
        configure: ConfigBlock<ActiveContainerConfig.Json>,
        namespace: AntPatternNamespace,
        supplier: suspend (Request) -> Flow<ContainerEvent<Any>>,
    ) {
        val config = with(configure) { ActiveContainerConfig.Json().apply { invoke() } }
        val namespace = namespace.withUsernameDecoding(config)
        with(JsonContext(dataSource)) {
            bindContainers(
                namespace,
                config,
                { supplier(namespace.request(it.pathAndQuery)) },
                ::readerOf,
            ) { path, value ->
                createMessage(path, value)
            }
        }
    }

    fun bindActiveContainerRecord(
        configure: ConfigBlock<ActiveContainerConfig.Record>,
        namespace: AntPatternNamespace,
        supplier: suspend (Request) -> Flow<ContainerEvent<Map<String, String>>>,
    ) {
        val config = with(configure) { ActiveContainerConfig.Record().apply { invoke() } }
        val namespace = namespace.withUsernameDecoding(config)
        with(RecordContext(config.rowImages, config.rowRecordType)) {
            bindContainers(
                namespace,
                config,
                { supplier(namespace.request(it.pathAndQuery)) },
                ::recordReader,
            ) { path, value ->
                createMessage(path, value)
            }
        }
    }

    fun bindFetchedActiveContainerJson(
        configure: ConfigBlock<FetchedContainerConfig.Json>,
        namespace: AntPatternNamespace,
        supplier: suspend (Request) -> FetchedContainer<Any>,
    ) {
        val config = with(configure) { FetchedContainerConfig.Json().apply { invoke() } }
        val namespace = namespace.withUsernameDecoding(config)
        with(JsonContext(dataSource)) {
            bindFetchedContainers(namespace, config, supplier, ::readerOf) { path, value ->
                createImage(path, value)
            }
        }
    }

    fun bindFetchedActiveContainerRecord(
        configure: ConfigBlock<FetchedContainerConfig.Record>,
        namespace: AntPatternNamespace,
        supplier: suspend (Request) -> FetchedContainer<Map<String, String>>,
    ) {
        val config = with(configure) { FetchedContainerConfig.Record().apply { invoke() } }
        val namespace = namespace.withUsernameDecoding(config)
        with(RecordContext(images = true, config.rowRecordType)) {
            bindFetchedContainers(namespace, config, supplier, ::recordReader) { path, value ->
                createMessage(path, value)
            }
        }
    }

    private fun <T : Any> bindFetchedContainers(
        namespace: AntPatternNamespace,
        config: FetchedContainerConfig,
        supplier: suspend (Request) -> FetchedContainer<T>,
        readerOf: (T) -> FieldReader,
        createImage: MessageFactory.(path: PathAndQuery, value: T) -> Message,
    ) {
        val rowNamespace = registerContainer("fetched container", namespace, config)
        val containers =
            FetchedContainers(
                dataSource,
                config,
                { supplier(namespace.request(it.pathAndQuery)) },
                readerOf,
                createImage,
            )
        dataSource.createCompatibilityPublisher(rowNamespace, containers.rowProvider)
        dataSource.createCompatibilityPublisher(namespace, containers.structureProvider)
    }

    /** Registers a Container and its Rows with the service. Returns the namespace of the Rows. */
    private fun registerContainer(
        what: String,
        namespace: AntPatternNamespace,
        config: ContainerConfig,
    ): AntPatternNamespace {
        val rowNamespace =
            AntPatternNamespace("${namespace.pattern}${config.rowPathSuffix}/{itemId}")
        logBind(what, namespace, config.objectMappings)
        logBind("container row", rowNamespace)

        serviceInfo?.registerNamespace(namespace, config.objectMappings)
        serviceInfo?.registerNamespace(rowNamespace, emptyMap())
        config.refinement?.let { refinement ->
            serviceInfo?.registerQueries(namespace, config.objectMappings)
            serviceInfo?.registerQueries(rowNamespace, emptyMap())
            refinement.refinerPrefix?.let {
                bindRefinerMapping(it, namespace, config.objectMappings)
            }
        }
        return rowNamespace
    }

    private fun bindRefinerMapping(
        prefix: String,
        container: AntPatternNamespace,
        objectMappings: Map<String, ObjectMappingToken>?,
    ) {
        val namespace = AntPatternNamespace("$prefix${container.pattern}")
        logBind("mapping of the Refiner", namespace, objectMappings)
        serviceInfo?.registerNamespace(namespace, objectMappings)
        serviceInfo?.registerQueries(namespace, objectMappings)
        dataSource.createActivePublisher(namespace, RefinerMapping(prefix))
    }

    fun bindChannelRecord(
        configure: ConfigBlock<ChannelConfig.Record>,
        namespace: AntPatternNamespace,
        supplier: suspend (ChannelRequest<Flow<Map<String, String>>>) -> Flow<Map<String, String>>,
    ) {
        val config = with(configure) { ChannelConfig.Record().apply { invoke() } }
        val namespace = namespace.withUsernameDecoding(config)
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
                            if (opened)
                                logger.atInfo {
                                    message = "Opening channel for ${channel.subject}"
                                    payload = mapOf(LogField.PATH to channel.subject)
                                }
                            if (type == ChannelType.BIDIRECTIONAL_STREAM) getOrInitChannel(channel)
                        }

                    override fun onChannelClose(channel: com.caplin.datasource.channel.Channel) {
                        logger.atInfo {
                            message = "Closing channel for ${channel.subject}"
                            payload = mapOf(LogField.PATH to channel.subject)
                        }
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
                            logger.atWarn {
                                message = "Cancelling previous stream request on ${channel.subject}"
                                payload = mapOf(LogField.PATH to channel.subject)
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

                            val sendToClientJob = flow {
                                val path = PathAndQuery(channel.subject)
                                val request =
                                    ChannelRequest(
                                        namespace.extractPathParameters(path.path),
                                        namespace.extractPathVariables(path.path),
                                        namespace.extractQueryParameters(path),
                                        fromClientChannel.consumeAsFlow(),
                                        path,
                                    )
                                emitAll(flowWithPath(path) { supplier(request) })
                            }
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
                                    logger.atWarn {
                                        message = "Unhandled exception in ${channel.subject}"
                                        cause = throwable
                                        payload = mapOf(LogField.PATH to channel.subject)
                                    }
                                    channel.sendSubjectError(
                                        channel.subject,
                                        throwable.toSubjectError(),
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
        supplier: suspend (ChannelRequest<Flow<R>>) -> Flow<Any>,
    ) {
        val config = with(configure) { ChannelConfig.Json().apply { invoke() } }
        val namespace = namespace.withUsernameDecoding(config)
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
                            if (opened)
                                logger.atInfo {
                                    message = "Opening channel for ${channel.subject}"
                                    payload = mapOf(LogField.PATH to channel.subject)
                                }
                            if (type == ChannelType.BIDIRECTIONAL_STREAM) getOrInitChannel(channel)
                        }

                    override fun onChannelClose(channel: JsonChannel) {
                        logger.atInfo {
                            message = "Closing channel for ${channel.subject}"
                            payload = mapOf(LogField.PATH to channel.subject)
                        }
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
                            logger.atWarn {
                                message = "Cancelling previous stream request on ${channel.subject}"
                                payload = mapOf(LogField.PATH to channel.subject)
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

                            val sendToClientJob = flow {
                                val path = PathAndQuery(channel.subject)
                                val request =
                                    ChannelRequest(
                                        namespace.extractPathParameters(path.path),
                                        namespace.extractPathVariables(path.path),
                                        namespace.extractQueryParameters(path),
                                        fromClientChannel.consumeAsFlow(),
                                        path,
                                    )
                                emitAll(flowWithPath(path) { supplier(request) })
                            }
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
                                    logger.atWarn {
                                        message = "Unhandled exception in ${channel.subject}"
                                        cause = throwable
                                        payload = mapOf(LogField.PATH to channel.subject)
                                    }
                                    channel.sendSubjectError(
                                        channel.subject,
                                        throwable.toSubjectError(),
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
            val cachedEvents: MutableMap<PathAndQuery, MappingMessage>?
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
                                    it.path.value,
                                    it.value.path.value,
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
                val cachedEvents: MutableMap<PathAndQuery, Message>?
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
                                // to all peers, so we don't need to also call
                                // publishToSubscribedPeers, however it means that we should always
                                // publish with the image flag set.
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
        createFlow: suspend (containerPath: ContainerPath) -> Flow<ContainerEvent<T>>,
        readerOf: (T) -> FieldReader,
        createMessage: CachedMessageFactory.(path: PathAndQuery, value: T) -> Message,
    ) {
        val rowPattern = registerContainer("active container", containerSubjectPattern, config)
        val containers = Containers(dataSource, config, createFlow, readerOf)

        dataSource.createCachingPublisher(
            rowPattern,
            object : CachingDataProvider {
                private val subscriptions = ConcurrentHashMap<RowPath, Job>()

                private lateinit var publisher: CachingPublisher

                override fun setPublisher(cachingPublisher: CachingPublisher) {
                    publisher = cachingPublisher
                }

                override fun onRequest(subject: String): Unit =
                    with(publisher) {
                        val path = RowPath(PathAndQuery(subject))
                        if (mapToSortedQuery(path.pathAndQuery)) return
                        val containerPath = path.containerPath(config.rowPathSuffix)

                        val container = containers[containerPath]
                        val job =
                            if (container == null) {
                                logger.atWarn {
                                    message = "Container $containerPath does not exist"
                                    payload =
                                        mapOf(LogField.CONTAINER_PATH to containerPath.toString())
                                }
                                publishError(path.pathAndQuery)
                                null
                            } else {

                                // We don't want to spam Liberator if the upstream completes or
                                // errors - we just send "NotFound" for the container and don't send
                                // anything for the records. When the container removes a record, we
                                // also do not send anything on the record, as we assume that the
                                // removeElement is enough.
                                container
                                    .getRowFlow(path)
                                    .map { value ->
                                        cachedMessageFactory.createMessage(path.pathAndQuery, value)
                                    }
                                    .onCompletion { throwable ->
                                        if (throwable == null) {
                                            logger.atWarn {
                                                message = "Row $path does not exist"
                                                payload =
                                                    mapOf(
                                                        LogField.PATH to path.toString(),
                                                        LogField.KEY to path.key,
                                                    )
                                            }
                                            publishError(path.pathAndQuery)
                                        }
                                    }
                                    .onEach { message -> publish(message) }
                                    .launchIn(container.scope)
                            }

                        // Register the entry before the completion handler: invokeOnCompletion
                        // fires immediately for an already-completed job, so registering first
                        // would remove nothing and then leave a dead job in the map.
                        job?.also { subscriptions[path] = it }
                            ?.apply { invokeOnCompletion { subscriptions.remove(path) } }
                    }

                override fun onDiscard(subject: String) {
                    subscriptions.remove(RowPath(PathAndQuery(subject)))?.cancel()
                }
            },
        )

        dataSource.createCompatibilityPublisher(
            containerSubjectPattern,
            StructureDataProvider(dataSource, ReentrantLock(), containers::serve),
        )
    }

    private fun <T : Any> bindActiveSubjects(
        namespace: AntPatternNamespace,
        createFlow: suspend (path: PathAndQuery) -> Flow<T>,
        createMessage: CachedMessageFactory.(path: PathAndQuery, value: T) -> Message,
    ) {
        dataSource.createCachingPublisher(
            namespace,
            object : CachingDataProvider {

                private val subscriptions = ConcurrentHashMap<PathAndQuery, Job>()

                private lateinit var publisher: CachingPublisher

                override fun setPublisher(cachingPublisher: CachingPublisher) {
                    publisher = cachingPublisher
                }

                override fun onRequest(subject: String) {
                    val path = PathAndQuery(subject)
                    if (publisher.mapToSortedQuery(path)) return
                    check(!subscriptions.containsKey(path)) {
                        "Multiple subscriptions to the same subject ($path)"
                    }
                    flowWithPath(path) { createFlow(path) }
                        .map { t -> publisher.cachedMessageFactory.createMessage(path, t) }
                        .onEach { message -> publisher.publish(message) }
                        .onCompletion { throwable ->
                            if (throwable == null) publisher.publishError(path)
                        }
                        .catch { throwable ->
                            logger.atWarn {
                                message = "Unhandled exception in $path"
                                cause = throwable
                                payload = mapOf(LogField.PATH to path.toString())
                            }
                            publisher.publishError(path, throwable)
                        }
                        .launchIn(dataSource)
                        .also { job -> subscriptions[path] = job }
                        .apply { invokeOnCompletion { subscriptions.remove(path) } }
                }

                override fun onDiscard(subject: String) {
                    subscriptions.remove(PathAndQuery(subject))?.cancel()
                }
            },
        )
    }

    /** Publishes the error for [failure], or for the normal end of the source when it is `null`. */
    private fun CachingPublisher.publishError(path: PathAndQuery, failure: Throwable? = null) {
        publishSubjectErrorEvent(
            cachedMessageFactory.createSubjectErrorEvent(path.value, failure.toSubjectError()),
        )
    }

    private fun Publisher.publishError(path: PathAndQuery, failure: Throwable) {
        publishSubjectErrorEvent(
            messageFactory.createSubjectErrorEvent(path.value, failure.toSubjectError()),
        )
    }

    private fun logBind(
        what: String,
        namespace: AntPatternNamespace,
        objectMappings: Map<String, ObjectMappingToken>? = null,
    ) {
        logger.atInfo {
            message = buildString {
                append(
                    "Binding $what to namespace '${namespace.pattern}' " +
                        "(posix '${namespace.posixExtendedPattern}')",
                )
                serviceInfo?.let { info ->
                    append(" on service '${info.serviceConfig.name}'")
                    objectMappings
                        ?.takeIf(Map<String, ObjectMappingToken>::isNotEmpty)
                        ?.let(namespace::getObjectMap)
                        ?.let { append(", object map '${it.fromPattern}' -> '${it.toPattern}'") }
                }
            }
            payload = mapOf(LogField.PATTERN to namespace.pattern, LogField.BINDING to what)
        }
    }

    private fun ServiceInfo.registerNamespace(
        antPatternNamespace: AntPatternNamespace,
        mappings: Map<String, ObjectMappingToken>?,
    ) {
        mappings?.takeIf(Map<String, ObjectMappingToken>::isNotEmpty)?.let {
            objectMaps += antPatternNamespace.getObjectMap(mappings)
        }
        service.addIncludeNamespace(antPatternNamespace)
    }

    private fun ServiceInfo.registerQueries(
        namespace: AntPatternNamespace,
        mappings: Map<String, ObjectMappingToken>?,
    ) {
        mappings?.takeIf(Map<String, ObjectMappingToken>::isNotEmpty)?.let {
            objectMaps += RefinedRouting.objectMap(namespace.getObjectMap(it))
        }
        service.addIncludePattern(RefinedRouting.includePattern(namespace))
    }

    private fun ServiceInfo.finalise(dataSource: DataSource) {
        // Liberator applies the first object map that matches, and a map's wildcards span `/`, so
        // `/A/%1/%2` would take `/A/B/x/y` from `/A/B/%1/%2`: the map with more of its pattern
        // written out goes first. Ties keep the order they were bound in.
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
