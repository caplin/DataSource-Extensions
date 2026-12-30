package com.caplin.integration.datasourcex.reactive.reactivestreams

import com.caplin.datasource.DataSource
import com.caplin.datasource.Peer
import com.caplin.datasource.SubjectErrorEvent
import com.caplin.datasource.messaging.Message
import com.caplin.datasource.messaging.MessageFactory
import com.caplin.datasource.messaging.record.GenericMessage
import com.caplin.datasource.publisher.CompatibilityPublisher
import com.caplin.datasource.publisher.DataProvider
import com.caplin.integration.datasourcex.util.AntPatternNamespace
import com.caplin.integration.datasourcex.util.store.Versioned
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.mockk.Runs
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.reactive.asPublisher

class FetchedPublisherTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        val message = mockk<GenericMessage>(relaxed = true)
        val error = mockk<SubjectErrorEvent>()
        val publisher =
            mockk<CompatibilityPublisher> {
                every { messageFactory } returns
                    mockk<MessageFactory> {
                        every { createGenericMessage(any()) } returns message
                        every { createSubjectErrorEvent(any(), any()) } returns error
                    }
                every { publishToSubscribedPeers(any<Message>()) } just Runs
                every { publishSubjectErrorEvent(any()) } just Runs
            }
        val provider = slot<DataProvider>()
        val dataSource =
            mockk<DataSource> {
                every {
                    createCompatibilityPublisher(any<AntPatternNamespace>(), capture(provider))
                } answers { publisher.also(provider.captured::setPublisher) }
            }

        val thePeer = mockk<Peer>()

        fun request(fetch: Flow<Versioned<Map<String, String>>>) {
            Bind.using(dataSource) {
                active {
                    record {
                        fetchedPattern(
                            "/TRADE/{id}",
                            fetch = { fetch.asPublisher() },
                            changes = {
                                flow<Versioned<Map<String, String>>> { awaitCancellation() }
                                    .asPublisher()
                            },
                        )
                    }
                }
            }
            provider.captured.onRequest(
                mockk {
                    every { subject } returns "/TRADE/1"
                    every { peer } returns thePeer
                },
            )
        }

        test("the first element of the fetch publisher is published") {
            request(flowOf(Versioned(mapOf("price" to "10"), 1)))
            verify(timeout = 5000) { publisher.publishToSubscribedPeers(message) }
            verify { message.setField("price", "10") }
        }

        test("an empty fetch publisher publishes NotFound") {
            request(emptyFlow())
            verify(timeout = 5000) { publisher.publishSubjectErrorEvent(error) }
        }

        test("the last discard cancels the fetch publisher") {
            val started = CountDownLatch(1)
            val cancelled = CountDownLatch(1)
            request(
                flow {
                    started.countDown()
                    try {
                        awaitCancellation()
                    } finally {
                        cancelled.countDown()
                    }
                },
            )
            started.await(5, TimeUnit.SECONDS) shouldBe true
            provider.captured.onDiscard(
                mockk {
                    every { subject } returns "/TRADE/1"
                    every { peer } returns thePeer
                },
            )
            cancelled.await(5, TimeUnit.SECONDS) shouldBe true
        }
    })
