package com.caplin.integration.datasourcex.reactive.api

import com.caplin.datasource.SubjectStatus

/** The result of [FetchedContainer.keys]. */
sealed interface ContainerKeys {
    /**
     * The Rows of the Container.
     *
     * @property versions the version of each Row, by the key of the Row.
     */
    class Rows(val versions: Map<String, RowVersion>) : ContainerKeys {
        override fun equals(other: Any?): Boolean =
            this === other || (other is Rows && versions == other.versions)

        override fun hashCode(): Int = versions.hashCode()

        override fun toString(): String = "Rows(versions=$versions)"
    }

    /**
     * An empty Container with a message, for example when a search finds too many Rows to list.
     *
     * The peers receive a structure without Rows, and then the [status] with the [message]. The
     * structure stays empty until the last peer discards it.
     */
    class Empty
    @JvmOverloads
    constructor(val message: String, val status: SubjectStatus = SubjectStatus.Ok) : ContainerKeys {
        override fun equals(other: Any?): Boolean =
            this === other || (other is Empty && message == other.message && status == other.status)

        override fun hashCode(): Int = 31 * message.hashCode() + status.hashCode()

        override fun toString(): String = "Empty(message='$message', status=$status)"
    }
}
