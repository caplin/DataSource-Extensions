package com.caplin.integration.datasourcex.spring.internal

import com.caplin.integration.datasourcex.reactive.api.ContainerEvent
import com.caplin.integration.datasourcex.spring.annotations.DataMessageMapping
import com.caplin.integration.datasourcex.spring.annotations.DataMessageMapping.Type.JSON
import com.caplin.integration.datasourcex.spring.annotations.DataMessageMapping.Type.MAPPING
import com.caplin.integration.datasourcex.spring.annotations.DataMessageMapping.Type.RECORD_GENERIC
import com.caplin.integration.datasourcex.spring.annotations.DataMessageMapping.Type.RECORD_TYPE1
import com.caplin.integration.datasourcex.util.Subject
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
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

        test("should infer a JSON container for Flow<ContainerEvent<Any>>") {
            getRequestType("containerJson") shouldBe
                RequestType.Stream(JSON, isContainer = true, isUpdating = true)
        }

        test("should infer a generic container for Flow<ContainerEvent<Map>> with RECORD_GENERIC") {
            getRequestType("containerGeneric") shouldBe
                RequestType.Stream(RECORD_GENERIC, isContainer = true, isUpdating = true)
        }

        test("should infer a type 1 container for Flow<ContainerEvent<Map>> with RECORD_TYPE1") {
            getRequestType("containerType1") shouldBe
                RequestType.Stream(RECORD_TYPE1, isContainer = true, isUpdating = true)
        }

        test("should infer JSON for Flow<Any>") {
            getRequestType("jsonUpdating") shouldBe
                RequestType.Stream(JSON, isContainer = false, isUpdating = true)
        }

        test("should infer JSON for Any (static)") {
            getRequestType("jsonStatic") shouldBe
                RequestType.Stream(JSON, isContainer = false, isUpdating = false)
        }

        test("should infer a generic record for Flow<Map<String, String>> with RECORD_GENERIC") {
            getRequestType("genericUpdating") shouldBe
                RequestType.Stream(RECORD_GENERIC, isContainer = false, isUpdating = true)
        }

        test("should infer a type 1 record for Flow<Map<String, String>> with RECORD_TYPE1") {
            getRequestType("type1Updating") shouldBe
                RequestType.Stream(RECORD_TYPE1, isContainer = false, isUpdating = true)
        }

        test("should infer MAPPING for Flow<Subject> with MAPPING") {
            getRequestType("mappingUpdating") shouldBe
                RequestType.Stream(MAPPING, isContainer = false, isUpdating = true)
        }
    })

class TestController {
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
