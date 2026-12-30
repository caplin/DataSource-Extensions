package samples

import com.caplin.datasource.DataSource
import com.caplin.integration.datasourcex.reactive.api.ContainerEvent.RowEvent
import com.caplin.integration.datasourcex.reactive.kotlin.bind
import com.caplin.integration.datasourcex.util.batching
import com.caplin.integration.datasourcex.util.store.Version
import com.caplin.integration.datasourcex.util.store.Versioned
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

class Samples {

    interface TradeRepository {
        /** The identifier and the version of each trade in the book. */
        suspend fun versions(book: String): Map<String, Version>

        /** The trades with the given identifiers, from one query. */
        suspend fun load(ids: Set<String>): Map<String, Versioned<Map<String, String>>>

        fun changes(book: String): Flow<Versioned<RowEvent<Map<String, String>>>>
    }

    fun fetched(dataSource: DataSource, scope: CoroutineScope, trades: TradeRepository) {
        val trade = scope.batching(load = trades::load)
        dataSource.bind {
            to("trades") {
                activeContainer {
                    record {
                        fetchedPattern(
                            pattern = "/trades/{book}",
                            keys = { trades.versions(pathVariables.getValue("book")) },
                            changes = { trades.changes(pathVariables.getValue("book")) },
                            fetch = { id -> trade(id) },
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
                            configure = { objectMappings = mapOf("username" to "%u") },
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
