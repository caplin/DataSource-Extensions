package com.caplin.integration.datasourcex.reactive.api

import java.time.Duration

/**
 * The settings of a Fetched Container. Each Row update of such a Container is an image. The request
 * timeout of the Liberator applies to each Row.
 */
sealed class FetchedContainerConfig : ContainerConfig() {

    /**
     * The time in which [FetchedContainer.keys] must return. After it, the peers receive
     * Unavailable.
     */
    var keysTimeout: Duration = Duration.ofMillis(ActiveContainerConfig.ROW_REQUEST_TIMEOUT_DEFAULT)

    class Json : FetchedContainerConfig()

    class Record : FetchedContainerConfig() {
        var rowRecordType: RecordType = RecordType.GENERIC
    }
}
