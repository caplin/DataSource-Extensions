package com.caplin.integration.datasourcex.spring

import app.cash.turbine.test
import com.caplin.integration.datasourcex.reactive.api.ContainerEvent
import com.caplin.integration.datasourcex.reactive.api.ContainerEvent.RowEvent.Upsert
import com.caplin.integration.datasourcex.reactive.api.ContainerKeys
import com.caplin.integration.datasourcex.reactive.api.Fetched
import com.caplin.integration.datasourcex.reactive.api.FetchedContainer
import com.caplin.integration.datasourcex.reactive.api.FetchedContainerConfig
import com.caplin.integration.datasourcex.reactive.api.FieldValue
import com.caplin.integration.datasourcex.reactive.api.RowVersion
import com.caplin.integration.datasourcex.spring.annotations.DataMessageMapping
import com.caplin.integration.datasourcex.spring.annotations.DataMessageMapping.Type.MAPPING
import com.caplin.integration.datasourcex.spring.annotations.DataMessageMapping.Type.RECORD_GENERIC
import com.caplin.integration.datasourcex.spring.annotations.DataMessageMapping.Type.RECORD_TYPE1
import com.caplin.integration.datasourcex.spring.annotations.DataService
import com.caplin.integration.datasourcex.spring.annotations.IngressDestinationVariable
import com.caplin.integration.datasourcex.spring.annotations.IngressToken
import com.caplin.integration.datasourcex.spring.annotations.IngressToken.USER_ID
import com.caplin.integration.datasourcex.util.Subject
import com.caplin.integration.datasourcex.util.store.Versioned
import com.caplin.integration.kotest.LiberatorContainerExtension
import com.caplin.integration.kotest.LiberatorContainerExtension.DefaultContainerConfig
import com.caplin.integration.streamlinkx.ContainerChange.RowChange.Added
import com.caplin.integration.streamlinkx.StreamLinkConnection
import com.caplin.integration.streamlinkx.StreamLinkConnection.Companion.getChannel
import com.caplin.integration.streamlinkx.StreamLinkConnection.Companion.getSubject
import com.caplin.integration.streamlinkx.filterIsUpdate
import com.caplin.streamlink.ServiceStatus
import io.kotest.assertions.nondeterministic.eventually
import io.kotest.core.extensions.install
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.maps.shouldContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withTimeout
import org.springframework.beans.factory.getBean
import org.springframework.boot.WebApplicationType
import org.springframework.boot.autoconfigure.EnableAutoConfiguration
import org.springframework.boot.builder.SpringApplicationBuilder
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.Import
import org.springframework.messaging.handler.annotation.DestinationVariable
import org.springframework.messaging.handler.annotation.Payload

/**
 * Serves each kind of handler method to StreamLink clients through a real Liberator. The tests in
 * `src/test` use a fake DataSource. This suite shows what Liberator sends and accepts.
 */
