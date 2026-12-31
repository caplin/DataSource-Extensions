@file:OptIn(ExperimentalCoroutinesApi::class)

package com.caplin.integration.datasourcex.reactive.kotlin

import com.caplin.datasource.DataSource
import com.caplin.datasource.Peer
import com.caplin.datasource.SubjectError.NotFound
import com.caplin.datasource.SubjectErrorEvent
import com.caplin.datasource.messaging.CachedMessageFactory
import com.caplin.datasource.messaging.MessageFactory
import com.caplin.datasource.messaging.container.ContainerMessage
import com.caplin.datasource.messaging.json.JsonMessage
import com.caplin.datasource.messaging.record.GenericMessage
import com.caplin.datasource.namespace.Namespace
import com.caplin.datasource.publisher.CachingDataProvider
import com.caplin.datasource.publisher.CachingPublisher
import com.caplin.datasource.publisher.CompatibilityPublisher
import com.caplin.datasource.publisher.DataProvider
import com.caplin.integration.datasourcex.reactive.api.ContainerEvent
import com.caplin.integration.datasourcex.reactive.api.ContainerEvent.RowEvent.Remove
import com.caplin.integration.datasourcex.reactive.api.ContainerEvent.RowEvent.Upsert
import com.caplin.integration.datasourcex.reactive.api.DataSourceSettings
import com.caplin.integration.datasourcex.reactive.api.InsertAt.HEAD
import com.caplin.integration.datasourcex.reactive.api.Request
import com.caplin.integration.datasourcex.util.AntPatternNamespace
import com.caplin.integration.datasourcex.util.ObjectMappingToken
import com.caplin.integration.datasourcex.util.Subject.Companion.path
import com.caplin.integration.datasourcex.util.flow.ValueOrCompletion
import com.caplin.integration.datasourcex.util.flow.ValueOrCompletion.Completion
import com.caplin.integration.datasourcex.util.flow.ValueOrCompletion.Value
import com.caplin.integration.datasourcex.util.flow.dematerialize
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.coroutines.backgroundScope
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.equals.shouldBeEqual
import io.kotest.matchers.equals.shouldNotBeEqual
import io.mockk.Runs
import io.mockk.confirmVerified
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import io.mockk.verifyOrder
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap
import kotlin.properties.ReadOnlyProperty
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow

class BindTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        suspend fun <T> MutableSharedFlow<ValueOrCompletion<T>>.emitUpdate(event: T) {
            emit(Value(event))
        }

        val dataProviders = mutableListOf<CachingDataProvider>()

        val dataProviderCaptor: CachingDataProvider by ReadOnlyProperty { _, _ ->
            dataProviders.first()
        }

        val structureProvider = slot<DataProvider>()
        val peer = mockk<Peer>()

        fun requestContainer(subject: String) =
            structureProvider.captured.onRequest(
                mockk {
                    every { this@mockk.subject } returns subject
                    every { this@mockk.peer } returns peer
                },
            )

        fun discardContainer(subject: String) =
            structureProvider.captured.onDiscard(
                mockk {
                    every { this@mockk.subject } returns subject
                    every { this@mockk.peer } returns peer
                },
            )

        val containerMessages = LoadingList<ContainerMessage> { mockk(relaxUnitFun = true) }
        val genericMessages = LoadingList<GenericMessage> { mockk(relaxUnitFun = true) }
        val jsonMessages = LoadingList<JsonMessage> { mockk(relaxUnitFun = true) }
        val subjectErrorEvents = LoadingList<SubjectErrorEvent> { mockk() }

        val cachedMessageFactory =
            mockk<CachedMessageFactory> {
                every { createGenericMessage(any()) } answers { genericMessages.next() }
                every { createJsonMessage(any(), any()) } answers { jsonMessages.next() }
                every { createSubjectErrorEvent(any(), any()) } answers
                    {
                        subjectErrorEvents.next()
                    }
            }

        val cachingPublisher =
            mockk<CachingPublisher> {
                every { this@mockk.cachedMessageFactory } returns cachedMessageFactory
                every { publishSubjectErrorEvent(any()) } just Runs
                every { publish(any()) } just Runs
            }

        val messageFactory =
            mockk<MessageFactory> {
                every { createContainerMessage(any()) } answers { containerMessages.next() }
                every { createSubjectErrorEvent(any(), any()) } answers
                    {
                        subjectErrorEvents.next()
                    }
            }

        val structurePublisher =
            mockk<CompatibilityPublisher> {
                every { this@mockk.messageFactory } returns messageFactory
                every { publishSubjectErrorEvent(any()) } just Runs
                every { publishInitialMessage(any()) } just Runs
                every { publishToSubscribedPeers(any()) } just Runs
            }

        val dataSource =
            mockk<DataSource> {
                every {
                    createCompatibilityPublisher(
                        any<Namespace>(),
                        capture(structureProvider),
                    )
                } answers
                    {
                        secondArg<DataProvider>().setPublisher(structurePublisher)
                        structurePublisher
                    }
                every {
                    createCachingPublisher(any<AntPatternNamespace>(), capture(dataProviders))
                } answers
                    {
                        secondArg<CachingDataProvider>().setPublisher(cachingPublisher)
                        cachingPublisher
                    }
            }

        val requestedContainerSubjects =
            mutableMapOf<
                String,
                MutableSharedFlow<ValueOrCompletion<ContainerEvent<Map<String, String>>>>,
            >()
        val genericContainerFunction:
            suspend Request.() -> Flow<ContainerEvent<Map<String, String>>> =
            {
                MutableSharedFlow<ValueOrCompletion<ContainerEvent<Map<String, String>>>>()
                    .also { requestedContainerSubjects[path.value] = it }
                    .dematerialize()
            }

        val requestedGenericSubjects =
            ConcurrentHashMap<String, MutableSharedFlow<ValueOrCompletion<Map<String, String>>>>()
        val genericSubjectFunction: suspend Request.() -> Flow<Map<String, String>> = {
            MutableSharedFlow<ValueOrCompletion<Map<String, String>>>()
                .also { requestedGenericSubjects[path.value] = it }
                .dematerialize()
        }

        val requestedJsonSubjects =
            mutableMapOf<String, MutableSharedFlow<ValueOrCompletion<Any>>>()
        val jsonSubjectFunction: suspend Request.() -> Flow<Any> = {
            MutableSharedFlow<ValueOrCompletion<Any>>()
                .also { requestedJsonSubjects[path.value] = it }
                .dematerialize()
        }

        test("Generic Container - Emits empty update after timeout") {
            dataSource.bind(scope = backgroundScope) {
                activeContainer {
                    record {
                        pattern(
                            pattern = "/SUBJECT/**",
                            configure = { structureDebounce = Duration.ofMillis(10) },
                            supplier = genericContainerFunction,
                        )
                    }
                }
            }

            requestContainer("/SUBJECT/1")

            delay(10.milliseconds)

            verify(exactly = 0) { messageFactory.createContainerMessage("/SUBJECT/1") }

            delay(1.milliseconds)

            verify { messageFactory.createContainerMessage("/SUBJECT/1") }

            val message = containerMessages.single()

            verify(exactly = 0) { message.addElement(any()) }
            verify(exactly = 0) { message.insertElement(any(), any()) }

            verify { structurePublisher.publishInitialMessage(message) }

            discardContainer("/SUBJECT/1")
        }

        test("Generic Container - Default add and removals") {
            dataSource.bind(scope = backgroundScope) {
                activeContainer {
                    record { pattern(pattern = "/SUBJECT/**", supplier = genericContainerFunction) }
                }
            }

            requestContainer("/SUBJECT/1")

            delay(1.milliseconds)
            requestedContainerSubjects.keys shouldContain "/SUBJECT/1"
            val sharedFlow = requestedContainerSubjects.getValue("/SUBJECT/1")

            sharedFlow.emitUpdate(Upsert(key = "1", value = mapOf("1" to "a", "2" to "b")))

            delay(50.milliseconds)

            sharedFlow.emitUpdate(Upsert(key = "2", value = mapOf("1" to "x", "2" to "y")))

            verify(exactly = 0) { structurePublisher.publishInitialMessage(any()) }
            delay(50.milliseconds)

            verify(exactly = 0) { structurePublisher.publishInitialMessage(any()) }
            delay(51.milliseconds)

            verify { messageFactory.createContainerMessage("/SUBJECT/1") }
            containerMessages.last().also { containerMessage ->
                verifyOrder {
                    containerMessage.addElement("/SUBJECT/1-items/1")
                    containerMessage.addElement("/SUBJECT/1-items/2")
                    structurePublisher.publishInitialMessage(containerMessage)
                }
            }

            dataProviderCaptor.onRequest("/SUBJECT/1-items/1")
            delay(1.milliseconds)

            verify { cachedMessageFactory.createGenericMessage("/SUBJECT/1-items/1") }
            genericMessages.last().also { genericMessage ->
                verifyOrder {
                    genericMessage.setField("1", "a")
                    genericMessage.setField("2", "b")
                    cachingPublisher.publish(genericMessage)
                }
            }

            dataProviderCaptor.onRequest("/SUBJECT/1-items/2")
            delay(1.milliseconds)

            verify { cachedMessageFactory.createGenericMessage("/SUBJECT/1-items/2") }
            genericMessages.last().also { genericMessage ->
                verifyOrder {
                    genericMessage.setField("1", "x")
                    genericMessage.setField("2", "y")
                    cachingPublisher.publish(genericMessage)
                }
            }

            sharedFlow.emitUpdate(Remove(key = "2"))

            delay(50.milliseconds)

            sharedFlow.emitUpdate(Upsert(key = "3", value = mapOf("1" to "l", "2" to "m")))

            delay(101.milliseconds)

            verify { messageFactory.createContainerMessage("/SUBJECT/1") }
            containerMessages.last().also { containerMessage ->
                verifyOrder {
                    containerMessage.removeElement("/SUBJECT/1-items/2")
                    containerMessage.addElement("/SUBJECT/1-items/3")
                    structurePublisher.publishToSubscribedPeers(containerMessage)
                }
            }

            dataProviderCaptor.onRequest("/SUBJECT/1-items/3")
            delay(1.milliseconds)

            verify { cachedMessageFactory.createGenericMessage("/SUBJECT/1-items/3") }
            genericMessages.last().also { genericMessage ->
                verifyOrder {
                    genericMessage.setField("1", "l")
                    genericMessage.setField("2", "m")
                    cachingPublisher.publish(genericMessage)
                }
            }

            discardContainer("/SUBJECT/1")
            dataProviderCaptor.onDiscard("/SUBJECT/1-items/1")
            dataProviderCaptor.onDiscard("/SUBJECT/1-items/2")
            dataProviderCaptor.onDiscard("/SUBJECT/1-items/3")
        }

        test("Generic Container - Insert at zero") {
            dataSource.bind(scope = backgroundScope) {
                activeContainer {
                    record {
                        pattern(
                            pattern = "/SUBJECT/**",
                            configure = { insertAt = HEAD },
                            supplier = genericContainerFunction,
                        )
                    }
                }
            }

            requestContainer("/SUBJECT/1")
            delay(1.milliseconds)

            requestedContainerSubjects.keys shouldContain "/SUBJECT/1"
            val sharedFlow = requestedContainerSubjects.getValue("/SUBJECT/1")

            sharedFlow.emitUpdate(Upsert(key = "1", value = mapOf()))

            delay(50.milliseconds)

            sharedFlow.emitUpdate(Upsert(key = "2", value = mapOf()))

            delay(101.milliseconds)

            verify { messageFactory.createContainerMessage("/SUBJECT/1") }
            containerMessages.last().also { containerMessage ->
                verifyOrder {
                    containerMessage.addElement("/SUBJECT/1-items/2")
                    containerMessage.addElement("/SUBJECT/1-items/1")
                    structurePublisher.publishInitialMessage(containerMessage)
                }
            }

            discardContainer("/SUBJECT/1")
            delay(1.milliseconds)
        }

        test("Generic Container - Re-request") {
            dataSource.bind(scope = backgroundScope) {
                activeContainer {
                    record {
                        pattern(
                            pattern = "/SUBJECT/**",
                            configure = { insertAt = HEAD },
                            supplier = genericContainerFunction,
                        )
                    }
                }
            }

            requestContainer("/SUBJECT/1")
            delay(1.milliseconds)

            requestedContainerSubjects.keys shouldContain "/SUBJECT/1"
            val sharedFlow = requestedContainerSubjects.getValue("/SUBJECT/1")

            sharedFlow.emitUpdate(Upsert(key = "1", value = mapOf()))

            delay(50.milliseconds)

            sharedFlow.emitUpdate(Upsert(key = "2", value = mapOf()))

            delay(101.milliseconds)

            verify { messageFactory.createContainerMessage("/SUBJECT/1") }
            containerMessages.last().also { containerMessage ->
                verifyOrder {
                    containerMessage.addElement("/SUBJECT/1-items/2")
                    containerMessage.addElement("/SUBJECT/1-items/1")
                    structurePublisher.publishInitialMessage(containerMessage)
                }
            }

            discardContainer("/SUBJECT/1")
            delay(1.milliseconds)

            // Resubscribe

            requestContainer("/SUBJECT/1")
            delay(1.milliseconds)

            requestedContainerSubjects.keys shouldContain "/SUBJECT/1"
            val sharedFlow2 = requestedContainerSubjects.getValue("/SUBJECT/1")

            sharedFlow2.emitUpdate(Upsert(key = "1", value = mapOf()))

            delay(50.milliseconds)

            sharedFlow2.emitUpdate(Upsert(key = "2", value = mapOf()))

            delay(101.milliseconds)

            verify { messageFactory.createContainerMessage("/SUBJECT/1") }

            containerMessages.last().also { containerMessage ->
                verifyOrder {
                    containerMessage.addElement("/SUBJECT/1-items/2")
                    containerMessage.addElement("/SUBJECT/1-items/1")
                    structurePublisher.publishInitialMessage(containerMessage)
                }
            }

            discardContainer("/SUBJECT/1")
            delay(1.milliseconds)
        }

        test("Generic Container - Upsert and remove quicker than debounce") {
            dataSource.bind(scope = backgroundScope) {
                activeContainer {
                    record { pattern(pattern = "/SUBJECT/**", supplier = genericContainerFunction) }
                }
            }

            requestContainer("/SUBJECT/1")
            delay(1.milliseconds)

            requestedContainerSubjects.keys shouldContain "/SUBJECT/1"
            val sharedFlow = requestedContainerSubjects.getValue("/SUBJECT/1")

            sharedFlow.emitUpdate(Upsert(key = "1", value = mapOf()))
            delay(50.milliseconds)

            sharedFlow.emitUpdate(Remove(key = "1"))
            delay(100.milliseconds)

            verify(exactly = 0) { structurePublisher.publishInitialMessage(any()) }

            sharedFlow.emitUpdate(Upsert(key = "1", value = mapOf()))
            delay(50.milliseconds)

            sharedFlow.emitUpdate(Upsert(key = "2", value = mapOf()))
            delay(50.milliseconds)

            sharedFlow.emitUpdate(Remove(key = "1"))
            delay(101.milliseconds)

            verify { messageFactory.createContainerMessage("/SUBJECT/1") }
            containerMessages.last().also { containerMessage ->
                verifyOrder {
                    containerMessage.addElement("/SUBJECT/1-items/2")
                    structurePublisher.publishToSubscribedPeers(containerMessage)
                }
            }

            dataProviderCaptor.onRequest("/SUBJECT/1-items/2")
            delay(1.milliseconds)
            verify { cachedMessageFactory.createGenericMessage("/SUBJECT/1-items/2") }
            genericMessages.last().also { genericMessage ->
                verify { cachingPublisher.publish(genericMessage) }
            }

            discardContainer("/SUBJECT/1")
            dataProviderCaptor.onDiscard("/SUBJECT/1-items/2")
            delay(1.milliseconds)

            confirmVerified(cachedMessageFactory, messageFactory)
        }

        test("Generic Container - Cleanup on error") {
            dataSource.bind(scope = backgroundScope) {
                activeContainer {
                    record { pattern(pattern = "/SUBJECT/**", supplier = genericContainerFunction) }
                }
            }

            requestContainer("/SUBJECT/1")
            delay(1.milliseconds)

            requestedContainerSubjects.keys shouldContain "/SUBJECT/1"
            val sharedFlow = requestedContainerSubjects.getValue("/SUBJECT/1")

            sharedFlow.subscriptionCount.value shouldNotBeEqual 0

            sharedFlow.emitUpdate(Upsert(key = "1", value = mapOf()))
            delay(50.milliseconds)

            dataProviderCaptor.onRequest("/SUBJECT/1-items/1")
            delay(1.milliseconds)

            sharedFlow.subscriptionCount.value shouldNotBeEqual 0

            sharedFlow.emit(Completion(IllegalStateException()))
            delay(1.milliseconds)

            sharedFlow.subscriptionCount.value shouldBeEqual 0

            verify { messageFactory.createSubjectErrorEvent("/SUBJECT/1", NotFound) }
            subjectErrorEvents.last().also { subjectErrorEvent ->
                verify { structurePublisher.publishSubjectErrorEvent(subjectErrorEvent) }
            }

            confirmVerified(cachedMessageFactory, messageFactory)
        }

        test("Generic Container - Cleanup on complete") {
            dataSource.bind(scope = backgroundScope) {
                activeContainer {
                    record { pattern(pattern = "/SUBJECT/**", supplier = genericContainerFunction) }
                }
            }

            requestContainer("/SUBJECT/1")
            delay(1.milliseconds)

            requestedContainerSubjects.keys shouldContain "/SUBJECT/1"
            val sharedFlow = requestedContainerSubjects.getValue("/SUBJECT/1")

            sharedFlow.subscriptionCount.value shouldNotBeEqual 0

            sharedFlow.emitUpdate(Upsert(key = "1", value = mapOf()))
            delay(50.milliseconds)

            dataProviderCaptor.onRequest("/SUBJECT/1-items/1")
            delay(1.milliseconds)

            sharedFlow.subscriptionCount.value shouldNotBeEqual 0

            sharedFlow.emit(Completion())
            delay(1.milliseconds)

            verify { messageFactory.createContainerMessage("/SUBJECT/1") }
            verify { cachedMessageFactory.createGenericMessage("/SUBJECT/1-items/1") }

            sharedFlow.subscriptionCount.value shouldBeEqual 0

            verify { messageFactory.createSubjectErrorEvent("/SUBJECT/1", NotFound) }
            subjectErrorEvents.last().also { subjectErrorEvent ->
                verify { structurePublisher.publishSubjectErrorEvent(subjectErrorEvent) }
            }

            confirmVerified(cachedMessageFactory, messageFactory)
        }

        test("Generic Container - Row request without container request") {
            dataSource.bind {
                activeContainer {
                    record { pattern(pattern = "/SUBJECT/**", supplier = genericContainerFunction) }
                }
            }

            dataProviderCaptor.onRequest("/SUBJECT/1-items/1")
            delay(1.milliseconds)

            verify { cachedMessageFactory.createSubjectErrorEvent("/SUBJECT/1-items/1", NotFound) }
            subjectErrorEvents.last().also { subjectErrorEvent ->
                verify { cachingPublisher.publishSubjectErrorEvent(subjectErrorEvent) }
            }
        }

        test("Generic Container - Invalid row request") {
            dataSource.bind(scope = backgroundScope) {
                activeContainer {
                    record { pattern(pattern = "/SUBJECT/**", supplier = genericContainerFunction) }
                }
            }

            requestContainer("/SUBJECT/1")
            delay(1.milliseconds)

            requestedContainerSubjects.keys shouldContain "/SUBJECT/1"
            val sharedFlow = requestedContainerSubjects.getValue("/SUBJECT/1")

            sharedFlow.subscriptionCount.value shouldNotBeEqual 0

            sharedFlow.emitUpdate(Upsert(key = "1", value = mapOf()))
            delay(101.milliseconds)

            verify { messageFactory.createContainerMessage("/SUBJECT/1") }

            dataProviderCaptor.onRequest("/SUBJECT/1-items/2")
            delay(9000.milliseconds)
            verify(exactly = 0) {
                cachedMessageFactory.createSubjectErrorEvent("/SUBJECT/1-items/2", NotFound)
            }
            delay(1001.milliseconds)

            verify { cachedMessageFactory.createSubjectErrorEvent("/SUBJECT/1-items/2", NotFound) }
            subjectErrorEvents.last().also { subjectErrorEvent ->
                verify { cachingPublisher.publishSubjectErrorEvent(subjectErrorEvent) }
            }

            discardContainer("/SUBJECT/1")
            delay(1.milliseconds)

            confirmVerified(cachedMessageFactory, messageFactory)
        }

        test("Generic Record - Publish and complete") {
            dataSource.bind(scope = backgroundScope) {
                active {
                    record { pattern(pattern = "/SUBJECT/**", supplier = genericSubjectFunction) }
                }
            }

            requestedGenericSubjects.keys shouldNotContain "/SUBJECT/1"

            dataProviderCaptor.onRequest("/SUBJECT/1")
            delay(1.milliseconds)

            requestedGenericSubjects.keys shouldContain "/SUBJECT/1"

            val sharedFlow = requestedGenericSubjects.getValue("/SUBJECT/1")

            sharedFlow.subscriptionCount.value shouldBeEqual 1

            sharedFlow.emitUpdate(mapOf("1" to "a", "2" to "b"))

            verify { cachedMessageFactory.createGenericMessage("/SUBJECT/1") }
            genericMessages.last().also { genericMessage ->
                verifyOrder {
                    genericMessage.setField("1", "a")
                    genericMessage.setField("2", "b")
                    cachingPublisher.publish(genericMessage)
                }
            }

            sharedFlow.emitUpdate(mapOf("1" to "x", "2" to "y"))

            verify { cachedMessageFactory.createGenericMessage("/SUBJECT/1") }
            genericMessages.last().also { genericMessage ->
                verifyOrder {
                    genericMessage.setField("1", "x")
                    genericMessage.setField("2", "y")
                    cachingPublisher.publish(genericMessage)
                }
            }

            sharedFlow.emit(Completion())

            verify {
                cachedMessageFactory.createSubjectErrorEvent("/SUBJECT/1", NotFound)
                cachingPublisher.publishSubjectErrorEvent(subjectErrorEvents.first())
            }

            sharedFlow.subscriptionCount.value shouldBeEqual 0
        }

        test("Generic Record - Cleanup on error") {
            dataSource.bind(scope = backgroundScope) {
                active {
                    record { pattern(pattern = "/SUBJECT/**", supplier = genericSubjectFunction) }
                }
            }

            requestedGenericSubjects.keys shouldNotContain "/SUBJECT/1"

            dataProviderCaptor.onRequest("/SUBJECT/1")
            delay(1.milliseconds)

            requestedGenericSubjects.keys shouldContain "/SUBJECT/1"

            val sharedFlow = requestedGenericSubjects.getValue("/SUBJECT/1")

            sharedFlow.subscriptionCount.value shouldBeEqual 1

            sharedFlow.emitUpdate(mapOf("1" to "a", "2" to "b"))

            verify { cachedMessageFactory.createGenericMessage("/SUBJECT/1") }
            genericMessages.last().also { genericMessage ->
                verifyOrder {
                    genericMessage.setField("1", "a")
                    genericMessage.setField("2", "b")
                    cachingPublisher.publish(genericMessage)
                }
            }

            sharedFlow.emit(Completion(IllegalStateException()))

            sharedFlow.subscriptionCount.value shouldBeEqual 0

            verify {
                cachedMessageFactory.createSubjectErrorEvent("/SUBJECT/1", NotFound)
                cachingPublisher.publishSubjectErrorEvent(subjectErrorEvents.first())
            }
        }

        test("Json Record - Publish and complete") {
            dataSource.bind(scope = backgroundScope) {
                active { json { pattern(pattern = "/SUBJECT/**", supplier = jsonSubjectFunction) } }
            }

            requestedJsonSubjects.keys shouldNotContain "/SUBJECT/1"
            dataProviderCaptor.onRequest("/SUBJECT/1")
            delay(1.milliseconds)
            requestedJsonSubjects.keys shouldContain "/SUBJECT/1"

            val sharedFlow = requestedJsonSubjects.getValue("/SUBJECT/1")

            sharedFlow.subscriptionCount.value shouldBeEqual 1

            val a = object {}
            sharedFlow.emitUpdate(a)

            verify { cachedMessageFactory.createJsonMessage("/SUBJECT/1", a) }
            jsonMessages.size shouldBeEqual 1
            jsonMessages.last().also { jsonMessage ->
                verifyOrder { cachingPublisher.publish(jsonMessage) }
            }

            val b = object {}
            sharedFlow.emitUpdate(b)

            verify { cachedMessageFactory.createJsonMessage("/SUBJECT/1", b) }
            jsonMessages.size shouldBeEqual 2
            jsonMessages.last().also { jsonMessage ->
                verifyOrder { cachingPublisher.publish(jsonMessage) }
            }

            sharedFlow.emit(Completion())

            verify {
                cachedMessageFactory.createSubjectErrorEvent("/SUBJECT/1", NotFound)
                cachingPublisher.publishSubjectErrorEvent(subjectErrorEvents.first())
            }

            sharedFlow.subscriptionCount.value shouldBeEqual 0
        }

        test("Json - receiver supplier receives decoded path variables and query parameters") {
            var captured: Request? = null
            dataSource.bind(scope = backgroundScope) {
                active {
                    json {
                        namespace(AntPatternNamespace("/QUERY/{productPair}")) {
                            captured = this
                            MutableSharedFlow<ValueOrCompletion<Any>>().dematerialize()
                        }
                    }
                }
            }

            dataProviderCaptor.onRequest("/QUERY/EUR%2FUSD?location=ONSHORE&tenor=SPOT")
            delay(1.milliseconds)

            captured!!.also { request ->
                request.path.value shouldBeEqual "/QUERY/EUR%2FUSD?location=ONSHORE&tenor=SPOT"
                request.pathVariables shouldBeEqual mapOf("productPair" to "EUR/USD")
                request.pathParameters shouldBeEqual listOf("QUERY", "EUR/USD")
                request.queryParameters shouldBeEqual
                    mapOf("location" to "ONSHORE", "tenor" to "SPOT")
            }
        }

        test("decodeUsernameObjectMappings defaults to false") {
            DataSourceSettings.decodeUsernameObjectMappings shouldBeEqual false
        }

        suspend fun withUsernameDecoding(enabled: Boolean, block: suspend () -> Unit) {
            val original = DataSourceSettings.decodeUsernameObjectMappings
            DataSourceSettings.decodeUsernameObjectMappings = enabled
            try {
                block()
            } finally {
                DataSourceSettings.decodeUsernameObjectMappings = original
            }
        }

        test(
            "Json - username object-mapping variables are left un-decoded when decoding is disabled",
        ) {
            withUsernameDecoding(enabled = false) {
                var captured: Request? = null
                dataSource.bind(scope = backgroundScope) {
                    active {
                        json {
                            namespace(
                                AntPatternNamespace("/PRIVATE/{username}/{productPair}"),
                                {
                                    objectMappings = mapOf("username" to ObjectMappingToken.USER_ID)
                                },
                            ) {
                                captured = this
                                MutableSharedFlow<ValueOrCompletion<Any>>().dematerialize()
                            }
                        }
                    }
                }

                dataProviderCaptor.onRequest("/PRIVATE/john%2Fdoe/EUR%2FUSD")
                delay(1.milliseconds)

                // The username (mapped from %u) is injected raw by Liberator, so it is not decoded,
                // while
                // the ordinary path variable still is.
                captured!!.pathVariables shouldBeEqual
                    mapOf("username" to "john%2Fdoe", "productPair" to "EUR/USD")
                // pathParameters holds every path segment, URL-decoded, regardless of the pattern.
                captured!!.pathParameters shouldBeEqual listOf("PRIVATE", "john/doe", "EUR/USD")
            }
        }

        test("Json - username object-mapping variables are decoded when decoding is enabled") {
            withUsernameDecoding(enabled = true) {
                var captured: Request? = null
                dataSource.bind(scope = backgroundScope) {
                    active {
                        json {
                            namespace(
                                AntPatternNamespace("/PRIVATE/{username}/{productPair}"),
                                {
                                    objectMappings = mapOf("username" to ObjectMappingToken.USER_ID)
                                },
                            ) {
                                captured = this
                                MutableSharedFlow<ValueOrCompletion<Any>>().dematerialize()
                            }
                        }
                    }
                }

                dataProviderCaptor.onRequest("/PRIVATE/john%2Fdoe/EUR%2FUSD")
                delay(1.milliseconds)

                // With decoding enabled the username is URL-decoded like any other path variable.
                captured!!.pathVariables shouldBeEqual
                    mapOf("username" to "john/doe", "productPair" to "EUR/USD")
            }
        }

        // Liberator substitutes an empty segment when the session's mapping data has no such key.
        context("a %{application} object mapping beside %u") {
            suspend fun bindSettings(): () -> Request? {
                var captured: Request? = null
                dataSource.bind(scope = backgroundScope) {
                    active {
                        json {
                            namespace(
                                AntPatternNamespace(
                                    "/PRIVATE/{username}/{application}/USER/SETTINGS",
                                    setOf("username", "application"),
                                ),
                                {
                                    objectMappings =
                                        mapOf(
                                            "username" to ObjectMappingToken.USER_ID,
                                            "application" to
                                                ObjectMappingToken.mappingData("application"),
                                        )
                                },
                            ) {
                                captured = this
                                MutableSharedFlow<ValueOrCompletion<Any>>().dematerialize()
                            }
                        }
                    }
                }
                return { captured }
            }

            test("is exposed raw when named raw") {
                val captured = bindSettings()

                dataProviderCaptor.onRequest("/PRIVATE/user1/app%2F1/USER/SETTINGS")
                delay(1.milliseconds)

                captured()!!.pathVariables shouldBeEqual
                    mapOf("username" to "user1", "application" to "app%2F1")
            }

            test("binds with an empty application segment") {
                val captured = bindSettings()

                dataProviderCaptor.onRequest("/PRIVATE/user1//USER/SETTINGS")
                delay(1.milliseconds)

                captured()!!.pathVariables shouldBeEqual
                    mapOf("username" to "user1", "application" to "")
            }
        }
    })
