package com.caplin.integration.datasourcex.util

/**
 * The text in an object map that the Liberator replaces with a value of the session.
 *
 * @property value the text, for example `%u`.
 */
class ObjectMappingToken(val value: String) {
    /** Whether the Liberator replaces this token with the username. */
    val isUsername: Boolean
        get() = value == "%u" || value == "%U"

    override fun equals(other: Any?): Boolean =
        this === other || (other is ObjectMappingToken && value == other.value)

    override fun hashCode(): Int = value.hashCode()

    /** Returns [value]. */
    override fun toString(): String = value

    companion object {
        /** The username. */
        @JvmField val USER_ID = ObjectMappingToken("%u")

        /** The session ID that stays the same when the client connects again. */
        @JvmField val PERSISTENT_SESSION_ID = ObjectMappingToken("%g")

        /** The session ID of one connection. */
        @JvmField val CONNECTION_SESSION_ID = ObjectMappingToken("%G")

        /**
         * Returns the token for the value that the mapping data of the session has for [key]. The
         * Liberator uses an empty text when the data does not have the [key].
         */
        @JvmStatic fun mappingData(key: String): ObjectMappingToken = ObjectMappingToken("%{$key}")
    }
}
