package com.caplin.integration.datasourcex.reactive.api

import com.caplin.datasource.SubjectError

/**
 * Names the error that the peers of a subject receive. A supplier, its Flow, and the functions of a
 * [Fetched] or a [FetchedContainer] can throw it. For another exception, the peers receive
 * [SubjectError.Unavailable].
 *
 * After [SubjectError.NotFound] or [SubjectError.Unavailable], the Liberator requests the subject
 * from another adapter of the same group, if the group has more adapters. After
 * [SubjectError.DeleteObject], it does not.
 */
class SubjectException
@JvmOverloads
constructor(
    val error: SubjectError,
    message: String = error.name,
    cause: Throwable? = null,
) : RuntimeException(message, cause)
