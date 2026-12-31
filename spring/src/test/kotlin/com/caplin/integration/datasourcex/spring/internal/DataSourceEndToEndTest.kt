package com.caplin.integration.datasourcex.spring.internal

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import com.caplin.datasource.DataSource
import com.caplin.datasource.SubjectError
import com.caplin.integration.datasourcex.reactive.api.ContainerEvent
import com.caplin.integration.datasourcex.reactive.api.ContainerEvent.RowEvent.Upsert
import com.caplin.integration.datasourcex.reactive.api.ContainerKeys
import com.caplin.integration.datasourcex.reactive.api.Fetched
import com.caplin.integration.datasourcex.reactive.api.FetchedContainer
import com.caplin.integration.datasourcex.reactive.api.FetchedContainerConfig
import com.caplin.integration.datasourcex.reactive.api.FieldValue
import com.caplin.integration.datasourcex.reactive.api.RowVersion
import com.caplin.integration.datasourcex.reactive.api.SubjectException
import com.caplin.integration.datasourcex.spring.BindingSettings
import com.caplin.integration.datasourcex.spring.annotations.DataMessageMapping
import com.caplin.integration.datasourcex.spring.annotations.DataMessageMapping.Type.MAPPING
import com.caplin.integration.datasourcex.spring.annotations.DataMessageMapping.Type.RECORD_GENERIC
import com.caplin.integration.datasourcex.spring.annotations.DataService
import com.caplin.integration.datasourcex.spring.annotations.IngressDestinationVariable
import com.caplin.integration.datasourcex.spring.annotations.IngressToken.USER_ID
import com.caplin.integration.datasourcex.spring.fetched
import com.caplin.integration.datasourcex.util.LogField
import com.caplin.integration.datasourcex.util.Subject
import com.caplin.integration.datasourcex.util.store.Versioned
import io.kotest.assertions.nondeterministic.eventually
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain as shouldContainText
import io.mockk.verify
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory
import org.slf4j.MDC
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.WebApplicationType
import org.springframework.boot.autoconfigure.ImportAutoConfiguration
import org.springframework.boot.builder.SpringApplicationBuilder
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.ApplicationContextException
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.messaging.handler.annotation.DestinationVariable
import org.springframework.messaging.handler.annotation.MessageExceptionHandler
import org.springframework.messaging.handler.annotation.Payload
import org.springframework.test.context.TestPropertySource
import reactor.core.publisher.Flux
import reactor.core.publisher.Mono
import tools.jackson.databind.ObjectMapper
import tools.jackson.module.kotlin.jacksonMapperBuilder

/**
 * End-to-end test of the Spring Boot starter: a real application context wires the
 * autoconfiguration, which binds the `@DataService` controller's `@DataMessageMapping` methods onto
 * a (faked) DataSource. Simulating peer requests drives the whole stack — message handler, argument
 * resolution, the controller, and the return-value handler — across every supported subject shape.
 */
@SpringBootTest(
    classes =
        [DataSourceEndToEndTest.TestConfig::class, DataSourceEndToEndTest.TestController::class],
)
@ImportAutoConfiguration(
    DataSourceAutoConfiguration::class,
    DataSourceServerAutoConfiguration::class,
)
@TestPropertySource(properties = ["caplin.datasource.managed.discovery.hostname=localhost"])
class DataSourceEndToEndTest : FunSpec() {

    @Autowired private lateinit var fake: FakeDataSource

    @Autowired private lateinit var context: ConfigurableApplicationContext

