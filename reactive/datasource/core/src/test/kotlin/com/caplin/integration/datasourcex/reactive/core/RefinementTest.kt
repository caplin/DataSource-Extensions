package com.caplin.integration.datasourcex.reactive.core

import com.caplin.integration.datasourcex.reactive.api.FieldType
import com.caplin.integration.datasourcex.reactive.api.RowOrder
import com.caplin.integration.datasourcex.reactive.api.Sort
import com.caplin.integration.datasourcex.util.PathAndQuery
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import java.net.URLEncoder

private val TYPES =
    mapOf(
        "amount" to FieldType.DECIMAL,
        "at" to FieldType.INSTANT,
        "day" to FieldType.LOCAL_DATE,
        "time" to FieldType.LOCAL_TIME,
        "length" to FieldType.DURATION,
    )

private fun parse(query: String) = StructureRequest.parse(PathAndQuery("/TRADES/X?$query"), TYPES)

private fun encode(value: String) = URLEncoder.encode(value, Charsets.UTF_8)

private fun matches(filter: String, vararg fields: Pair<String, Any>): Boolean {
    val row = fields.toMap()
    return parse("filter=${encode(filter)}").filter.toMatcher().matches { row[it.name] }
}

private fun sorted(sort: String, field: String, vararg values: Any?): List<Any?> {
    val order = SortOrder(parse(sort).sorts)
    return values
        .mapIndexed { index, value ->
            value to SortKey(order, { if (it.name == field) value else null }, index.toLong())
        }
        .sortedBy { it.second }
        .map { it.first }
}

