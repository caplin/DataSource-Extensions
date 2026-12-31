package com.caplin.integration.datasourcex.reactive.core

import com.caplin.integration.datasourcex.reactive.api.FieldValue

/** A field that a request names. The path is parsed once, because each Row reads the field. */
internal class Field(val name: String) {
    val path: JsonPath? = if (JsonPath.isPath(name)) JsonPath.parse(name) else null
}

/** Reads the fields of one Row. */
internal fun interface FieldReader {
    /**
     * Returns a value of a type that [FieldValue] accepts, or `null` for a missing field. The value
     * of a JSON array is a [List].
     */
    fun read(field: Field): Any?
}

/** The text of a value in the form that a peer receives. */
internal fun textOf(value: Any): String =
    if (value is java.math.BigDecimal) value.toPlainString() else value.toString()

/**
 * A path into a JSON value, for example `$.client.name`, `$['client']`, `$.legs[0].amount` and
 * `$.legs[*].amount`.
 */
internal class JsonPath private constructor(private val steps: List<Step>) {
    private sealed interface Step {
        class Name(val name: String) : Step

        class Index(val index: Int) : Step

        data object Each : Step
    }

    fun read(root: Any?): Any? = read(root, 0)

    private fun read(value: Any?, depth: Int): Any? {
        if (depth == steps.size) return value
        return when (val step = steps[depth]) {
            is Step.Name -> read((value as? Map<*, *>)?.get(step.name) ?: return null, depth + 1)
            is Step.Index ->
                read((value as? List<*>)?.getOrNull(step.index) ?: return null, depth + 1)
            Step.Each -> {
                val elements =
                    when (value) {
                        is List<*> -> value
                        is Map<*, *> -> value.values
                        else -> return null
                    }
                elements.mapNotNull { read(it, depth + 1) }
            }
        }
    }

    companion object {
        private val STEP =
            Regex("""\.\*|\[\*]|\.([^.\[\]*'"()?@]+)|\['([^']*)']|\["([^"]*)"]|\[(\d{1,9})]""")

        fun isPath(field: String) = field.startsWith("$")

        fun parse(path: String): JsonPath {
            val steps = mutableListOf<Step>()
            var position = 1
            while (position < path.length) {
                val step =
                    requireNotNull(STEP.matchAt(path, position)) {
                        "\"$path\" is not a supported JSON path"
                    }
                val names = listOf(1, 2, 3).firstNotNullOfOrNull { step.groups[it]?.value }
                val index = step.groups[4]?.value
                steps +=
                    when {
                        names != null -> Step.Name(names)
                        index != null -> Step.Index(index.toInt())
                        else -> Step.Each
                    }
                position = step.range.last + 1
            }
            return JsonPath(steps)
        }
    }
}
