package com.caplin.integration.datasourcex.reactive.core

import com.caplin.datasource.DataSource
import com.caplin.datasource.publisher.Publisher
import com.caplin.integration.datasourcex.reactive.api.JsonText
import com.caplin.integration.datasourcex.util.PathAndQuery
import com.caplin.integration.datasourcex.util.SimpleDataSourceFactory
import java.lang.reflect.Proxy
import java.net.URLEncoder
import java.util.Random
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import org.openjdk.jmh.annotations.Benchmark
import org.openjdk.jmh.annotations.BenchmarkMode
import org.openjdk.jmh.annotations.Fork
import org.openjdk.jmh.annotations.Level
import org.openjdk.jmh.annotations.Measurement
import org.openjdk.jmh.annotations.Mode
import org.openjdk.jmh.annotations.OutputTimeUnit
import org.openjdk.jmh.annotations.Param
import org.openjdk.jmh.annotations.Scope
import org.openjdk.jmh.annotations.Setup
import org.openjdk.jmh.annotations.State
import org.openjdk.jmh.annotations.Warmup

/** A text that has the same start in each Row, so that a comparison reads all of it. */
private val PREFIX = "x".repeat(200)

/** A filter with 100 terms, of which a Row matches the last. */
private val MANY_TERMS = (0 until 99).joinToString("|") { "Status=S$it" } + "|Status=Completed"

/** The fields of a trade, as a record of a blotter has them. */
private fun trades(count: Int, random: Random = Random(1)): List<Map<String, String>> =
    List(count) { index ->
        buildMap {
            put("TradeID", "T$index")
            put("Status", if (index % 4 == 0) "Pending" else "Completed")
            put("CurrencyPair", listOf("EURUSD", "GBPUSD", "USDJPY", "EURGBP")[random.nextInt(4)])
            put("Amount", "${random.nextInt(5_000) * 1_000}.${random.nextInt(100)}")
            put("Same", "1")
            put("Long", PREFIX + random.nextInt(count))
            repeat(24) { put("Field$it", "value$it") }
        }
    }

private fun view(filter: String, sort: String): StructureView {
    val query =
        listOf("filter" to filter, "sort" to sort)
            .filter { it.second.isNotEmpty() }
            .joinToString("&") { "${it.first}=${URLEncoder.encode(it.second, Charsets.UTF_8)}" }
    return StructureView(StructureRequest.parse(PathAndQuery("/X?$query"), emptyMap()))
}

/** A publisher that does nothing, and whose messages do nothing. */
private fun <T> nothing(type: Class<T>): T =
    type.cast(
        Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { _, method, _ ->
            when {
                method.returnType.isInterface -> nothing(method.returnType)
                method.returnType == Boolean::class.javaPrimitiveType -> false
                method.returnType == Int::class.javaPrimitiveType -> 0
                else -> null
            }
        },
    )

/**
 * Measures the work of a refined Container whose Rows have 30 fields. Some of the parameters are
 * the worst cases: a sort that leaves each Row equal, values of another type, a missing field, and
 * a filter with 100 terms.
 */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
@Warmup(iterations = 3, time = 1, timeUnit = TimeUnit.SECONDS)
@Measurement(iterations = 5, time = 1, timeUnit = TimeUnit.SECONDS)
@Fork(1)
open class RefinementBenchmark {

    @State(Scope.Benchmark)
    open class Filtered {
        @Param(
            "Status=Pending",
            "Amount>2500000",
            "Status~^Pend",
            "(Status=Pending)&((Amount>1000000)&(CurrencyPair=EURUSD))",
            "CurrencyPair>5",
            "NoSuchField=x",
            "MANY_TERMS",
        )
        lateinit var filter: String

        @Param("10000") var rowCount = 0

        private lateinit var rows: List<FieldReader>
        private lateinit var matcher: RowMatcher

        @Setup
        fun setup() {
            rows = trades(rowCount).map(::recordReader)
            val expression = if (filter == "MANY_TERMS") MANY_TERMS else filter
            matcher = view(expression, "").request.filter.toMatcher()
        }

        fun count(): Int = rows.count(matcher::matches)
    }

    @State(Scope.Benchmark)
    open class Sorted {
        @Param(
            "Amount:number:descending",
            "CurrencyPair:text:ascending",
            "CurrencyPair:text:ascending,Status:text:ascending,Amount:number:descending",
            "Same:text:ascending",
            "CurrencyPair:number:ascending",
            "NoSuchField:number:ascending",
            "Long:text:ascending",
        )
        lateinit var sort: String

        @Param("10000") var rowCount = 0