    init {
        extension(SpringExtension())

        test("the DataSource status is down after a pause and up after a restart") {
            context.pause()
            verify(exactly = 1) { fake.dataSource.setStatusDown() }

            context.restart()
            verify(exactly = 1) { fake.dataSource.setStatusUp() }

            verify(exactly = 1) { fake.dataSource.start() }
            verify(exactly = 0) { fake.dataSource.stop() }
        }

        test("active JSON subject publishes the controller's flow") {
            fake.request("/price/USD")
            eventually(TIMEOUT) {
                fake.publishedJson shouldContain
                    ("/price/USD" to mapOf("ccy" to "USD", "bid" to "1.23"))
            }
        }

        test("active generic-record subject publishes the controller's flow as record fields") {
            fake.request("/record/EUR")
            eventually(TIMEOUT) {
                fake.publishedRecords shouldContain
                    ("/record/EUR" to mapOf("ccy" to "EUR", "bid" to "1.10"))
            }
        }

        test("active mapping subject publishes the remapped subject") {
            fake.request("/map/abc")
            eventually(TIMEOUT) { fake.publishedMappings shouldContain ("/map/abc" to "/real/abc") }
        }

        test("active mapping subject publishes the remapped subject with query parameters") {
            fake.request("/mapq/abc")
            eventually(TIMEOUT) {
                fake.publishedMappings shouldContain ("/mapq/abc" to "/real/abc?depth=5")
            }
        }

        test("a streaming subject publishes each update in order then NotFound on completion") {
            fake.request("/ticks")
            eventually(TIMEOUT) {
                fake.publishedJson.filter { it.first == "/ticks" }.map { it.second } shouldBe
                    listOf(mapOf("seq" to "1"), mapOf("seq" to "2"), mapOf("seq" to "3"))
                fake.erroredSubjects shouldContain "/ticks"
            }
        }

        test("a failing flow publishes a SubjectError and nothing else") {
            fake.request("/broken")
            eventually(TIMEOUT) { fake.erroredSubjects shouldContain "/broken" }
            fake.publishedJson.any { it.first == "/broken" } shouldBe false
        }

        test("a method can name the error, before or after it returns its flow") {
            listOf("/denied/method", "/denied/flow", "/denied/fetched").forEach { fake.request(it) }
            fake.request("/broken?error=1")
            eventually(TIMEOUT) {
                fake.errors shouldContain ("/denied/method" to SubjectError.ReadDeny)
                fake.errors shouldContain ("/denied/flow" to SubjectError.ReadDeny)
                fake.errors shouldContain ("/denied/fetched" to SubjectError.ReadDeny)
                fake.errors shouldContain ("/broken?error=1" to SubjectError.Unavailable)
            }
        }

        test("a settings bean refines a container") {
            val path = "/refined/X?filter=px%3E5&sort=px:number:descending"
            fake.request(path)
            eventually(TIMEOUT) {
                fake.publishedContainers shouldContain
                    (path to listOf("/refined/X-items/c", "/refined/X-items/b"))
            }
        }

        test("a log event has the path as a field and in its message") {
            val logger = LoggerFactory.getLogger(BINDER) as Logger
            val events = ListAppender<ILoggingEvent>().apply { start() }
            logger.addAppender(events)
            try {
                fake.request("/broken?day=1")
                eventually(TIMEOUT) {
                    val event = events.list.single { it.level == Level.WARN }
                    event.formattedMessage shouldBe "Unhandled exception in /broken?day=1"
                    event.keyValuePairs.associate { it.key to it.value } shouldBe
                        mapOf(LogField.PATH to "/broken?day=1")
                }
            } finally {
                logger.detachAppender(events)
            }
        }

        test("the log context of a method has the path while its flow and its fetch run") {
            val flow = "/context/flow?day=1"
            val fetched = "/context/fetched?day=1"
            fake.request(flow)
            fake.request(fetched)
            eventually(TIMEOUT) {
                fake.publishedJson shouldContain (flow to mapOf("method" to flow, "source" to flow))
                fake.publishedJsonImages shouldContain
                    (fetched to """{"method":"$fetched","source":"$fetched"}""")
            }
            MDC.get(LogField.PATH) shouldBe null
        }

        test("a container subject publishes element structure and serves row data on request") {
            fake.request("/book/X")
            eventually(TIMEOUT) {
                fake.publishedContainers shouldContain ("/book/X" to listOf("/book/X-items/1"))
            }

            fake.request("/book/X-items/1")
            eventually(TIMEOUT) {
                fake.publishedRecords shouldContain ("/book/X-items/1" to mapOf("px" to "100"))
            }
        }

        test("a method that returns a Fetched is called once and fetches for each request") {
            val controller = context.getBean(TestController::class.java)
            fake.request("/trade/1")
            eventually(TIMEOUT) {
                fake.publishedJsonImages shouldContain ("/trade/1" to """{"id":"1"}""")
            }
            fake.request("/trade/1")
            eventually(TIMEOUT) { controller.tradeFetches.get() shouldBe 2 }
            controller.tradeCalls.get() shouldBe 1
        }

        test("a method that returns a FetchedContainer serves the keys and fetches each row") {
            fake.request("/trades/X")
            eventually(TIMEOUT) {
                fake.publishedContainers shouldContain ("/trades/X" to listOf("/trades/X-items/1"))
            }
            fake.request("/trades/X-items/1")
            eventually(TIMEOUT) {
                fake.publishedRecords shouldContain
                    ("/trades/X-items/1" to mapOf("book" to "X", "key" to "1"))
            }
        }

        test("a method can return a Fetched that reads with publishers") {
            fake.request("/trade-flux/1")
            eventually(TIMEOUT) {
                fake.publishedJsonImages shouldContain ("/trade-flux/1" to """{"id":"1"}""")
            }
        }

        test("a request-stream channel returns a response derived from the client's message") {
            val responses = fake.openChannel("/echo/42")
            fake.sendToChannel("/echo/42", mapOf("ping" to "1"))
            eventually(TIMEOUT) { responses shouldContain mapOf("ping" to "1", "echoedBy" to "42") }
        }

        test("a bidirectional channel responds to each client message") {
            val responses = fake.openChannel("/chat/7")
            fake.sendToChannel("/chat/7", mapOf("m" to "a"))
            fake.sendToChannel("/chat/7", mapOf("m" to "b"))
            eventually(TIMEOUT) {
                responses shouldContain mapOf("m" to "a", "by" to "7")
                responses shouldContain mapOf("m" to "b", "by" to "7")
            }
        }

        test("a fire-and-forget channel returns an OK acknowledgement") {
            val responses = fake.openChannel("/submit")
            fake.sendToChannel("/submit", mapOf("x" to "1"))
            eventually(TIMEOUT) { responses shouldContain mapOf("Result" to "ok") }
        }

        test("a method with two patterns serves both patterns") {
            fake.request("/first/1")
            fake.request("/second/2")
            eventually(TIMEOUT) {
                fake.publishedJson shouldContain ("/first/1" to mapOf("id" to "1"))
                fake.publishedJson shouldContain ("/second/2" to mapOf("id" to "2"))
            }
        }

        test("when patterns overlap, the most specific pattern serves the subject") {
            fake.request("/overlap/any")
            fake.request("/overlap/exact")
            eventually(TIMEOUT) {
                fake.publishedJson shouldContain ("/overlap/any" to mapOf("by" to "wildcard"))
                fake.publishedJson shouldContain ("/overlap/exact" to mapOf("by" to "exact"))
            }
        }

        test("the method receives the username unchanged") {
            fake.request("/price/a+b")
            eventually(TIMEOUT) {
                fake.publishedJson shouldContain
                    ("/price/a+b" to mapOf("ccy" to "a+b", "bid" to "1.23"))
            }
        }

        test("the method receives a URL-decoded path variable") {
            fake.request("/first/a%2Fb")
            eventually(TIMEOUT) {
                fake.publishedJson shouldContain ("/first/a%2Fb" to mapOf("id" to "a/b"))
            }
        }

        test("when a method throws, the response comes from the exception handler") {
            fake.request("/throws")
            eventually(TIMEOUT) {
                fake.publishedJson shouldContain ("/throws" to mapOf("handled" to "bad"))
            }
        }

        test("the startup fails when a stream and a channel serve the same subject") {
            val failure =
                shouldThrow<ApplicationContextException> {
                    SpringApplicationBuilder(
                            TestConfig::class.java,
                            ConflictingController::class.java,
                            DataSourceAutoConfiguration::class.java,
                            DataSourceServerAutoConfiguration::class.java,
                        )
                        .web(WebApplicationType.NONE)
                        .run("--caplin.datasource.managed.discovery.hostname=localhost")
                        .close()
                }
            failure.cause?.message shouldContainText "/conflict/{key}"
        }

        mapOf(
                UnknownPattern::class.java to "pattern /unknown, and no handler method has it",
                WrongConfiguration::class.java to "The settings of /price/{ccy} are for",
            )
            .forEach { (configuration, message) ->
                test("the startup fails for the settings of ${configuration.simpleName}") {
                    val failure =
                        shouldThrow<ApplicationContextException> {
                            SpringApplicationBuilder(
                                    TestConfig::class.java,
                                    TestController::class.java,
                                    configuration,
                                    DataSourceAutoConfiguration::class.java,
                                    DataSourceServerAutoConfiguration::class.java,
                                )
                                .web(WebApplicationType.NONE)
                                .run("--caplin.datasource.managed.discovery.hostname=localhost")
                                .close()
                        }
                    failure.cause?.message shouldContainText message
                }
            }
    }

