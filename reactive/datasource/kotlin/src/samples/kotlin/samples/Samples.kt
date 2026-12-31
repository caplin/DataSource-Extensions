package samples

import com.caplin.datasource.DataSource
import com.caplin.integration.datasourcex.reactive.api.ContainerEvent.RowEvent
import com.caplin.integration.datasourcex.reactive.api.ContainerKeys
import com.caplin.integration.datasourcex.reactive.api.ContainerQuery
import com.caplin.integration.datasourcex.reactive.api.FieldType
import com.caplin.integration.datasourcex.reactive.api.RowVersion
import com.caplin.integration.datasourcex.reactive.api.Sort
import com.caplin.integration.datasourcex.reactive.api.fetchedContainer
import com.caplin.integration.datasourcex.reactive.kotlin.bind
import com.caplin.integration.datasourcex.util.ObjectMappingToken
import com.caplin.integration.datasourcex.util.batching
import com.caplin.integration.datasourcex.util.store.FlowStore
import com.caplin.integration.datasourcex.util.store.Versioned
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

class Samples {

    interface TradeRepository {
        /** The identifier and the version of each trade in the book. */
        suspend fun versions(book: String): Map<String, RowVersion>

        /** The trades with the given identifiers, from one query. */
        suspend fun load(ids: Set<String>): Map<String, Versioned<Map<String, String>>>

        fun changes(book: String): Flow<Versioned<RowEvent<Map<String, String>>>>
    }

    fun fetched(dataSource: DataSource, scope: CoroutineScope, trades: TradeRepository) {
        val trade = scope.batching(load = trades::load)
        dataSource.bind {
            to("trades") {
                fetchedContainer {
                    record {
                        pattern(
                            pattern = "/trades/{book}",
                            keys = {
                                ContainerKeys.Rows(trades.versions(pathVariables.getValue("book")))
                            },
                            fetch = { id -> trade(id) },
                            changes = { trades.changes(pathVariables.getValue("book")) },
                        )
                    }
                }
            }
        }
    }

    class Trade(val book: String, val price: String)

    fun fetchedFromStore(
        dataSource: DataSource,
        store: FlowStore<Long, Trade>,
        versions: suspend (book: String) -> Map<Long, RowVersion>,
    ) {
        dataSource.bind {
            to("trades") {
                fetchedContainer {
                    record {
                        pattern("/trades/{book}") {
                            val book = pathVariables.getValue("book")
                            store.fetchedContainer(
                                keys = { versions(book) },
                                rowKey = Long::toString,
                                storeKey = String::toLongOrNull,
                                predicate = { _, trade -> trade.book == book },
                                transform = { mapOf("price" to it.price) },
                            )
                        }
                    }
                }
            }
        }
    }

    interface FilteredTradeRepository {
        /** The trades that the query can list, with the values of `query.fields`. */
        suspend fun find(book: String, query: ContainerQuery): Map<String, RowVersion>

        suspend fun load(id: String): Versioned<Map<String, String>>?

        fun changes(book: String): Flow<Versioned<RowEvent<Map<String, String>>>>
    }

    fun refined(dataSource: DataSource, trades: FilteredTradeRepository) {
        dataSource.bind {
            to("trades") {
                fetchedContainer {
                    record {
                        pattern(
                            pattern = "/trades/{book}",
                            configure = {
                                limit = { 500 }
                                refine {
                                    fieldTypes =
                                        mapOf(
                                            "price" to FieldType.DECIMAL,
                                            "executionTime" to FieldType.INSTANT,
                                        )
                                    defaultOrder =
                                        listOf(
                                            Sort(
                                                "executionTime",
                                                FieldType.INSTANT,
                                                isDescending = true,
                                            ),
                                        )
                                }
                            },
                            keys = { query ->
                                ContainerKeys.Rows(
                                    trades.find(pathVariables.getValue("book"), query),
                                )
                            },
                            fetch = { id -> trades.load(id) },
                            changes = { trades.changes(pathVariables.getValue("book")) },
                        )
                    }
                }
            }
        }
    }

    fun bind(dataSource: DataSource) {
        dataSource.bind {
            to("my-service") {
                active {
                    record {
                        path(
                            path = "/example/activeSubject",
                            publisher =
                                flow {
                                    var count = 0
                                    while (true) {
                                        emit(mapOf("Count" to "${count++}"))
                                        delay(1.seconds)
                                    }
                                },
                        )
                    }

                    json {
                        pattern(
                            pattern = "/{username}/example/subjectPattern/{myKey}",
                            configure = {
                                objectMappings = mapOf("username" to ObjectMappingToken.USER_ID)
                            },
                        ) {
                            val username: String by pathVariables
                            val myKey: String by pathVariables
                            flow {
                                var count = 0
                                while (true) {
                                    emit(JsonObject("$username $myKey ${count++}"))
                                    delay(1.seconds)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
