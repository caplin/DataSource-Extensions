package com.caplin.integration.datasourcex.reactive.api

import java.time.Duration

sealed class ActiveConfig {

    companion object {
        const val FETCH_TIMEOUT_DEFAULT: Long = 10000L
    }

    /**
     * Object mappings to be applied by Liberator.
     *
     * For a patten `/{username}/my-subject` you could provide a map of `{ "username": "%u" }` to
     * have Liberator map the username into the `{username}` placeholder.
     *
     * A request of `/my-subject` by a user named `john.connor` would be made as
     * `/john.connor/my-subject`.
     *
     * Please ensure that usernames provided to Liberator are appropriately URL Encoded if they are
     * to contain special characters - especially the `/` path separator.
     */
    var objectMappings: Map<String, String>? = null

    class Json : ActiveConfig() {
        /**
         * The time in which a Fetched binding must send a value to a peer that waits. After this
         * time, the binding cancels the fetch and publishes NotFound. Cached bindings ignore this
         * value.
         */
        var fetchTimeout: Duration = Duration.ofMillis(FETCH_TIMEOUT_DEFAULT)
    }

    class Record : ActiveConfig() {
        /** Whether each update is an image. The updates of a Fetched binding are always images. */
        var images: Boolean = false
        var recordType: RecordType = RecordType.GENERIC

        /**
         * The time in which a Fetched binding must send a value to a peer that waits. After this
         * time, the binding cancels the fetch and publishes NotFound. Cached bindings ignore this
         * value.
         */
        var fetchTimeout: Duration = Duration.ofMillis(FETCH_TIMEOUT_DEFAULT)
    }

    class Mapping : ActiveConfig()
}
