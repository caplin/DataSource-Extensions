package com.caplin.integration.datasourcex.util

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.equals.shouldBeEqual
import io.kotest.matchers.shouldBe

class AntPatternNamespaceTest :
    FunSpec({
        test("subject with trailing query matches iff its path portion matches") {
            val namespace = AntPatternNamespace("/CALENDAR/TENORDATES/{productPair}")

            namespace.match("/CALENDAR/TENORDATES/EURUSD?locationType=ONSHORE") shouldBe true
            namespace.match("/CALENDAR/TENORDATES/EURUSD") shouldBe true
            namespace.match("/CALENDAR/OTHER/EURUSD?locationType=ONSHORE") shouldBe false
        }

        test("path variables are not polluted by a trailing query") {
            val namespace = AntPatternNamespace("/CALENDAR/TENORDATES/{productPair}")

            namespace.extractPathVariables(
                PathAndQuery("/CALENDAR/TENORDATES/EURUSD?locationType=ONSHORE").path,
            ) shouldBe mapOf("productPair" to "EURUSD")
            namespace.extractPathVariables(
                PathAndQuery("/CALENDAR/TENORDATES/EURUSD").path,
            ) shouldBe mapOf("productPair" to "EURUSD")
        }

        test("extractPathVariables URL-decodes values") {
            AntPatternNamespace("/CALENDAR/TENORDATES/{productPair}")
                .extractPathVariables(
                    PathAndQuery("/CALENDAR/TENORDATES/EUR%2FUSD?locationType=ONSHORE").path,
                ) shouldBe mapOf("productPair" to "EUR/USD")
        }

        test("extractPathVariables returns rawPathVariables verbatim without decoding") {
            val namespace =
                AntPatternNamespace(
                    "/PRIVATE/{username}/{productPair}",
                    rawPathVariables = setOf("username"),
                )

            namespace.extractPathVariables(
                PathAndQuery("/PRIVATE/john%2Fdoe/EUR%2FUSD").path,
            ) shouldBe mapOf("username" to "john%2Fdoe", "productPair" to "EUR/USD")
        }

        test("copy derives a namespace with different rawPathVariables but the same pattern") {
            val namespace = AntPatternNamespace("/PRIVATE/{username}/{productPair}")
            val raw = namespace.copy(rawPathVariables = setOf("username"))

            raw.pattern shouldBe namespace.pattern
            namespace.extractPathVariables(PathAndQuery("/PRIVATE/john%2Fdoe/EURUSD").path) shouldBe
                mapOf("username" to "john/doe", "productPair" to "EURUSD")
            raw.extractPathVariables(PathAndQuery("/PRIVATE/john%2Fdoe/EURUSD").path) shouldBe
                mapOf("username" to "john%2Fdoe", "productPair" to "EURUSD")
        }

        test("extractQueryParameters returns an empty map when there is no query") {
            AntPatternNamespace("/CALENDAR/TENORDATES/{productPair}")
                .extractQueryParameters(PathAndQuery("/CALENDAR/TENORDATES/EURUSD")) shouldBe
                emptyMap()
        }

        test("extractQueryParameters parses a single parameter") {
            AntPatternNamespace("/CALENDAR/TENORDATES/{productPair}")
                .extractQueryParameters(
                    PathAndQuery("/CALENDAR/TENORDATES/EURUSD?locationType=ONSHORE"),
                ) shouldBe mapOf("locationType" to "ONSHORE")
        }

        test("extractQueryParameters parses multiple parameters") {
            AntPatternNamespace("/CALENDAR/TENORDATES/{productPair}")
                .extractQueryParameters(
                    PathAndQuery("/CALENDAR/TENORDATES/EURUSD?locationType=ONSHORE&tenor=SPOT"),
                ) shouldBe mapOf("locationType" to "ONSHORE", "tenor" to "SPOT")
        }

        test("extractQueryParameters parses a query on an exact pattern with no path variables") {
            AntPatternNamespace("/CALENDAR/HOLIDAYS")
                .extractQueryParameters(PathAndQuery("/CALENDAR/HOLIDAYS?year=2026")) shouldBe
                mapOf("year" to "2026")
        }

        test("extractQueryParameters URL-decodes keys and values") {
            AntPatternNamespace("/CALENDAR/{id}")
                .extractQueryParameters(PathAndQuery("/CALENDAR/x?a%20b=c%2Bd&e=%3D")) shouldBe
                mapOf("a b" to "c+d", "e" to "=")
        }

        test("extractQueryParameters yields empty values for keys without a value") {
            AntPatternNamespace("/CALENDAR/{id}")
                .extractQueryParameters(PathAndQuery("/CALENDAR/x?flag&empty=")) shouldBe
                mapOf("flag" to "", "empty" to "")
        }

        test("extractQueryParameters keeps the last value for a repeated key") {
            AntPatternNamespace("/CALENDAR/{id}")
                .extractQueryParameters(PathAndQuery("/CALENDAR/x?a=1&a=2")) shouldBe
                mapOf("a" to "2")
        }

        test("object maps are created as expected") {
            AntPatternNamespace(
                    "/PRIVATE/{mapping1}/FX/{baseCurrency}/{termCurrency}/*/{mapping2}/**",
                )
                .getObjectMap(
                    mapOf(
                        "mapping1" to ObjectMappingToken.USER_ID,
                        "mapping2" to ObjectMappingToken.PERSISTENT_SESSION_ID,
                    ),
                )
                .run {
                    fromPattern shouldBeEqual "/PRIVATE/FX/%1/%2/%3/%4"
                    toPattern shouldBeEqual "/PRIVATE/%u/FX/%1/%2/%3/%g/%4"
                }

            AntPatternNamespace(
                    "/PRIVATE/{mapping1}/{mapping2}/FX/{baseCurrency}/{termCurrency}/*/**",
                )
                .getObjectMap(
                    mapOf(
                        "mapping1" to ObjectMappingToken.USER_ID,
                        "mapping2" to ObjectMappingToken.PERSISTENT_SESSION_ID,
                    ),
                )
                .run {
                    fromPattern shouldBeEqual "/PRIVATE/FX/%1/%2/%3/%4"
                    toPattern shouldBeEqual "/PRIVATE/%u/%g/FX/%1/%2/%3/%4"
                }

            AntPatternNamespace("/post/{userId}/{sessionId}")
                .getObjectMap(
                    mapOf(
                        "userId" to ObjectMappingToken.USER_ID,
                        "sessionId" to ObjectMappingToken("%s"),
                    ),
                )
                .run {
                    fromPattern shouldBeEqual "/post"
                    toPattern shouldBeEqual "/post/%u/%s"
                }

            AntPatternNamespace("/post/{userId}")
                .getObjectMap(mapOf("userId" to ObjectMappingToken.USER_ID))
                .run {
                    fromPattern shouldBeEqual "/post"
                    toPattern shouldBeEqual "/post/%u"
                }
        }

        // Liberator reads `%{key}` from the session's mapping data, so a token that is not a
        // username
        // maps exactly as `%u` does.
        test("object maps carry a %{key} token beside %u") {
            AntPatternNamespace("/PRIVATE/{username}/{application}/USER/SETTINGS")
                .getObjectMap(
                    mapOf(
                        "username" to ObjectMappingToken.USER_ID,
                        "application" to ObjectMappingToken.mappingData("application"),
                    ),
                )
                .run {
                    fromPattern shouldBeEqual "/PRIVATE/USER/SETTINGS"
                    toPattern shouldBeEqual "/PRIVATE/%u/%{application}/USER/SETTINGS"
                }
        }
    })
