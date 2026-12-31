package com.caplin.integration.datasourcex.reactive.kotlin

import app.cash.turbine.test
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
import com.caplin.integration.streamlinkx.StreamLinkConnection.Companion.getSubject
import com.caplin.integration.streamlinkx.filterIsUpdate
import io.kotest.assertions.nondeterministic.continually
import io.kotest.assertions.nondeterministic.eventually
import io.kotest.core.extensions.install
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout

private const val SERVICE = "mapped-test"

private val DESKS = mapOf("north" to listOf("N1", "N2"), "south" to listOf("S1", "S2"))

/** Changes the target of a mapped Container on a Liberator. */
class MappedContainerTest :
    FunSpec({
        timeout = 60.seconds.inWholeMilliseconds

        val fields = checkNotNull(javaClass.getResource("/fields.conf")).readText()
        val liberator =
            install(
                LiberatorContainerExtension(
                    System.getenv("LIBERATOR_BASE_IMAGE")?.let {
                        DefaultContainerConfig(fields.byteInputStream(), baseImage = it)
                    } ?: DefaultContainerConfig(fields.byteInputStream()),
                ),
            )
        val desks = listOf("CACHED", "FETCHED").associateWith { MutableStateFlow("north") }
        val recordDesk = MutableStateFlow("north")
        val dataSource =
            SimpleDataSourceFactory.createDataSource(
                Peer(
                    name = "mapped",
                    outgoing =
                        listOf(
                            Outgoing(
                                liberator.containerState.host,
                                liberator.dataSourcePort,
                                true,
                            ),
                        ),
                    extraConfig = fields,
                ),
            )
        autoClose(dataSource)

        dataSource.bind {
            to(SERVICE) {
                active {
                    mapping {
                        desks.forEach { (kind, desk) ->
                            pattern("/$kind/MINE", { refinerPrefix = "/FILTER" }) {
                                desk.map { Subject(listOf(kind, "DESK", it), queryParameters) }
                            }
                        }
                        pattern("/RECORD/MINE") { recordDesk.map { Subject("RECORD", "DESK", it) } }
                    }
                    record {
                        pattern("/RECORD/DESK/{desk}") {
                            flow {
                                val desk = pathVariables.getValue("desk")
                                emit(
                                    mapOf(
                                        "FullName" to desk,
                                        (if (desk == "north") "Bid" else "Ask") to "1",
                                    ),
                                )
                                awaitCancellation()
                            }
                        }
                    }
                }
                activeContainer {
                    record {
                        pattern("/CACHED/DESK/{desk}", { refine {} }) {
                            flow {
                                DESKS.getValue(pathVariables.getValue("desk")).forEach {
                                    emit(RowEvent.Upsert(it, mapOf("FullName" to it)))
                                }
                                awaitCancellation()
                            }
                        }
                    }
                }
                fetchedContainer {
                    record {
                        pattern(
                            "/FETCHED/DESK/{desk}",
                            { refine {} },
                            keys = {
                                ContainerKeys.Rows(
                                    DESKS.getValue(pathVariables.getValue("desk")).associateWith {
                                        RowVersion(1, mapOf("FullName" to FieldValue.of(it)))
                                    },
                                )
                            },
                            fetch = { Versioned(mapOf("FullName" to it), 1) },
                            changes = { flow { awaitCancellation() } },
                        )
                    }
                }
            }
        }
        dataSource.start()

        val clients = listOf("joe", "jane").map { liberator.connect(it) }
        clients.forEach { autoClose(it) }
        beforeSpec {
            withTimeout(60.seconds) {
                clients.forEach {
                    it.awaitConnected()
                    it.awaitServiceUp(SERVICE)
                }
            }
        }

        val filter = mapOf("filter" to "FullName~1")
        desks.forEach { (kind, desk) ->
            listOf(
                    Triple("a mapped", Subject(kind, "MINE"), Subject(kind, "DESK", "north")),
                    Triple(
                        "a mapped and filtered",
                        Subject(listOf(kind, "MINE"), filter),
                        Subject(listOf(kind, "DESK", "north"), filter),
                    ),
                    Triple(
                        "a mapped Refiner",
                        Subject("FILTER", kind, "MINE"),
                        Subject(listOf(kind, "DESK", "north"), mapOf("filter" to "")),
                    ),
                )
                .forEach { (name, source, north) ->
                    test("$name $kind container has only the rows of its target") {
                        desk.value = "north"
                        fun rowsOf(desk: String) =
                            DESKS.getValue(desk)
                                .filter { north.queryParameters != filter || "1" in it }
                                .map { "/$kind/DESK/$desk-items/$it" }
                        coroutineScope {
                            val (joe, jane) = clients
                            // Liberator has the first target for as long as Joe requests it.
                            val stays = ShownRows(this, joe, north)
                            val mapped = ShownRows(this, jane, source)
                            stays.shows(rowsOf("north"))
                            mapped.shows(rowsOf("north"))
                            listOf("south", "north", "south").forEach {
                                desk.value = it
                                mapped.shows(rowsOf(it))
                                stays.shows(rowsOf("north"))
                            }
                            // A second user of the mapping receives the rows of the latest target.
                            val late = ShownRows(this, joe, source)
                            late.shows(rowsOf("south"))
                            mapped.shows(rowsOf("south"))
                            listOf(stays, mapped, late).forEach { it.job.cancel() }
                        }
                    }
                }
        }

        test("a mapped record has only the fields of its target") {
            val (joe, jane) = clients
            coroutineScope {
                val stays = launch {
                    joe.getSubject(Subject("RECORD", "DESK", "north")).collect {}
                }
                jane.getSubject(Subject("RECORD", "MINE")).filterIsUpdate().test(30.seconds) {
                    listOf("north", "south", "north").forEach {
                        recordDesk.value = it
                        awaitItem() shouldBe
                            mapOf("FullName" to it, (if (it == "north") "Bid" else "Ask") to "1")
                    }
                    cancelAndIgnoreRemainingEvents()
                }
                stays.cancel()
            }
        }
    })

/** The rows that [client] shows for a container. */
private class ShownRows(scope: CoroutineScope, client: StreamLinkConnection, subject: Subject) {
    private val rows = CopyOnWriteArrayList<String>()
    val job = scope.launch {
        client.getContainer(subject).filterIsUpdate().collect {
            when (it) {
                is Clear -> rows.clear()
                is Added -> rows.add(it.index, it.path.value)
                is Removed -> rows.remove(it.path.value)
            }
        }
    }

    suspend fun shows(expected: List<String>) {
        eventually(10.seconds) { rows.toList() shouldBe expected }
        continually(300.milliseconds) { rows.toList() shouldBe expected }
    }
}
