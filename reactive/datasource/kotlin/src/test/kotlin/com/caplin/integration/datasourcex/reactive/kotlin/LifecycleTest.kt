package com.caplin.integration.datasourcex.reactive.kotlin

import com.caplin.datasource.DataSource
import com.caplin.datasource.channel.Channel
import com.caplin.datasource.channel.ChannelListener
import com.caplin.integration.datasourcex.util.LifecycleDataSource
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import io.mockk.verifyOrder
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

class LifecycleTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        val listener = slot<ChannelListener>()
        val sdk =
            mockk<DataSource>(relaxed = true) {
                every { peers } returns emptySet()
                every { addGenericChannelListener(any(), capture(listener)) } answers {}
            }
        val dataSource = LifecycleDataSource(sdk)

        class Probe {
            val started = CompletableDeferred<Unit>()
            val ended = CompletableDeferred<Unit>()

            suspend fun run(): Nothing {
                started.complete(Unit)
                try {
                    awaitCancellation()
                } finally {
                    ended.complete(Unit)
                }
            }
        }

        val supplier = Probe()
        val broadcast = Probe()
        val channel = mockk<Channel>(relaxed = true) { every { subject } returns "/CHANNEL/1" }

        suspend fun start() {
            dataSource.bind {
                channel { record { pattern("/CHANNEL/{id}") { supplier.run() } } }
                broadcast { record { path("/BROADCAST", flow { broadcast.run() }) } }
            }
            listener.captured.onChannelOpen(channel)
            inRealTime {
                supplier.started.await()
                broadcast.started.await()
            }
        }

        test("close stops the SDK, then ends the bindings without an error to the peers") {
            start()
            dataSource.close()
            inRealTime {
                supplier.ended.await()
                broadcast.ended.await()
            }
            verifyOrder { sdk.stop() }
            verify(exactly = 0) { channel.sendSubjectError(any(), any()) }
        }

        test("a DataSource whose status is down keeps its bindings") {
            start()
            dataSource.setStatusDown()
            inRealTime { delay(50.milliseconds) }
            supplier.ended.isCompleted shouldBe false
            broadcast.ended.isCompleted shouldBe false
            dataSource.close()
        }
    })

/** The bindings run on other threads, so the virtual time of the test does not apply. */
private suspend fun inRealTime(block: suspend () -> Unit) =
    withContext(Dispatchers.Default) { withTimeout(5.seconds) { block() } }
