package com.caplin.integration.datasourcex.reactive.kotlin

import com.caplin.integration.datasourcex.reactive.api.ContainerEvent
import com.caplin.integration.datasourcex.reactive.api.ContainerEvent.RowEvent
import com.caplin.integration.datasourcex.reactive.api.ContainerKeys
import com.caplin.integration.datasourcex.reactive.api.FieldValue
import com.caplin.integration.datasourcex.reactive.api.RowVersion
import com.caplin.integration.datasourcex.util.SimpleDataSourceConfig.Peer
import com.caplin.integration.datasourcex.util.SimpleDataSourceConfig.Peer.Outgoing
import com.caplin.integration.datasourcex.util.SimpleDataSourceFactory
import com.caplin.integration.datasourcex.util.Subject
import com.caplin.integration.datasourcex.util.store.Versioned
import com.caplin.integration.kotest.LiberatorContainerExtension
import com.caplin.integration.kotest.LiberatorContainerExtension.DefaultContainerConfig
import com.caplin.integration.streamlinkx.ContainerChange.Clear
import com.caplin.integration.streamlinkx.ContainerChange.RowChange.Added
import com.caplin.integration.streamlinkx.ContainerChange.RowChange.Removed
import com.caplin.integration.streamlinkx.StreamLinkConnection
import com.caplin.integration.streamlinkx.filterIsUpdate
import io.kotest.assertions.nondeterministic.eventually
import io.kotest.core.extensions.install
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout

private const val SERVICE = "many-rows-test"

private const val COUNT = 70_000

/** The number of rows that change at one time. */
private const val CHANGES = 20_000

/** Sorts more rows than one message of DataSource can hold, which is 65,535. */
class ManyRowsTest :
    FunSpec({
        timeout = 90.seconds.inWholeMilliseconds

        val fields = checkNotNull(javaClass.getResource("/fields.conf")).readText()
        val liberators =
            List(2) {
                install(
                    LiberatorContainerExtension(
                        System.getenv("LIBERATOR_BASE_IMAGE")?.let {
                            DefaultContainerConfig(fields.byteInputStream(), baseImage = it)
                        } ?: DefaultContainerConfig(fields.byteInputStream()),
                    ),
                )
            }
        val dataSource =
            SimpleDataSourceFactory.createDataSource(
                Peer(
                    name = "many",
                    outgoing =
                        liberators.map {
                            Outgoing(it.containerState.host, it.dataSourcePort, true)
                        },
                    extraConfig = fields,
                ),
            )
        autoClose(dataSource)

        val changes = MutableSharedFlow<Versioned<RowEvent<Map<String, String>>>>()
        dataSource.bind {
            to(SERVICE) {
                activeContainer {
                    record {
                        pattern("/CACHED/{count}", { refine {} }) {
                            val count = pathVariables.getValue("count").toInt()
                            changes
                                .map<_, ContainerEvent<Map<String, String>>> { it.value }
                                .onStart {
                                    emit(
                                        ContainerEvent.Bulk(
                                            List(count) {
                                                RowEvent.Upsert("$it", mapOf("Bid" to "$it"))
                                            },
                                        ),
                                    )
                                }
                        }
                    }
                }
                fetchedContainer {
                    record {
                        pattern(
                            "/FETCHED/{count}",
                            { refine {} },
                            keys = {
                                ContainerKeys.Rows(
                                    List(pathVariables.getValue("count").toInt()) { "$it" }
                                        .associateWith {
                                            RowVersion(1, mapOf("Bid" to FieldValue.of(it)))
                                        },
                                )
                            },
                            fetch = { Versioned(mapOf("Bid" to it), 1) },
                            changes = { changes },
                        )
                    }
                }
            }
        }
        dataSource.start()

        val clients = liberators.map { it.connect("joe") }
        clients.forEach { autoClose(it) }
        beforeSpec {
            withTimeout(60.seconds) {
                clients.forEach {
                    it.awaitConnected()
                    it.awaitServiceUp(SERVICE)
                }
            }
        }

        listOf("CACHED", "FETCHED").forEach { kind ->
            test("the $kind rows keep the order when many rows change") {
                val subject =
                    Subject(listOf(kind, "$COUNT"), mapOf("sort" to "Bid:number:descending"))
                val rows = (0 until COUNT).toList().reversed()
                coroutineScope {
                    val first = ManyRows(this, clients[0], subject)
                    first.shows(rows)
                    // The second Liberator requests a structure that the first already has.
                    val second = ManyRows(this, clients[1], subject)
                    second.shows(rows)
                    first.shows(rows)
                    repeat(CHANGES) {
                        val row = mapOf("Bid" to "${COUNT + it}")
                        changes.emit(Versioned(RowEvent.Upsert("$it", row), 2))
                    }
                    val changed = (0 until CHANGES).reversed() + (CHANGES until COUNT).reversed()
                    first.shows(changed)
                    second.shows(changed)
                    first.job.cancel()
                    second.job.cancel()
                }
            }
        }
    })

/** The keys of the rows that [client] shows for a container. */
private class ManyRows(scope: CoroutineScope, client: StreamLinkConnection, subject: Subject) {
    private val lock = ReentrantLock()
    private val rows = ArrayList<String>(COUNT)
    val job = scope.launch {
        client.getContainer(subject).filterIsUpdate().collect {
            lock.withLock {
                when (it) {
                    is Clear -> rows.clear()
                    is Added -> rows.add(it.index, it.path.value.substringAfterLast('/'))
                    is Removed -> rows.removeAt(it.index)
                }
            }
        }
    }

    suspend fun shows(expected: List<Int>) {
        eventually(30.seconds) {
            val shown = lock.withLock { rows.toList() }
            shown.size shouldBe expected.size
            // The message of a failure must not hold all the rows.
            shown.indices.firstOrNull { shown[it] != "${expected[it]}" } shouldBe null
        }
    }
}