/** The expected results follow the Refiner module, except where a declared type applies. */
class RefinementTest :
    FunSpec({
        test("text operators") {
            matches("a=1", "a" to "1") shouldBe true
            matches("a=1", "a" to "1.0") shouldBe false
            matches("a!=1", "a" to "2") shouldBe true
            matches("a!=1") shouldBe false
            matches("a=", "a" to "") shouldBe true
            matches("text:a<b", "a" to "a") shouldBe true
            matches("text:a>=b", "a" to "a") shouldBe false
        }

        test("text comparison keeps spaces, letter case and the order of ISO dates") {
            matches("a= ", "a" to "") shouldBe false
            matches("a=", "a" to " ") shouldBe false
            matches("a=x ", "a" to "x") shouldBe false
            matches("a=X", "a" to "x") shouldBe false
            matches("a!=X", "a" to "x") shouldBe true
            val time = "2026-09-28T14@b46@b44.000000Z"
            val (before, same, after) =
                listOf("08", "09", "10").map { "2026-$it-28T14:46:44.000000Z" }
            mapOf(
                    "<" to listOf(before),
                    "<=" to listOf(before, same),
                    ">" to listOf(after),
                    ">=" to listOf(same, after),
                    "=" to listOf(same),
                    "!=" to listOf(before, after),
                )
                .forEach { (operator, expected) ->
                    withClue(operator) {
                        listOf(before, same, after).filter {
                            matches("text:a$operator$time", "a" to it)
                        } shouldBe expected
                    }
                }
        }

        test("numeric operators") {
            matches("a==1", "a" to "1.000001") shouldBe true
            matches("a==1", "a" to "1.001") shouldBe false
            matches("a!==1", "a" to "1.001") shouldBe true
            matches("number:a=1", "a" to "1.0") shouldBe true
            matches("a<10", "a" to "9") shouldBe true
            matches("a<10", "a" to "x") shouldBe false
            matches("a<=10", "a" to "10") shouldBe true
            matches("a>=-1", "a" to "-0.5") shouldBe true
            matches("a==0", "a" to "0") shouldBe true
            matches("a==0", "a" to "") shouldBe false
            matches("a==0", "a" to " ") shouldBe false
            matches("a==5", "a" to "NZDUSD") shouldBe false
            matches("a>5", "a" to " 1e1 ") shouldBe true
            matches("a<5", "a" to "-Infinity") shouldBe true
            matches("a>5", "a" to 12345678901234567) shouldBe true
        }

        test("regular expressions match a part of the value") {
            matches("a~BM", "a" to "IBM") shouldBe true
            matches("a~bm", "a" to "IBM") shouldBe false
            matches("a#bm", "a" to "IBM") shouldBe true
            matches("a#é", "a" to "É") shouldBe true
        }

        test("a missing field matches only the missing operator") {
            matches("a!") shouldBe true
            matches("a!", "a" to "") shouldBe false
            matches("a~.*") shouldBe false
        }

        test("the operators group from the right with equal precedence") {
            matches("a=1&b=1|c=1", "a" to "2", "c" to "1") shouldBe false
            matches("(a=1&b=1)|c=1", "a" to "2", "c" to "1") shouldBe true
            matches("((a=1))", "a" to "1") shouldBe true
            val ranges = "((((a>5))&((a<7)))|((((b>5))&((b<7)))))"
            matches(ranges, "a" to "6", "b" to "9") shouldBe true
            matches(ranges, "a" to "9", "b" to "6") shouldBe true
            matches(ranges, "a" to "5", "b" to "7") shouldBe false
            val rates = "(((a>=0&a<=3)|(a>=4&a<=5)|(a>=5&a<=6)|a>=8)&b#^FI.*$)"
            listOf("2", "3.5", "5", "7", "9").filter {
                matches(rates, "a" to it, "b" to "Fixed")
            } shouldBe listOf("2", "5", "9")
            matches(rates, "a" to "2", "b" to "A Fixed") shouldBe false
        }

        test("an escape stands for a reserved character") {
            matches("a=@0@1@2@3@4@5@6@7@8@9@a@b@c@d@e", "a" to "@()&|!=><~#:,?;") shouldBe true
            matches("a@bb=x", "a:b" to "x") shouldBe true
            matches("a~^@1EUR@4USD@2$", "a" to "USD") shouldBe true
            shouldThrow<IllegalArgumentException> { parse("filter=a%3D@A") }
            shouldThrow<IllegalArgumentException> { parse("filter=a%3D@z") }
            shouldThrow<IllegalArgumentException> { parse("filter=a%3D@") }
        }

        test("one element of an array is sufficient") {
            matches("a=x", "a" to listOf("y", "x")) shouldBe true
            matches("a>5", "a" to listOf(1, 2)) shouldBe false
            matches("a==5", "a" to listOf(5, 6)) shouldBe true
            matches("a=2017", "a" to listOf(2015, 2017)) shouldBe true
            matches("a~30\\.0", "a" to listOf(30.0, 1)) shouldBe true
        }

        test("a declared type replaces the type of an ordered comparison") {
            matches("amount>12345678901234567890.1", "amount" to "12345678901234567890.2") shouldBe
                true
            matches("text:amount<9", "amount" to "10") shouldBe false
            matches("text:at<2026-01-01T12:00:00Z", "at" to "2026-01-01T12:30:00+01:00") shouldBe
                true
            matches("at>2026-01-01T12:00:00Z", "at" to "20260101120001") shouldBe true
            matches("length>PT90M", "length" to "PT2H") shouldBe true
            matches("day>=2026-10-12", "day" to "20261012") shouldBe true
        }

        test("a number sort puts missing values first and other text second") {
            sorted(
                "sort=a:number:ascending",
                "a",
                "10",
                "x",
                "9",
                null,
                "-1.5e1",
            ) shouldContainExactly listOf(null, "x", "-1.5e1", "9", "10")
            sorted("sort=a:number:descending", "a", "10", "x", "9", null) shouldContainExactly
                listOf("10", "9", "x", null)
        }

        test("a number sort accepts each form of a number") {
            // Each value is greater than the value before it, and some are equal as a `double`.
            val numbers =
                listOf(
                    "-1e400",
                    "-12345678901234567890",
                    "-1.50",
                    "-.5",
                    "0",
                    "+.25",
                    "0.3",
                    "7",
                    "12345678901234567",
                    "12345678901234568",
                    "123456789012345678",
                    "1234567890123456789.1",
                    "1234567890123456789.2",
                    "1e400",
                )
            sorted("sort=a:number:ascending", "a", *numbers.reversed().toTypedArray()) shouldBe
                numbers
            // The values without a digit at the end, or with two points, are text.
            sorted("sort=a:number:ascending", "a", "1", "2.", "1.2.3", "-", "", null) shouldBe
                listOf(null, "2.", "1.2.3", "-", "", "1")
        }

        test("a text sort compares text") {
            sorted("sort=a:text:ascending", "a", "b", "10", "9") shouldContainExactly
                listOf("10", "9", "b")
        }

        test("a declared type decides the order of a sort") {
            sorted("sort=length:text:ascending", "length", "PT2H", "PT90M", "PT1H")
                .shouldContainExactly("PT1H", "PT90M", "PT2H")
            sorted(
                    "sort=at:text:ascending",
                    "at",
                    "2026-01-01T12:00:00Z",
                    "2026-01-01T12:30:00+01:00",
                )
                .shouldContainExactly("2026-01-01T12:30:00+01:00", "2026-01-01T12:00:00Z")
        }

        test("the request names the Container without the refinement") {
            parse("filter=a%3D1&sort=a:text:ascending").path.toString() shouldBe "/TRADES/X"
            parse("day=1%262&filter=a%3D1&desk=2").path.toString() shouldBe
                "/TRADES/X?day=1%262&desk=2"
        }

        test("a comma separates the keys of the sort") {
            parse("sort=a:number:descending,b@cc:text:ascending").sorts shouldBe
                listOf(
                    Sort("a", FieldType.NUMBER, isDescending = true),
                    Sort("b,c", FieldType.TEXT),
                )
        }

        test("a Subject of the Refiner has an equivalent Subject") {
            mapOf(
                    "/X?filter=(a>1&b=x y);sort=a:text:ascending;sort=b:number:descending" to
                        "/X?filter=%28a%3E1%26b%3Dx%20y%29&" +
                            "sort=a%3Atext%3Aascending%2Cb%3Anumber%3Adescending",
                    "/X;mode=live;filter=a=1;cachebuster=2" to "/X?filter=a%3D1",
                    "/X?mode=live;day=7;filter=a=1" to "/X?day=7&filter=a%3D1",
                    "/X?day=7;filter=a=1" to "/X?day=7&filter=a%3D1",
                    "/X?zone=3&account=4;sort=a:text:ascending;filter=a=1" to
                        "/X?account=4&filter=a%3D1&sort=a%3Atext%3Aascending&zone=3",
                    "/X?filter=a=1;filter=a=2" to "/X?filter=a%3D2",
                    "/X?sort=a:text:ascending;sort=b" to "/X?filter=",
                )
                .forEach { (refiner, refined) ->
                    RefinerMapping.toRefinedPath(refiner) shouldBe PathAndQuery(refined)
                }
            listOf("groupby=a", "aggregate=sum:a:b", "having=a>1", "mapsuffix=x", "mapPrefix=x")
                .forEach {
                    shouldThrow<IllegalArgumentException> {
                        RefinerMapping.toRefinedPath("/X?filter=a=1;$it")
                    }
                }
        }

        test("a sort by an unknown type compares text, unless the field has a declared type") {
            parse("sort=a:tenor:descending").sorts shouldBe
                listOf(Sort("a", FieldType.TEXT, isDescending = true))
            parse("sort=amount:tenor:ascending").sorts shouldBe
                listOf(Sort("amount", FieldType.DECIMAL))
        }

        test("a request that the library cannot serve is refused") {
            listOf(
                    "filter=${encode("a")}",
                    "filter=${encode("(==5)")}",
                    "filter=${encode("|a>5")}",
                    "filter=${encode("a>5&")}",
                    "filter=${encode("a>5&()")}",
                    "filter=${encode("()")}",
                    "filter=${encode("(a{^b$)")}",
                    "filter=${encode("(a>15")}",
                    "filter=${encode("(a=1)&(b=2")}",
                    "filter=${encode("a=1)")}",
                    "filter=${encode("(a=1)(b=2)")}",
                    "filter=${encode("a=1=2")}",
                    "filter=${encode("currency_pair:a=EURUSD")}",
                    "filter=${encode("date:a=1")}",
                    "filter=${encode("a<x")}",
                    "filter=${encode("a~@1")}",
                    "filter=${encode("\$..a=1")}",
                    "sort=a:text:up",
                    "sort=a",
                )
                .forEach { withClue(it) { shouldThrow<IllegalArgumentException> { parse(it) } } }
        }

        test("a path reads a value from JSON") {
            val json =
                mapOf(
                    "client" to mapOf("name" to "Acme"),
                    "legs" to listOf(mapOf("amount" to 5), mapOf("amount" to null)),
                )
            JsonPath.parse("$.client.name").read(json) shouldBe "Acme"
            JsonPath.parse("$['client']['name']").read(json) shouldBe "Acme"
            JsonPath.parse("$.legs[0].amount").read(json) shouldBe 5
            JsonPath.parse("$.legs[*].amount").read(json) shouldBe listOf(5)
            JsonPath.parse("$.client.other").read(json) shouldBe null
        }

        test("an ordered type sorts and filters by the position in the list") {
            val state = FieldType.ordered("orderState", "New", "Working", "Filled")
            val types = mapOf("State" to state)
            fun request(query: String) = StructureRequest.parse(PathAndQuery("/X?$query"), types)
            val rows = listOf("Filled", "Unknown", "New", null, "Working")
            fun rowOf(value: String?) = FieldReader { value }

            listOf("orderState", "text").forEach { type ->
                val order = SortOrder(request("sort=State:$type:ascending").sorts)
                rows
                    .withIndex()
                    .map { (index, value) -> SortKey(order, rowOf(value), index.toLong()) to value }
                    .sortedBy { it.first }
                    .map { it.second } shouldBe listOf(null, "Unknown", "New", "Working", "Filled")
            }
            listOf("State%3E%3DWorking", "orderState:State%3E%3DWorking").forEach { filter ->
                val matcher = request("filter=$filter").filter.toMatcher()
                rows.filter { matcher.matches(rowOf(it)) } shouldBe listOf("Filled", "Working")
            }
            // A value that is not in the list has no position to compare with.
            shouldThrow<IllegalArgumentException> { request("filter=State%3EOther") }
        }

        test("a custom type sorts by the value that its parser returns") {
            val tenor =
                FieldType.custom("tenor") {
                    it.dropLast(1).toInt() *
                        mapOf('D' to 1, 'W' to 7, 'M' to 30).getValue(it.last())
                }
            val order =
                SortOrder(
                    StructureRequest.parse(
                            PathAndQuery("/X?sort=Tenor:tenor:descending"),
                            mapOf("Tenor" to tenor),
                        )
                        .sorts,
                )
            listOf("2W", "broken", "1M", "10D")
                .withIndex()
                .map { (index, value) -> SortKey(order, { value }, index.toLong()) to value }
                .sortedBy { it.first }
                .map { it.second } shouldBe listOf("1M", "2W", "10D", "broken")
        }

        test("the place of a row decides the order that the sorts leave open") {
            fun keysOf(sort: String, vararg rows: Pair<String, RowOrder?>): List<String> {
                val order = SortOrder(parse(sort).sorts)
                return rows
                    .mapIndexed { index, (key, place) ->
                        SortKey(order, { "1" }, index.toLong(), place) to key
                    }
                    .sortedBy { it.first }
                    .map { it.second }
            }
            val rows =
                arrayOf(
                    "arrived first" to null,
                    "old" to RowOrder(-1, 1),
                    "new, leg 2" to RowOrder(-5, 2),
                    "new, leg 1" to RowOrder(-5, 1),
                    "arrived last" to null,
                )
            val expected =
                listOf("new, leg 1", "new, leg 2", "old", "arrived first", "arrived last")
            keysOf("filter=a%3D1", *rows) shouldBe expected
            keysOf("sort=a:number:ascending", *rows) shouldBe expected
            keysOf("sort=a:number:descending", *rows) shouldBe expected.reversed()
        }

        test("a type with a matcher decides equality when the filter names the type") {
            val pair =
                FieldType.custom("currency_pair") { it }
                    .matching { value, requested ->
                        value.replace("/", "") == requested.replace("/", "")
                    }
            fun matches(filter: String, value: String) =
                StructureRequest.parse(
                        PathAndQuery("/X?filter=${encode(filter)}"),
                        mapOf("Pair" to pair),
                    )
                    .filter
                    .toMatcher()
                    .matches { value }
            matches("currency_pair:Pair=EURUSD", "EUR/USD") shouldBe true
            matches("currency_pair:Pair!=EUR/USD", "EURUSD") shouldBe false
            matches("currency_pair:Pair=EUR/USD", "EUR/GBP") shouldBe false
            matches("Pair=EUR/USD", "EURUSD") shouldBe false
            matches("Pair!=EUR/USD", "EURUSD") shouldBe true
        }

        test("the type for currency pairs matches a pair with or without a separator") {
            val types = mapOf("Pair" to FieldType.CURRENCY_PAIR)
            fun request(query: String) = StructureRequest.parse(PathAndQuery("/X?$query"), types)
            val pairs = listOf("USD/JPY", "EURUSD", "EUR/GBP", "GBP_USD", "E")
            mapOf(
                    "currency_pair:Pair=EUR/USD" to listOf("EURUSD"),
                    "currency_pair:Pair=EUR/" to listOf("EURUSD", "EUR/GBP"),
                    "currency_pair:Pair=GBP" to listOf("EUR/GBP", "GBP_USD"),
                    "currency_pair:Pair!=USD" to listOf("EUR/GBP", "E"),
                    "currency_pair:Pair=EUR/U" to listOf("EURUSD"),
                    // Without the name of the type, the text must be equal.
                    "Pair=EURUSD" to listOf("EURUSD"),
                    "Pair=EUR/USD" to emptyList(),
                    "Pair=USD" to emptyList(),
                    "Pair!=EURUSD" to listOf("USD/JPY", "EUR/GBP", "GBP_USD", "E"),
                    "text:Pair=EUR/GBP" to listOf("EUR/GBP"),
                )
                .forEach { (filter, expected) ->
                    withClue(filter) {
                        val matcher = request("filter=${encode(filter)}").filter.toMatcher()
                        pairs.filter { pair -> matcher.matches { pair } } shouldBe expected
                    }
                }
            val order = SortOrder(request("sort=Pair:currency_pair:ascending").sorts)
            pairs
                .withIndex()
                .map { (index, pair) -> SortKey(order, { pair }, index.toLong()) to pair }
                .sortedBy { it.first }
                .map { it.second } shouldBe listOf("E", "EUR/GBP", "EURUSD", "GBP_USD", "USD/JPY")
        }

        test("a filter has at most 1,000 terms, and at most 1,000 brackets") {
            fun terms(count: Int) = (1..count).joinToString("|") { "a=$it" }
            fun brackets(count: Int) = "(".repeat(count) + "a=1" + ")".repeat(count)
            matches(terms(1000), "a" to "1000") shouldBe true
            matches(terms(1000), "a" to "1001") shouldBe false
            matches(brackets(999), "a" to "1") shouldBe true
            listOf(terms(1001), brackets(1001)).forEach {
                shouldThrow<IllegalArgumentException> { parse("filter=${encode(it)}") }
            }
        }

        test("a slow regular expression stops") {
            val filter = parse("filter=${encode("a~@1.*a@2{10}$")}").filter
            val matcher = filter.toMatcher()
            matcher.matches { "a".repeat(10) } shouldBe true
            matcher.matches { "a".repeat(100) + "b" } shouldBe false
            matcher.matches { "a".repeat(10) } shouldBe false
        }

        test("the Subject of a row holds the query of the container after the key") {
            listOf("/TRADES/X", "/TRADES/X?day=1/2&desk=3").forEach { path ->
                val container = ContainerPath(PathAndQuery(path))
                val row = container.rowPath("a/b?c", "-items")
                row.containerPath("-items") shouldBe container
                row.key shouldBe "a/b?c"
            }
            ContainerPath(PathAndQuery("/TRADES/X?day=1&desk=2")).rowPath("7", "-items") shouldBe
                RowPath(PathAndQuery("/TRADES/X-items/7?day=1&desk=2"))
        }

        test("only a query with a filter or a sort is refined") {
            StructureRequest.isRefined(PathAndQuery("/TRADES/X?filter=a%3D1")) shouldBe true
            StructureRequest.isRefined(
                PathAndQuery("/TRADES/X?book=7&sort=a:text:ascending"),
            ) shouldBe true
            StructureRequest.isRefined(PathAndQuery("/TRADES/X")) shouldBe false
            StructureRequest.isRefined(PathAndQuery("/TRADES/X?book=7")) shouldBe false
        }
    })
