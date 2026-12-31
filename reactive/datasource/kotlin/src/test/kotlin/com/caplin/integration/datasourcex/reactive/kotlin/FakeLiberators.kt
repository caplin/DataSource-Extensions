package com.caplin.integration.datasourcex.reactive.kotlin

import com.caplin.datasource.DataSource
import com.caplin.datasource.Peer
import com.caplin.datasource.SubjectError
import com.caplin.datasource.SubjectErrorEvent
import com.caplin.datasource.SubjectStatusEvent
import com.caplin.datasource.messaging.CachedMessageFactory
import com.caplin.datasource.messaging.Message
import com.caplin.datasource.messaging.MessageFactory
import com.caplin.datasource.messaging.container.ContainerMessage
import com.caplin.datasource.messaging.json.JsonMessage
import com.caplin.datasource.messaging.mapping.MappingMessage
import com.caplin.datasource.messaging.record.GenericMessage
import com.caplin.datasource.namespace.Namespace
import com.caplin.datasource.publisher.CachingDataProvider
import com.caplin.datasource.publisher.CachingPublisher
import com.caplin.datasource.publisher.CompatibilityPublisher
import com.caplin.datasource.publisher.DataProvider
import com.caplin.integration.datasourcex.util.AntPatternNamespace
import com.caplin.integration.datasourcex.util.SimpleDataSourceFactory
import io.mockk.every
import io.mockk.mockk

/** What a peer received for a Subject. */
sealed interface Received {
    data class Image(val value: Any) : Received

    data class Update(val value: Any) : Received

    data class Mapping(val target: String) : Received

    data class Status(val message: String) : Received

    data class Failed(val error: SubjectError) : Received

    companion object {
        val NotFound = Failed(SubjectError.NotFound)
        val Unavailable = Failed(SubjectError.Unavailable)
    }
}

/**
 * A DataSource whose peers are in memory. It follows the rules of the SDK: a peer waits until its
 * first image, an image also serves the peers that wait, and an error removes every peer. A
 * CompatibilityPublisher reports the discard of each peer, and a CachingPublisher the last discard.
 */
class FakeLiberators {
    private val publishers = mutableListOf<Pair<Namespace, Subjects>>()
    private val received = mutableMapOf<Pair<String, String>, MutableList<Received>>()

    /**
     * The elements that each published container message inserted (`+`) and removed (`-`). An
     * insertion that is not at the end also has its index.
     */
    val containerChanges = mutableListOf<List<String>>()

    val dataSource: DataSource = mockk {
        every { extraConfiguration.jsonHandler } returns
            SimpleDataSourceFactory.defaultJackson3JsonHandler
        every { createCompatibilityPublisher(any<Namespace>(), any()) } answers
            {
                val provider = secondArg<DataProvider>()
                val subjects = Subjects(provider)
                publishers += firstArg<Namespace>() to subjects
                compatibilityPublisher(subjects).also(provider::setPublisher)
            }
        every { createCachingPublisher(any<AntPatternNamespace>(), any()) } answers
            {
                val provider = secondArg<CachingDataProvider>()
                val subjects = Subjects(CachingAsActive(provider))
                publishers += firstArg<AntPatternNamespace>() to subjects
                cachingPublisher(subjects).also(provider::setPublisher)
            }
    }

    private val peers = mutableMapOf<String, Peer>()

    private fun peer(name: String) = peers.getOrPut(name) { mockk<Peer>() }

    fun request(peer: String, subject: String) = subjectsOf(subject).request(peer, subject)

    fun discard(peer: String, subject: String) = subjectsOf(subject).discard(peer, subject)

    fun received(peer: String, subject: String): List<Received> =
        received[peer to subject].orEmpty().toList()

    private fun subjectsOf(subject: String) = publishers.first { it.first.match(subject) }.second

