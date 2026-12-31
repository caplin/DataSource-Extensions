package com.caplin.integration.datasourcex.reactive.core

import com.caplin.datasource.messaging.container.ContainerMessage
import com.caplin.datasource.publisher.Publisher
import com.caplin.integration.datasourcex.util.PathAndQuery
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import java.lang.reflect.Proxy
import java.util.concurrent.locks.ReentrantLock
import kotlin.random.Random

/** The rows of a peer. An element that the peer already has moves to the new index. */
private class PeerRows {
    val rows = mutableListOf<String>()
    var images = 0

    val publisher: Publisher =
        proxy<Publisher> { name, _ ->
            when (name) {
                "getMessageFactory" ->
                    proxy(Publisher::class.java.getMethod("getMessageFactory").returnType) { _, _ ->
                        proxy(ContainerMessage::class.java, ::change)
                    }
                else -> null
            }
        }

    private fun change(name: String, arguments: List<Any?>): Any? {
        val element = arguments.firstOrNull()
        when (name) {
            "setImage" ->
                if (element == true) {
                    images++
                    rows.clear()
                }
            "addElement" -> {
                rows -= element as String
                rows += element
            }
            "insertElement" -> {
                rows -= element as String
                rows.add(arguments[1] as Int, element)
            }
            "removeElement" -> check(rows.remove(element as String))
        }
        return null
    }

    private inline fun <reified T : Any> proxy(noinline call: (String, List<Any?>) -> Any?): T =
        T::class.java.cast(proxy(T::class.java, call))

    private fun proxy(type: Class<*>, call: (String, List<Any?>) -> Any?): Any =
        Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { _, method, arguments ->
            call(method.name, arguments.orEmpty().toList())
        }
}

/** Applies batches to a [Structure], and compares the rows of the peer with a new sort. */
class StructureTest :
    FunSpec({
        fun path(key: Int) = RowPath(PathAndQuery("/X-items/$key"))

        fun run(sort: String, keys: Int, batches: Int, changes: Int, random: Random): Int {
            val view =
                StructureView(
                    StructureRequest.parse(PathAndQuery("/X?filter=a%3E2&sort=$sort"), emptyMap()),
                )
            val peer = PeerRows()
            val structure = Structure(ReentrantLock(), peer.publisher, PathAndQuery("/X"))
            val expected = hashMapOf<Int, SortKey>()
            fun next(key: Int): SortKey? {
                // A few different values, so that many rows are equal in the sort.
                val row = mapOf("a" to "${random.nextInt(10)}", "b" to "${random.nextInt(3)}")
                val position = view.place({ row[it.name] }, key.toLong(), null)
                if (random.nextInt(10) == 0 || position == null) expected.remove(key)
                else expected[key] = position
                return expected[key]
            }

            structure.open(
                (0 until keys).mapNotNull { key -> next(key)?.let { PlacedRow(path(key), it) } },
            )
            repeat(batches) { batch ->
                val changed = List(changes) { random.nextInt(keys) }.distinct()
                structure.update(changed.associate { path(it) to next(it) })
                withClue("batch $batch") {
                    peer.rows shouldBe
                        expected.entries.sortedBy { it.value }.map { "/X-items/${it.key}" }
                }
            }
            return peer.images
        }

        val sorts =
            listOf(
                "a:number:ascending",
                "a:number:descending",
                "b:text:ascending,a:number:descending",
                "none:text:descending",
            )
        sorts.forEach { sort ->
            test("inserts, moves and removals in one batch keep the order of $sort") {
                val images = run(sort, keys = 12, batches = 2000, changes = 6, Random(1))
                images shouldBe 1
            }
        }

        test("a batch that changes most of the rows is one image") {
            run(sorts[2], keys = 4000, batches = 3, changes = 4000, Random(2)) shouldBe 4
        }

        test("a batch that changes few of the rows is not an image") {
            run(sorts[2], keys = 12_000, batches = 3, changes = 1100, Random(3)) shouldBe 1
        }
    })
