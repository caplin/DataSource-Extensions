package com.caplin.integration.datasourcex.reactive.core

import com.caplin.integration.datasourcex.util.LogField
import com.caplin.integration.datasourcex.util.PathAndQuery
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.slf4j.MDCContext
import kotlinx.coroutines.withContext
import org.slf4j.MDC

/** The MDC of the caller, with [path] as [LogField.PATH]. */
private fun pathContext(path: PathAndQuery) =
    MDCContext(MDC.getCopyOfContextMap().orEmpty() + (LogField.PATH to path.value))

/** Runs code of the adapter for [path]. The log events of the adapter then have the path. */
internal suspend fun <T> withPath(path: PathAndQuery, block: suspend () -> T): T =
    withContext(pathContext(path)) { block() }

/** Calls [supplier] and collects its Flow for [path], as [withPath] does for other code. */
internal fun <T> flowWithPath(path: PathAndQuery, supplier: suspend () -> Flow<T>): Flow<T> = flow {
    // The context has no dispatcher. The collection therefore starts without a dispatch.
    emitAll(flow { emitAll(supplier()) }.flowOn(pathContext(path)))
}
