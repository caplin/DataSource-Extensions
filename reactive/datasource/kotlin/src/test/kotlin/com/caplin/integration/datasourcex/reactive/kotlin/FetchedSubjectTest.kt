@file:OptIn(ExperimentalCoroutinesApi::class)

package com.caplin.integration.datasourcex.reactive.kotlin

import com.caplin.integration.datasourcex.reactive.kotlin.Received.Image
import com.caplin.integration.datasourcex.reactive.kotlin.Received.NotFound
import com.caplin.integration.datasourcex.util.store.Version
import com.caplin.integration.datasourcex.util.store.Versioned
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.core.test.TestScope
import io.kotest.engine.coroutines.backgroundScope
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import java.time.Duration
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
                active {
                    record {
                        fetchedPattern(
                            "/TRADE/{id}",
                            configure = { fetchTimeout = Duration.ofSeconds(10) },
                            changes = { changes },
                            fetch = { fetch() },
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

        test("a fetch that throws publishes NotFound") {
            bind(changes) { error("No connection") }
            liberators.request("A", SUBJECT)
            settle()
            liberators.received("A", SUBJECT) shouldContainExactly listOf(NotFound)
        }

        test("a fetch that passes the timeout is cancelled, and publishes NotFound") {
            bindOnDemand()
            liberators.request("A", SUBJECT)
            delay(9.seconds)
            liberators.received("A", SUBJECT).shouldBeEmpty()
            delay(2.seconds)
            fetchesCancelled shouldBe 1
            liberators.received("A", SUBJECT) shouldContainExactly listOf(NotFound)
        }

        test("repeated fetches of an older version count towards the timeout") {
            var isStale = false
            bind(changes) { Versioned(trade("10"), if (isStale) 1 else 2) }
            liberators.request("A", SUBJECT)
            settle()
            isStale = true
            liberators.request("B", SUBJECT)
            delay(11.seconds)
            liberators.received("B", SUBJECT) shouldContainExactly listOf(NotFound)
        }

        test("the timeout covers only the time that a peer waits") {
            bind(changes) { Versioned(trade("10"), 1) }
            liberators.request("A", SUBJECT)
            delay(60.seconds)
            liberators.received("A", SUBJECT) shouldContainExactly listOf(Image(trade("10")))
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
                active {
                    json {
                        fetchedPattern(
                            "/TRADE/{id}",
                            changes = { flow { awaitCancellation() } },
                            fetch = {
                                Versioned(mapOf("id" to pathVariables.getValue("id")), 1)
                            },
                        )
                    }
                }
            }
            liberators.request("A", SUBJECT)
            settle()
            liberators.received("A", SUBJECT) shouldContainExactly listOf(Image("""{"id":"1"}"""))
        }
    })
