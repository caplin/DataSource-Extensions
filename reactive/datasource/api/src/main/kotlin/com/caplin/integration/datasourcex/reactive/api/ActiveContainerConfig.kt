package com.caplin.integration.datasourcex.reactive.api

import java.time.Duration

sealed class ActiveContainerConfig : ContainerConfig() {

    companion object {
        const val STRUCTURE_DEBOUNCE_DEFAULT: Long = 100L
        const val ROW_REQUEST_TIMEOUT_DEFAULT: Long = 10000L
        const val ITEMS_SUFFIX_DEFAULT = "-items"
    }

    /**
     * How long to wait for a row request before timing out.
     *
     * This typically only matters for recovery scenarios where the rows may be re-requested before
     * the container.
     */
    var rowRequestTimeout: Duration = Duration.ofMillis(ROW_REQUEST_TIMEOUT_DEFAULT)

    class Json : ActiveContainerConfig()

    class Record : ActiveContainerConfig() {
        var rowImages: Boolean = false
        var rowRecordType: RecordType = RecordType.GENERIC
    }
}
