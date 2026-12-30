@file:OptIn(ExperimentalCoroutinesApi::class)

package com.caplin.integration.datasourcex.util

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

class BatchingTest :
    FunSpec({
        test("keys that arrive in the window are loaded together") {
            runTest {
                val loads = mutableListOf<Set<String>>()
                val load =
                    backgroundScope.batching<String, String>(window = 10.milliseconds) { keys ->
                        loads += keys
                        keys.associateWith { "value of $it" }
                    }

                val a = async { load("a") }
                delay(9.milliseconds)
                val b = async { load("b") }

                listOf(a, b).awaitAll() shouldBe listOf("value of a", "value of b")
                currentTime shouldBe 10
                loads shouldContainExactly listOf(setOf("a", "b"))
            }
        }

        test("a key that arrives after the window starts another batch") {
            runTest {
                val loads = mutableListOf<Set<String>>()
                val load =
                    backgroundScope.batching<String, String>(window = 10.milliseconds) { keys ->
                        loads += keys
                        keys.associateWith { it }
                    }

                val a = async { load("a") }
                delay(11.milliseconds)
                val b = async { load("b") }

                listOf(a, b).awaitAll()
                loads shouldContainExactly listOf(setOf("a"), setOf("b"))
            }
        }

        test("a full batch loads before the window ends") {
            runTest {
                val loads = mutableListOf<Set<String>>()
                val load =
                    backgroundScope.batching<String, String>(window = 1.seconds, maxSize = 2) {
                        loads += it
                        it.associateWith { key -> key }
                    }

                listOf("a", "b").map { async { load(it) } }.awaitAll()

                currentTime shouldBe 0
                loads shouldContainExactly listOf(setOf("a", "b"))
            }
        }

        test("callers of the same key share one load of it") {
            runTest {
                val loads = mutableListOf<Set<String>>()
                val load =
                    backgroundScope.batching<String, String> { keys ->
                        loads += keys
                        keys.associateWith { it }
                    }

                List(3) { async { load("a") } }.awaitAll() shouldBe listOf("a", "a", "a")
                loads shouldContainExactly listOf(setOf("a"))
            }
        }

        test("a key that the load leaves out is null") {
            runTest {
                val load = backgroundScope.batching<String, String> { emptyMap() }
                load("a") shouldBe null
            }
        }

        test("a failed load fails its callers, and the next batch loads") {
            runTest {
                var attempts = 0
                val load =
                    backgroundScope.batching<String, String> { keys ->
                        check(++attempts > 1) { "No connection" }
                        keys.associateWith { it }
                    }

                shouldThrow<IllegalStateException> { load("a") }.message shouldBe "No connection"
                load("a") shouldBe "a"
            }
        }

        test("a caller that stops waiting before the load leaves its key out") {
            runTest {
                val loads = mutableListOf<Set<String>>()
                val load =
                    backgroundScope.batching<String, String> { keys ->
                        loads += keys
                        keys.associateWith { it }
                    }

                val a = async { load("a") }
                val b = async { load("b") }
                runCurrent()
                a.cancel()

                b.await() shouldBe "b"
                loads shouldContainExactly listOf(setOf("b"))
            }
        }

        test("the load is cancelled when its last caller stops waiting") {
            runTest {
                val started = CompletableDeferred<Unit>()
                val cancelled = CompletableDeferred<Unit>()
                val load =
                    backgroundScope.batching<String, String> {
                        started.complete(Unit)
                        try {
                            awaitCancellation()
                        } finally {
                            cancelled.complete(Unit)
                        }
                    }

                val a = async { load("a") }
                val b = async { load("b") }
                started.await()

                a.cancel()
                runCurrent()
                cancelled.isCompleted shouldBe false

                b.cancel()
                cancelled.await()
            }
        }

        test("a batch whose callers all leave before the window ends does not load") {
            runTest {
                val loads = mutableListOf<Set<String>>()
                val load =
                    backgroundScope.batching<String, String> { keys ->
                        loads += keys
                        emptyMap()
                    }

                val a = async { load("a") }
                runCurrent()
                a.cancel()
                delay(1.seconds)

                loads.shouldBeEmpty()
            }
        }

        test("a timeout in the load is a failure for its callers and not their cancellation") {
            runTest {
                val load =
                    backgroundScope.batching<String, String> {
                        kotlinx.coroutines.withTimeout(5.milliseconds) { awaitCancellation() }
                    }

                shouldThrow<IllegalStateException> { load("a") }
            }
        }
    })
