package com.caplin.integration.datasourcex.reactive.kotlin

import com.caplin.integration.datasourcex.reactive.api.ContainerConfig
import com.caplin.integration.datasourcex.reactive.api.ContainerEvent
import com.caplin.integration.datasourcex.reactive.api.ContainerEvent.RowEvent
import com.caplin.integration.datasourcex.reactive.api.ContainerKeys
import com.caplin.integration.datasourcex.reactive.api.ContainerQuery
import com.caplin.integration.datasourcex.reactive.api.FieldType
import com.caplin.integration.datasourcex.reactive.api.FieldValue
import com.caplin.integration.datasourcex.reactive.api.Filter
import com.caplin.integration.datasourcex.reactive.api.InsertAt
import com.caplin.integration.datasourcex.reactive.api.RowOrder
import com.caplin.integration.datasourcex.reactive.api.RowVersion
import com.caplin.integration.datasourcex.reactive.api.Sort
import com.caplin.integration.datasourcex.reactive.kotlin.Received.Companion.NotFound
import com.caplin.integration.datasourcex.reactive.kotlin.Received.Image
import com.caplin.integration.datasourcex.util.store.Versioned
import io.kotest.assertions.nondeterministic.eventually
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.core.test.TestScope
import io.kotest.engine.coroutines.backgroundScope
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.launch

private const val BOOK = "/TRADES/X"

class RefinedContainerTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        val liberators = FakeLiberators()
        val table = linkedMapOf<String, Versioned<Map<String, String>>>()
        val changes =
            MutableSharedFlow<Versioned<RowEvent<Map<String, String>>>>(extraBufferCapacity = 64)
        val events =
            MutableSharedFlow<ContainerEvent<Map<String, String>>>(extraBufferCapacity = 64)
        val orders = mutableMapOf<String, RowOrder>()
        val queries = mutableListOf<ContainerQuery>()
        var version = 1L

        suspend fun settle() = delay(300.milliseconds)

        suspend fun upsert(key: String, vararg fields: Pair<String, String>) {
            val row = Versioned(fields.toMap(), ++version)
            table[key] = row
            changes.emit(Versioned(RowEvent.Upsert(key, row.value, orders[key]), row.version))
            events.emit(RowEvent.Upsert(key, row.value, orders[key]))
        }

        suspend fun remove(key: String) {
            table.remove(key)
            changes.emit(Versioned(RowEvent.Remove(key), ++version))
            events.emit(RowEvent.Remove(key))
        }

        fun rows(peer: String, subject: String) =
            liberators.structure(peer, subject).map { it.removePrefix("$BOOK-items/") }

        val bindings =
            mapOf<String, TestScope.(ContainerConfig.() -> Unit) -> Unit>(
                "Cached" to
                    { configure ->
                        liberators.dataSource.bind(backgroundScope) {
                            activeContainer {
                                record {
                                    pattern("/TRADES/{book}", { configure() }) {
                                        flow {
                                            emitAll(
                                                events.onSubscription {
                                                    emit(
                                                        ContainerEvent.Bulk(
                                                            table.map { (key, row) ->
                                                                RowEvent.Upsert(
                                                                    key,
                                                                    row.value,
                                                                    orders[key],
                                                                )
                                                            },
                                                        ),
                                                    )
                                                },
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    },
                "Fetched" to
                    { configure ->
                        liberators.dataSource.bind(backgroundScope) {
                            fetchedContainer {
                                record {
                                    pattern(
                                        "/TRADES/{book}",
                                        { configure() },
                                        keys = { query ->
                                            queries += query
                                            ContainerKeys.Rows(
                                                table.mapValues { (key, row) ->
                                                    RowVersion(
                                                        row.version,
                                                        query.fields.associateWith { field ->
                                                            row.value[field]?.let(FieldValue::of)
                                                        },
                                                        orders[key],
                                                    )
                                                },
                                            )
                                        },
                                        fetch = { key -> table[key] },
                                        changes = { changes },
                                    )
                                }
                            }
                        }
                    },
            )

        bindings.forEach { (kind, bind) ->
            fun rowsOf(vararg prices: String) = prices.forEachIndexed { index, price ->
                table["${index + 1}"] = Versioned(mapOf("price" to price), 1)
            }

            fun rowsByIndex(index: Int) {
                table["$index"] = Versioned(mapOf("price" to "$index"), 1)
            }

            context(kind) {
                test("a filter and a sort decide the rows and their order") {
                    rowsOf("10", "9", "100", "2")
                    bind { refine {} }
                    val subject = "$BOOK?filter=price%3E5&sort=price:number:ascending"
                    liberators.request("A", subject)
                    settle()
                    rows("A", subject) shouldContainExactly listOf("2", "1", "3")
                    liberators.request("A", "$BOOK-items/2")
                    settle()
                    liberators.received("A", "$BOOK-items/2") shouldContainExactly
                        listOf(Image(mapOf("price" to "9")))
                }

                test("an update inserts, moves and removes rows without a query") {
                    rowsOf("10", "20", "30")
                    bind { refine {} }
                    val subject = "$BOOK?filter=price%3E5&sort=price:number:ascending"
                    liberators.request("A", subject)
                    settle()
                    upsert("4", "price" to "15")
                    settle()
                    rows("A", subject) shouldContainExactly listOf("1", "4", "2", "3")
                    upsert("1", "price" to "25")
                    settle()
                    rows("A", subject) shouldContainExactly listOf("4", "2", "1", "3")
                    upsert("2", "price" to "1")
                    settle()
                    rows("A", subject) shouldContainExactly listOf("4", "1", "3")
                    upsert("2", "price" to "40")
                    remove("4")
                    settle()
                    rows("A", subject) shouldContainExactly listOf("1", "3", "2")
                    if (kind == "Fetched") queries shouldHaveSize 1
                }

                test("changes that never pause still reach the peers") {
                    rowsOf("10", "20")
                    bind { refine {} }
                    val subject = "$BOOK?sort=price:number:ascending"
                    liberators.request("A", subject)
                    settle()
                    val stream = backgroundScope.launch {
                        var price = 30
                        while (true) {
                            upsert("1", "price" to "${price++}")
                            delay(20.milliseconds)
                        }
                    }
                    eventually(3.seconds) {
                        rows("A", subject) shouldContainExactly listOf("2", "1")
                    }
                    stream.cancel()
                }

                test("a batch with many changes keeps the order") {
                    repeat(3000) { rowsByIndex(it) }
                    bind { refine {} }
                    val subject = "$BOOK?sort=price:number:ascending"
                    liberators.request("A", subject)
                    settle()
                    rows("A", subject).first() shouldBe "0"
                    repeat(3000) { upsert("$it", "price" to "${-it}") }
                    remove("7")
                    eventually(5.seconds) {
                        rows("A", subject) shouldBe (2999 downTo 0).filter { it != 7 }.map { "$it" }
                    }
                }

                test("a request that arrives as the last request closes receives the changes") {
                    rowsOf("10", "20")
                    bind { refine {} }
                    val subjects = listOf(5, 6).map { "$BOOK?filter=price%3E$it" }
                    liberators.request("A", subjects[0])
                    settle()
                    repeat(50) {
                        liberators.discard("A", subjects[it % 2])
                        liberators.request("A", subjects[(it + 1) % 2])
                        // The container can close, open or read its rows at this moment.
                        if (it % 3 == 0) delay(1.milliseconds)
                    }
                    settle()
                    rows("A", subjects[0]) shouldContainExactly listOf("1", "2")
                    upsert("3", "price" to "30")
                    settle()
                    rows("A", subjects[0]) shouldContainExactly listOf("1", "2", "3")
                }

                test("a value that keeps the position publishes only the row") {
                    rowsOf("10", "20")
                    bind { refine {} }
                    val subject = "$BOOK?sort=price:number:ascending"
                    liberators.request("A", subject)
                    settle()
                    val published = liberators.containerChanges.size
                    upsert("1", "price" to "11")
                    settle()
                    liberators.containerChanges shouldHaveSize published
                }

                test("a late peer receives the current order") {
                    rowsOf("10", "20", "30")
                    bind { refine {} }
                    val subject = "$BOOK?sort=price:number:descending"
                    liberators.request("A", subject)
                    settle()
                    upsert("1", "price" to "25")
                    settle()
                    liberators.request("B", subject)
                    settle()
                    rows("B", subject) shouldContainExactly listOf("3", "1", "2")
                    rows("A", subject) shouldContainExactly listOf("3", "1", "2")
                    liberators.discard("A", subject)
                    upsert("2", "price" to "50")
                    settle()
                    rows("B", subject) shouldContainExactly listOf("2", "3", "1")
                }

                test("the plain and the refined structures are open at the same time") {
                    rowsOf("30", "10")
                    bind { refine {} }
                    val subject = "$BOOK?sort=price:number:ascending"
                    liberators.request("A", BOOK)
                    settle()
                    liberators.request("A", subject)
                    settle()
                    rows("A", BOOK) shouldContainExactly listOf("1", "2")
                    rows("A", subject) shouldContainExactly listOf("2", "1")
                    liberators.discard("A", BOOK)
                    upsert("3", "price" to "20")
                    settle()
                    rows("A", subject) shouldContainExactly listOf("2", "3", "1")
                    liberators.request("A", "$BOOK-items/3")
                    settle()
                    liberators.received("A", "$BOOK-items/3") shouldContainExactly
                        listOf(Image(mapOf("price" to "20")))
                }

                test("the limit applies to the first image only") {
                    rowsOf("10", "20", "30")
                    var limit = 2
                    bind {
                        refine {}
                        this.limit = { limit }
                    }
                    liberators.request("A", BOOK)
                    settle()
                    rows("A", BOOK) shouldContainExactly listOf("1", "2")
                    upsert("4", "price" to "40")
                    settle()
                    rows("A", BOOK) shouldContainExactly listOf("1", "2", "4")
                    limit = 1
                    liberators.request("A", "$BOOK?filter=price%3E15")
                    settle()
                    rows("A", "$BOOK?filter=price%3E15") shouldContainExactly listOf("2")
                }

                test("a row goes to the place that the adapter states, and moves with it") {
                    rowsOf("1", "9", "1")
                    listOf("1" to 10L, "2" to 20L, "3" to 30L).forEach { (key, place) ->
                        orders[key] = RowOrder(place)
                    }
                    bind { refine {} }
                    val filtered = "$BOOK?filter=price%3D1"
                    val sorted = "$BOOK?sort=price:number:descending"
                    listOf(BOOK, filtered, sorted).forEach { liberators.request("A", it) }
                    settle()
                    rows("A", BOOK) shouldContainExactly listOf("1", "2", "3")
                    rows("A", filtered) shouldContainExactly listOf("1", "3")
                    rows("A", sorted) shouldContainExactly listOf("2", "3", "1")

                    upsert("2", "price" to "1")
                    settle()
                    rows("A", filtered) shouldContainExactly listOf("1", "2", "3")
                    rows("A", sorted) shouldContainExactly listOf("3", "2", "1")

                    orders["1"] = RowOrder(25)
                    upsert("1", "price" to "1")
                    orders["4"] = RowOrder(5)
                    upsert("4", "price" to "1")
                    settle()
                    rows("A", BOOK) shouldContainExactly listOf("4", "2", "1", "3")
                    rows("A", filtered) shouldContainExactly listOf("4", "2", "1", "3")

                    // An update without an order keeps the place.
                    val _ = orders.remove("1")
                    upsert("1", "price" to "1")
                    settle()
                    rows("A", filtered) shouldContainExactly listOf("4", "2", "1", "3")
                }

                test("a new row goes to the head when the binding inserts at the head") {
                    rowsOf("1", "1")
                    bind {
                        refine {}
                        insertAt = InsertAt.HEAD
                    }
                    liberators.request("A", "$BOOK?filter=price%3D1")
                    settle()
                    upsert("3", "price" to "1")
                    settle()
                    rows("A", "$BOOK?filter=price%3D1").first() shouldBe "3"
                }

                test("a container with a query serves its rows") {
                    rowsOf("10", "2")
                    bind { refine {} }
                    val subject = "$BOOK?day=1&filter=price%3E5"
                    liberators.request("A", subject)
                    settle()
                    liberators.structure("A", subject) shouldContainExactly
                        listOf("$BOOK-items/1?day=1")
                    liberators.request("A", "$BOOK-items/1?day=1")
                    settle()
                    liberators.received("A", "$BOOK-items/1?day=1") shouldContainExactly
                        listOf(Image(mapOf("price" to "10")))
                }

                test("a request that is not valid receives NotFound") {
                    rowsOf("1")
                    bind { refine {} }
                    liberators.request("A", "$BOOK?sort=price")
                    settle()
                    liberators.received("A", "$BOOK?sort=price") shouldContainExactly
                        listOf(NotFound)
                    queries.shouldBeEmpty()
                }

                test("a row that is removed and inserted before the publication keeps its place") {
                    rowsOf("1", "2")
                    bind {}
                    liberators.request("A", BOOK)
                    settle()
                    remove("1")
                    upsert("1", "price" to "3")
                    settle()
                    rows("A", BOOK) shouldContainExactly listOf("1", "2")
                }
            }
        }

        test("the limit applies to the first rows of a slow source") {
            liberators.dataSource.bind(backgroundScope) {
                activeContainer {
                    record { pattern("/TRADES/{book}", { limit = { 2 } }) { events } }
                }
            }
            liberators.request("A", BOOK)
            settle()
            rows("A", BOOK).shouldBeEmpty()
            events.emit(
                ContainerEvent.Bulk(
                    listOf("1", "2", "3").map { RowEvent.Upsert(it, mapOf("price" to it)) },
                ),
            )
            settle()
            rows("A", BOOK) shouldContainExactly listOf("1", "2")
            upsert("4", "price" to "4")
            settle()
            rows("A", BOOK) shouldContainExactly listOf("1", "2", "4")
        }

        bindings.forEach { (kind, bind) ->
            test("$kind - an unsorted query is mapped to the sorted query") {
                table["1"] = Versioned(mapOf("price" to "10"), 1)
                bind { refine {} }
                val unsorted = "$BOOK?sort=price:number:ascending&day=1"
                val sorted = "$BOOK?day=1&sort=price:number:ascending"
                liberators.request("A", unsorted)
                settle()
                liberators.received("A", unsorted) shouldContainExactly
                    listOf(Received.Mapping(sorted))
                queries.shouldBeEmpty()
                liberators.request("A", sorted)
                settle()
                liberators.discard("A", unsorted)
                upsert("2", "price" to "5")
                settle()
                liberators.structure("A", sorted) shouldContainExactly
                    listOf("$BOOK-items/2?day=1", "$BOOK-items/1?day=1")
            }
        }

        val tooMany = Received.Status("Too many results")

        test("a Cached container can show a message in place of its rows") {
            liberators.dataSource.bind(backgroundScope) {
                activeContainer {
                    record { pattern("/TRADES/{book}", { limit = { 1 } }) { events } }
                }
            }
            liberators.request("A", BOOK)
            settle()
            upsert("1", "price" to "5")
            settle()
            rows("A", BOOK) shouldContainExactly listOf("1")
            events.emit(ContainerEvent.Empty("Too many results"))
            settle()
            rows("A", BOOK).shouldBeEmpty()
            liberators.received("A", BOOK) shouldContainExactly listOf(tooMany)
            liberators.request("B", BOOK)
            settle()
            liberators.received("B", BOOK) shouldContainExactly listOf(tooMany)
            events.emit(
                ContainerEvent.Bulk(
                    listOf("2", "3").map { RowEvent.Upsert(it, mapOf("price" to it)) },
                ),
            )
            settle()
            rows("A", BOOK) shouldContainExactly listOf("2")
            liberators.received("A", BOOK) shouldContainExactly
                listOf(tooMany, tooMany, Received.Status(""))
        }

        test("the keys of a Fetched container can be a message") {
            var isTooMany = true
            liberators.dataSource.bind(backgroundScope) {
                fetchedContainer {
                    record {
                        pattern(
                            "/TRADES/{book}",
                            keys = {
                                if (isTooMany) ContainerKeys.Empty("Too many results")
                                else ContainerKeys.Rows(emptyMap())
                            },
                            fetch = { null },
                            changes = { changes },
                        )
                    }
                }
            }
            liberators.request("A", BOOK)
            settle()
            upsert("1", "price" to "5")
            settle()
            rows("A", BOOK).shouldBeEmpty()
            liberators.received("A", BOOK) shouldContainExactly listOf(tooMany)
            liberators.discard("A", BOOK)
            isTooMany = false
            liberators.request("A", BOOK)
            settle()
            upsert("2", "price" to "5")
            settle()
            rows("A", BOOK) shouldContainExactly listOf("2")
        }

        test("the source receives the container's parameters without the refinement") {
            val requested = mutableListOf<Map<String, String>>()
            liberators.dataSource.bind(backgroundScope) {
                activeContainer {
                    record {
                        pattern("/TRADES/{book}", { refine {} }) {
                            requested += queryParameters
                            events
                        }
                    }
                }
            }
            liberators.request("A", "$BOOK?day=1&desk=2&filter=a%3D1%26b%3D2")
            settle()
            requested shouldContainExactly listOf(mapOf("day" to "1", "desk" to "2"))
        }

        test("the query holds the filter, the sorts and the limit") {
            bindings.getValue("Fetched")(this) {
                refine {}
                limit = { 500 }
                refine {
                    fieldTypes = mapOf("price" to FieldType.DECIMAL, "other" to FieldType.INSTANT)
                }
            }
            liberators.request("A", BOOK)
            liberators.request("A", "$BOOK?filter=book%3DX&sort=price:text:descending")
            settle()
            val (plain, refined) = queries
            plain.filter shouldBe Filter.All
            plain.sorts.shouldBeEmpty()
            plain.limit shouldBe 500
            refined.fields shouldBe setOf("book", "price")
            refined.sorts shouldContainExactly
                listOf(Sort("price", FieldType.DECIMAL, isDescending = true))
            refined.fieldTypes shouldBe mapOf("price" to FieldType.DECIMAL)
        }

        test("a reopened refined Fetched container fetches the rows that can have missed changes") {
            table["1"] = Versioned(mapOf("price" to "10"), 1)
            bindings.getValue("Fetched")(this) { refine {} }
            liberators.request("A", BOOK)
            liberators.request("A", "$BOOK-items/1")
            settle()
            liberators.discard("A", BOOK)
            settle()
            table["1"] = Versioned(mapOf("price" to "1"), 2)
            // The source leaves out the Rows that do not match.
            val unlisted = table.remove("1")!!
            liberators.request("A", "$BOOK?filter=price%3E5")
            table["1"] = unlisted
            settle()
            liberators.received("A", "$BOOK-items/1") shouldContainExactly
                listOf(Image(mapOf("price" to "10")), Image(mapOf("price" to "1")))
        }
    })
