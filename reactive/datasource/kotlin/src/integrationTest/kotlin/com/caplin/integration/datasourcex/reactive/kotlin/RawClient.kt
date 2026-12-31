package com.caplin.integration.datasourcex.reactive.kotlin

import com.caplin.integration.kotest.LiberatorContainerExtension.ContainerConfig
import com.caplin.keymaster.AuthenticationParameters
import com.caplin.keymaster.KeyMaster
import com.caplin.keymaster.StandardFormatter
import com.caplin.keymaster.permissioning.Permission
import com.caplin.keymaster.permissioning.UserPermissions
import com.caplin.streamlink.BaseSubscriptionListener
import com.caplin.streamlink.ContainerElement
import com.caplin.streamlink.ContainerEvent
import com.caplin.streamlink.ContainerModel
import com.caplin.streamlink.CredentialsProvider
import com.caplin.streamlink.CredentialsReceiver
import com.caplin.streamlink.StreamLinkFactory
import com.caplin.streamlink.Subscription
import com.caplin.streamlink.impl.credentials.CredentialsImpl
import java.util.concurrent.CopyOnWriteArrayList

/** A StreamLink client without the `sl4jx` wrapper, which does not have `select`. */
internal class RawClient(port: Int, config: ContainerConfig, username: String) : AutoCloseable {
    private val token =
        KeyMaster(config.keymasterConfiguration)
            .generateToken(
                AuthenticationParameters(
                    username,
                    UserPermissions()
                        .apply { addPermission(Permission(".*", true, true, false)) }
                        .toPermissionString(),
                    emptyMap(),
                ),
                StandardFormatter(),
            )
            .lines()
            .single { it.startsWith("token=") }
            .removePrefix("token=")

    private val streamLink =
        StreamLinkFactory.create(
            StreamLinkFactory.createConfiguration().apply {
                setLiberatorUrlProvider { "rttp://${config.container.host}:$port" }
            },
            object : CredentialsProvider {
                override fun onCredentialsRequired(receiver: CredentialsReceiver) {
                    receiver.provideCredentials(CredentialsImpl(username, token))
                }

                override fun cancel() = Unit
            },
        )

    init {
        streamLink.connect()
    }

    suspend fun select(
        subject: String,
        where: String,
        orderBy: String,
        block: suspend (rows: () -> List<String>) -> Unit,
    ) {
        val rows = CopyOnWriteArrayList<String>()
        val listener =
            object : BaseSubscriptionListener() {
                override fun onContainerUpdate(subscription: Subscription, event: ContainerEvent) {
                    event.updateModel(
                        object : ContainerModel {
                            override fun clear() = rows.clear()

                            override fun insert(index: Int, element: ContainerElement) =
                                rows.add(index, element.subject)

                            override fun remove(index: Int, element: ContainerElement) {
                                val _ = rows.removeAt(index)
                            }

                            override fun move(from: Int, to: Int, element: ContainerElement) {
                                rows.add(to, rows.removeAt(from))
                            }
                        },
                    )
                }
            }
        val parameters =
            streamLink.createContainerSubscriptionParameters().select(where, orderBy, null)
        val subscription = streamLink.subscribe(subject, listener, parameters)
        try {
            block { rows.toList() }
        } finally {
            subscription.unsubscribe()
        }
    }

    override fun close() = streamLink.disconnect()
}
