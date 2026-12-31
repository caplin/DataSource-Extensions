@file:OptIn(ExperimentalCoroutinesApi::class)

package com.caplin.integration.datasourcex.reactive.kotlin

import com.caplin.integration.datasourcex.reactive.api.ContainerEvent.RowEvent
import com.caplin.integration.datasourcex.reactive.api.ContainerKeys
import com.caplin.integration.datasourcex.reactive.api.RowVersion
import com.caplin.integration.datasourcex.reactive.kotlin.Received.Companion.NotFound
import com.caplin.integration.datasourcex.reactive.kotlin.Received.Companion.Unavailable
import com.caplin.integration.datasourcex.reactive.kotlin.Received.Image
import com.caplin.integration.datasourcex.util.store.Versioned
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.core.test.TestScope
import io.kotest.engine.coroutines.backgroundScope
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow

private const val CONTAINER = "/TRADES/X"

private fun row(key: String) = "/TRADES/X-items/$key"

private fun trade(price: String) = mapOf("price" to price)

class FetchedContainerTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        val liberators = FakeLiberators()
        val changes =
            MutableSharedFlow<Versioned<RowEvent<Map<String, String>>>>(
                extraBufferCapacity = 16,
            )
        val fetched = mutableListOf<String>()

        /** The database. A test changes it, then emits the change. */
        val table = linkedMapOf<String, Versioned<Map<String, String>>>()

        suspend fun settle() = delay(200.milliseconds)

        fun TestScope.bind(
            keys: suspend () -> Map<String, RowVersion> = {
                table.mapValues { RowVersion(it.value.version) }
            },
            fetch: suspend (String) -> Versioned<Map<String, String>>? = { table[it] },
        ) =
            liberators.dataSource.bind(backgroundScope) {
                fetchedContainer {
                    record {
                        pattern(
                            "/TRADES/{book}",
                            keys = { ContainerKeys.Rows(keys()) },
                            fetch = { key ->
                                fetched += key
                                fetch(key)
                            },
                            changes = { changes },
                        )
                    }
                }
            }

        test("the container lists the keys, and fetches only the requested rows") {
            table["1"] = Versioned(trade("10"), 1)
            table["2"] = Versioned(trade("20"), 1)
            bind()
            liberators.request("A", CONTAINER)
            settle()
            liberators.containerChanges shouldContainExactly
                listOf(listOf("+ ${row("1")}", "+ ${row("2")}"))
            fetched.shouldBeEmpty()

            liberators.request("A", row("2"))
            settle()
            fetched shouldContainExactly listOf("2")
            liberators.received("A", row("2")) shouldContainExactly listOf(Image(trade("20")))
        }

        test("an empty container is published") {
            bind()
            liberators.request("A", CONTAINER)
            settle()
            liberators.containerChanges shouldContainExactly listOf(emptyList())
        }

        test("a late peer causes a new fetch of the row") {
            table["1"] = Versioned(trade("10"), 1)
            bind()
            liberators.request("A", CONTAINER)
            liberators.request("A", row("1"))
            settle()
            liberators.request("B", row("1"))
            settle()
            fetched shouldContainExactly listOf("1", "1")
            liberators.received("A", row("1")) shouldContainExactly listOf(Image(trade("10")))
            liberators.received("B", row("1")) shouldContainExactly listOf(Image(trade("10")))
        }

        test("changes insert, update and remove rows") {
            table["1"] = Versioned(trade("10"), 1)
            bind()
            liberators.request("A", CONTAINER)
            liberators.request("A", row("1"))
            settle()

            changes.emit(Versioned(RowEvent.Upsert("1", trade("11")), 2))
            changes.emit(Versioned(RowEvent.Upsert("2", trade("20")), 1))
            settle()
            changes.emit(Versioned(RowEvent.Remove("1"), 3))
            settle()

            liberators.containerChanges shouldContainExactly
                listOf(listOf("+ ${row("1")}"), listOf("+ ${row("2")}"), listOf("- ${row("1")}"))
            liberators.received("A", row("1")) shouldContainExactly
                listOf(Image(trade("10")), Image(trade("11")))
        }

        test("a key that contains reserved characters is encoded in the subject of the row") {
            table["a/b c"] = Versioned(trade("10"), 1)
            bind()
            liberators.request("A", CONTAINER)
            liberators.request("A", row("a%2Fb+c"))
            settle()
            liberators.containerChanges shouldContainExactly listOf(listOf("+ ${row("a%2Fb+c")}"))
            fetched shouldContainExactly listOf("a/b c")
            liberators.received("A", row("a%2Fb+c")) shouldContainExactly listOf(Image(trade("10")))
        }

        test("a removal that arrives while the keys are read removes the row") {
            val keys = CompletableDeferred<Map<String, RowVersion>>()
            bind(keys = { keys.await() })
            liberators.request("A", CONTAINER)
            settle()
            changes.emit(Versioned(RowEvent.Remove("1"), 2))
            keys.complete(mapOf("1" to RowVersion(1), "2" to RowVersion(1)))
            settle()
            liberators.containerChanges shouldContainExactly
                listOf(listOf("+ ${row("1")}", "+ ${row("2")}"), listOf("- ${row("1")}"))
        }

        test("a removal that is older than the keys is discarded") {
            table["1"] = Versioned(trade("10"), 5)
            bind()
            liberators.request("A", CONTAINER)
            settle()
            changes.emit(Versioned(RowEvent.Remove("1"), 4))
            settle()
            liberators.containerChanges shouldContainExactly listOf(listOf("+ ${row("1")}"))
        }

        test("a row that is removed during a fetch stays removed") {
            val result = CompletableDeferred<Versioned<Map<String, String>>?>()
            table["1"] = Versioned(trade("10"), 1)
            bind(fetch = { result.await() })
            liberators.request("A", CONTAINER)
            liberators.request("A", row("1"))
            settle()
            changes.emit(Versioned(RowEvent.Remove("1"), 2))
            settle()
            result.complete(Versioned(trade("10"), 1))
            changes.emit(Versioned(RowEvent.Upsert("1", trade("10")), 1))
            delay(1.seconds)
            liberators.containerChanges shouldContainExactly
                listOf(listOf("+ ${row("1")}"), listOf("- ${row("1")}"))
            liberators.received("A", row("1")).shouldBeEmpty()
        }

        test("a fetch that is older than a change before the request runs again") {
            table["1"] = Versioned(trade("10"), 1)
            val results = ArrayDeque(listOf(trade("10") to 1L, trade("11") to 2L))
            bind(fetch = { results.removeFirst().let { (value, v) -> Versioned(value, v) } })
            liberators.request("A", CONTAINER)
            settle()
            changes.emit(Versioned(RowEvent.Upsert("1", trade("11")), 2))
            settle()
            liberators.request("A", row("1"))
            settle()
            liberators.received("A", row("1")) shouldContainExactly listOf(Image(trade("11")))
        }

        test("a row that is requested before its container waits for the container") {
            table["1"] = Versioned(trade("10"), 1)
            bind()
            liberators.request("A", row("1"))
            delay(2.seconds)
            liberators.received("A", row("1")).shouldBeEmpty()
            liberators.request("A", CONTAINER)
            settle()
            liberators.received("A", row("1")) shouldContainExactly listOf(Image(trade("10")))
        }

        test("a row that the container does not hold waits for an insertion") {
            bind()
            liberators.request("A", CONTAINER)
            liberators.request("A", row("9"))
            delay(60.seconds)
            liberators.received("A", row("9")).shouldBeEmpty()
            table["9"] = Versioned(trade("90"), 1)
            changes.emit(Versioned(RowEvent.Upsert("9", trade("90")), 1))
            settle()
            liberators.received("A", row("9")) shouldContainExactly listOf(Image(trade("90")))
        }

        test("a failed fetch publishes Unavailable for that row only") {
            table["1"] = Versioned(trade("10"), 1)
            table["2"] = Versioned(trade("20"), 1)
            bind(fetch = { key -> if (key == "1") error("No connection") else table[key] })
            liberators.request("A", CONTAINER)
            liberators.request("A", row("1"))
            liberators.request("A", row("2"))
            settle()
            liberators.received("A", row("1")) shouldContainExactly listOf(Unavailable)
            liberators.received("A", row("2")) shouldContainExactly listOf(Image(trade("20")))
            liberators.received("A", CONTAINER).shouldBeEmpty()
        }

        test("keys that throw publish Unavailable for the container") {
            bind(keys = { error("No connection") })
            liberators.request("A", CONTAINER)
            settle()
            liberators.received("A", CONTAINER) shouldContainExactly listOf(Unavailable)
        }

        test("keys that pass the timeout publish Unavailable for the container") {
            bind(keys = { awaitCancellation() })
            liberators.request("A", CONTAINER)
            delay(11.seconds)
            liberators.received("A", CONTAINER) shouldContainExactly listOf(Unavailable)
        }

        test("a container that is requested again publishes NotFound for the rows that it lost") {
            table["1"] = Versioned(trade("10"), 1)
            table["2"] = Versioned(trade("20"), 1)
            bind()
            liberators.request("A", CONTAINER)
            liberators.request("A", row("1"))
            liberators.request("A", row("2"))
            settle()

            liberators.discard("A", CONTAINER)
            table.remove("1")
            liberators.request("A", CONTAINER)
            settle()
            liberators.received("A", row("1")) shouldContainExactly
                listOf(Image(trade("10")), NotFound)
            liberators.received("A", row("2")) shouldContainExactly listOf(Image(trade("20")))
        }

        test("a container that is requested again refreshes the rows that missed a change") {
            table["1"] = Versioned(trade("10"), 1)
            bind()
            liberators.request("A", CONTAINER)
            liberators.request("A", row("1"))
            settle()
            liberators.discard("A", CONTAINER)
            settle()
            changes.subscriptionCount.value shouldBe 0
            table["1"] = Versioned(trade("11"), 2)

            liberators.request("A", CONTAINER)
            settle()
            liberators.received("A", row("1")) shouldContainExactly
                listOf(Image(trade("10")), Image(trade("11")))
        }

        test(
            "a row that missed a change publishes Unavailable when the fetch of the change fails",
        ) {
            table["1"] = Versioned(trade("10"), 1)
            var hasConnection = true
            bind(fetch = { key -> if (hasConnection) table[key] else error("No connection") })
            liberators.request("A", CONTAINER)
            liberators.request("A", row("1"))
            settle()
            liberators.discard("A", CONTAINER)
            table["1"] = Versioned(trade("11"), 2)
            hasConnection = false

            liberators.request("A", CONTAINER)
            settle()
            liberators.received("A", row("1")) shouldContainExactly
                listOf(Image(trade("10")), Unavailable)
        }
    })
