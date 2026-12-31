package com.caplin.integration.datasourcex.reactive.kotlin

import app.cash.turbine.ReceiveTurbine
import app.cash.turbine.test
import app.cash.turbine.testIn
import app.cash.turbine.turbineScope
import com.caplin.integration.datasourcex.reactive.api.ContainerEvent
import com.caplin.integration.datasourcex.reactive.api.ContainerEvent.RowEvent
import com.caplin.integration.datasourcex.reactive.api.ContainerKeys
import com.caplin.integration.datasourcex.reactive.api.RowVersion
import com.caplin.integration.datasourcex.util.SimpleDataSourceConfig.Peer
import com.caplin.integration.datasourcex.util.SimpleDataSourceConfig.Peer.Outgoing
import com.caplin.integration.datasourcex.util.SimpleDataSourceFactory
import com.caplin.integration.datasourcex.util.Subject
import com.caplin.integration.datasourcex.util.store.Versioned
import com.caplin.integration.kotest.LiberatorContainerExtension
import com.caplin.integration.kotest.LiberatorContainerExtension.DefaultContainerConfig
import com.caplin.integration.streamlinkx.ContainerChange.Clear
import com.caplin.integration.streamlinkx.ContainerChange.RowChange.Added
import com.caplin.integration.streamlinkx.ContainerChange.RowChange.Removed
import com.caplin.integration.streamlinkx.ErrorEvent
import com.caplin.integration.streamlinkx.Event
import com.caplin.integration.streamlinkx.StreamLinkConnection
import com.caplin.integration.streamlinkx.StreamLinkConnection.Companion.getSubject
import com.caplin.integration.streamlinkx.UpdateEvent
import com.caplin.integration.streamlinkx.filterIsUpdate
import io.kotest.assertions.nondeterministic.eventually
import io.kotest.core.extensions.install
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout

private typealias Fields = Map<String, String>

private const val SERVICE = "fetched-test"
private val TIMEOUT = 30.seconds

/** The database row behind one Subject. A test completes each fetch when [isManual] is set. */
private class Source {
    @Volatile var current: Versioned<Fields>? = null
    @Volatile var isManual = false
    val changes = MutableSharedFlow<Versioned<Fields>>(extraBufferCapacity = 64)
    val fetches = Channel<CompletableDeferred<Versioned<Fields>?>>(Channel.UNLIMITED)
    val fetchCount = AtomicInteger()
    val cancelledCount = AtomicInteger()

    suspend fun fetch(): Versioned<Fields>? {
        val _ = fetchCount.incrementAndGet()
        if (!isManual) return current
        val result = CompletableDeferred<Versioned<Fields>?>()
        fetches.send(result)
        try {
            return result.await()
        } catch (e: kotlinx.coroutines.CancellationException) {
            val _ = cancelledCount.incrementAndGet()
            throw e
        }
    }
}

/** The database rows behind one Container. */
private class Table {
    val rows = ConcurrentHashMap<String, Source>()
    val changes = MutableSharedFlow<Versioned<RowEvent<Fields>>>(extraBufferCapacity = 64)

    fun put(key: String, value: Fields, version: Long) {
        rows.getOrPut(key, ::Source).current = Versioned(value, version)
    }

    fun keys(): Map<String, RowVersion> =
        rows.mapNotNull { (key, row) -> row.current?.let { key to RowVersion(it.version) } }.toMap()
}

