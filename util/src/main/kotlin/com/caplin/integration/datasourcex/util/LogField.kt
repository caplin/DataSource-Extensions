package com.caplin.integration.datasourcex.util

/**
 * The names of the fields in the log events of the libraries. SLF4J receives each field as a
 * key-value pair, and the text of the message has the same information.
 */
object LogField {
    /** The path and the query of the subject. */
    const val PATH = "path"

    /** The path of the container that a row or a structure belongs to. */
    const val CONTAINER_PATH = "containerPath"

    /** The pattern of the namespace. */
    const val PATTERN = "pattern"

    /** The kind of binding, for example `active JSON`. */
    const val BINDING = "binding"

    /** The key of the row. */
    const val KEY = "key"

    /** The reason that the library refused or stopped something. */
    const val REASON = "reason"
}