    @Configuration
    class UnknownPattern {
        @Bean fun settings() = BindingSettings<FetchedContainerConfig>("/unknown") { refine {} }
    }

    @Configuration
    class WrongConfiguration {
        @Bean fun settings() = BindingSettings<FetchedContainerConfig>("/price/{ccy}") { refine {} }
    }

    @DataService
    class ConflictingController {
        @DataMessageMapping("/conflict/{id}")
        fun stream(@DestinationVariable("id") id: String): Flow<Any> = flowOf(id)

        @DataMessageMapping("/conflict/{key}")
        fun channel(
            @DestinationVariable("key") key: String,
            @Payload messages: Flow<Map<String, String>>,
        ): Flow<Map<String, String>> = messages.map { it + ("by" to key) }
    }

    @DataService
    class TestController {
        @DataMessageMapping("/price/{ccy}")
        fun price(
            @IngressDestinationVariable(token = USER_ID, value = "ccy") ccy: String,
        ): Flow<Any> = flowOf(mapOf("ccy" to ccy, "bid" to "1.23"))

        @DataMessageMapping("/record/{ccy}", type = RECORD_GENERIC)
        fun record(
            @IngressDestinationVariable(token = USER_ID, value = "ccy") ccy: String,
        ): Flow<Map<String, String>> = flowOf(mapOf("ccy" to ccy, "bid" to "1.10"))

