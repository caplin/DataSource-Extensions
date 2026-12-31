package com.caplin.integration.datasourcex.spring.internal

import com.caplin.integration.datasourcex.reactive.api.ChannelType
import com.caplin.integration.datasourcex.spring.annotations.DataMessageMapping

/** The [patterns] and the [requestType] of a handler method. */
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
        /**
         * `false` when the method returns a single value. That value is current until the discard.
         */
        val isUpdating: Boolean,
        /** `true` when the method returns a `Fetched` or a `FetchedContainer`. */
        val isFetched: Boolean = false,
    ) : RequestType
}
