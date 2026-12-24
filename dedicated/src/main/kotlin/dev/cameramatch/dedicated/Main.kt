package dev.cameramatch.dedicated

import dev.cameramatch.core.Hosting
import dev.cameramatch.transport.RoomHub
import dev.cameramatch.transport.RoomTls
import dev.cameramatch.transport.TlsRoomListener
import java.io.IOException
import java.net.InetSocketAddress
import java.nio.file.Files
import java.nio.file.Path
import java.security.GeneralSecurityException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess

internal data class ServerConfiguration(
    val host: String,
    val port: Int,
    val maximumRooms: Int,
    val maximumPeers: Int,
    val idleRoomMs: Long,
    val resultsRoomMs: Long,
    val keystore: Path,
) {
    companion object {
        fun from(environment: Map<String, String>): ServerConfiguration {
            fun number(name: String, default: Int, range: IntRange): Int {
                val key = "CAMERA_MATCH_$name"
                val value = environment[key] ?: return default
                return value.toIntOrNull()?.takeIf { it in range }
                    ?: throw IllegalArgumentException("$key must be an integer in $range")
            }

            val host = environment["CAMERA_MATCH_BIND"] ?: "127.0.0.1"
            require(host.isNotBlank()) { "CAMERA_MATCH_BIND must specify a listen interface" }
            val keystore = environment["CAMERA_MATCH_KEYSTORE"]?.takeIf(String::isNotBlank)
                ?: throw IllegalArgumentException("CAMERA_MATCH_KEYSTORE must name a PKCS#12 keystore")
            return ServerConfiguration(
                host = host,
                port = number("PORT", 8443, 0..65535),
                maximumRooms = number("MAX_ROOMS", 32, 1..512),
                maximumPeers = number("MAX_PEERS", 64, 1..4096),
                idleRoomMs = number("LOBBY_TTL_SECONDS", 180, 1..86400) * 1000L,
                resultsRoomMs = number("RESULTS_TTL_SECONDS", 60, 1..86400) * 1000L,
                keystore = Path.of(keystore),
            )
        }
    }
}

private fun loadPassword(environment: Map<String, String>): CharArray {
    val file = environment["CAMERA_MATCH_KEYSTORE_PASSWORD_FILE"]
    val inline = environment["CAMERA_MATCH_KEYSTORE_PASSWORD"]
    require((file == null) != (inline == null)) {
        "Specify one of CAMERA_MATCH_KEYSTORE_PASSWORD_FILE or CAMERA_MATCH_KEYSTORE_PASSWORD"
    }
    if (file == null) {
        require(!inline.isNullOrEmpty()) { "Keystore password is empty" }
        return inline.toCharArray()
    }
    val data = Files.newInputStream(Path.of(file)).use { it.readNBytes(8193) }
    return try {
        require(data.size <= 8192) { "Keystore password file exceeds 8192 bytes" }
        val password = data.toString(Charsets.UTF_8).trimEnd('\r', '\n')
        require(password.isNotEmpty()) { "Keystore password is empty" }
        password.toCharArray()
    } finally {
        data.fill(0)
    }
}

internal fun runServer(environment: Map<String, String>) {
    val configuration = ServerConfiguration.from(environment)
    val password = loadPassword(environment)
    val tls = try {
        RoomTls.serverFromPkcs12(Files.newInputStream(configuration.keystore), password)
    } finally {
        password.fill('\u0000')
    }
    val address = InetSocketAddress(configuration.host, configuration.port)
    require(!address.isUnresolved) { "CAMERA_MATCH_BIND does not resolve to a listen interface" }
    RoomHub(
        Hosting.DEDICATED,
        maximumRooms = configuration.maximumRooms,
        idleRoomMs = configuration.idleRoomMs,
        resultsRoomMs = configuration.resultsRoomMs,
    ).use { hub ->
        TlsRoomListener(hub, tls, address, configuration.maximumPeers).use { listener ->
            val stopped = CountDownLatch(1)
            val shutdown = Thread({
                listener.close()
                hub.close()
                stopped.countDown()
            }, "camera-match-shutdown")
            Runtime.getRuntime().addShutdownHook(shutdown)
            try {
                println("Camera Match server listening on TLS port ${listener.localPort}")
                while (!stopped.await(60, TimeUnit.SECONDS)) {
                    val runtime = Runtime.getRuntime()
                    println(
                        "rooms=${hub.activeRooms} peers=${listener.connectedPeers} " +
                            "used_heap_bytes=${runtime.totalMemory() - runtime.freeMemory()}",
                    )
                }
            } finally {
                runCatching { Runtime.getRuntime().removeShutdownHook(shutdown) }
            }
        }
    }
}

fun main() {
    try {
        runServer(System.getenv())
    } catch (error: IllegalArgumentException) {
        System.err.println("Invalid server configuration. Check the CAMERA_MATCH_* settings and TLS files.")
        exitProcess(2)
    } catch (error: GeneralSecurityException) {
        System.err.println("Could not initialize TLS. Check the PKCS#12 keystore and password.")
        exitProcess(2)
    } catch (error: IOException) {
        System.err.println("Could not read the TLS files or bind the configured listen address.")
        exitProcess(2)
    }
}
