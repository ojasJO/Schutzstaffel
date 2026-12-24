package dev.cameramatch.transport

import dev.cameramatch.protocol.ClientEnvelope
import dev.cameramatch.protocol.ServerEnvelope
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.security.KeyStore
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.ArrayDeque
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.Semaphore
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager

object RoomTls {
    fun serverFromPkcs12(stream: InputStream, password: CharArray): SSLContext {
        val keys = KeyStore.getInstance("PKCS12")
        stream.use { keys.load(it, password) }
        return server(keys, password)
    }

    fun server(keys: KeyStore, password: CharArray): SSLContext {
        val manager = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
        manager.init(keys, password)
        return SSLContext.getInstance("TLS").apply { init(manager.keyManagers, null, null) }
    }

    fun fingerprint(certificate: X509Certificate): String = sha256(certificate).joinToString("") { "%02x".format(it) }

    fun forPinnedLanHost(pin: String): SSLContext {
        require(pin.matches(Regex("[0-9a-fA-F]{64}"))) { "Invalid host certificate fingerprint" }
        val expected = ByteArray(32) { pin.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
        val trust = object : X509TrustManager {
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()

            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                throw CertificateException("Client certificates are not used for LAN rooms")
            }

            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                val leaf = chain?.singleOrNull() ?: throw CertificateException("Expected one room certificate")
                leaf.checkValidity()
                if (!MessageDigest.isEqual(expected, sha256(leaf))) throw CertificateException("Room certificate fingerprint mismatch")
            }
        }
        return SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), null) }
    }

    private fun sha256(certificate: X509Certificate) = MessageDigest.getInstance("SHA-256").digest(certificate.encoded)
}

interface RoomLink : AutoCloseable {
    fun send(message: ClientEnvelope): Boolean
}

class LocalRoomLink(
    hub: RoomHub,
    onMessage: (ServerEnvelope) -> Unit,
) : RoomLink {
    private val input = ArrayBlockingQueue<ClientEnvelope>(96)
    private val closed = AtomicBoolean()
    private val peer = hub.open(onMessage)
    private val worker = Thread({
        try {
            while (!closed.get()) peer.receive(input.take())
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        } finally {
            peer.close()
        }
    }, "camera-local-room-client").apply { isDaemon = true; start() }

    fun invitation(hub: RoomHub): RoomHub.LanRoom? = hub.invitation(peer)
    override fun send(message: ClientEnvelope): Boolean {
        if (closed.get()) return false
        if (input.offer(message)) return true
        close()
        return false
    }

    override fun close() {
        if (closed.compareAndSet(false, true)) worker.interrupt()
    }
}

/** A bounded, ordered output queue. A newer snapshot supersedes an older queued snapshot. */
private class ServerOutput {
    private val monitor = Object()
    private val items = ArrayDeque<ServerEnvelope>()
    private var closed = false

    fun offer(message: ServerEnvelope): Boolean = synchronized(monitor) {
        if (closed) return false
        if (message.hasSnapshot()) items.removeIf { it.hasSnapshot() }
        if (items.size >= 96) return false
        items.addLast(message)
        monitor.notify()
        true
    }

    fun take(): ServerEnvelope? = synchronized(monitor) {
        while (!closed && items.isEmpty()) monitor.wait()
        items.pollFirst()
    }

    fun close() = synchronized(monitor) {
        closed = true
        items.clear()
        monitor.notifyAll()
    }
}

