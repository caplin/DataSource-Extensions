package com.caplin.integration.datasourcex.reactive.core

import com.caplin.datasource.SubjectError
import com.caplin.integration.datasourcex.reactive.api.SubjectException

/**
 * The error that the peers receive for this failure, or for the normal end of the source when it is
 * `null`. A framework can wrap the exception of the adapter, so the causes also count.
 */
internal fun Throwable?.toSubjectError(): SubjectError =
    when (this) {
        null,
        is InvalidRefinementException -> SubjectError.NotFound
        else ->
            generateSequence(this) { it.cause }
                .take(MAX_CAUSES)
                .firstNotNullOfOrNull { (it as? SubjectException)?.error }
                ?: SubjectError.Unavailable
    }

/** An exception can be its own cause through a longer chain. */
private const val MAX_CAUSES = 16
