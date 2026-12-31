package com.caplin.integration.datasourcex.reactive.kotlin

import com.caplin.datasource.DataSource
import com.caplin.datasource.SubjectError
import com.caplin.datasource.SubjectError.Unavailable
import com.caplin.datasource.channel.Channel
import com.caplin.datasource.channel.ChannelListener
import com.caplin.datasource.channel.JsonChannel
import com.caplin.datasource.channel.JsonChannelListener
import com.caplin.datasource.namespace.Namespace
import com.caplin.datasource.publisher.ActivePublisher
import com.caplin.datasource.publisher.DataProvider
import com.caplin.integration.datasourcex.reactive.api.ChannelType
import com.caplin.integration.datasourcex.reactive.api.SubjectException
import com.caplin.integration.datasourcex.util.AntPatternNamespace
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.coroutines.backgroundScope
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.map

class SupplierTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        val mappingProvider = slot<DataProvider>()
        val recordListener = slot<ChannelListener>()
        val jsonListener = slot<JsonChannelListener>()
        val publisher = mockk<ActivePublisher>(relaxed = true)
        val dataSource =
            mockk<DataSource>(relaxed = true) {
                every { createActivePublisher(any<Namespace>(), capture(mappingProvider)) } answers
                    {
                        secondArg<DataProvider>().setPublisher(publisher)
                        publisher
                    }
                every { addGenericChannelListener(any(), capture(recordListener)) } answers {}
                every { addJsonChannelListener(any(), capture(jsonListener)) } answers {}
            }

        test("a supplier of a mapping that throws sends Unavailable") {
            dataSource.bind(scope = backgroundScope) {
                active { mapping { pattern("/MAP/{id}") { error("No mapping") } } }
            }
            mappingProvider.captured.onRequest(mockk { every { subject } returns "/MAP/1" })
            delay(1.milliseconds)
            verify(exactly = 1) {
                publisher.messageFactory.createSubjectErrorEvent("/MAP/1", Unavailable)
                publisher.publishSubjectErrorEvent(any())
            }
        }

        test("a supplier of a record channel that throws sends Unavailable") {
            dataSource.bind(scope = backgroundScope) {
                channel { record { pattern("/CHANNEL/{id}") { error("No channel") } } }
            }
            val channel = mockk<Channel>(relaxed = true) { every { subject } returns "/CHANNEL/1" }
            recordListener.captured.onChannelOpen(channel)
            delay(1.milliseconds)
            verify(exactly = 1) { channel.sendSubjectError("/CHANNEL/1", Unavailable) }
        }

        test("a supplier of a JSON channel that throws sends Unavailable") {
            dataSource.bind(scope = backgroundScope) {
                channel {
                    json {
                        namespace(AntPatternNamespace("/CHANNEL/{id}"), String::class.java) {
                            error("No channel")
                        }
                    }
                }
            }
            val channel =
                mockk<JsonChannel>(relaxed = true) { every { subject } returns "/CHANNEL/1" }
            jsonListener.captured.onChannelOpen(channel)
            delay(1.milliseconds)
            verify(exactly = 1) { channel.sendSubjectError("/CHANNEL/1", Unavailable) }
        }

        test("a supplier can name the error") {
            dataSource.bind(scope = backgroundScope) {
                channel {
                    record {
                        pattern("/CHANNEL/{id}") {
                            val denied = SubjectException(SubjectError.ReadDeny)
                            throw IllegalStateException("The framework wraps it", denied)
                        }
                    }
                }
            }
            val channel = mockk<Channel>(relaxed = true) { every { subject } returns "/CHANNEL/1" }
            recordListener.captured.onChannelOpen(channel)
            delay(1.milliseconds)
            verify(exactly = 1) {
                channel.sendSubjectError("/CHANNEL/1", SubjectError.ReadDeny)
            }
        }

        test("a one-way channel keeps the message that arrives while its supplier is suspended") {
            val isReady = CompletableDeferred<Unit>()
            dataSource.bind(scope = backgroundScope) {
                channel {
                    record {
                        pattern(
                            "/CHANNEL/{id}",
                            { channelType = ChannelType.UNIDIRECTIONAL_STREAM },
                        ) {
                            isReady.await()
                            receive.map { mapOf("echo" to "$it") }
                        }
                    }
                }
            }
            val channel = mockk<Channel>(relaxed = true) { every { subject } returns "/CHANNEL/1" }
            recordListener.captured.onChannelOpen(channel)
            recordListener.captured.onMessageReceived(
                channel,
                mockk { every { fields } returns emptyList() },
            )
            delay(1.milliseconds)
            verify(exactly = 0) { channel.sendMessage(any()) }
            isReady.complete(Unit)
            delay(1.milliseconds)
            verify(exactly = 1) { channel.sendMessage(any()) }
        }
    })
