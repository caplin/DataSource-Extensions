package com.caplin.integration.datasourcex.util

import com.caplin.integration.datasourcex.util.Subject.Companion.path
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe

class ExactPathTest :
    FunSpec({
        test("the path and the query are the parts on each side of the first question mark") {
            val exact = ExactPath("/A/B?b=1?2&a=%3F")
            exact.path shouldBe Path("/A/B")
            exact.query shouldBe "b=1?2&a=%3F"
            ExactPath("/A").path shouldBe Path("/A")
            ExactPath("/A").query shouldBe ""
        }

        test("a path cannot have a query") {
            shouldThrow<IllegalArgumentException> { Path("/A?b=1") }
        }

        test("the order of the query parameters makes two exact paths different") {
            ExactPath("/A?a=1&b=2") shouldNotBe ExactPath("/A?b=2&a=1")
            ExactPath("/A?a=1&b=2") shouldBe ExactPath("/A?a=1&b=2")
        }

        test("the sort uses the decoded names, and keeps the order of a repeated name") {
            ExactPath("/A?b=2&%61=3&a=1&&b=1").sortedByQuery() shouldBe
                ExactPath("/A?%61=3&a=1&b=2&b=1")
            ExactPath("/A?").sortedByQuery() shouldBe ExactPath("/A")
            ExactPath("/A?b&%zz=1").sortedByQuery() shouldBe ExactPath("/A?%zz=1&b")
        }

        test("the sort gives the order in which a Subject writes its query") {
            val subject = Subject(listOf("A"), mapOf("b" to "2", "B" to "1", "a é" to "3"))
            subject.path.sortedByQuery() shouldBe subject.path
        }
    })
