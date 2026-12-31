package com.caplin.integration.datasourcex.reactive.api

sealed class ActiveConfig : SubjectConfig() {
    class Json : ActiveConfig()

    class Record : ActiveConfig() {
        var images: Boolean = false
        var recordType: RecordType = RecordType.GENERIC
    }

    class Mapping : ActiveConfig() {
        /**
         * The prefix of the Subjects of the Refiner module that the binding also serves, or `null`.
         * Use it when the target is a Refined Container, for example to give the users of one desk
         * the same Container.
         *
         * The library first maps `/FILTER/TRADES?filter=(price>5)` to
         * `/TRADES?filter=%28price%3E5%29`. The supplier then receives the filter and the sort in
         * [Request.queryParameters]. It must add them to the target.
         */
        var refinerPrefix: String? = null
    }
}
