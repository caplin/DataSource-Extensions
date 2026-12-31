@file:OptIn(ExperimentalCoroutinesApi::class)

package com.caplin.integration.datasourcex.util.flow

import app.cash.turbine.test
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.equals.shouldBeEqual
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.types.shouldBeInstanceOf
import java.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.consumeAsFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.toList

class BufferKtTest :
    FunSpec({
        test("bufferingDebounce accepts a Kotlin Duration") {
            val channel = Channel<String>(Channel.BUFFERED)
            channel.consumeAsFlow().bufferingDebounce(10.milliseconds).test {
                channel.send("A")
                delay(5)
                channel.send("B")
                delay(9)
                expectNoEvents()
                delay(2)
                awaitItem() shouldBeEqual listOf("A", "B")
                channel.close()
                awaitComplete()
            }
        }

        test("bufferingDebounce accepts milliseconds") {
            val channel = Channel<String>(Channel.BUFFERED)
            channel.consumeAsFlow().bufferingDebounce(10).test {
                delay(1)
                channel.send("A")
                delay(11)
                awaitItem() shouldBeEqual listOf("A")
                channel.send("B")
                delay(5)
                channel.send("C")
                delay(5)
                channel.send("D")
                delay(11)
                awaitItem() shouldBeEqual listOf("B", "C", "D")
                channel.send("E")
                delay(9)
                channel.send("F")
                awaitItem() shouldBeEqual listOf("E", "F")
                channel.close()
                awaitComplete()
            }
        }

        test("bufferingDebounce accepts a Java Duration") {
            val channel = Channel<String>(Channel.BUFFERED)
            channel.consumeAsFlow().bufferingDebounce(Duration.ofMillis(10)).test {
                delay(1)
                channel.send("A")
                delay(11)
                awaitItem() shouldBeEqual listOf("A")
                channel.close()
                awaitComplete()
            }
        }

        test("bufferingDebounce emits after the longest wait when the upstream never pauses") {
            flow {
                    repeat(40) {
                        emit(it)
                        delay(10)
                    }
                }
                .bufferingDebounce(100.milliseconds, maxWait = 150.milliseconds)
                .toList()
                .also { it.size shouldBeGreaterThan 1 }
                .flatten() shouldBeEqual (0 until 40).toList()
        }

        test("bufferingDebounce emits the remaining elements and then the upstream error") {
            val channel = Channel<String>(Channel.BUFFERED)
            channel.receiveAsFlow().bufferingDebounce(10).test {
                channel.send("A")
                delay(50) // Ensure "A" is processed into bufferedItems
                channel.close(IllegalArgumentException("test error"))
                awaitItem() shouldBeEqual listOf("A")
                awaitError().shouldBeInstanceOf<IllegalArgumentException>()
            }
        }

        test("bufferingDebounce emits the remaining elements when the upstream completes") {
            val channel = Channel<String>(Channel.BUFFERED)
            channel.consumeAsFlow().bufferingDebounce(1000).test {
                channel.send("A")
                channel.send("B")
                channel.close()
                awaitItem() shouldBeEqual listOf("A", "B")
                awaitComplete()
            }
        }
    })
