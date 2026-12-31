package com.caplin.integration.datasourcex.reactive.api

sealed class ChannelConfig : SubjectConfig() {

    var channelType: ChannelType = ChannelType.BIDIRECTIONAL_STREAM

    class Json : ChannelConfig()

    class Record : ChannelConfig() {
        var images: Boolean = true
        var recordType: RecordType = RecordType.GENERIC
    }
}
