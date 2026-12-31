package com.caplin.integration.datasourcex.reactive.kotlin

import com.caplin.integration.datasourcex.reactive.api.FetchedContainer
import com.caplin.integration.datasourcex.reactive.api.RowVersion
import com.caplin.integration.datasourcex.reactive.api.fetchedContainer
import com.caplin.integration.datasourcex.reactive.kotlin.Received.Image
import com.caplin.integration.datasourcex.util.flow.VersionedMapEvent
import com.caplin.integration.datasourcex.util.flow.VersionedMapEvent.Removed
import com.caplin.integration.datasourcex.util.flow.VersionedMapEvent.Upsert
import com.caplin.integration.datasourcex.util.store.StoreReader
import com.caplin.integration.datasourcex.util.store.Versioned
import com.caplin.integration.datasourcex.util.store.flowStore
import com.github.benmanes.caffeine.cache.Caffeine
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.core.test.TestScope
import io.kotest.engine.coroutines.backgroundScope
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow

private class Trade(val book: String, val price: String)

class FlowStoreContainerTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        val table =
            linkedMapOf(
                1L to Versioned(Trade("X", "10"), 1),
                2L to Versioned(Trade("Y", "20"), 1),
            )
        val inbound = MutableSharedFlow<VersionedMapEvent<Long, Trade>>()
        val liberators = FakeLiberators()

        fun rows(peer: String) = liberators.structure(peer, "/TRADES/X").map { it.takeLast(1) }

        suspend fun settle() = delay(300.milliseconds)

        suspend fun put(key: Long, trade: Trade, version: Long) {
            table[key] = Versioned(trade, version)
            inbound.emit(Upsert(key, trade, version))
            settle()
        }

        lateinit var source: FetchedContainer<Map<String, String>>

        suspend fun TestScope.open() {
            val scope = backgroundScope
            val store =
                flowStore(
                    object : StoreReader<Long, Trade> {
                        override fun load(key: Long) = table[key]
                    },
                    inbound,
                    Caffeine.newBuilder(),
                    scope,
                    Dispatchers.Unconfined,
                )
            liberators.dataSource.bind(scope) {
                fetchedContainer {
                    record {
                        pattern("/TRADES/{book}") {
                            val book = pathVariables.getValue("book")
                            store
                                .fetchedContainer(
                                    keys = {
                                        table
                                            .filterValues { row -> row.value.book == book }
                                            .mapValues { (_, row) -> RowVersion(row.version) }
                                    },
                                    rowKey = Long::toString,
                                    storeKey = String::toLongOrNull,
                                    predicate = { _, trade -> trade.book == book },
                                    transform = { trade -> mapOf("price" to trade.price) },
                                )
                                .also { source = it }
                        }
                    }
                }
            }
            liberators.request("A", "/TRADES/X")
            settle()
        }

        test("a row enters and leaves the container when its value changes") {
            open()
            rows("A") shouldContainExactly listOf("1")
            put(2, Trade("X", "21"), version = 2)
            rows("A") shouldContainExactly listOf("1", "2")
            put(1, Trade("Y", "11"), version = 2)
            rows("A") shouldContainExactly listOf("2")
            inbound.emit(Removed(2, 3))
            settle()
            rows("A") shouldContainExactly emptyList()
        }

        test("a change of a row of another container has no effect") {
            open()
            put(2, Trade("Y", "22"), version = 2)
            inbound.emit(Removed(2, 3))
            settle()
            rows("A") shouldContainExactly listOf("1")
        }

        test("a late peer receives the latest value") {
            open()
            liberators.request("A", "/TRADES/X-items/1")
            settle()
            put(1, Trade("X", "12"), version = 2)
            liberators.request("B", "/TRADES/X-items/1")
            settle()
            liberators.received("B", "/TRADES/X-items/1") shouldContainExactly
                listOf(Image(mapOf("price" to "12")))
        }

        test("a peer cannot read a row of another container, or a text that is not a key") {
            open()
            listOf("/TRADES/X-items/2", "/TRADES/X-items/other").forEach { path ->
                liberators.request("A", path)
                settle()
                liberators.received("A", path) shouldContainExactly emptyList()
            }
            source.fetch("1")?.value shouldBe mapOf("price" to "10")
            source.fetch("2") shouldBe null
            source.fetch("other") shouldBe null
        }
    })