class TlsRoomListener(
    private val hub: RoomHub,
    tls: SSLContext,
    address: InetSocketAddress,
    maximumPeers: Int = 64,
) : AutoCloseable {
    private val closed = AtomicBoolean()
    private val permits = Semaphore(maximumPeers.also { require(it in 1..4096) })
    private val executor = Executors.newCachedThreadPool { runnable ->
        Thread(runnable, "camera-room-tls").apply { isDaemon = true }
    }
    private val sockets = ConcurrentHashMap.newKeySet<SSLSocket>()
    private val server = (tls.serverSocketFactory.createServerSocket() as SSLServerSocket).apply {
        enabledProtocols = supportedProtocols.filter { it == "TLSv1.3" || it == "TLSv1.2" }.toTypedArray()
        bind(address, 32)
    }
    val localPort: Int get() = server.localPort
    val connectedPeers: Int get() = sockets.size

    init {
        executor.execute {
            while (!closed.get()) {
                try {
                    val socket = server.accept() as SSLSocket
                    if (closed.get() || !permits.tryAcquire()) {
                        runCatching { socket.close() }
                        continue
                    }
                    sockets.add(socket)
                    try {
                        executor.execute { serve(socket) }
                    } catch (_: RejectedExecutionException) {
                        sockets.remove(socket)
                        permits.release()
                        runCatching { socket.close() }
                    }
                } catch (_: java.io.IOException) {
                    if (!closed.get()) close()
                }
            }
        }
    }

    private fun serve(socket: SSLSocket) {
        val output = ServerOutput()
        val peer = hub.open(
            send = { if (!output.offer(it)) runCatching { socket.close() } },
            end = { output.close(); runCatching { socket.close() } },
        )
        try {
            socket.tcpNoDelay = true
            socket.soTimeout = 6_000
            socket.startHandshake()
            executor.execute {
                try {
                    val stream = socket.getOutputStream()
                    while (true) {
                        val message = output.take() ?: break
                        FrameCodec.write(stream, message.toByteArray())
                        stream.flush()
                    }
                } catch (_: java.io.IOException) {
                    runCatching { socket.close() }
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                }
            }
            val stream = socket.getInputStream()
            while (!closed.get()) {
                val next = FrameCodec.read(stream) ?: break
                peer.receive(ClientEnvelope.parseFrom(next))
            }
        } catch (_: Exception) {
            // No client input, invitation, or token is logged.
        } finally {
            peer.close()
            sockets.remove(socket)
            permits.release()
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        runCatching { server.close() }
        sockets.forEach { runCatching { it.close() } }
        executor.shutdownNow()
    }
}

class TlsRoomLink private constructor(
    private val socket: SSLSocket,
    private val onMessage: (ServerEnvelope) -> Unit,
    private val onLost: () -> Unit,
) : RoomLink {
    private val closed = AtomicBoolean()
    private val outgoing = ArrayBlockingQueue<ClientEnvelope>(96)
    private val workers = Executors.newFixedThreadPool(2) { runnable ->
        Thread(runnable, "camera-match-client-tls").apply { isDaemon = true }
    }

    init {
        workers.execute {
            try {
                val input = socket.getInputStream()
                while (!closed.get()) {
                    val frame = FrameCodec.read(input) ?: break
                    onMessage(ServerEnvelope.parseFrom(frame))
                }
            } catch (_: Exception) {
                // A closed connection transitions through the same reconnect path.
            } finally {
                fail()
            }
        }
        workers.execute {
            try {
                val output = socket.getOutputStream()
                while (!closed.get()) {
                    FrameCodec.write(output, outgoing.take().toByteArray())
                    output.flush()
                }
            } catch (_: Exception) {
                fail()
            }
        }
    }

    override fun send(message: ClientEnvelope): Boolean {
        if (closed.get()) return false
        if (outgoing.offer(message)) return true
        fail()
        return false
    }

    private fun fail() {
        if (release()) onLost()
    }

    override fun close() { release() }

    private fun release(): Boolean {
        if (!closed.compareAndSet(false, true)) return false
        runCatching { socket.close() }
        workers.shutdownNow()
        return true
    }

    companion object {
        /** The caller opens the raw socket on the chosen network before performing a handshake. */
        fun connect(
            raw: Socket,
            host: String,
            tls: SSLContext = SSLContext.getDefault(),
            verifyHostname: Boolean = true,
            onMessage: (ServerEnvelope) -> Unit,
            onLost: () -> Unit,
        ): TlsRoomLink {
            try {
                val socket = tls.socketFactory.createSocket(raw, host, raw.port, true) as SSLSocket
                socket.tcpNoDelay = true
                socket.soTimeout = 6_000
                socket.enabledProtocols = socket.supportedProtocols.filter { it == "TLSv1.3" || it == "TLSv1.2" }.toTypedArray()
                if (verifyHostname) socket.sslParameters = socket.sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
                socket.startHandshake()
                return TlsRoomLink(socket, onMessage, onLost)
            } catch (failure: Exception) {
                runCatching { raw.close() }
                throw failure
            }
        }
    }
}