        private lateinit var rows: List<Map<String, String>>
        private lateinit var paths: List<RowPath>
        private val random = Random(2)
        private val publisher = nothing(Publisher::class.java)
        private lateinit var view: StructureView
        private lateinit var structure: Structure

        @Setup(Level.Trial)
        fun setup() {
            rows = trades(rowCount)
            paths = List(rowCount) { RowPath(PathAndQuery("/X-items/$it")) }
            view = view("", sort)
            structure = open()
        }

        internal fun open(): Structure =
            Structure(ReentrantLock(), publisher, PathAndQuery("/X")).also { structure ->
                structure.open(
                    rows.mapIndexed { index, row ->
                        PlacedRow(
                            paths[index],
                            view.place(recordReader(row), index.toLong(), null)!!,
                        )
                    },
                )
            }

        fun update() {
            structure.update(listOf(random.nextInt(rowCount)).associate { change(it) })
        }

        fun updateMany() {
            structure.update((0 until rowCount step 10).associate { change(it) })
        }

        fun updateAll() {
            structure.update(rows.indices.associate { change(it) })
        }

        private fun change(
            index: Int,
            amount: Int = random.nextInt(5_000) * 1_000,
        ): Pair<RowPath, SortKey?> {
            val row = rows[index]
            val text = "$amount"
            // Without a copy of the row, which is the work of the adapter.
            val reader = FieldReader { if (it.name == "Amount") text else row[it.name] }
            return paths[index] to view.place(reader, index.toLong(), null)
        }

        private var isFirst = false

        fun updateFromEndToEnd() {
            isFirst = !isFirst
            structure.update(listOf(0).associate { change(it, if (isFirst) -1 else 9_999_999) })
        }
    }

    /** Rows with 30 fields, as the JSON text that an adapter supplies. */
    @State(Scope.Benchmark)
    open class FilteredJson {
        private val values =
            SimpleDataSourceFactory.defaultJackson3JsonHandler.let { handler ->
                trades(10_000).map { JsonText(handler.format(handler.toJsonTree(it))) }
            }
        private val context = JsonContext(dataSourceWithJson())
        private val matcher = view("$.Status=Pending", "").request.filter.toMatcher()
        private val readers = values.map(context::readerOf)

        fun countFirst(): Int = values.count { matcher.matches(context.readerOf(it)) }

        fun countAgain(): Int = readers.count(matcher::matches)

        private fun dataSourceWithJson(): DataSource {
            fun <T> proxy(type: Class<T>, result: () -> Any): T =
                type.cast(
                    Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { _, _, _ -> result() },
                )
            val configuration = DataSource::class.java.getMethod("getExtraConfiguration").returnType
            return proxy(DataSource::class.java) {
                proxy(configuration) { SimpleDataSourceFactory.defaultJackson3JsonHandler }!!
            }
        }
    }

    /**
     * One Row, and an expression that needs exponential time to find that the Row does not match.
     */
    @State(Scope.Benchmark)
    open class SlowExpression {
        private val row = recordReader(mapOf("Remarks" to "a".repeat(24) + "!"))
        private lateinit var matcher: RowMatcher

        // Each run needs a new matcher, because the matcher skips an expression that was too slow.
        @Setup(Level.Invocation)
        fun setup() {
            matcher = view("Remarks~@1a+@2+$", "").request.filter.toMatcher()
        }

        fun matches(): Boolean = matcher.matches(row)
    }

    /** Applies the filter to each Row. */
    @Benchmark fun filter(state: Filtered): Int = state.count()

    /** Reads each JSON value, and applies the filter to it. */
    @Benchmark fun filterJsonFirst(state: FilteredJson): Int = state.countFirst()

    /** Applies the filter to JSON values that a structure has read. */
    @Benchmark fun filterJsonAgain(state: FilteredJson): Int = state.countAgain()

    /** Opens a structure: reads the fields of the sort, and sorts the Rows. */
    @Benchmark fun open(state: Sorted): Any = state.open()

    /** Changes the amount of one Row, which moves the Row when the sort has the amount. */
    @Benchmark fun update(state: Sorted) = state.update()

    /** Changes the amount of one Row in ten in one batch. */
    @Benchmark fun updateMany(state: Sorted) = state.updateMany()

    /** Changes the amount of each Row in one batch. */
    @Benchmark fun updateAll(state: Sorted) = state.updateAll()

    /** Moves one Row from one end of the structure to the other. */
    @Benchmark fun updateFromEndToEnd(state: Sorted) = state.updateFromEndToEnd()

    @Benchmark fun filterSlowExpression(state: SlowExpression): Boolean = state.matches()
}