class LiberatorIntegrationTest :
    FunSpec({
        val liberator = install(LiberatorContainerExtension(liberatorConfig()))
        val lateLiberator = install(LiberatorContainerExtension(liberatorConfig()))

        val application =
            SpringApplicationBuilder(TestApplication::class.java)
                .web(WebApplicationType.NONE)
                .run(
                    "--caplin.datasource.managed.name=integration",
                    "--caplin.datasource.managed.extra-configuration-file=classpath:fields.conf",
                    "--caplin.datasource.managed.peer.outgoing=" +
                        listOf(liberator, lateLiberator).joinToString(",") {
                            "ws://${it.containerState.host}:${it.dataSourcePort}"
                        },
                )
        autoClose(AutoCloseable { application.close() })

        val client = liberator.connect("alice")
        autoClose(client)

        beforeSpec {
            withTimeout(TIMEOUT) {
                client.awaitConnected()
                client.awaitServiceUp(SERVICE)
            }
        }

        context("a username that Liberator maps into the subject") {
            listOf("alice", "a+b", "a%2Fb", "first.last@example.com").forEach { username ->
                test("the method receives the username $username unchanged") {
                    liberator.connect(username).use { connection ->
                        withTimeout(TIMEOUT) {
                            connection.awaitConnected()
                            connection.json("whoami") shouldBe mapOf("user" to username)
                        }
                    }
                }
            }
        }

        test("the method receives a URL-decoded path variable") {
            client.json("first", "a/b +c") shouldBe mapOf("id" to "a/b +c")
        }

        test("a method with two patterns serves both patterns") {
            client.json("first", "1") shouldBe mapOf("id" to "1")
            client.json("second", "2") shouldBe mapOf("id" to "2")
        }

        test("when patterns overlap, the most specific pattern serves the subject") {
            client.json("overlap", "any") shouldBe mapOf("by" to "wildcard")
            client.json("overlap", "exact") shouldBe mapOf("by" to "exact")
        }

        test("a method that returns a single value serves that value") {
            client.json("static") shouldBe mapOf("value" to "one")
        }

        test("the client receives the fields of generic and type 1 records") {
            client.record("generic", "EUR") shouldContain ("ccy" to "EUR")
            client.record("type1", "EUR") shouldContain ("ccy" to "EUR")
        }

        test("a mapping sends the client to the subject that the method returns") {
            client.json("map", "7") shouldBe mapOf("id" to "7")
        }

        test("the client receives the rows of a container and the record of each row") {
            client.getContainer(Subject("book", "X")).filterIsUpdate().test(TIMEOUT) {
                var change = awaitItem()
                while (change !is Added) change = awaitItem()
                change.path.value shouldBe "/book/X-items/1"
                client.record("book", "X-items", "1") shouldContain ("px" to "100")
                cancelAndIgnoreRemainingEvents()
            }
        }

        test("a method that returns a Fetched is called once and fetches for each Liberator") {
            val controller = application.getBean<TestController>()
            // The first subscription stays open to make the second Liberator a late peer.
            client.getSubject<Map<String, String>>(Subject("fetched", "7")).filterIsUpdate().test(
                TIMEOUT,
            ) {
                awaitItem() shouldBe mapOf("id" to "7", "fetch" to "1")
                lateLiberator.connect("bob").use { late ->
                    withTimeout(TIMEOUT) {
                        late.awaitConnected()
                        late.awaitServiceUp(SERVICE)
                    }
                    late.json("fetched", "7") shouldBe mapOf("id" to "7", "fetch" to "2")
                }
                controller.fetchedCalls.get() shouldBe 1
                cancelAndIgnoreRemainingEvents()
            }
        }

        test("a method that returns a FetchedContainer serves its rows") {
            client.getContainer(Subject("fetchedbook", "X")).filterIsUpdate().test(TIMEOUT) {
                var change = awaitItem()
                while (change !is Added) change = awaitItem()
                change.path.value shouldBe "/fetchedbook/X-items/1"
                client.record("fetchedbook", "X-items", "1") shouldContain ("px" to "100")
                cancelAndIgnoreRemainingEvents()
            }
        }

        test("a settings bean refines a container that has the username in its subject") {
            val subject =
                Subject(
                    listOf("refined", "BOOK"),
                    mapOf("filter" to "px>5", "sort" to "px:number:descending"),
                )
            client.getContainer(subject).filterIsUpdate().filterIsInstance<Added>().test(TIMEOUT) {
                awaitItem().path.value shouldBe "/refined/alice/BOOK-items/c"
                awaitItem().path.value shouldBe "/refined/alice/BOOK-items/b"
                expectNoEvents()
                cancelAndIgnoreRemainingEvents()
            }
        }

        test("a request-stream channel responds to the message of the client") {
            client.jsonChannel(Subject("echo", "42"), sendAndHold(mapOf("ping" to "1"))).test(
                TIMEOUT,
            ) {
                awaitItem() shouldBe mapOf("ping" to "1", "by" to "42")
                cancelAndIgnoreRemainingEvents()
            }
        }

        test("a bidirectional channel responds to each message of the client") {
            client
                .jsonChannel(
                    Subject("chat", "7"),
                    sendAndHold(mapOf("m" to "a"), mapOf("m" to "b")),
                )
                .test(TIMEOUT) {
                    awaitItem() shouldBe mapOf("m" to "a", "by" to "7")
                    awaitItem() shouldBe mapOf("m" to "b", "by" to "7")
                    cancelAndIgnoreRemainingEvents()
                }
        }

        test("a record channel responds with a record") {
            client
                .getChannel(Subject("recordecho", "9"), sendAndHold(mapOf("ping" to "1")))
                .filterIsUpdate()
                .test(TIMEOUT) {
                    val response = awaitItem()
                    response shouldContain ("ping" to "1")
                    response shouldContain ("by" to "9")
                    cancelAndIgnoreRemainingEvents()
                }
        }

        test("a fire-and-forget channel calls the method and acknowledges the message") {
            client.jsonChannel(Subject("submit"), sendAndHold(mapOf("x" to "1"))).test(TIMEOUT) {
                awaitItem() shouldBe mapOf("Result" to "ok")
                cancelAndIgnoreRemainingEvents()
            }
            application.getBean<TestController>().submitted shouldBe listOf(mapOf("x" to "1"))
        }

        test("Liberator reports the service as down after a pause and as up after a restart") {
            application.pause()
            eventually(TIMEOUT) { client.serviceStatus() shouldNotBe ServiceStatus.OK }

            application.restart()
            withTimeout(TIMEOUT) { client.awaitServiceUp(SERVICE) }
            client.json("first", "after-restart") shouldBe mapOf("id" to "after-restart")
        }
    }) {

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @Import(TestController::class)
    class TestApplication {
        @Bean
        fun refinedSettings() =
            BindingSettings<FetchedContainerConfig>("/refined/{user}/BOOK") { refine {} }
    }

    @DataService(SERVICE)
    class TestController {
        val submitted = CopyOnWriteArrayList<Map<String, String>>()

        @DataMessageMapping("/whoami/{user}")
        fun whoAmI(@IngressDestinationVariable(USER_ID) user: String): Flow<Any> =
            sendAndHold(mapOf("user" to user))

        @DataMessageMapping("/first/{id}", "/second/{id}")
        fun twoPatterns(@DestinationVariable id: String): Flow<Any> = sendAndHold(mapOf("id" to id))

        @DataMessageMapping("/overlap/{id}")
        fun wildcard(@DestinationVariable id: String): Flow<Any> =
            sendAndHold(mapOf("by" to "wildcard"))

        @DataMessageMapping("/overlap/exact")
        fun exact(): Flow<Any> = sendAndHold(mapOf("by" to "exact"))

        @DataMessageMapping("/static") fun static(): Any = mapOf("value" to "one")

        @DataMessageMapping("/generic/{ccy}", type = RECORD_GENERIC)
        fun generic(@DestinationVariable ccy: String): Flow<Map<String, String>> =
            sendAndHold(mapOf("ccy" to ccy))

        @DataMessageMapping("/type1/{ccy}", type = RECORD_TYPE1)
        fun type1(@DestinationVariable ccy: String): Flow<Map<String, String>> =
            sendAndHold(mapOf("ccy" to ccy))

        @DataMessageMapping("/map/{id}", type = MAPPING)
        fun map(@DestinationVariable id: String): Flow<Subject> = sendAndHold(Subject("first", id))

        @DataMessageMapping("/book/{id}", type = RECORD_GENERIC)
        fun book(@DestinationVariable id: String): Flow<ContainerEvent<Map<String, String>>> =
            sendAndHold(Upsert("1", mapOf("px" to "100", "book" to id)))

        val fetchedCalls = AtomicInteger()

        @DataMessageMapping("/fetched/{id}")
        fun fetched(@DestinationVariable id: String): Fetched<Map<String, String>> {
            val _ = fetchedCalls.incrementAndGet()
            val fetches = AtomicInteger()
            return Fetched(
                fetch = {
                    Versioned(mapOf("id" to id, "fetch" to "${fetches.incrementAndGet()}"), 1)
                },
                changes = { sendAndHold() },
            )
        }

        @DataMessageMapping("/fetchedbook/{id}", type = RECORD_GENERIC)
        fun fetchedBook(@DestinationVariable id: String): FetchedContainer<Map<String, String>> =
            FetchedContainer(
                keys = { ContainerKeys.Rows(mapOf("1" to RowVersion(1))) },
                fetch = { Versioned(mapOf("px" to "100", "book" to id), 1) },
                changes = { sendAndHold() },
            )

        @DataMessageMapping("/refined/{user}/BOOK", type = RECORD_GENERIC)
        fun refined(
            @IngressDestinationVariable(IngressToken.USER_ID) user: String,
        ): FetchedContainer<Map<String, String>> =
            FetchedContainer(
                keys = { query ->
                    ContainerKeys.Rows(
                        mapOf("a" to "4", "b" to "6", "c" to "8").mapValues { (_, px) ->
                            RowVersion(1, query.fields.associateWith { FieldValue.of(px) })
                        },
                    )
                },
                fetch = { key -> Versioned(mapOf("px" to key, "user" to user), 1) },
                changes = { sendAndHold() },
            )

        @DataMessageMapping("/echo/{id}")
        fun echo(
            @DestinationVariable id: String,
            @Payload request: Map<String, String>,
        ): Flow<Map<String, String>> = sendAndHold(request + ("by" to id))

        @DataMessageMapping("/chat/{id}")
        fun chat(
            @DestinationVariable id: String,
            @Payload messages: Flow<Map<String, String>>,
        ): Flow<Map<String, String>> = messages.map { it + ("by" to id) }

        @DataMessageMapping("/recordecho/{id}", type = RECORD_GENERIC)
        fun recordEcho(
            @DestinationVariable id: String,
            @Payload request: Map<String, String>,
        ): Flow<Map<String, String>> = sendAndHold(request + ("by" to id))

        @DataMessageMapping("/submit")
        fun submit(@Payload request: Map<String, String>) {
            submitted += request
        }
    }
}

