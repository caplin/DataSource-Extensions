package com.caplin.integration.datasourcex.reactive.core

import com.caplin.datasource.DataSource
import com.caplin.integration.datasourcex.util.LifecycleDataSource
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.plus

class ScopedDataSource
internal constructor(
    private val dataSource: DataSource,
    private val coroutineScope: CoroutineScope,
) : DataSource by dataSource, CoroutineScope by coroutineScope {

    companion object {
        private val logger = KotlinLogging.logger {}

        /** Runs the bindings for as long as [dataSource], when it is a [LifecycleDataSource]. */
        @OptIn(DelicateCoroutinesApi::class)
        operator fun invoke(dataSource: DataSource): ScopedDataSource =
            invoke(dataSource, (dataSource as? LifecycleDataSource)?.bindingScope ?: GlobalScope)

        operator fun invoke(dataSource: DataSource, parentScope: CoroutineScope): ScopedDataSource =
            ScopedDataSource(
                dataSource,
                parentScope +
                    SupervisorJob(parentScope.coroutineContext[Job]) +
                    CoroutineExceptionHandler { _, throwable ->
                        logger.warn(throwable) { "Unhandled exception" }
                    },
            )
    }
}
