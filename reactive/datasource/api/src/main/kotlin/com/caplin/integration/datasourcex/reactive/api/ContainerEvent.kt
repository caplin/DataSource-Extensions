package com.caplin.integration.datasourcex.reactive.api

import com.caplin.datasource.SubjectStatus

sealed interface ContainerEvent<out T : Any> {

    /** Send a number of updates in one. This may be more efficient on the wire. */
    class Bulk<out T : Any>(val events: List<RowEvent<T>>) : ContainerEvent<T> {

        constructor(vararg events: RowEvent<T>) : this(events.toList())

        operator fun component1(): List<RowEvent<T>> = events

        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (javaClass != other?.javaClass) return false

            other as Bulk<*>

            return events == other.events
        }

        override fun hashCode(): Int {
            return events.hashCode()
        }

        override fun toString(): String {
            return "Bulk(events=$events)"
        }
    }

    /**
     * Removes every Row, and shows a message, for example when a search finds too many Rows to
     * list. The peers receive the [status] with the [message]. A later Row removes the message.
     */
    class Empty
    @JvmOverloads
    constructor(val message: String, val status: SubjectStatus = SubjectStatus.Ok) :
        ContainerEvent<Nothing> {
        override fun equals(other: Any?): Boolean =
            this === other || (other is Empty && message == other.message && status == other.status)

        override fun hashCode(): Int = 31 * message.hashCode() + status.hashCode()

        override fun toString(): String = "Empty(message='$message', status=$status)"
    }

    sealed interface RowEvent<out T : Any> : ContainerEvent<T> {
        val key: String

        operator fun component1(): String = key

        /**
         * Insert or replace an existing row
         *
         * @property order the place of the Row, or `null` when the event does not state it.
         */
        class Upsert<out T : Any>
        @JvmOverloads
        constructor(override val key: String, val value: T, val order: RowOrder? = null) :
            RowEvent<T> {

            operator fun component2(): T = value

            override fun equals(other: Any?): Boolean {
                if (this === other) return true
                if (javaClass != other?.javaClass) return false

                other as Upsert<*>

                if (key != other.key) return false
                if (value != other.value) return false
                if (order != other.order) return false

                return true
            }

            override fun hashCode(): Int {
                var result = key.hashCode()
                result = 31 * result + value.hashCode()
                result = 31 * result + order.hashCode()
                return result
            }

            override fun toString(): String {
                return "Upsert(key='$key', value=$value, order=$order)"
            }
        }

        /** Remove an existing row */
        class Remove(override val key: String) : RowEvent<Nothing> {

            override fun toString(): String {
                return "Remove(key='$key')"
            }

            override fun equals(other: Any?): Boolean {
                if (this === other) return true
                if (javaClass != other?.javaClass) return false

                other as Remove

                return key == other.key
            }

            override fun hashCode(): Int {
                return key.hashCode()
            }
        }
    }
}
