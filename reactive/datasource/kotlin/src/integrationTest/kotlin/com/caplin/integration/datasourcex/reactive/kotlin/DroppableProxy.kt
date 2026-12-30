package com.caplin.integration.datasourcex.reactive.kotlin

import java.io.IOException
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/** A TCP proxy to [host] and [port] that can close its connections, and refuse new ones. */
class DroppableProxy(private val host: String, private val port: Int) : AutoCloseable {
    private val server = ServerSocket(0)
    private val sockets = CopyOnWriteArrayList<Socket>()

    @Volatile private var isUp = true

    val localPort: Int = server.localPort

    init {
        val _ =
            thread(isDaemon = true) {
                while (!server.isClosed) {
                    val client =
                        try {
                            server.accept()
                        } catch (_: IOException) {
                            break
                        }
                    if (isUp) connect(client) else client.close()
                }
            }
    }

    fun drop() {
        isUp = false
        sockets.forEach { it.close() }
        sockets.clear()
    }

    fun restore() {
        isUp = true
    }

    override fun close() {
        server.close()
        drop()
    }

    private fun connect(client: Socket) {
        val upstream = Socket(host, port)
        sockets += listOf(client, upstream)
        copy(client, upstream)
        copy(upstream, client)
    }

    private fun copy(from: Socket, to: Socket) {
        val _ =
            thread(isDaemon = true) {
                try {
                    val _ = from.inputStream.transferTo(to.outputStream)
                } catch (_: IOException) {
                    // The proxy or a peer closed the connection.
                } finally {
                    from.close()
                    to.close()
                }
            }
    }
}
