package com.caplin.integration.datasourcex.reactive.kotlin

import com.caplin.integration.datasourcex.reactive.api.ContainerConfig
import com.caplin.integration.datasourcex.reactive.api.ContainerEvent
import com.caplin.integration.datasourcex.reactive.api.ContainerEvent.RowEvent
import com.caplin.integration.datasourcex.reactive.api.ContainerKeys
import com.caplin.integration.datasourcex.reactive.api.ContainerQuery
import com.caplin.integration.datasourcex.reactive.api.FieldType
import com.caplin.integration.datasourcex.reactive.api.FieldValue
import com.caplin.integration.datasourcex.reactive.api.InsertAt
import com.caplin.integration.datasourcex.reactive.api.RowOrder
import com.caplin.integration.datasourcex.reactive.api.RowVersion
import com.caplin.integration.datasourcex.util.ObjectMappingToken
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
import com.caplin.integration.streamlinkx.StatusEvent
import com.caplin.integration.streamlinkx.StreamLinkConnection
import com.caplin.integration.streamlinkx.StreamLinkConnection.Companion.getSubject
import com.caplin.integration.streamlinkx.UpdateEvent
import com.caplin.integration.streamlinkx.filterIsUpdate
import com.caplin.streamlink.SubscriptionStatusType
import io.kotest.assertions.nondeterministic.eventually
import io.kotest.core.extensions.install
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout

private typealias Record = Map<String, String>

private const val SERVICE = "refined-test"

/** The records of the integration tests of the Refiner. The key of each record is its index. */
private val RECORDS: List<Record> =
    listOf(
            listOf("IBM", "B", "5", "25", "USDEUR"),
            listOf("IBM", "A", "7", "25", "EURUSD"),
            listOf("IBM", null, "5", "27", "EURGBP"),
            listOf("IBM", "A", "7", "27", "EUSDT"),
            listOf("IBM", "A", "5.00", "25.00", "EUR_USD"),
            listOf("IBM", "A", "5.00", "24.99", "USD_ABC"),
            listOf("iBM", "A", "5.00", "24.99", "EUR_USDT"),
            listOf("IBM", "B", "5.01", "25.01", "EURUSD"),
            listOf("IBM", "A", "4.99", "24.99", "EUS_DT"),
            listOf("IBM", "B", "NAN", "NAN", "USD"),
            listOf("IBM", "A", "-5", "-25", "USDT"),
            listOf(null, "A", "-5", "-25", "EUR/USD"),
            listOf(null, null, "0", "-25", ""),
            listOf(null, "B", "-4", null, null),
            listOf(null, null, "-5", "10", "USD.GBP"),
            listOf(null, null, null, null, "EUR:USD"),
        )
        .map { values ->
            listOf("FullName", "Department", "Bid", "Ask", "Currency")
                .zip(values)
                .mapNotNull { (name, value) -> value?.let { name to it } }
                .toMap()
        }

/** The rows of one Container. A test changes them. */
private class Rows(initial: Map<String, Record>) {
    private val lock = ReentrantLock()
    private val current = initial.mapValuesTo(linkedMapOf()) { Versioned(it.value, 1) }
    private var version = 1L
    val changes = MutableSharedFlow<Versioned<RowEvent<Record>>>(extraBufferCapacity = 64)

    fun snapshot(): Map<String, Versioned<Record>> = lock.withLock { current.toMap() }

    suspend fun put(key: String, row: Record) {
        val value = lock.withLock { Versioned(row, ++version).also { current[key] = it } }
        changes.emit(Versioned(RowEvent.Upsert(key, row), value.version))
    }

    suspend fun set(key: Int, field: String, value: String) =
        put("$key", snapshot().getValue("$key").value + (field to value))

    suspend fun remove(key: String) {
        val removed = lock.withLock {
            val _ = current.remove(key)
            ++version
        }
        changes.emit(Versioned(RowEvent.Remove(key), removed))
    }
}

