package com.caplin.integration.datasourcex.reactive.api

/** The settings of a Fetched binding. Each update of such a binding is an image. */
sealed class FetchedConfig : SubjectConfig() {
    class Json : FetchedConfig()

    class Record : FetchedConfig() {
        var recordType: RecordType = RecordType.GENERIC
    }
}