        @DataMessageMapping("/map/{id}", type = MAPPING)
        fun map(
            @IngressDestinationVariable(token = USER_ID, value = "id") id: String,
        ): Flow<Subject> = flowOf(Subject("real", id))

        @DataMessageMapping("/mapq/{id}", type = MAPPING)
        fun mapWithQuery(
            @IngressDestinationVariable(token = USER_ID, value = "id") id: String,
        ): Flow<Subject> = flowOf(Subject(listOf("real", id), mapOf("depth" to "5")))

        @DataMessageMapping("/ticks")
        fun ticks(): Flow<Any> =
            flowOf(mapOf("seq" to "1"), mapOf("seq" to "2"), mapOf("seq" to "3"))

        @DataMessageMapping("/refined/{id}", type = RECORD_GENERIC)
        fun refined(): FetchedContainer<Map<String, String>> =
            FetchedContainer(
                keys = { query ->
                    ContainerKeys.Rows(
                        mapOf("a" to "4", "b" to "6", "c" to "8", "d" to "9").mapValues { (_, px) ->
                            RowVersion(
                                1,
                                query.fields.associateWith { FieldValue.of(px) },
                            )
                        },
                    )
                },
                fetch = { null },
                changes = { flow { awaitCancellation() } },
            )

        @DataMessageMapping("/context/flow")
        fun contextOfFlow(): Flow<Any> {
            val path = MDC.get(LogField.PATH)
            return flow {
                withContext(Dispatchers.IO) { delay(1.milliseconds) }
                emit(mapOf("method" to path, "source" to MDC.get(LogField.PATH)))
                awaitCancellation()
            }
        }

        @DataMessageMapping("/context/fetched")
        fun contextOfFetched(): Fetched<Any> {
            val path = MDC.get(LogField.PATH)
            return Fetched(
                fetch = {
                    withContext(Dispatchers.IO) { delay(1.milliseconds) }
                    Versioned(mapOf("method" to path, "source" to MDC.get(LogField.PATH)), 1)
                },
                changes = { flow { awaitCancellation() } },
            )
        }

        @DataMessageMapping("/denied/method")
        fun deniedMethod(): Flow<Any> = throw SubjectException(SubjectError.ReadDeny)

