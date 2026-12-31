@file:OptIn(ExperimentalCoroutinesApi::class)

package com.caplin.integration.datasourcex.reactive.kotlin

import com.caplin.integration.datasourcex.reactive.kotlin.Received.Companion.NotFound
import com.caplin.integration.datasourcex.reactive.kotlin.Received.Companion.Unavailable
import com.caplin.integration.datasourcex.reactive.kotlin.Received.Image
import com.caplin.integration.datasourcex.util.store.Version
import com.caplin.integration.datasourcex.util.store.Versioned
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.core.test.TestScope
import io.kotest.engine.coroutines.backgroundScope
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.flow

private typealias Fields = Map<String, String>

private const val SUBJECT = "/TRADE/1"

private fun trade(price: String) = mapOf("price" to price)

class FetchedSubjectTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        val liberators = FakeLiberators()
        val changes = MutableSharedFlow<Versioned<Fields>>(extraBufferCapacity = 16)
        val fetches = Channel<CompletableDeferred<Versioned<Fields>?>>(Channel.UNLIMITED)
        var fetchesCancelled = 0

        suspend fun settle() = delay(1)

        /** Each call of `fetch` waits for the test to complete it. */
        suspend fun fetchOnDemand(): Versioned<Fields>? {
            val result = CompletableDeferred<Versioned<Fields>?>()
            fetches.send(result)
            try {
                return result.await()
            } catch (e: kotlinx.coroutines.CancellationException) {
                fetchesCancelled++
                throw e
            }
        }

        fun TestScope.bind(
            changes: Flow<Versioned<Fields>>,
            fetch: suspend () -> Versioned<Fields>?,
        ) =
            liberators.dataSource.bind(backgroundScope) {
                fetched {
                    record {
                        pattern(
                            "/TRADE/{id}",
                            fetch = { fetch() },
                            changes = { changes },
                        )
                    }
                }
            }

        fun TestScope.bindOnDemand() = bind(changes) { fetchOnDemand() }

        test("the first peer receives the fetched value as an image") {
            bind(changes) { Versioned(trade("10"), 1) }
            liberators.request("A", SUBJECT)
            settle()
            liberators.received("A", SUBJECT) shouldContainExactly listOf(Image(trade("10")))
        }

        test("a late peer causes a new fetch, and only that peer receives the same version") {
            var count = 0
            bind(changes) { Versioned(trade("10"), 1).also { count++ } }
            liberators.request("A", SUBJECT)
            settle()
            liberators.request("B", SUBJECT)
            settle()
            count shouldBe 2
            liberators.received("A", SUBJECT) shouldContainExactly listOf(Image(trade("10")))
            liberators.received("B", SUBJECT) shouldContainExactly listOf(Image(trade("10")))
        }

        test("every peer receives a newer version that a late peer's fetch finds") {
            var version = 0L
            bind(changes) { Versioned(trade("${++version}"), version) }
            liberators.request("A", SUBJECT)
            settle()
            liberators.request("B", SUBJECT)
            settle()
            liberators.received("A", SUBJECT) shouldContainExactly
                listOf(Image(trade("1")), Image(trade("2")))
            liberators.received("B", SUBJECT) shouldContainExactly listOf(Image(trade("2")))
        }

        test("each change is sent as an image, and an older change is discarded") {
            bind(changes) { Versioned(trade("10"), 5) }
            liberators.request("A", SUBJECT)
            settle()
            changes.emit(Versioned(trade("9"), 4))
            changes.emit(Versioned(trade("11"), 6))
            settle()
            liberators.received("A", SUBJECT) shouldContainExactly
                listOf(Image(trade("10")), Image(trade("11")))
        }

        test("a change that arrives during a fetch serves the peer, and the fetch is cancelled") {
            bindOnDemand()
            liberators.request("A", SUBJECT)
            settle()
            changes.emit(Versioned(trade("11"), 2))
            settle()
            fetchesCancelled shouldBe 1
            liberators.received("A", SUBJECT) shouldContainExactly listOf(Image(trade("11")))
        }

        test("a fetch that finds an older version runs again") {
            bindOnDemand()
            liberators.request("A", SUBJECT)
            fetches.receive().complete(Versioned(trade("11"), 2))
            settle()
            liberators.request("B", SUBJECT)
            fetches.receive().complete(Versioned(trade("10"), 1))
            fetches.receive().complete(Versioned(trade("11"), 2))
            settle()
            liberators.received("A", SUBJECT) shouldContainExactly listOf(Image(trade("11")))
            liberators.received("B", SUBJECT) shouldContainExactly listOf(Image(trade("11")))
        }

        test("a fetch that finds a mixed version runs again") {
            bindOnDemand()
            liberators.request("A", SUBJECT)
            fetches.receive().complete(Versioned(trade("a"), Version(1, 2)))
            settle()
            liberators.request("B", SUBJECT)
            fetches.receive().complete(Versioned(trade("b"), Version(2, 1)))
            fetches.receive().complete(Versioned(trade("c"), Version(2, 2)))
            settle()
            liberators.received("A", SUBJECT) shouldContainExactly
                listOf(Image(trade("a")), Image(trade("c")))
            liberators.received("B", SUBJECT) shouldContainExactly listOf(Image(trade("c")))
        }

        test("a fetch that finds no value publishes NotFound, and a new request fetches again") {
            bindOnDemand()
            liberators.request("A", SUBJECT)
            fetches.receive().complete(null)
            settle()
            liberators.received("A", SUBJECT) shouldContainExactly listOf(NotFound)

            liberators.request("A", SUBJECT)
            fetches.receive().complete(Versioned(trade("10"), 1))
            settle()
            liberators.received("A", SUBJECT) shouldContainExactly
                listOf(NotFound, Image(trade("10")))
        }

        test("a fetch that throws publishes Unavailable") {
            bind(changes) { error("No connection") }
            liberators.request("A", SUBJECT)
            settle()
            liberators.received("A", SUBJECT) shouldContainExactly listOf(Unavailable)
        }

        test("the discard of a late peer cancels its fetch, and the first peer keeps its value") {
            bindOnDemand()
            liberators.request("A", SUBJECT)
            fetches.receive().complete(Versioned(trade("10"), 1))
            settle()
            liberators.request("B", SUBJECT)
            val _ = fetches.receive()
            liberators.discard("B", SUBJECT)
            settle()
            fetchesCancelled shouldBe 1

            changes.emit(Versioned(trade("11"), 2))
            settle()
            liberators.received("A", SUBJECT) shouldContainExactly
                listOf(Image(trade("10")), Image(trade("11")))
            liberators.received("B", SUBJECT).shouldBeEmpty()
        }

        test("a late peer that requests the subject again after a discard causes a new fetch") {
            bindOnDemand()
            liberators.request("A", SUBJECT)
            fetches.receive().complete(Versioned(trade("10"), 1))
            settle()
            liberators.request("B", SUBJECT)
            val _ = fetches.receive()
            liberators.discard("B", SUBJECT)
            liberators.request("B", SUBJECT)
            fetches.receive().complete(Versioned(trade("10"), 1))
            settle()
            liberators.received("B", SUBJECT) shouldContainExactly listOf(Image(trade("10")))
        }

        test("the discard of one peer that waits leaves the fetch for the other") {
            bindOnDemand()
            liberators.request("A", SUBJECT)
            liberators.request("B", SUBJECT)
            liberators.discard("A", SUBJECT)
            fetches.receive().complete(Versioned(trade("10"), 1))
            settle()
            fetchesCancelled shouldBe 0
            liberators.received("B", SUBJECT) shouldContainExactly listOf(Image(trade("10")))
        }

        test("the discard of a late peer stops the repeated fetches of an older version") {
            var count = 0
            var version = 2L
            bind(changes) { Versioned(trade("10"), version).also { count++ } }
            liberators.request("A", SUBJECT)
            settle()
            version = 1
            liberators.request("B", SUBJECT)
            delay(1.seconds)
            liberators.discard("B", SUBJECT)
            val countAtDiscard = count
            delay(1.seconds)
            count shouldBe countAtDiscard
            liberators.received("A", SUBJECT) shouldContainExactly listOf(Image(trade("10")))
        }

        listOf<Pair<String, (CompletableDeferred<Versioned<Fields>?>) -> Boolean>>(
                "throws" to { it.completeExceptionally(IllegalStateException("No connection")) },
                "finds no value" to { it.complete(null) },
            )
            .forEach { (what, end) ->
                test("a fetch for a late peer that $what leaves the value of the first peer") {
                    bindOnDemand()
                    liberators.request("A", SUBJECT)
                    fetches.receive().complete(Versioned(trade("10"), 1))
                    settle()
                    liberators.request("B", SUBJECT)
                    end(fetches.receive())
                    settle()
                    liberators.received("A", SUBJECT) shouldContainExactly
                        listOf(Image(trade("10")))
                    liberators.received("B", SUBJECT).shouldBeEmpty()

                    liberators.request("C", SUBJECT)
                    fetches.receive().complete(Versioned(trade("10"), 1))
                    settle()
                    liberators.received("B", SUBJECT) shouldContainExactly
                        listOf(Image(trade("10")))
                    liberators.received("C", SUBJECT) shouldContainExactly
                        listOf(Image(trade("10")))
                }
            }

        test("the last discard cancels the fetch and the changes") {
            bindOnDemand()
            liberators.request("A", SUBJECT)
            liberators.request("B", SUBJECT)
            settle()
            liberators.discard("A", SUBJECT)
            settle()
            fetchesCancelled shouldBe 0
            liberators.discard("B", SUBJECT)
            settle()
            fetchesCancelled shouldBe 1
            changes.subscriptionCount.value shouldBe 0
        }

        test("changes that complete or fail publish NotFound") {
            bind(flow { delay(1.seconds) }) { Versioned(trade("10"), 1) }
            liberators.request("A", SUBJECT)
            delay(2.seconds)
            liberators.received("A", SUBJECT) shouldContainExactly
                listOf(Image(trade("10")), NotFound)
        }

        test("a JSON value is sent whole") {
            liberators.dataSource.bind(backgroundScope) {
                fetched {
                    json {
                        pattern(
                            "/TRADE/{id}",
                            fetch = {
                                Versioned(mapOf("id" to pathVariables.getValue("id")), 1)
                            },
                            changes = { flow { awaitCancellation() } },
                        )
                    }
                }
            }
            liberators.request("A", SUBJECT)
            settle()
            liberators.received("A", SUBJECT) shouldContainExactly listOf(Image("""{"id":"1"}"""))
        }
    })
