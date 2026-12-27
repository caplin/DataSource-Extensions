package com.caplin.integration.streamlinkx

import com.caplin.integration.streamlinkx.StreamLinkConnectionFactory.Companion.convertDerToPem
import com.caplin.keymaster.KeyMasterHashingAlgorithm.SHA256
import com.caplin.keymaster.PEMPKCS8KeyMasterConfiguration
import com.caplin.keymaster.permissioning.Permission
import com.caplin.keymaster.permissioning.UserPermissions
import com.caplin.streamlink.CredentialsProvider
import com.caplin.streamlink.CredentialsReceiver
import com.caplin.streamlink.StreamLink
import com.caplin.streamlink.impl.credentials.CredentialsImpl
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import java.net.URLDecoder
import java.security.KeyPairGenerator

/** What the token that [StreamLinkConnectionFactory.connect] signs grants and carries. */
class StreamLinkConnectionCredentialsTest :
    FunSpec({
        fun tokenOf(connect: StreamLinkConnectionFactory.() -> Unit): String {
            lateinit var credentials: CredentialsProvider
            StreamLinkConnectionFactory.withStreamLink(
                    "rttp://localhost:8080",
                    PEMPKCS8KeyMasterConfiguration(
                        KeyPairGenerator.getInstance("RSA")
                            .generateKeyPair()
                            .private
                            .encoded
                            .convertDerToPem()
                            .byteInputStream(),
                        SHA256,
                        null,
                    ),
                ) { _, provider ->
                    credentials = provider
                    mockk<StreamLink>(relaxed = true)
                }
                .connect()
            val provided = slot<CredentialsImpl>()
            val receiver =
                mockk<CredentialsReceiver> {
                    every { provideCredentials(capture(provided)) } returns Unit
                }
            credentials.onCredentialsRequired(receiver)
            // KeyMaster URL-encodes each part of the token.
            return URLDecoder.decode(provided.captured.password, Charsets.UTF_8)
        }

        fun permissions(pattern: String) =
            UserPermissions().apply { addPermission(Permission(pattern, true, false, false)) }

        test("a username alone is granted every subject") {
            tokenOf { connect("alice") } shouldContain permissionsText(".*", write = true)
        }

        test("given permissions replace the grant of every subject") {
            val token = tokenOf {
                val _ = connect("alice", permissions("^/PRIVATE/CONFIG$"))
            }

            token shouldContain permissions("^/PRIVATE/CONFIG$").toPermissionString()
            token shouldNotContain permissionsText(".*", write = true)
        }

        test("mapping data is signed into the token") {
            val token = tokenOf {
                val _ = connect("alice", permissions(".*"), mapOf("application" to "pro"))
            }

            token shouldContain "application"
            token shouldContain "pro"
        }

        test("an unsafe username is refused with permissions too") {
            shouldThrow<IllegalArgumentException> { tokenOf { connect("a/b", permissions(".*")) } }
        }
    })

private fun permissionsText(pattern: String, write: Boolean) =
    UserPermissions()
        .apply { addPermission(Permission(pattern, true, write, false)) }
        .toPermissionString()
