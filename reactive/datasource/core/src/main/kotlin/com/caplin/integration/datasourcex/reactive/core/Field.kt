package com.caplin.integration.datasourcex.reactive.core

/** A field that a request names. The path is parsed once, because each Row reads the field. */
internal class Field(val name: String) {
    val path: JsonPath? = if (JsonPath.isPath(name)) JsonPath.parse(name) else null
}