/** Serves Fetched bindings to two real Liberators. The second Liberator is the late peer. */
class FetchedLiberatorTest :
    FunSpec({
        timeout = 60.seconds.inWholeMilliseconds

        fun fields() =
            checkNotNull(FetchedLiberatorTest::class.java.getResourceAsStream("/fields.conf"))

        // LIBERATOR_BASE_IMAGE names another copy of the image, for a machine without access to the
        // default registry.
        fun liberatorExtension() =
            LiberatorContainerExtension(
                System.getenv("LIBERATOR_BASE_IMAGE")?.let {
                    DefaultContainerConfig(adapterConfig = fields(), baseImage = it)
                } ?: DefaultContainerConfig(adapterConfig = fields()),
            )

        val first = install(liberatorExtension())
        val second = install(liberatorExtension())
        val proxy = DroppableProxy(second.containerState.host, second.dataSourcePort)
        autoClose(proxy)

        val sources = ConcurrentHashMap<String, Source>()
        val tables = ConcurrentHashMap<String, Table>()
        fun source(id: String) = sources.getOrPut(id, ::Source)
        fun table(id: String) = tables.getOrPut(id, ::Table)

        val cachedRows =
            MutableSharedFlow<ContainerEvent<Fields>>(replay = 16, extraBufferCapacity = 16)

        val dataSource =
            SimpleDataSourceFactory.createDataSource(
                Peer(
                    name = "fetched",
                    outgoing =
                        listOf(
                            Outgoing(first.containerState.host, first.dataSourcePort, true),
                            Outgoing("localhost", proxy.localPort, true),
                        ),
                    extraConfig = fields().reader().readText(),
                ),
            )
        autoClose(dataSource)

        dataSource.bind {
            to(SERVICE, { discardTimeout = Duration.ofSeconds(1) }) {
                fetched {
                    json {
                        pattern(
                            "/JSON/{id}",
                            fetch = { source(pathVariables.getValue("id")).fetch() },
                            changes = { source(pathVariables.getValue("id")).changes },
                        )
                    }
                    record {
                        pattern(
                            "/RECORD/{id}",
                            fetch = { source(pathVariables.getValue("id")).fetch() },
                            changes = { source(pathVariables.getValue("id")).changes },
                        )
                    }
                }
                activeContainer {
                    record {
                        pattern("/CACHEDBOOK/{id}", { refine {} }) { cachedRows }
                    }
                }
                fetchedContainer {
                    json {
                        pattern(
                            "/JSONBOOK/{id}",
                            keys = {
                                ContainerKeys.Rows(table(pathVariables.getValue("id")).keys())
                            },
                            fetch = { key ->
                                table(pathVariables.getValue("id")).rows[key]?.fetch()
                            },
                            changes = { table(pathVariables.getValue("id")).changes },
                        )
                    }
                    record {
                        pattern(
                            "/BOOK/{id}",
                            keys = {
                                ContainerKeys.Rows(table(pathVariables.getValue("id")).keys())
                            },
                            fetch = { key ->
                                table(pathVariables.getValue("id")).rows[key]?.fetch()
                            },
                            changes = { table(pathVariables.getValue("id")).changes },
                        )
                    }
                }
            }
        }
        dataSource.start()

        val early = first.connect("early")
        val late = second.connect("late")
        autoClose(early)
        autoClose(late)

        beforeSpec {
            withTimeout(60.seconds) {
                listOf(early, late).forEach {
                    it.awaitConnected()
                    it.awaitServiceUp(SERVICE)
                }
            }
        }

        fun price(value: String) = mapOf("price" to value)

        test("a late Liberator receives the current order of a Cached container") {
            suspend fun StreamLinkConnection.shows(vararg keys: String) {
                val subject =
                    Subject(listOf("CACHEDBOOK", "1"), mapOf("sort" to "price:number:ascending"))
                val rows = mutableListOf<String>()
                val _ =
                    withTimeout(TIMEOUT) {
                        getContainer(subject).filterIsUpdate().first { change ->
                            when (change) {
                                is Added ->
                                    rows.add(
                                        change.index,
                                        change.path.value.substringAfterLast('/'),
                                    )
                                is Removed -> {
                                    val _ = rows.removeAt(change.index)
                                }
                                Clear -> rows.clear()
                            }
                            rows == keys.toList()
                        }
                    }
            }
            listOf("1" to "10", "2" to "20", "3" to "30").forEach { (key, value) ->
                cachedRows.emit(RowEvent.Upsert(key, price(value)))
            }
            coroutineScope {
                // The first client keeps the structure open.
                val open = launch {
                    early
                        .getContainer(
                            Subject(
                                listOf("CACHEDBOOK", "1"),
                                mapOf("sort" to "price:number:ascending"),
                            ),
                        )
                        .collect {}
                }
                early.shows("1", "2", "3")
                cachedRows.emit(RowEvent.Upsert("1", price("25")))
                early.shows("2", "1", "3")
                late.shows("2", "1", "3")
                open.cancel()
            }
        }

        test("a late Liberator causes a new fetch and receives the latest value") {
            val source = source("late").apply { current = Versioned(price("10"), 1) }
            turbineScope(TIMEOUT) {
                val a = early.json("late").testIn(this)
                a.awaitItem() shouldBe price("10")

                source.current = Versioned(price("11"), 2)
                late.json("late").first() shouldBe price("11")
                a.awaitItem() shouldBe price("11")
                source.fetchCount.get() shouldBe 2
                a.cancelAndIgnoreRemainingEvents()
            }
        }

        test("a change that arrives during a fetch reaches both clients, and the result does not") {
            val source = source("overtake").apply { current = Versioned(price("10"), 1) }
            turbineScope(TIMEOUT) {
                val a = early.json("overtake").testIn(this)
                a.awaitItem() shouldBe price("10")

                source.isManual = true
                val b = late.json("overtake").testIn(this)
                val fetch = source.fetches.receive()
                source.changes.emit(Versioned(price("11"), 2))
                a.awaitItem() shouldBe price("11")
                b.awaitItem() shouldBe price("11")

                val _ = fetch.complete(Versioned(price("10"), 1))
                delay(500.milliseconds)
                a.expectNoEvents()
                b.expectNoEvents()
                a.cancelAndIgnoreRemainingEvents()
                b.cancelAndIgnoreRemainingEvents()
            }
        }

        test("an out-of-date result causes another fetch") {
            val source = source("stale").apply { current = Versioned(price("11"), 2) }
            turbineScope(TIMEOUT) {
                val a = early.json("stale").testIn(this)
                a.awaitItem() shouldBe price("11")

                source.isManual = true
                val b = late.json("stale").testIn(this)
                val _ = source.fetches.receive().complete(Versioned(price("10"), 1))
                val _ = source.fetches.receive().complete(Versioned(price("12"), 3))
                b.awaitItem() shouldBe price("12")
                a.awaitItem() shouldBe price("12")
                a.cancelAndIgnoreRemainingEvents()
                b.cancelAndIgnoreRemainingEvents()
            }
        }

        test("a field that a newer JSON value leaves out is cleared") {
            val source =
                source("json-clear").apply {
                    current = Versioned(mapOf("price" to "10", "note" to "x"), 1)
                }
            turbineScope(TIMEOUT) {
                val a = early.json("json-clear").testIn(this)
                val b = late.json("json-clear").testIn(this)
                a.awaitItem() shouldBe mapOf("price" to "10", "note" to "x")
                b.awaitItem() shouldBe mapOf("price" to "10", "note" to "x")
                source.changes.emit(Versioned(price("11"), 2))
                a.awaitItem() shouldBe price("11")
                b.awaitItem() shouldBe price("11")
                a.cancelAndIgnoreRemainingEvents()
                b.cancelAndIgnoreRemainingEvents()
            }
        }

        test("a field that a newer record leaves out is cleared") {
            val source =
                source("record-clear").apply {
                    current = Versioned(mapOf("price" to "10", "note" to "x"), 1)
                }
            turbineScope(TIMEOUT) {
                val a = early.record("RECORD", "record-clear").testIn(this)
                val b = late.record("RECORD", "record-clear").testIn(this)
                a.awaitItem()["note"] shouldBe "x"
                b.awaitItem()["note"] shouldBe "x"
                source.changes.emit(Versioned(price("11"), 2))
                a.awaitItem()["price"] shouldBe "11"
                b.awaitItem()["price"] shouldBe "11"

                // Another client of each Liberator receives the record that the Liberator holds.
                listOf(first, second).forEach { liberator ->
                    liberator.connect("other").use { other ->
                        withTimeout(TIMEOUT) {
                            other.awaitConnected()
                            val held = other.record("RECORD", "record-clear").first()
                            held["price"] shouldBe "11"
                            held["note"] shouldBe null
                        }
                    }
                }
                a.cancelAndIgnoreRemainingEvents()
                b.cancelAndIgnoreRemainingEvents()
            }
        }

        test("a fetch that throws sends an error") {
            source("throws").isManual = true
            early.getSubject<Fields>(Subject("JSON", "throws")).test(TIMEOUT) {
                source("throws")
                    .fetches
                    .receive()
                    .completeExceptionally(
                        IllegalStateException("No connection"),
                    ) shouldBe true
                awaitErrorEvent()
                cancelAndIgnoreRemainingEvents()
            }
        }

        test("a fetch that hangs for a late Liberator ends at the timeout of that Liberator") {
            val source = source("hangs").apply { current = Versioned(price("10"), 1) }
            turbineScope(TIMEOUT) {
                val a = early.getSubject<Fields>(Subject("JSON", "hangs")).testIn(this)
                a.awaitUpdate() shouldBe price("10")

                source.isManual = true
                late.getSubject<Fields>(Subject("JSON", "hangs")).test(TIMEOUT) {
                    val _ = source.fetches.receive()
                    awaitErrorEvent()
                    cancelAndIgnoreRemainingEvents()
                }
                eventually(5.seconds) { source.cancelledCount.get() shouldBe 1 }

                source.isManual = false
                late.json("hangs").first() shouldBe price("10")
                source.changes.emit(Versioned(price("11"), 2))
                a.awaitUpdate() shouldBe price("11")
                a.cancelAndIgnoreRemainingEvents()
            }
        }

        test("a fetch that throws for a late Liberator leaves the value of the first Liberator") {
            val source = source("late-throws").apply { current = Versioned(price("10"), 1) }
            turbineScope(TIMEOUT) {
                val a = early.getSubject<Fields>(Subject("JSON", "late-throws")).testIn(this)
                a.awaitUpdate() shouldBe price("10")

                source.isManual = true
                late.getSubject<Fields>(Subject("JSON", "late-throws")).test(TIMEOUT) {
                    val _ =
                        source.fetches
                            .receive()
                            .completeExceptionally(IllegalStateException("No connection"))
                    awaitErrorEvent()
                    cancelAndIgnoreRemainingEvents()
                }
                source.changes.emit(Versioned(price("11"), 2))
                a.awaitUpdate() shouldBe price("11")
                a.cancelAndIgnoreRemainingEvents()
            }
        }

        test("the last discard cancels a fetch") {
            val source = source("discard").apply { isManual = true }
            val _ =
                turbineScope(TIMEOUT) {
                    val a = early.json("discard").testIn(this)
                    val _ = source.fetches.receive()
                    a.cancelAndIgnoreRemainingEvents()
                }
            // The Liberator also discards at its request timeout, which is 10 seconds. The fetch
            // must end before that time.
            eventually(5.seconds) { source.cancelledCount.get() shouldBe 1 }
        }

        test("a row that is removed during a fetch stays removed on both Liberators") {
            val table = table("removed").apply { put("1", price("10"), 1) }
            // StreamLink requests each Row that a Container inserts.
            val row = table.rows.getValue("1").apply { isManual = true }
            turbineScope(TIMEOUT) {
                val a = early.rows("removed").testIn(this)
                val b = late.rows("removed").testIn(this)
                a.awaitItem() shouldBe "+1"
                b.awaitItem() shouldBe "+1"

                val value = early.record("BOOK", "removed-items", "1").testIn(this)
                val fetch = row.fetches.receive()
                table.changes.emit(Versioned(RowEvent.Remove("1"), 2))
                a.awaitItem() shouldBe "-1"
                b.awaitItem() shouldBe "-1"

                val _ = fetch.complete(Versioned(price("10"), 1))
                delay(500.milliseconds)
                value.expectNoEvents()
                a.expectNoEvents()
                b.expectNoEvents()
                listOf(a, b, value).forEach { it.cancelAndIgnoreRemainingEvents() }
            }
        }

        test(
            "a JSON container fetches its rows again for a late Liberator, and sends each change",
        ) {
            val table = table("json").apply { put("1", mapOf("price" to "10", "note" to "x"), 1) }
            val source = table.rows.getValue("1")
            turbineScope(TIMEOUT) {
                val rowsA = early.rows("json", "JSONBOOK").testIn(this)
                rowsA.awaitItem() shouldBe "+1"
                val a = early.json("JSONBOOK", "json-items", "1").testIn(this)
                a.awaitItem() shouldBe mapOf("price" to "10", "note" to "x")
                val fetches = source.fetchCount.get()

                val rowsB = late.rows("json", "JSONBOOK").testIn(this)
                rowsB.awaitItem() shouldBe "+1"
                val b = late.json("JSONBOOK", "json-items", "1").testIn(this)
                b.awaitItem() shouldBe mapOf("price" to "10", "note" to "x")
                source.fetchCount.get() shouldBe fetches + 1

                table.changes.emit(Versioned(RowEvent.Upsert("1", price("11")), 2))
                a.awaitItem() shouldBe price("11")
                b.awaitItem() shouldBe price("11")

                table.put("2", price("20"), 1)
                table.changes.emit(Versioned(RowEvent.Upsert("2", price("20")), 1))
                rowsA.awaitItem() shouldBe "+2"
                rowsB.awaitItem() shouldBe "+2"
                late.json("JSONBOOK", "json-items", "2").first() shouldBe price("20")

                table.changes.emit(Versioned(RowEvent.Remove("1"), 3))
                rowsA.awaitItem() shouldBe "-1"
                rowsB.awaitItem() shouldBe "-1"
                listOf(a, b, rowsA, rowsB).forEach { it.cancelAndIgnoreRemainingEvents() }
            }
        }

        // This test stays last, because the proxy drops the second Liberator.
        test("a Liberator that connects again causes a new fetch of its rows") {
            val table = table("reconnect").apply { put("1", price("10"), 1) }
            turbineScope(TIMEOUT) {
                val a = early.record("BOOK", "reconnect-items", "1").testIn(this)
                val rowsA = early.rows("reconnect").testIn(this)
                val rowsB = late.rows("reconnect").testIn(this)
                val b = late.record("BOOK", "reconnect-items", "1").testIn(this)
                rowsA.awaitItem() shouldBe "+1"
                rowsB.awaitItem() shouldBe "+1"
                a.awaitItem()["price"] shouldBe "10"
                b.awaitItem()["price"] shouldBe "10"

                proxy.drop()
                delay(1.seconds)
                table.put("1", price("11"), 2)
                table.changes.emit(Versioned(RowEvent.Upsert("1", price("11")), 2))
                a.awaitItem()["price"] shouldBe "11"
                val fetches = table.rows.getValue("1").fetchCount.get()

                proxy.restore()
                b.awaitItem()["price"] shouldBe "11"
                table.rows.getValue("1").fetchCount.get() shouldBe fetches + 1
                listOf(a, b, rowsA, rowsB).forEach { it.cancelAndIgnoreRemainingEvents() }
            }
        }
    })

