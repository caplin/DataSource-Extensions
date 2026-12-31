package com.caplin.integration.datasourcex.util

import com.caplin.datasource.DataSource
import com.caplin.datasource.Peer
import com.caplin.datasource.PeerStatus
import com.caplin.datasource.PeerStatus.DOWN
import com.caplin.datasource.PeerStatus.UP
import java.lang.AutoCloseable
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlinx.collections.immutable.toPersistentMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.first

interface LifecycleDataSource : DataSource, AutoCloseable {

    companion object {
        operator fun invoke(dataSource: DataSource): LifecycleDataSource =
            object : LifecycleDataSource, DataSource by dataSource {

                override val bindingScope = CoroutineScope(Dispatchers.Default + SupervisorJob())

                final override val peerStates: SharedFlow<Map<Peer, PeerStatus>>
                    field =
                        MutableSharedFlow<Map<Peer, PeerStatus>>(
                            replay = 1,
                            extraBufferCapacity = Int.MAX_VALUE,
                        )

                init {
                    var knownPeers =
                        dataSource.peers.associate { PeerKey(it) as Peer to DOWN }.toPersistentMap()
                    peerStates.tryEmit(knownPeers)
                    val lock = ReentrantLock()
                    dataSource.addConnectionListener {
                        lock.withLock {
                            knownPeers = knownPeers.putting(PeerKey(it.peer), it.peerStatus)
                            peerStates.tryEmit(knownPeers)
                        }
                    }
                }

                /** Await all known peers to be connected */
                override suspend fun awaitConnected() {
                    peerStates.first { it.values.all { it == UP } }
                }

                override fun stop() {
                    // The SDK stops first, so that the cancellation cannot publish a message.
                    dataSource.stop()
                    bindingScope.cancel()
                }

                override fun close() = stop()
            }

        /** A [Peer] whose identity is its index, so it can be used as a map key. */
        private class PeerKey(peer: Peer) : Peer by peer {
            override fun equals(other: Any?) = other is PeerKey && other.index == index

            override fun hashCode() = index

            override fun getLoggingId(): String? {
                return super.getLoggingId()
            }
        }
    }

    val peerStates: SharedFlow<Map<Peer, PeerStatus>>

    /**
     * The scope in which the bindings of this DataSource run. [stop] and [close] stop the
     * connections, then cancel this scope. [setStatusDown] does not cancel it.
     */
    val bindingScope: CoroutineScope

    suspend fun awaitConnected()
}