    private inner class Subjects(private val provider: DataProvider) {
        private val waiting = mutableMapOf<String, MutableSet<String>>()
        private val subscribed = mutableMapOf<String, MutableSet<String>>()

        fun request(peer: String, subject: String) {
            waiting.getOrPut(subject, ::mutableSetOf) += peer
            provider.onRequest(
                mockk {
                    every { this@mockk.subject } returns subject
                    every { this@mockk.peer } returns peer(peer)
                },
            )
        }

        fun discard(peer: String, subject: String) {
            val hadPeer =
                listOfNotNull(waiting[subject], subscribed[subject]).count { it.remove(peer) } > 0
            val isLast = waiting[subject].isNullOrEmpty() && subscribed[subject].isNullOrEmpty()
            if (hadPeer && (isLast || provider !is CachingAsActive))
                provider.onDiscard(
                    mockk {
                        every { this@mockk.subject } returns subject
                        every { this@mockk.peer } returns peer(peer)
                    },
                )
        }

        fun publishToSubscribed(message: Message) {
            recordStructure(message)
            subscribed[message.subject].orEmpty().forEach { send(it, message) }
            if (message.isImage) publishInitial(message)
        }

        /** The first message to a peer is an image. This fake has no cache for a late peer. */
        fun publishCached(message: Message) {
            subscribed[message.subject].orEmpty().forEach { send(it, message) }
            val peers = waiting.remove(message.subject).orEmpty()
            peers.forEach { send(it, message, isImage = true) }
            subscribed.getOrPut(message.subject, ::mutableSetOf) += peers
        }

        fun publishInitial(message: Message) {
            recordStructure(message)
            val peers = waiting.remove(message.subject).orEmpty()
            peers.forEach { send(it, message) }
            subscribed.getOrPut(message.subject, ::mutableSetOf) += peers
        }

        fun publishMapping(message: MappingMessage) {
            val peers = waiting.remove(message.subject).orEmpty()
            peers.forEach {
                received.getOrPut(it to message.subject, ::mutableListOf) +=
                    Received.Mapping(contents.getValue(message)() as String)
            }
            subscribed.getOrPut(message.subject, ::mutableSetOf) += peers
        }

        /** A status goes to the peers that have an image. */
        fun publishStatus(subject: String, message: String) {
            subscribed[subject].orEmpty().forEach {
                received.getOrPut(it to subject, ::mutableListOf) += Received.Status(message)
            }
        }

        fun publishError(subject: String, error: SubjectError) {
            (waiting.remove(subject).orEmpty() + subscribed.remove(subject).orEmpty()).forEach {
                received.getOrPut(it to subject, ::mutableListOf) += Received.Failed(error)
            }
        }

        private fun send(peer: String, message: Message, isImage: Boolean = message.isImage) {
            val value = contents.getValue(message)()
            if (message is ContainerMessage) return sendStructure(peer, message, value as List<*>)
            received.getOrPut(peer to message.subject, ::mutableListOf) +=
                if (isImage) Received.Image(value) else Received.Update(value)
        }
    }

    private fun recordStructure(message: Message) {
        if (message !is ContainerMessage) return
        containerChanges += (contents.getValue(message)() as List<*>).map { it as String }
    }

    /**
     * The structure that each peer holds, after it applied each message in the order of Liberator.
     */
    private fun sendStructure(peer: String, message: ContainerMessage, changes: List<*>) {
        val elements = structures.getOrPut(peer to message.subject, ::mutableListOf)
        if (message.isImage) elements.clear()
        changes.forEach { change ->
            val (operation, subject, index) = (change as String).split(' ', limit = 3) + ""
            val _ = elements.remove(subject)
            when (operation) {
                "+" ->
                    if (index.isEmpty()) elements += subject
                    else elements.add(index.toInt(), subject)
            }
        }
    }

    private val structures = mutableMapOf<Pair<String, String>, MutableList<String>>()

    /** The elements that the peer sees, in order. */
    fun structure(peer: String, subject: String): List<String> =
        structures[peer to subject].orEmpty().toList()

    private class CachingAsActive(private val provider: CachingDataProvider) : DataProvider {
        override fun onRequest(requestEvent: com.caplin.datasource.publisher.RequestEvent) =
            provider.onRequest(requestEvent.subject)

        override fun onDiscard(discardEvent: com.caplin.datasource.publisher.DiscardEvent) =
            provider.onDiscard(discardEvent.subject)
    }

    private val contents = java.util.IdentityHashMap<Message, () -> Any>()

