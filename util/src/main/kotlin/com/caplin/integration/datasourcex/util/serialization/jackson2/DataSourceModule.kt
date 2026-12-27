package com.caplin.integration.datasourcex.util.serialization.jackson2

import com.caplin.integration.datasourcex.util.flow.FlowMapStreamEvent
import com.caplin.integration.datasourcex.util.flow.MapEvent
import com.caplin.integration.datasourcex.util.flow.SetEvent
import com.caplin.integration.datasourcex.util.flow.SimpleMapEvent
import com.caplin.integration.datasourcex.util.flow.ValueOrCompletion
import com.caplin.integration.datasourcex.util.flow.VersionedMapEvent
import com.fasterxml.jackson.databind.JsonDeserializer
import com.fasterxml.jackson.databind.JsonSerializer
import com.fasterxml.jackson.databind.Module
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.module.SimpleModule

@IgnorableReturnValue
fun ObjectMapper.registerDataSourceModule(): ObjectMapper = registerModule(DataSourceModule)

/**
 * A Jackson [Module] that provides support for serializing and deserializing DataSource types
 * without requiring annotations on the classes themselves.
 */
object DataSourceModule : SimpleModule() {
    @Suppress("unused") private fun readResolve(): Any = DataSourceModule

    init {
        addSerializer(FlowMapStreamEvent::class.java, FlowMapStreamEventSerializer())
        addDeserializer(FlowMapStreamEvent::class.java, FlowMapStreamEventDeserializer())

        val mapEventSerializer = MapEventSerializer()
        val mapEventDeserializer = MapEventDeserializer()

        addSerializer(MapEvent::class.java, mapEventSerializer)
        addDeserializer(MapEvent::class.java, mapEventDeserializer)

        @Suppress("UNCHECKED_CAST")
        addSerializer(
            MapEvent.EntryEvent::class.java,
            mapEventSerializer as JsonSerializer<MapEvent.EntryEvent<*, *>>,
        )
        @Suppress("UNCHECKED_CAST")
        addDeserializer(
            MapEvent.EntryEvent::class.java,
            mapEventDeserializer as JsonDeserializer<MapEvent.EntryEvent<*, *>>,
        )

        val simpleMapEventSerializer = SimpleMapEventSerializer()
        val simpleMapEventDeserializer = SimpleMapEventDeserializer()

        addSerializer(SimpleMapEvent::class.java, simpleMapEventSerializer)
        addDeserializer(SimpleMapEvent::class.java, simpleMapEventDeserializer)

        @Suppress("UNCHECKED_CAST")
        addSerializer(
            SimpleMapEvent.EntryEvent::class.java,
            simpleMapEventSerializer as JsonSerializer<SimpleMapEvent.EntryEvent<*, *>>,
        )
        @Suppress("UNCHECKED_CAST")
        addDeserializer(
            SimpleMapEvent.EntryEvent::class.java,
            simpleMapEventDeserializer as JsonDeserializer<SimpleMapEvent.EntryEvent<*, *>>,
        )

        val versionedMapEventSerializer = VersionedMapEventSerializer()
        val versionedMapEventDeserializer = VersionedMapEventDeserializer()

        addSerializer(VersionedMapEvent::class.java, versionedMapEventSerializer)
        addDeserializer(VersionedMapEvent::class.java, versionedMapEventDeserializer)

        @Suppress("UNCHECKED_CAST")
        addSerializer(
            VersionedMapEvent.Upsert::class.java,
            versionedMapEventSerializer as JsonSerializer<VersionedMapEvent.Upsert<*, *>>,
        )
        @Suppress("UNCHECKED_CAST")
        addSerializer(
            VersionedMapEvent.Removed::class.java,
            versionedMapEventSerializer as JsonSerializer<VersionedMapEvent.Removed<*>>,
        )

        val setEventSerializer = SetEventSerializer()
        val setEventDeserializer = SetEventDeserializer()

        addSerializer(SetEvent::class.java, setEventSerializer)
        addDeserializer(SetEvent::class.java, setEventDeserializer)

        @Suppress("UNCHECKED_CAST")
        addSerializer(
            SetEvent.EntryEvent::class.java,
            setEventSerializer as JsonSerializer<SetEvent.EntryEvent<*>>,
        )
        @Suppress("UNCHECKED_CAST")
        addDeserializer(
            SetEvent.EntryEvent::class.java,
            setEventDeserializer as JsonDeserializer<SetEvent.EntryEvent<*>>,
        )

        val valueOrCompletionSerializer = ValueOrCompletionSerializer()
        val valueOrCompletionDeserializer = ValueOrCompletionDeserializer()

        addSerializer(ValueOrCompletion::class.java, valueOrCompletionSerializer)
        addDeserializer(ValueOrCompletion::class.java, valueOrCompletionDeserializer)

        @Suppress("UNCHECKED_CAST")
        addSerializer(
            ValueOrCompletion.Value::class.java,
            valueOrCompletionSerializer as JsonSerializer<ValueOrCompletion.Value<*>>,
        )
        @Suppress("UNCHECKED_CAST")
        addDeserializer(
            ValueOrCompletion.Value::class.java,
            valueOrCompletionDeserializer as JsonDeserializer<ValueOrCompletion.Value<*>>,
        )

        @Suppress("UNCHECKED_CAST")
        addSerializer(
            ValueOrCompletion.Completion::class.java,
            valueOrCompletionSerializer as JsonSerializer<ValueOrCompletion.Completion>,
        )
        @Suppress("UNCHECKED_CAST")
        addDeserializer(
            ValueOrCompletion.Completion::class.java,
            valueOrCompletionDeserializer as JsonDeserializer<ValueOrCompletion.Completion>,
        )
    }
}
