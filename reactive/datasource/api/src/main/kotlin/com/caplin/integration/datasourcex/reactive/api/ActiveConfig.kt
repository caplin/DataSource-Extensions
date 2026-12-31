package com.caplin.integration.datasourcex.reactive.api

sealed class ActiveConfig : SubjectConfig() {
    class Json : ActiveConfig()

    class Record : ActiveConfig() {
        var images: Boolean = false
        var recordType: RecordType = RecordType.GENERIC
    }

    /**
     * The settings of a mapping. The target of a mapping can change.
     *
     * When the new target is a Container, the library removes the Rows of the previous target from
     * the peers. The library recognises only a Container that the same `bind` call binds. For
     * another Container, a peer can keep the Rows of the previous target.
     */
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
