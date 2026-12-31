package com.caplin.integration.datasourcex.reactive.api

sealed class ActiveConfig : SubjectConfig() {
    class Json : ActiveConfig()

    class Record : ActiveConfig() {
        var images: Boolean = false
        var recordType: RecordType = RecordType.GENERIC
    }

    class Mapping : ActiveConfig()
}
