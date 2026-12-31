package com.caplin.integration.datasourcex.reactive.kotlin

import com.caplin.datasource.DataSource
import com.caplin.integration.datasourcex.reactive.api.BindContext
import com.caplin.integration.datasourcex.reactive.api.BindMarker
import com.caplin.integration.datasourcex.reactive.api.ServiceConfig
import com.caplin.integration.datasourcex.reactive.core.Binder
import com.caplin.integration.datasourcex.reactive.core.IFlowAdapter
import com.caplin.integration.datasourcex.reactive.core.ScopedDataSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow

/**
 * DSL entrypoint for binding [Flow] publishers to [DataSource] endpoints. The bindings of a
 * [LifecycleDataSource][com.caplin.integration.datasourcex.util.LifecycleDataSource] end when it
 * stops.
 *
 * @param decodeUsernameObjectMappings whether the bindings URL-decode the path variables that
 *   Liberator fills with a username (`%u` or `%U`). Liberator does not encode a username.
 */
fun DataSource.bind(decodeUsernameObjectMappings: Boolean = false, bind: Bind.() -> Unit) {
    Bind(Binder(ScopedDataSource(this), decodeUsernameObjectMappings)).also(bind)
}

internal fun DataSource.bind(
    scope: CoroutineScope,
    decodeUsernameObjectMappings: Boolean = false,
    bind: Bind.() -> Unit,
) {
    Bind(Binder(ScopedDataSource(this, scope), decodeUsernameObjectMappings)).also(bind)
}

@BindMarker
class Bind internal constructor(private val binder: Binder) {

    val context: BindContext =
        object : BindContext {
            override val dataSource = binder.dataSource
        }

    private companion object {
        @Suppress("UNCHECKED_CAST")
        private object Adapter : IFlowAdapter {

            override fun <T> asFlow(p: Any): Flow<T> = p as Flow<T>

            override fun <P> asPublisher(p: Flow<Any>): P = p as P
        }
    }

    /** Bind to a named dynamic service. */
    fun to(name: String, serviceConfig: ServiceConfig.() -> Unit = {}, bind: Bind.() -> Unit) {
        binder.withServiceConfig(ServiceConfig(name).also(serviceConfig)) { Bind(it).bind() }
    }

    /**
     * Configure bindings for channels.
     *
     * This should be used for bidirectional communication. A channel will be opened when first
     * requested and closed when no longer needed.
     */
    fun channel(channel: BindChannel.() -> Unit) {
        BindChannel(binder, Adapter).also(channel)
    }

    /**
     * Configure bindings for Active (AKA Cold) publishers.
     *
     * This should be used for demand-driven publication. Publication will be started when first
     * requested and cancelled when no longer needed.
     */
    fun active(active: BindActive.() -> Unit) {
        BindActive(binder, Adapter).also(active)
    }

    /**
     * Configure bindings for Active (AKA Cold) container publishers.
     *
     * This should be used for demand-driven container publication. Publication will be started when
     * first requested and cancelled when no longer needed.
     */
    fun activeContainer(activeContainer: BindActiveContainer.() -> Unit) {
        BindActiveContainer(binder, Adapter).also(activeContainer)
    }

    /**
     * Configure bindings for subjects that are fetched again for each late peer.
     *
     * This should be used for data that the source can read again, such as the data of a database.
     * The binding serves on demand. It keeps the version of each value, and discards the value.
     */
    fun fetched(fetched: BindFetched.() -> Unit) {
        BindFetched(binder, Adapter).also(fetched)
    }

    /**
     * Configure bindings for containers that are fetched again for each late peer.
     *
     * This should be used for data that the source can read again, such as the data of a database.
     * The binding serves on demand. It keeps the version of each value, and discards the value.
     */
    fun fetchedContainer(fetchedContainer: BindFetchedContainer.() -> Unit) {
        BindFetchedContainer(binder, Adapter).also(fetchedContainer)
    }

    /**
     * Configure bindings for Broadcast (AKA Hot) publishers.
     *
     * This should be used for publishing data regardless of demand. Publication will be started
     * eagerly and never cancelled.
     */
    fun broadcast(broadcast: BindBroadcast.() -> Unit) {
        BindBroadcast(binder, Adapter).also(broadcast)
    }
}
