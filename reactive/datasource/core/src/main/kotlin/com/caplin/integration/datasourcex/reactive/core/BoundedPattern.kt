package com.caplin.integration.datasourcex.reactive.core

import com.caplin.integration.datasourcex.util.LogField
import io.github.oshai.kotlinlogging.KotlinLogging
import java.util.regex.Pattern

/**
 * Finds a regular expression from a request. Some expressions take a very long time on some values.
 * When one search reads too many characters, this expression matches no more values.
 */
internal class BoundedPattern(private val pattern: Pattern) {
    private companion object {
        const val MAX_READS = 1_000_000
        val logger = KotlinLogging.logger {}
    }

    @Volatile private var isStopped = false

    fun isIn(value: String): Boolean {
        if (isStopped) return false
        try {
            return pattern.matcher(BoundedText(value)).find()
        } catch (_: TooManyReadsException) {
            stop("reads too many characters")
        } catch (_: StackOverflowError) {
            stop("needs too much stack")
        }
        return false
    }

    private fun stop(reason: String) {
        isStopped = true
        logger.atWarn {
            message = "Stopped the regular expression '$pattern', because it $reason"
            payload = mapOf(LogField.REASON to reason)
        }
    }

    private class TooManyReadsException : RuntimeException(null, null, false, false)

    private class BoundedText(private val text: String) : CharSequence {
        private var reads = 0

        override val length
            get() = text.length

        override fun get(index: Int): Char {
            if (++reads > MAX_READS) throw TooManyReadsException()
            return text[index]
        }

        override fun subSequence(startIndex: Int, endIndex: Int) =
            text.subSequence(startIndex, endIndex)

        override fun toString() = text
    }
}
