package com.caplin.integration.datasourcex.spring.internal

import com.caplin.integration.datasourcex.reactive.api.ContainerEvent
import com.caplin.integration.datasourcex.reactive.api.Fetched
import com.caplin.integration.datasourcex.reactive.api.FetchedContainer
import com.caplin.integration.datasourcex.spring.annotations.DataMessageMapping
import com.caplin.integration.datasourcex.spring.annotations.DataMessageMapping.Type.JSON
import com.caplin.integration.datasourcex.spring.annotations.DataMessageMapping.Type.MAPPING
import com.caplin.integration.datasourcex.spring.annotations.DataMessageMapping.Type.RECORD_GENERIC
import com.caplin.integration.datasourcex.spring.annotations.DataMessageMapping.Type.RECORD_TYPE1
import com.caplin.integration.datasourcex.util.Subject
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.mockk.mockk
import kotlinx.coroutines.flow.Flow
import org.springframework.core.ReactiveAdapterRegistry
import org.springframework.messaging.handler.HandlerMethod

internal class DataSourceMessageHandlerTests :
    FunSpec({
        val registry = ReactiveAdapterRegistry.getSharedInstance()
        val handler = TestDataSourceMessageHandler().apply { reactiveAdapterRegistry = registry }

        fun getRequestType(methodName: String): RequestType? {
            val method = TestController::class.java.getMethod(methodName)
            return handler
                .exposedExtendMapping(
                    DataSourceMapping(setOf("/test")),
                    HandlerMethod(TestController(), method),
                )
                .requestType
        }

        test("Flow<ContainerEvent<Any>> is a JSON container") {
            getRequestType("containerJson") shouldBe
                RequestType.Stream(JSON, isContainer = true, isUpdating = true)
        }

        test("Flow<ContainerEvent<Map>> with RECORD_GENERIC is a generic container") {
            getRequestType("containerGeneric") shouldBe
                RequestType.Stream(RECORD_GENERIC, isContainer = true, isUpdating = true)
        }

        test("Flow<ContainerEvent<Map>> with RECORD_TYPE1 is a type 1 container") {
            getRequestType("containerType1") shouldBe
                RequestType.Stream(RECORD_TYPE1, isContainer = true, isUpdating = true)
        }

        test("Flow<Any> is a JSON stream") {
            getRequestType("jsonUpdating") shouldBe
                RequestType.Stream(JSON, isContainer = false, isUpdating = true)
        }

        test("Any is a JSON stream with a single value") {
            getRequestType("jsonStatic") shouldBe
                RequestType.Stream(JSON, isContainer = false, isUpdating = false)
        }

        test("Flow<Map<String, String>> with RECORD_GENERIC is a generic record") {
            getRequestType("genericUpdating") shouldBe
                RequestType.Stream(RECORD_GENERIC, isContainer = false, isUpdating = true)
        }

        test("Flow<Map<String, String>> with RECORD_TYPE1 is a type 1 record") {
            getRequestType("type1Updating") shouldBe
                RequestType.Stream(RECORD_TYPE1, isContainer = false, isUpdating = true)
        }

        test("Flow<Subject> with MAPPING is a mapping") {
            getRequestType("mappingUpdating") shouldBe
                RequestType.Stream(MAPPING, isContainer = false, isUpdating = true)
        }

        test("Fetched<Any> is a fetched JSON subject") {
            getRequestType("fetchedJson") shouldBe
                RequestType.Stream(
                    JSON,
                    isContainer = false,
                    isUpdating = false,
                    isFetched = true,
                )
        }

        test("FetchedContainer<Map> with RECORD_TYPE1 is a fetched type 1 container") {
            getRequestType("fetchedContainerType1") shouldBe
                RequestType.Stream(
                    RECORD_TYPE1,
                    isContainer = true,
                    isUpdating = false,
                    isFetched = true,
                )
        }

        test("Flow<Fetched<Any>> is refused") {
            shouldThrow<IllegalStateException> { getRequestType("fetchedStream") }
                .message shouldContain "single Fetched"
        }
    })

class TestController {
    @DataMessageMapping("/fetched") fun fetchedJson(): Fetched<Any> = mockk()

    @DataMessageMapping("/fetched-type1", type = DataMessageMapping.Type.RECORD_TYPE1)
    fun fetchedContainerType1(): FetchedContainer<Map<String, String>> = mockk()

    @DataMessageMapping("/fetched-stream") fun fetchedStream(): Flow<Fetched<Any>> = mockk()

    @DataMessageMapping("/json") fun containerJson(): Flow<ContainerEvent<Any>> = mockk()

    @DataMessageMapping("/generic", type = DataMessageMapping.Type.RECORD_GENERIC)
    fun containerGeneric(): Flow<ContainerEvent<Map<String, String>>> = mockk()

    @DataMessageMapping("/type1", type = DataMessageMapping.Type.RECORD_TYPE1)
    fun containerType1(): Flow<ContainerEvent<Map<String, String>>> = mockk()

    @DataMessageMapping("/json-up") fun jsonUpdating(): Flow<Any> = mockk()

    @DataMessageMapping("/json-static") fun jsonStatic(): Any = mockk()

    @DataMessageMapping("/generic-up", type = DataMessageMapping.Type.RECORD_GENERIC)
    fun genericUpdating(): Flow<Map<String, String>> = mockk()

    @DataMessageMapping("/type1-up", type = DataMessageMapping.Type.RECORD_TYPE1)
    fun type1Updating(): Flow<Map<String, String>> = mockk()

    @DataMessageMapping("/mapping-up", type = DataMessageMapping.Type.MAPPING)
    fun mappingUpdating(): Flow<Subject> = mockk()
}

internal class TestDataSourceMessageHandler : DataSourceMessageHandler() {
    fun exposedExtendMapping(
        mapping: DataSourceMapping,
        handler: HandlerMethod,
    ): DataSourceMapping = extendMapping(mapping, handler)
}
