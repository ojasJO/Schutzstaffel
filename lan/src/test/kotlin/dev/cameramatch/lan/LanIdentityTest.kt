package dev.cameramatch.lan

import dev.cameramatch.transport.RoomTls
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException
import java.net.InetAddress
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLSocket

class LanIdentityTest {
    @Test
    fun freshIdentitiesAcceptOnlyTheirOwnPin() {
        val identity = LanIdentity.create()
        val other = LanIdentity.create()
        assertNotEquals(identity.fingerprint, other.fingerprint)
        val loopback = InetAddress.getLoopbackAddress()
        val handshakesCompleted = AtomicInteger()
        val worker = Executors.newSingleThreadExecutor()
        try {
            identity.context.serverSocketFactory.createServerSocket(0, 2, loopback).use { server ->
                server.soTimeout = 5_000
                val accepted = worker.submit {
                    repeat(2) {
                        (server.accept() as SSLSocket).use { peer ->
                            peer.soTimeout = 5_000
                            try {
                                peer.startHandshake()
                                handshakesCompleted.incrementAndGet()
                                peer.outputStream.write(42)
                            } catch (_: IOException) {
                                // A rejected TLS 1.3 peer may close or reset before ServerFinished completes.
                            }
                        }
                    }
                }
                val verified = RoomTls.forPinnedLanHost(identity.fingerprint)
                (verified.socketFactory.createSocket(loopback, server.localPort) as SSLSocket).use { socket ->
                    socket.soTimeout = 5_000
                    socket.startHandshake()
                    assertEquals(42, socket.inputStream.read())
                }
                val unverified = RoomTls.forPinnedLanHost(other.fingerprint)
                (unverified.socketFactory.createSocket(loopback, server.localPort) as SSLSocket).use { socket ->
                    socket.soTimeout = 5_000
                    assertThrows(SSLHandshakeException::class.java) { socket.startHandshake() }
                }
                accepted.get(6, TimeUnit.SECONDS)
                assertEquals(1, handshakesCompleted.get())
            }
        } finally {
            worker.shutdownNow()
        }
    }
}
