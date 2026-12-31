package com.caplin.integration.datasourcex.util.store

import com.caplin.integration.datasourcex.util.store.Version.Order.MIXED
import com.caplin.integration.datasourcex.util.store.Version.Order.NEWER
import com.caplin.integration.datasourcex.util.store.Version.Order.OLDER
import com.caplin.integration.datasourcex.util.store.Version.Order.SAME
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

class VersionTest :
    FunSpec({
        test("a version with one part orders by its number") {
            Version(2).compareWith(Version(1)) shouldBe NEWER
            Version(1).compareWith(Version(1)) shouldBe SAME
            Version(1).compareWith(Version(2)) shouldBe OLDER
        }

        test("a version is newer when one part is higher and the others are equal") {
            Version(2, 1).compareWith(Version(1, 1)) shouldBe NEWER
            Version(1, 2).compareWith(Version(1, 1)) shouldBe NEWER
            Version(2, 2).compareWith(Version(1, 1)) shouldBe NEWER
        }

        test("a version is older when one part is lower and the others are equal") {
            Version(1, 1).compareWith(Version(1, 2)) shouldBe OLDER
        }

        test("versions are mixed when each is ahead in a different part") {
            Version(2, 1).compareWith(Version(1, 2)) shouldBe MIXED
            Version(1, 2).compareWith(Version(2, 1)) shouldBe MIXED
        }

        test("versions with different numbers of parts are refused") {
            shouldThrow<IllegalArgumentException> { Version(1).compareWith(Version(1, 2)) }
        }

        test("a version without parts is refused") {
            shouldThrow<IllegalArgumentException> { Version() }
        }

        test("a later change to the array leaves the version as it was") {
            val parts = longArrayOf(1, 2)
            val version = Version(*parts)
            parts[0] = 9
            version.toLongArray()[1] = 9
            version shouldBe Version(1, 2)
        }
    })
