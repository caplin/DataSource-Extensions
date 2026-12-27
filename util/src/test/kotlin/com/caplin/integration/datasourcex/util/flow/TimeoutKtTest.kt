@file:OptIn(ExperimentalCoroutinesApi::class)

package com.caplin.integration.datasourcex.util.flow

import app.cash.turbine.test
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import java.time.Duration
import java.util.concurrent.TimeoutException
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.consumeAsFlow

internal class TimeoutKtTest :
    FunSpec({
        test("timeoutFirst accepts a Kotlin Duration") {
            Channel<String>().consumeAsFlow().timeoutFirst(10.milliseconds).test {
                delay(9)
                expectNoEvents()
                delay(1)
                awaitError().shouldBeInstanceOf<TimeoutException>()
            }
        }

        test("timeoutFirstOrDefault accepts a Kotlin Duration") {
            listOf<Flow<String?>>(
                    Channel<String>().consumeAsFlow().timeoutFirstOrDefault(10.milliseconds, "D"),
                    Channel<String>().consumeAsFlow().timeoutFirstOrDefault(10.milliseconds) {
                        "D"
                    },
                )
                .forEach { flow ->
                    flow.test {
                        delay(9)
                        expectNoEvents()
                        delay(1)
                        expectMostRecentItem() shouldBe "D"
                    }
                }
        }

        test("timeoutFirstOrNull accepts a Kotlin Duration") {
            Channel<String>().consumeAsFlow().timeoutFirstOrNull(10.milliseconds).test {
                delay(9)
                expectNoEvents()
                delay(1)
                expectMostRecentItem() shouldBe null
            }
        }

        test("timeoutFirst fails when the first element is late") {
            val channel = Channel<String>()
            channel.consumeAsFlow().timeoutFirst(10).test {
                delay(9)
                expectNoEvents()
                delay(1)
                awaitError().shouldBeInstanceOf<TimeoutException>()
            }
        }

        test("timeoutFirst accepts a Java Duration") {
            val channel = Channel<String>()
            channel.consumeAsFlow().timeoutFirst(Duration.ofMillis(10)).test {
                delay(10)
                awaitError().shouldBeInstanceOf<TimeoutException>()
            }
        }

        test("timeoutFirst emits the upstream when the first element is on time") {
            val channel = Channel<String>()
            channel.consumeAsFlow().timeoutFirst(10).test {
                delay(9)
                expectNoEvents()
                channel.send("S")
                expectMostRecentItem() shouldBe "S"
                delay(10)
                expectNoEvents()
                channel.close()
                awaitComplete()
            }
        }

        test("timeoutFirstOrNull emits null when the first element is late") {
            val channel = Channel<String>()
            channel.consumeAsFlow().timeoutFirstOrNull(10).test {
                delay(9)
                expectNoEvents()
                delay(1)
                expectMostRecentItem() shouldBe null
                channel.send("S")
                expectMostRecentItem() shouldBe "S"
                delay(10)
                expectNoEvents()
                channel.close()
                awaitComplete()
            }
        }

        test("timeoutFirstOrNull accepts a Java Duration") {
            val channel = Channel<String>()
            channel.consumeAsFlow().timeoutFirstOrNull(Duration.ofMillis(10)).test {
                delay(10)
                expectMostRecentItem() shouldBe null
                channel.close()
                awaitComplete()
            }
        }

        test("timeoutFirstOrNull emits the upstream when the first element is on time") {
            val channel = Channel<String>()
            channel.consumeAsFlow().timeoutFirstOrNull(10).test {
                delay(9)
                expectNoEvents()
                channel.send("S")
                expectMostRecentItem() shouldBe "S"
                delay(10)
                expectNoEvents()
                channel.close()
                awaitComplete()
            }
        }

        test("timeoutFirstOrDefault emits the default when the first element is late") {
            val channel = Channel<String>()
            channel
                .consumeAsFlow()
                .timeoutFirstOrDefault(10) { "X" }
                .test {
                    delay(9)
                    expectNoEvents()
                    delay(1)
                    expectMostRecentItem() shouldBe "X"
                    channel.send("S")
                    expectMostRecentItem() shouldBe "S"
                    channel.close()
                    awaitComplete()
                }
        }

        test("timeoutFirstOrDefault accepts a Java Duration and a function") {
            val channel = Channel<String>()
            channel
                .consumeAsFlow()
                .timeoutFirstOrDefault(Duration.ofMillis(10)) { "X" }
                .test {
                    delay(10)
                    expectMostRecentItem() shouldBe "X"
                    channel.close()
                    awaitComplete()
                }
        }

        test("timeoutFirstOrDefault accepts a Java Duration and a value") {
            val channel = Channel<String>()
            channel.consumeAsFlow().timeoutFirstOrDefault(Duration.ofMillis(10), "X").test {
                delay(10)
                expectMostRecentItem() shouldBe "X"
                channel.close()
                awaitComplete()
            }
        }

        test("timeoutFirstOrDefault emits an early upstream error") {
            val channel = Channel<String>()
            channel
                .consumeAsFlow()
                .timeoutFirstOrDefault(10) { "X" }
                .test {
                    delay(9)
                    expectNoEvents()
                    channel.close(IllegalArgumentException())
                    awaitError()
                }
        }

        test("timeoutFirstOrDefault emits the upstream when the first element is on time") {
            val channel = Channel<String>()
            channel
                .consumeAsFlow()
                .timeoutFirstOrDefault(10) { "X" }
                .test {
                    delay(9)
                    expectNoEvents()
                    channel.send("S")
                    expectMostRecentItem() shouldBe "S"
                    delay(10)
                    expectNoEvents()
                    channel.close()
                    awaitComplete()
                }
        }
    })