    private fun compatibilityPublisher(subjects: Subjects): CompatibilityPublisher = mockk {
        every { messageFactory } returns
            mockk<MessageFactory> {
                every { createGenericMessage(any()) } answers { genericMessage(firstArg()) }
                every { createContainerMessage(any()) } answers { containerMessage(firstArg()) }
                @Suppress("DEPRECATION")
                every { createJsonImageMessage(any(), any()) } answers
                    {
                        jsonMessage(firstArg(), secondArg())
                    }
                every { createMappingMessage(any(), any()) } answers
                    {
                        val (from, to) = firstArg<String>() to secondArg<String>()
                        mockk<MappingMessage> { every { subject } returns from }
                            .also { contents[it] = { to } }
                    }
                every { createSubjectStatusEvent(any(), any(), any()) } answers
                    {
                        val subject = firstArg<String>()
                        val text = thirdArg<String>()
                        mockk<SubjectStatusEvent> {
                            every { this@mockk.subject } returns subject
                            every { message } returns text
                        }
                    }
                every { createSubjectErrorEvent(any(), any()) } answers
                    {
                        errorEvent(firstArg(), secondArg())
                    }
            }
        every { publishToSubscribedPeers(any()) } answers
            {
                subjects.publishToSubscribed(firstArg())
            }
        every { publishInitialMessage(any()) } answers { subjects.publishInitial(firstArg()) }
        every { publishMappingMessage(any()) } answers { subjects.publishMapping(firstArg()) }
        every { publishSubjectStatusEvent(any()) } answers
            {
                firstArg<SubjectStatusEvent>().let {
                    subjects.publishStatus(it.subject, it.message)
                }
            }
        every { publishSubjectErrorEvent(any()) } answers
            {
                firstArg<SubjectErrorEvent>().let { subjects.publishError(it.subject, it.error) }
            }
    }

    private fun cachingPublisher(subjects: Subjects): CachingPublisher = mockk {
        every { cachedMessageFactory } returns
            mockk<CachedMessageFactory> {
                every { createGenericMessage(any()) } answers { genericMessage(firstArg()) }
                every { createJsonMessage(any(), any()) } answers
                    {
                        jsonMessage(firstArg(), secondArg<Any>().toString())
                    }
                every { createMappingMessage(any(), any()) } answers
                    {
                        val (from, to) = firstArg<String>() to secondArg<String>()
                        mockk<MappingMessage> { every { subject } returns from }
                            .also { contents[it] = { to } }
                    }
                every { createSubjectErrorEvent(any(), any()) } answers
                    {
                        errorEvent(firstArg(), secondArg())
                    }
            }
        every { publish(any()) } answers
            {
                val message = firstArg<Message>()
                if (message is MappingMessage) subjects.publishMapping(message)
                else subjects.publishCached(message)
            }
        every { publishSubjectErrorEvent(any()) } answers
            {
                firstArg<SubjectErrorEvent>().let { subjects.publishError(it.subject, it.error) }
            }
    }

    private fun genericMessage(subject: String): GenericMessage {
        val fields = linkedMapOf<String, String>()
        var isImage = false
        return mockk<GenericMessage> {
                every { this@mockk.subject } returns subject
                every { this@mockk.isImage } answers { isImage }
                every { this@mockk.isImage = any() } answers { isImage = firstArg() }
                every { setField(any<String>(), any<String>()) } answers
                    {
                        fields[firstArg()] = secondArg()
                    }
            }
            .also { contents[it] = { fields.toMap() } }
    }

    private fun jsonMessage(subject: String, json: String): JsonMessage =
        mockk<JsonMessage> {
                every { this@mockk.subject } returns subject
                every { isImage } returns true
            }
            .also { contents[it] = { json } }

    private fun containerMessage(subject: String): ContainerMessage {
        val changes = mutableListOf<String>()
        var isImage = false
        return mockk<ContainerMessage>(relaxUnitFun = true) {
                every { this@mockk.subject } returns subject
                every { this@mockk.isImage } answers { isImage }
                every { this@mockk.isImage = any() } answers { isImage = firstArg() }
                every { addElement(any()) } answers { changes += "+ ${firstArg<String>()}" }
                every { insertElement(any(), any()) } answers
                    {
                        changes += "+ ${firstArg<String>()} ${secondArg<Int>()}"
                    }
                every { removeElement(any<String>()) } answers
                    {
                        changes += "- ${firstArg<String>()}"
                    }
            }
            .also { contents[it] = { changes.toList() } }
    }

    private fun errorEvent(subject: String, error: SubjectError): SubjectErrorEvent = mockk {
        every { this@mockk.subject } returns subject
        every { this@mockk.error } returns error
    }
}