private const val SERVICE = "integration-test"
private val TIMEOUT = 30.seconds

/**
 * LIBERATOR_BASE_IMAGE names another copy of the Liberator image, for a machine without access to
 * the registry.
 */
private fun liberatorConfig(): DefaultContainerConfig {
    val fields = LiberatorIntegrationTest::class.java.getResourceAsStream("/fields.conf")
    return System.getenv("LIBERATOR_BASE_IMAGE")?.let {
        DefaultContainerConfig(adapterConfig = fields, baseImage = it)
    } ?: DefaultContainerConfig(adapterConfig = fields)
}

/** Emits [values], then stays open. */
private fun <T> sendAndHold(vararg values: T): Flow<T> = flow {
    values.forEach { emit(it) }
    awaitCancellation()
}

private suspend fun StreamLinkConnection.json(vararg path: String): Map<String, String> =
    withTimeout(TIMEOUT) {
        getSubject<Map<String, String>>(Subject(*path)).filterIsUpdate().first()
    }

private suspend fun StreamLinkConnection.record(vararg path: String): Map<String, String> =
    withTimeout(TIMEOUT) { getSubject(Subject(*path)).filterIsUpdate().first() }

/** The responses on a JSON channel, without the `{}` that DataSource sends when a channel opens. */
private fun StreamLinkConnection.jsonChannel(
    subject: Subject,
    send: Flow<Map<String, String>>,
): Flow<Map<String, String>> =
    getChannel<_, Map<String, String>>(subject, send).filterIsUpdate().filter { it.isNotEmpty() }

private fun StreamLinkConnection.serviceStatus(): ServiceStatus? =
    connectionCurrentState.serviceStatusArray
        .firstOrNull { it.serviceName == SERVICE }
        ?.serviceStatus
