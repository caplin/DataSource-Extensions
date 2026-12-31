package com.caplin.integration.datasourcex.reactive.core

import com.caplin.datasource.messaging.container.ContainerMessage
import com.caplin.datasource.messaging.mapping.MappingMessage
import com.caplin.datasource.publisher.Publisher
import com.caplin.integration.datasourcex.util.PathAndQuery
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.mockk.every
import io.mockk.mockk

class MappingTargetTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        val published = mutableListOf<String>()
        val publisher =
            mockk<Publisher> {
                every { messageFactory.createMappingMessage(any(), any()) } answers
                    {
                        val message = mockk<MappingMessage>()
                        every { message.toString() } returns
                            "${firstArg<String>()} -> ${secondArg<String>()}"
                        message
                    }
                every { messageFactory.createContainerMessage(any()) } answers
                    {
                        val message = mockk<ContainerMessage>(relaxUnitFun = true)
                        every { message.toString() } returns "empty ${firstArg<String>()}"
                        message
                    }
                every { publishMappingMessage(any()) } answers { published += "${firstArg<Any>()}" }
                every { publishToSubscribedPeers(any()) } answers
                    {
                        published += "${firstArg<Any>()}"
                    }
            }
        val target = MappingTarget(publisher, PathAndQuery("/MINE")) { "/DESK/" in it.value }

        test("a change to another container first removes the rows") {
            target.set(PathAndQuery("/DESK/A"))
            target.set(PathAndQuery("/DESK/B"))
            published shouldContainExactly
                listOf("/MINE -> /DESK/A", "empty /MINE", "/MINE -> /DESK/B")
        }

        test("a change to a record publishes only the mapping") {
            target.set(PathAndQuery("/RECORD/A"))
            target.set(PathAndQuery("/RECORD/B"))
            published shouldContainExactly listOf("/MINE -> /RECORD/A", "/MINE -> /RECORD/B")
        }

        test("a repeated target publishes nothing, and a later request repeats the mapping") {
            target.publish()
            target.set(PathAndQuery("/DESK/A"))
            target.set(PathAndQuery("/DESK/A"))
            target.publish()
            published shouldContainExactly listOf("/MINE -> /DESK/A", "/MINE -> /DESK/A")
        }
    })
