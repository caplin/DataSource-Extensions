package com.caplin.integration.datasourcex.spring.internal

import com.caplin.integration.datasourcex.reactive.api.ChannelType
import com.caplin.integration.datasourcex.spring.annotations.DataMessageMapping

/** The [patterns] of the subjects that a handler method serves, and how it serves them. */
internal data class DataSourceMapping(
    val patterns: Set<String>,
    /** `null` until [DataSourceMessageHandler.extendMapping] reads the signature of the method. */
    val requestType: RequestType? = null,
)

internal sealed interface RequestType {
    val type: DataMessageMapping.Type

    data class Channel(
        override val type: DataMessageMapping.Type,
        val channelType: ChannelType,
        val payloadType: Class<*>?,
        val fireAndForget: Boolean,
    ) : RequestType

    data class Stream(
        override val type: DataMessageMapping.Type,
        val isContainer: Boolean,
        /** `false` when the method returns one value, which stays current until the discard. */
        val isUpdating: Boolean,
    ) : RequestType
}