private fun StreamLinkConnection.json(id: String): Flow<Fields> = json("JSON", id)

private fun StreamLinkConnection.json(first: String, vararg rest: String): Flow<Fields> =
    getSubject<Fields>(Subject(first, *rest)).filterIsUpdate()

private fun StreamLinkConnection.record(vararg path: String): Flow<Fields> =
    getSubject(Subject(*path)).filterIsUpdate()

/** The Rows that the Container inserts (`+key`) and removes (`-key`). */
private fun StreamLinkConnection.rows(id: String, container: String = "BOOK"): Flow<String> =
    kotlinx.coroutines.flow.flow {
        getContainer(Subject(container, id)).filterIsUpdate().collect { change ->
            when (change) {
                is Added -> emit("+${change.path.value.substringAfterLast('/')}")
                is Removed -> emit("-${change.path.value.substringAfterLast('/')}")
                else -> {}
            }
        }
    }

private suspend fun ReceiveTurbine<Event<Fields>>.awaitErrorEvent() {
    while (true) if (awaitItem() is ErrorEvent) return
}

/** Returns the next value. Fails when the peer receives an error first. */
private suspend fun ReceiveTurbine<Event<Fields>>.awaitUpdate(): Fields {
    while (true) {
        val event = awaitItem()
        if (event is UpdateEvent) return event.payload
        check(event !is ErrorEvent) { "Received $event" }
    }
}
