package com.caplin.integration.datasourcex.reactive.kotlin

import com.caplin.datasource.DataSource
import com.caplin.datasource.SubjectError.NotFound
import com.caplin.datasource.channel.Channel
import com.caplin.datasource.channel.ChannelListener
import com.caplin.datasource.channel.JsonChannel
import com.caplin.datasource.channel.JsonChannelListener
import com.caplin.datasource.namespace.Namespace
import com.caplin.datasource.publisher.ActivePublisher
import com.caplin.datasource.publisher.DataProvider
import com.caplin.integration.datasourcex.util.AntPatternNamespace
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.coroutines.backgroundScope
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.delay

/** A supplier can throw before it returns a Flow. The peer must then receive NotFound. */
class SupplierFailureTest :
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

        test("a mapping") {
            dataSource.bind(scope = backgroundScope) {
                active { mapping { pattern("/MAP/{id}") { error("No mapping") } } }
            }
            mappingProvider.captured.onRequest(mockk { every { subject } returns "/MAP/1" })
            delay(1.milliseconds)
            verify(exactly = 1) {
                publisher.messageFactory.createSubjectErrorEvent("/MAP/1", NotFound)
                publisher.publishSubjectErrorEvent(any())
            }
        }

        test("a record channel") {
            dataSource.bind(scope = backgroundScope) {
                channel { record { pattern("/CHANNEL/{id}") { error("No channel") } } }
            }
            val channel = mockk<Channel>(relaxed = true) { every { subject } returns "/CHANNEL/1" }
            recordListener.captured.onChannelOpen(channel)
            delay(1.milliseconds)
            verify(exactly = 1) { channel.sendSubjectError("/CHANNEL/1", NotFound) }
        }

        test("a JSON channel") {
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
            verify(exactly = 1) { channel.sendSubjectError("/CHANNEL/1", NotFound) }
        }
    })
