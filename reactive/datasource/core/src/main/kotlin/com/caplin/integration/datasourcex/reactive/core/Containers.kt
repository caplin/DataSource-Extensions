package com.caplin.integration.datasourcex.reactive.core

import com.caplin.integration.datasourcex.reactive.api.ActiveContainerConfig
import com.caplin.integration.datasourcex.reactive.api.ContainerEvent
import com.caplin.integration.datasourcex.util.PathAndQuery
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.job

/** The Cached Containers that have a structure in use. */
internal class Containers<T : Any>(
    private val scope: CoroutineScope,
    private val config: ActiveContainerConfig,
    private val supplier: suspend (ContainerPath) -> Flow<ContainerEvent<T>>,
    private val readerOf: (T) -> FieldReader,
) {
    private class Shared<T : Any>(val container: Container<T>) {
        var structures = 0
    }

    private val lock = ReentrantLock()
    private val shared = hashMapOf<ContainerPath, Shared<T>>()

    operator fun get(path: ContainerPath): Container<T>? = lock.withLock { shared[path]?.container }

    suspend fun serve(path: PathAndQuery, structure: Structure) {
        val view = config.viewOf(path)
        val containerPath = view.request.path
        val container = acquire(containerPath)
        try {
            container.container.serve(view, structure)
        } finally {
            release(containerPath, container)
        }
    }

    private fun acquire(path: ContainerPath): Shared<T> = lock.withLock {
        shared
            .getOrPut(path) {
                val job = SupervisorJob(scope.coroutineContext.job)
                Shared(
                    Container(
                        path,
                        config,
                        supplier,
                        readerOf,
                        CoroutineScope(scope.coroutineContext + job),
                    ),
                )
            }
            .also { it.structures++ }
    }

    private fun release(path: ContainerPath, container: Shared<T>) {
        lock.withLock {
            if (--container.structures > 0) return
            val _ = shared.remove(path, container)
        }
        container.container.scope.cancel()
    }
}