        @DataMessageMapping("/denied/flow")
        fun deniedFlow(): Flow<Any> = flow { throw SubjectException(SubjectError.ReadDeny) }

        @DataMessageMapping("/denied/fetched")
        fun deniedFetched(): Fetched<Any> = throw SubjectException(SubjectError.ReadDeny)

        @DataMessageMapping("/broken") fun broken(): Flow<Any> = flow { error("boom") }

        @DataMessageMapping("/book/{id}", type = RECORD_GENERIC)
        fun book(
            @IngressDestinationVariable(token = USER_ID, value = "id") id: String,
        ): Flow<ContainerEvent<Map<String, String>>> = flow {
            emit(Upsert("1", mapOf("px" to "100")))
            awaitCancellation()
        }

        val tradeCalls = AtomicInteger()
        val tradeFetches = AtomicInteger()

        @DataMessageMapping("/trade/{id}")
        fun trade(@DestinationVariable("id") id: String): Fetched<Map<String, String>> {
            val _ = tradeCalls.incrementAndGet()
            return Fetched(
                fetch = {
                    val _ = tradeFetches.incrementAndGet()
                    Versioned(mapOf("id" to id), 1)
                },
                changes = { flow { awaitCancellation() } },
            )
        }

        @DataMessageMapping("/trades/{book}", type = RECORD_GENERIC)
        fun trades(
            @DestinationVariable("book") book: String,
        ): FetchedContainer<Map<String, String>> =
            FetchedContainer(
                keys = { ContainerKeys.Rows(mapOf("1" to RowVersion(1))) },
                fetch = { key -> Versioned(mapOf("book" to book, "key" to key), 1) },
                changes = { flow { awaitCancellation() } },
            )

        @DataMessageMapping("/trade-flux/{id}")
        fun tradeFlux(@DestinationVariable("id") id: String): Fetched<Map<String, String>> =
            fetched(
                fetch = { Mono.just(Versioned(mapOf("id" to id), 1)) },
                changes = { Flux.never() },
            )

        @DataMessageMapping("/echo/{id}")
        fun echo(
            @IngressDestinationVariable(token = USER_ID, value = "id") id: String,
            @Payload request: Map<String, String>,
        ): Flow<Map<String, String>> = flowOf(request + ("echoedBy" to id))

        @DataMessageMapping("/chat/{id}")
        fun chat(
            @IngressDestinationVariable(token = USER_ID, value = "id") id: String,
            @Payload messages: Flow<Map<String, String>>,
        ): Flow<Map<String, String>> = messages.map { it + ("by" to id) }

        @DataMessageMapping("/submit")
        fun submit(@Payload request: Map<String, String>) {
            // fire-and-forget: side effects only; the starter returns an OK acknowledgement
        }

        @DataMessageMapping("/first/{id}", "/second/{id}")
        fun twoPatterns(@DestinationVariable("id") id: String): Flow<Any> =
            flowOf(mapOf("id" to id))

        @DataMessageMapping("/overlap/{id}")
        fun wildcard(@DestinationVariable("id") id: String): Flow<Any> =
            flowOf(mapOf("by" to "wildcard"))

        @DataMessageMapping("/overlap/exact")
        fun exact(): Flow<Any> = flowOf(mapOf("by" to "exact"))

        @DataMessageMapping("/throws")
        fun throws(): Flow<Any> = throw IllegalArgumentException("bad")

        @MessageExceptionHandler
        fun handle(e: IllegalArgumentException): Flow<Any> = flowOf(mapOf("handled" to e.message))
    }

    @Configuration(proxyBeanMethods = false)
    class TestConfig {
        private val fake = FakeDataSource()

        @Bean fun fakeDataSource(): FakeDataSource = fake

        @Bean fun dataSource(): DataSource = fake.dataSource

        @Bean
        fun refinedSettings() =
            BindingSettings<FetchedContainerConfig>("/refined/{id}") {
                limit = { 2 }
                refine {}
            }

        @Bean fun objectMapper(): ObjectMapper = jacksonMapperBuilder().build()
    }

    private companion object {
        const val BINDER = "com.caplin.integration.datasourcex.reactive.core.Binder"
        val TIMEOUT = 5.seconds
    }
}