/** Runs the scenarios of the Refiner against a Liberator, with Cached and Fetched Containers. */
class RefinedLiberatorTest :
    FunSpec({
        timeout = 60.seconds.inWholeMilliseconds

        fun fields() =
            checkNotNull(RefinedLiberatorTest::class.java.getResourceAsStream("/fields.conf"))
        val containerConfig =
            System.getenv("LIBERATOR_BASE_IMAGE")?.let {
                DefaultContainerConfig(adapterConfig = fields(), baseImage = it)
            } ?: DefaultContainerConfig(adapterConfig = fields())
        val liberator = install(LiberatorContainerExtension(containerConfig))
        val secondConfig =
            System.getenv("LIBERATOR_BASE_IMAGE")?.let {
                DefaultContainerConfig(adapterConfig = fields(), baseImage = it)
            } ?: DefaultContainerConfig(adapterConfig = fields())
        val secondLiberator = install(LiberatorContainerExtension(secondConfig))

        val tables = ConcurrentHashMap<String, Rows>()
        fun table(id: String) =
            tables.getOrPut(id) {
                Rows(RECORDS.withIndex().associate { (index, record) -> "$index" to record })
            }

        fun events(id: String): Flow<ContainerEvent<Record>> = flow {
            val rows = table(id)
            emitAll(
                flow {
                    rows.changes
                        .onSubscription {
                            rows.snapshot().forEach { (key, row) ->
                                emit(Versioned(RowEvent.Upsert(key, row.value), row.version))
                            }
                        }
                        .collect { emit(it.value) }
                },
            )
        }

        fun keys(id: String, query: ContainerQuery) =
            ContainerKeys.Rows(
                table(id).snapshot().mapValues { (_, row) ->
                    RowVersion(
                        row.version,
                        query.fields.associateWith {
                            row.value[it.removePrefix("$.")]?.let(FieldValue::of)
                        },
                    )
                },
            )

        val dataSource =
            SimpleDataSourceFactory.createDataSource(
                Peer(
                    name = "refined",
                    outgoing =
                        listOf(liberator, secondLiberator).map {
                            Outgoing(it.containerState.host, it.dataSourcePort, true)
                        },
                    extraConfig = fields().reader().readText(),
                ),
            )
        autoClose(dataSource)

        val refined: ContainerConfig.() -> Unit = {
            refine {
                refinerPrefix = "/FILTER"
                fieldTypes = mapOf("Currency" to FieldType.CURRENCY_PAIR)
            }
        }
        val byUser: ContainerConfig.() -> Unit = {
            refined()
            objectMappings = mapOf("user" to ObjectMappingToken.USER_ID)
        }
        val typed: ContainerConfig.() -> Unit = {
            refined()
            limit = { 4 }
            insertAt = InsertAt.HEAD
            refine {
                fieldTypes =
                    mapOf(
                        "at" to FieldType.INSTANT,
                        "tenor" to FieldType.ordered("tenor", "1W", "1M", "3M", "1Y"),
                    )
            }
        }

        dataSource.bind {
            to(SERVICE) {
                active {
                    mapping {
                        listOf("CACHED", "FETCHED").forEach { kind ->
                            pattern(
                                "/$kind/DESK/{user}/BLOTTER",
                                {
                                    objectMappings = mapOf("user" to ObjectMappingToken.USER_ID)
                                    refinerPrefix = "/FILTER"
                                },
                            ) {
                                val target = Subject(listOf(kind, "READONLY"), queryParameters)
                                flow {
                                    emit(target)
                                    awaitCancellation()
                                }
                            }
                        }
                    }
                }
                activeContainer {
                    record {
                        pattern("/CACHED/{id}", { refined() }) {
                            events(pathVariables.getValue("id"))
                        }
                        pattern("/CACHED/USER/{user}/BOOK", { byUser() }) {
                            events(pathVariables.getValue("user"))
                        }
                        pattern("/CACHED/TOOMANY/{id}") {
                            flow {
                                emit(ContainerEvent.Empty("Too many results"))
                                awaitCancellation()
                            }
                        }
                        pattern("/CACHED/TYPED/{id}", { typed() }) {
                            events(pathVariables.getValue("id"))
                        }
                    }
                    json {
                        pattern("/CACHED/JSON/{id}", { refined() }) {
                            events(pathVariables.getValue("id"))
                        }
                    }
                }
                fetchedContainer {
                    record {
                        pattern(
                            "/FETCHED/{id}",
                            { refined() },
                            keys = { keys(pathVariables.getValue("id"), it) },
                            fetch = { table(pathVariables.getValue("id")).snapshot()[it] },
                            changes = { table(pathVariables.getValue("id")).changes },
                        )
                        pattern(
                            "/FETCHED/USER/{user}/BOOK",
                            { byUser() },
                            keys = { keys(pathVariables.getValue("user"), it) },
                            fetch = { table(pathVariables.getValue("user")).snapshot()[it] },
                            changes = { table(pathVariables.getValue("user")).changes },
                        )
                        pattern(
                            "/FETCHED/TOOMANY/{id}",
                            keys = { ContainerKeys.Empty("Too many results") },
                            fetch = { null },
                            changes = { flow { awaitCancellation() } },
                        )
                        pattern(
                            "/FETCHED/TYPED/{id}",
                            { typed() },
                            keys = { keys(pathVariables.getValue("id"), it) },
                            fetch = { table(pathVariables.getValue("id")).snapshot()[it] },
                            changes = { table(pathVariables.getValue("id")).changes },
                        )
                    }
                    record {
                        pattern(
                            "/FETCHED/PLACED/{id}",
                            { refined() },
                            keys = { query ->
                                ContainerKeys.Rows(
                                    keys(pathVariables.getValue("id"), query).versions.mapValues {
                                        (key, row) ->
                                        RowVersion(
                                            row.version,
                                            row.fields,
                                            RowOrder(key.toLong()),
                                        )
                                    },
                                )
                            },
                            fetch = { table(pathVariables.getValue("id")).snapshot()[it] },
                            changes = {
                                table(pathVariables.getValue("id")).changes.map { change ->
                                    when (val event = change.value) {
                                        is RowEvent.Remove -> change
                                        is RowEvent.Upsert ->
                                            Versioned(
                                                RowEvent.Upsert(
                                                    event.key,
                                                    event.value,
                                                    // A change of row 21 does not state its place.
                                                    event.key
                                                        .takeIf { it != "21" }
                                                        ?.let { RowOrder(it.toLong()) },
                                                ),
                                                change.version,
                                            )
                                    }
                                }
                            },
                        )
                    }
                    json {
                        pattern(
                            "/FETCHED/JSON/{id}",
                            { refined() },
                            keys = { keys(pathVariables.getValue("id"), it) },
                            fetch = { table(pathVariables.getValue("id")).snapshot()[it] },
                            changes = { table(pathVariables.getValue("id")).changes },
                        )
                    }
                }
            }
        }
        dataSource.start()

        val client = liberator.connect("joe")
        autoClose(client)
        val secondClient = secondLiberator.connect("jane")
        autoClose(secondClient)
        beforeSpec {
            withTimeout(60.seconds) {
                listOf(client, secondClient).forEach {
                    it.awaitConnected()
                    it.awaitServiceUp(SERVICE)
                }
            }
        }

        fun query(filter: String?, sort: String?) = buildMap {
            filter?.let { put("filter", it) }
            sort?.let { put("sort", it) }
        }

        test("a row that starts to match goes to the place that the adapter states") {
            val rows = table("placed")
            RECORDS.indices.forEach { rows.remove("$it") }
            listOf("20", "21", "22").forEach {
                rows.put(it, mapOf("FullName" to "ON", "Ask" to "1"))
            }
            rows.set(21, "FullName", "OFF")
            suspend fun open(query: Map<String, String>, block: suspend OpenBook.() -> Unit) =
                coroutineScope {
                    val subject = Subject(listOf("FETCHED", "PLACED", "placed"), query)
                    val book = OpenBook(this, client, subject)
                    book.block()
                    book.job.cancel()
                }

            open(mapOf("filter" to "FullName=ON")) {
                shows(20, 22)
                rows.set(21, "FullName", "ON")
                shows(20, 21, 22)
                rows.set(21, "FullName", "OFF")
                shows(20, 22)
                rows.set(21, "FullName", "ON")
                shows(20, 21, 22)
                rows.put("10", mapOf("FullName" to "ON", "Ask" to "1"))
                shows(10, 20, 21, 22)
            }
            open(mapOf("sort" to "Ask:number:descending")) {
                shows(22, 21, 20, 10)
                rows.set(21, "Ask", "2")
                shows(21, 22, 20, 10)
            }
            open(emptyMap()) {
                shows(10, 20, 21, 22)
                rows.put("5", mapOf("FullName" to "ON", "Ask" to "1"))
                shows(5, 10, 20, 21, 22)
            }
        }

        listOf("CACHED", "FETCHED").forEach { kind ->
            /** Opens a structure, runs [block], and closes the structure. */
            suspend fun open(
                id: List<String>,
                filter: String? = null,
                sort: String? = null,
                connection: StreamLinkConnection = client,
                block: suspend OpenBook.() -> Unit = {},
            ) = coroutineScope {
                val book =
                    OpenBook(this, connection, Subject(listOf(kind) + id, query(filter, sort)))
                book.block()
                book.job.cancel()
            }

            suspend fun check(filter: String?, sort: String?, vararg expected: Int) =
                open(listOf("READONLY"), filter, sort) { shows(*expected) }

            context(kind) {
                test("row updates change a filtered structure") {
                    val rows = table("$kind-updates")
                    open(
                        listOf("$kind-updates"),
                        "FullName#IBM.*&Bid<=5&(Ask<=25|Ask=27)",
                    ) {
                        shows(0, 2, 4, 5, 6, 8, 10)
                        rows.set(0, "Ask", "25.01")
                        rows.set(1, "Bid", "5.00")
                        shows(1, 2, 4, 5, 6, 8, 10)
                        rows.put("16", RECORDS[0])
                        shows(1, 2, 4, 5, 6, 8, 10, 16)
                        rows.remove("16")
                        shows(1, 2, 4, 5, 6, 8, 10)
                    }
                }

                test(
                    "a second Liberator receives the current refined structure, then its changes",
                ) {
                    val rows = table("$kind-peers")
                    listOf("20" to "1", "21" to "2", "22" to "3").forEach { (key, ask) ->
                        rows.put(key, mapOf("FullName" to "PEER", "Ask" to ask))
                    }
                    val id = listOf("$kind-peers")
                    val sort = "Ask:number:ascending"
                    open(id, "FullName=PEER", sort) {
                        val first = this
                        first.shows(20, 21, 22)
                        rows.set(20, "Ask", "9")
                        rows.set(21, "FullName", "OTHER")
                        first.shows(22, 20)

                        open(id, "FullName=PEER", sort, secondClient) {
                            val second = this
                            second.shows(22, 20)
                            rows.set(20, "Ask", "0")
                            rows.set(21, "FullName", "PEER")
                            rows.remove("22")
                            first.shows(20, 21)
                            second.shows(20, 21)
                        }

                        // The first Liberator keeps its structure when the second discards it.
                        rows.set(20, "Ask", "5")
                        first.shows(21, 20)
                    }
                }

                test("a row that loses the field matches the missing operator") {
                    val rows = table("$kind-missing")
                    open(listOf("$kind-missing"), "FullName!") {
                        shows(11, 12, 13, 14, 15)
                        rows.put("1", emptyMap())
                        shows(1, 11, 12, 13, 14, 15)
                        rows.put("3", RECORDS[3] - "FullName")
                        shows(1, 3, 11, 12, 13, 14, 15)
                        rows.set(13, "FullName", "IBM")
                        rows.set(15, "FullName", "IbM")
                        shows(1, 3, 11, 12, 14)
                    }
                }

                test("a filter with a sort") {
                    check("Ask<25&Bid>=5", "FullName:text:ascending", 5, 6)
                    check("Bid>4", "Bid:number:descending", 3, 1, 7, 6, 5, 4, 2, 0, 8)
                    check(
                        "FullName#IBM.*&Bid<=5&(Ask<=25|Ask=27)",
                        "Bid:number:descending,FullName:text:descending",
                        *intArrayOf(6, 5, 4, 2, 0, 8, 10),
                    )
                    check("FullName!&(Bid<0|Bid!)", "Ask:number:descending", 14, 11, 15, 13)
                }

                test("a filter names the type of a field") {
                    check("text:Bid>5&text:Ask>25", null, 3, 4, 7, 9)
                    check("number:Bid>5&number:Ask>25", null, 3, 7)
                    check("text:FullName<a&number:Ask<25", null, 5, 8, 10)
                }

                test("an adapter declares a type for currency pairs") {
                    val eurUsd = intArrayOf(1, 4, 6, 7, 11, 15)
                    check("currency_pair:Currency=EURUSD", null, *eurUsd)
                    check("currency_pair:Currency=EUR/USD", null, *eurUsd)
                    check("currency_pair:Currency=EUR.US", null, *eurUsd)
                    check("currency_pair:Currency=EUR/", null, 1, 2, 4, 6, 7, 11, 15)
                    check("currency_pair:Currency=E", null, 0, 1, 2, 3, 4, 6, 7, 8, 11, 15)
                    check("currency_pair:Currency=EUR:USDT".replace("EUR:", "EUR@b"), null, 6)
                    check("currency_pair:Currency=", null, *(0..15).minus(13).toIntArray())
                    check("Currency=EUR/USD", null, 11)
                    check("Currency=EUR", null)
                }

                test("a live update moves a row in a sorted structure") {
                    val rows = table("$kind-live")
                    open(listOf("$kind-live"), "Bid>0", "Bid:number:ascending") {
                        shows(8, 0, 2, 4, 5, 6, 7, 1, 3)
                        rows.set(2, "Bid", "-10")
                        shows(8, 0, 4, 5, 6, 7, 1, 3)
                        rows.set(10, "Bid", "5.0")
                        shows(8, 0, 4, 5, 6, 10, 7, 1, 3)
                        rows.set(8, "Bid", "6.0")
                        shows(0, 4, 5, 6, 10, 7, 8, 1, 3)
                        rows.set(3, "Bid", "1")
                        shows(3, 0, 4, 5, 6, 10, 7, 8, 1)
                    }
                }

                test("a sort with several keys") {
                    check(
                        null,
                        "Bid:number:descending",
                        *intArrayOf(3, 1, 7, 6, 5, 4, 2, 0, 8, 12, 13, 14, 11, 10, 9, 15),
                    )
                    check(
                        null,
                        "Bid:number:descending,Ask:number:descending",
                        *intArrayOf(3, 1, 7, 2, 4, 0, 6, 5, 8, 12, 13, 14, 11, 10, 9, 15),
                    )
                    check(
                        null,
                        "Bid:number:descending,Ask:number:ascending",
                        *intArrayOf(1, 3, 7, 5, 6, 0, 4, 2, 8, 12, 13, 10, 11, 14, 9, 15),
                    )
                    check(
                        null,
                        "FullName:text:descending,Bid:number:descending,Ask:number:ascending",
                        *intArrayOf(6, 1, 3, 7, 5, 0, 4, 2, 8, 10, 9, 12, 13, 11, 14, 15),
                    )
                }

                test("two containers with the same row keys change separately") {
                    val rows = table("$kind-one")
                    open(listOf("$kind-one"), "Ask<25") {
                        val one = this
                        open(listOf("$kind-two"), "Bid<5") {
                            one.shows(5, 6, 8, 10, 11, 12, 14)
                            shows(8, 10, 11, 12, 13, 14)
                            rows.set(2, "Ask", "-10")
                            one.shows(2, 5, 6, 8, 10, 11, 12, 14)
                            shows(8, 10, 11, 12, 13, 14)
                        }
                    }
                }

                test("one container has several structures at the same time") {
                    val id = listOf("$kind-several")
                    val rows = table("$kind-several")
                    open(id, null, "Ask:number:ascending") {
                        val sorted = this
                        open(id) {
                            sorted.shows(13, 15, 9, 10, 11, 12, 14, 5, 6, 8, 0, 1, 4, 7, 2, 3)
                            shows(*(0..15).toList().toIntArray())
                            rows.set(2, "Ask", "-50")
                            sorted.shows(13, 15, 9, 2, 10, 11, 12, 14, 5, 6, 8, 0, 1, 4, 7, 3)
                        }
                    }
                }

                test("the users of a mapped container have the rows of the user") {
                    val anna = liberator.connect("anna")
                    try {
                        anna.awaitConnected()
                        val filter = "FullName#IBM.*&Bid=5.00&(Ask<=25|Ask=27)"
                        val book = listOf("USER", "BOOK")
                        table("joe").set(4, "Bid", "6")
                        open(book, filter, "Bid:number:descending") {
                            val joe = this
                            open(book, filter, "Bid:number:descending", anna) {
                                joe.shows(6, 5)
                                shows(6, 5, 4)
                                joe.paths().first() shouldBe "/$kind/USER/joe/BOOK-items/6"
                            }
                        }
                        table("joe").set(4, "Bid", "5.00")
                    } finally {
                        anna.close()
                    }
                }

                test("a client that sends an unsorted query receives the sorted subject") {
                    val unsorted =
                        object : Subject {
                            override val pathParameters = listOf(kind, "USER", "BOOK")
                            override val queryParameters =
                                sortedMapOf(reverseOrder(), "filter" to "Bid==5.01", "desk" to "7")
                        }
                    val book = OpenBook(this, client, unsorted)
                    eventually(20.seconds) {
                        book.paths() shouldBe listOf("/$kind/USER/joe/BOOK-items/7?desk=7")
                    }
                    book.job.cancel()
                    val row =
                        object : Subject {
                            override val pathParameters = listOf(kind, "READONLY-items", "7")
                            override val queryParameters =
                                sortedMapOf(reverseOrder<String>(), "b" to "1", "a" to "2")
                        }
                    val rowBook =
                        OpenBook(
                            this,
                            client,
                            Subject(listOf(kind, "READONLY"), mapOf("a" to "2", "b" to "1")),
                        )
                    eventually(20.seconds) { rowBook.paths().size shouldBe RECORDS.size }
                    withTimeout(20.seconds) {
                        client.getSubject(row).filterIsUpdate().first() shouldBe RECORDS[7]
                    }
                    rowBook.job.cancel()
                }

                test("the users of a mapping share the rows of one refined container") {
                    open(listOf("DESK", "BLOTTER"), "Bid>=7", "Bid:number:ascending") {
                        shows(1, 3)
                        paths().first() shouldBe "/$kind/READONLY-items/1"
                    }
                    open(listOf("DESK", "BLOTTER")) { shows(*(0..15).toList().toIntArray()) }
                    RawClient(liberator.httpPort, containerConfig, "anna").use { raw ->
                        raw.select("/$kind/DESK/BLOTTER", "Bid>=7", "Bid ASC NUMBER") { rows ->
                            eventually(20.seconds) {
                                rows() shouldBe listOf(1, 3).map { "/$kind/READONLY-items/$it" }
                            }
                        }
                    }
                }

                test("a client receives the message of an empty container") {
                    val status =
                        withTimeout(20.seconds) {
                            client
                                .getContainer(Subject(kind, "TOOMANY", "1"))
                                .filterIsInstance<StatusEvent>()
                                .first { it.message == "Too many results" }
                        }
                    status.type shouldBe SubscriptionStatusType.STATUS_OK
                }

                test("the limit and the declared type") {
                    val id = "$kind-typed"
                    val rows =
                        Rows(
                            listOf(
                                    "10:00:00Z",
                                    "12:30:00+01:00",
                                    "12:00:00Z",
                                    "09:00:00Z",
                                    "08:00:00Z",
                                )
                                .withIndex()
                                .associate { (index, time) ->
                                    "$index" to mapOf("Bid" to "1", "at" to "2026-01-01T$time")
                                },
                        )
                    tables[id] = rows
                    val newest = "at:text:descending"
                    open(listOf("TYPED", id), "Bid=1", newest) {
                        shows(2, 1, 0, 3)
                        rows.put("5", mapOf("Bid" to "1", "at" to "2026-01-01T11:45:00Z"))
                        shows(2, 5, 1, 0, 3)
                    }
                    open(listOf("TYPED", id), "at>2026-01-01T11:00:00Z", newest) { shows(2, 5, 1) }
                }

                test("a filter reads a path of a JSON value") {
                    open(
                        listOf("JSON", "READONLY"),
                        "$.Bid>4&$.FullName=IBM",
                        "$.Bid:number:descending",
                    ) {
                        shows(3, 1, 7, 5, 4, 2, 0, 8)
                    }
                }

                test("a request that is not valid receives NotFound") {
                    withTimeout(20.seconds) {
                        val _ =
                            client
                                .getContainer(
                                    Subject(listOf(kind, "READONLY"), mapOf("sort" to "Bid:up")),
                                )
                                .first { it is ErrorEvent }
                    }
                }

                test("a StreamLink client that uses select receives a refined structure") {
                    RawClient(liberator.httpPort, containerConfig, "joe").use { raw ->
                        raw.select("/$kind/READONLY", "Bid>4", "Bid DESC NUMBER") { rows ->
                            eventually(20.seconds) {
                                rows() shouldBe
                                    listOf(3, 1, 7, 6, 5, 4, 2, 0, 8).map {
                                        "/$kind/READONLY-items/$it"
                                    }
                            }
                        }
                        raw.select("/$kind/USER/BOOK", "Bid>=7", "Bid ASC NUMBER") { rows ->
                            eventually(20.seconds) {
                                rows() shouldBe
                                    listOf(1, 3).map { "/$kind/USER/joe/BOOK-items/$it" }
                            }
                        }
                    }
                }

                test("a StreamLink client sorts by a type that the adapter declares") {
                    val id = "$kind-tenors"
                    tables[id] =
                        Rows(
                            listOf("1Y", "1M", "1W", "3M").withIndex().associate { (index, tenor) ->
                                "$index" to mapOf("Bid" to "1", "tenor" to tenor)
                            },
                        )
                    RawClient(liberator.httpPort, containerConfig, "joe").use { raw ->
                        raw.select("/$kind/TYPED/$id", "tenor>1W", "tenor ASC TENOR") { rows ->
                            eventually(20.seconds) {
                                rows() shouldBe listOf(1, 3, 0).map { "/$kind/TYPED/$id-items/$it" }
                            }
                        }
                    }
                }

                test("a client reads a row of a container with a query") {
                    val subject =
                        Subject(
                            listOf(kind, "READONLY"),
                            mapOf("desk" to "7", "filter" to "Bid==5.01"),
                        )
                    val book = OpenBook(this, client, subject)
                    eventually(20.seconds) {
                        book.paths() shouldBe listOf("/$kind/READONLY-items/7?desk=7")
                    }
                    withTimeout(20.seconds) {
                        client
                            .getSubject(
                                Subject(listOf(kind, "READONLY-items", "7"), mapOf("desk" to "7")),
                            )
                            .filterIsUpdate()
                            .first() shouldBe RECORDS[7]
                    }
                    book.job.cancel()
                }

                test("a client reads a row of a refined structure") {
                    open(listOf("READONLY"), "Bid==5.01") {
                        shows(7)
                        withTimeout(20.seconds) {
                            client
                                .getSubject(Subject(kind, "READONLY-items", "7"))
                                .filterIsUpdate()
                                .first() shouldBe RECORDS[7]
                        }
                    }
                }
            }
        }
    })

/** A requested structure, as the client sees it. */
private class OpenBook(
    scope: CoroutineScope,
    connection: StreamLinkConnection,
    subject: Subject,
) {
    @Volatile private var rows = emptyList<String>()

    val job: Job = scope.launch {
        connection.getContainer(subject).collect { event ->
            val change = (event as? UpdateEvent)?.payload ?: return@collect
            rows =
                rows.toMutableList().apply {
                    when (change) {
                        is Added -> add(change.index, change.path.value)
                        is Removed -> check(removeAt(change.index) == change.path.value)
                        Clear -> clear()
                    }
                }
        }
    }

    fun paths() = rows

    suspend fun shows(vararg expected: Int) {
        val _ =
            eventually(20.seconds) {
                rows.map { it.substringAfterLast('/').toInt() } shouldBe expected.toList()
            }
    }
}
