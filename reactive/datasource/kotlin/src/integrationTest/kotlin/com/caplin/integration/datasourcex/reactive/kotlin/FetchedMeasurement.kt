package com.caplin.integration.datasourcex.reactive.kotlin

import com.caplin.integration.datasourcex.reactive.api.ContainerEvent.RowEvent.Upsert
import com.caplin.integration.datasourcex.reactive.api.ContainerKeys
import com.caplin.integration.datasourcex.reactive.api.RowVersion
import com.caplin.integration.datasourcex.util.SimpleDataSourceConfig.Peer
import com.caplin.integration.datasourcex.util.SimpleDataSourceConfig.Peer.Outgoing
import com.caplin.integration.datasourcex.util.SimpleDataSourceFactory
import com.caplin.integration.datasourcex.util.batching
import com.caplin.integration.datasourcex.util.store.Versioned
import com.caplin.integration.kotest.LiberatorContainerExtension
import com.caplin.integration.kotest.LiberatorContainerExtension.DefaultContainerConfig
import com.caplin.integration.streamlinkx.StreamLinkConnection
import com.caplin.streamlink.BaseSubscriptionListener
import com.caplin.streamlink.JsonEvent
import com.caplin.streamlink.Subscription
import io.kotest.core.extensions.install
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import java.lang.management.ManagementFactory
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withTimeout

private const val SERVICE = "fetched-measurement"
private const val ROWS = 50_000
private const val OPEN_ROWS = 500

/** A row of 60 fields, about the size of a trade on a blotter. */
private fun row(key: Int): Map<String, String> =
    (0 until 60).associate { "field$it" to "value-$key-$it" }

/**
 * Compares the heap of a Cached Container and a Fetched Container of 50,000 Rows, and counts the
 * queries that a second Liberator causes. Runs only when `MEASURE_FETCHED` is `true`.
 */
class FetchedMeasurement :
    FunSpec({
        val isEnabled = System.getenv("MEASURE_FETCHED") == "true"

        test("heap and queries of a large Container").config(
            enabled = isEnabled,
            timeout = 3.minutes,
        ) {
            fun liberator() =
                LiberatorContainerExtension(
                    System.getenv("LIBERATOR_BASE_IMAGE")?.let {
                        DefaultContainerConfig(baseImage = it)
                    } ?: DefaultContainerConfig(),
                )
            val first = install(liberator())
            val second = install(liberator())
            val queries = AtomicInteger()
            val scope = CoroutineScope(Dispatchers.Default)
            val fetchRow =
                scope.batching<String, Versioned<Map<String, String>>> { keys ->
                    val _ = queries.incrementAndGet()
                    delay(20.milliseconds)
                    keys.associateWith { Versioned(row(it.toInt()), 1) }
                }

            val dataSource =
                SimpleDataSourceFactory.createDataSource(
                    Peer(
                        name = "measurement",
                        outgoing =
                            listOf(first, second).map {
                                Outgoing(it.containerState.host, it.dataSourcePort, true)
                            },
                    ),
                )
            dataSource.bind {
                to(SERVICE, { discardTimeout = Duration.ofSeconds(1) }) {
                    activeContainer {
                        json {
                            pattern("/CACHED/{id}") {
                                flow {
                                    repeat(ROWS) { emit(Upsert("$it", row(it))) }
                                    awaitCancellation()
                                }
                            }
                        }
                    }
                    fetchedContainer {
                        json {
                            pattern(
                                "/FETCHED/{id}",
                                keys = {
                                    ContainerKeys.Rows(
                                        (0 until ROWS).associate { "$it" to RowVersion(1) },
                                    )
                                },
                                fetch = { key -> fetchRow(key) },
                                changes = { flow { awaitCancellation() } },
                            )
                        }
                    }
                }
            }
            dataSource.start()
            val early = first.connect("early")
            val late = second.connect("late")
            try {
                withTimeout(60.seconds) {
                    listOf(early, late).forEach {
                        it.awaitConnected()
                        it.awaitServiceUp(SERVICE)
                    }
                }
                val idle = usedHeap()
                val retained =
                    listOf("CACHED", "FETCHED").associateWith { mode ->
                        coroutineScope {
                            val earlyRead = CompletableDeferred<Unit>()
                            val lateRead = CompletableDeferred<Unit>()
                            val earlyRows = early.openWindow(mode) { earlyRead.complete(Unit) }
                            withTimeout(40.seconds) { earlyRead.await() }
                            val before = queries.get()
                            val lateRows = late.openWindow(mode) { lateRead.complete(Unit) }
                            withTimeout(40.seconds) { lateRead.await() }
                            val heap = usedHeap() - idle
                            println(
                                "MEASURED $mode: ${heap / 1024 / 1024} MiB above idle, " +
                                    "$before queries for the first Liberator, " +
                                    "${queries.get() - before} for the second",
                            )
                            listOf(earlyRows, lateRows).forEach { it.unsubscribe() }
                            heap
                        }
                            .also { delay(4.seconds) }
                    }
                (retained.getValue("FETCHED") < retained.getValue("CACHED") / 2) shouldBe true
            } finally {
                early.close()
                late.close()
                dataSource.close()
                scope.cancel()
            }
        }
    })

/** Opens a window of [OPEN_ROWS] Rows. Calls [onRead] when each of these Rows has a value. */
private fun StreamLinkConnection.openWindow(mode: String, onRead: () -> Unit): Subscription {
    val read = ConcurrentHashMap.newKeySet<String>()
    return subscribe(
        "/$mode/1",
        object : BaseSubscriptionListener() {
            override fun onJsonUpdate(subscription: Subscription, event: JsonEvent) {
                if (read.add(event.subject) && read.size == OPEN_ROWS) onRead()
            }
        },
        createContainerSubscriptionParameters().setWindow(0, OPEN_ROWS),
    )
}

private suspend fun usedHeap(): Long {
    repeat(3) {
        System.gc()
        delay(200.milliseconds)
    }
    return ManagementFactory.getMemoryMXBean().heapMemoryUsage.used
}
