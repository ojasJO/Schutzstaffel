package dev.cameramatch.lan

import java.net.URI
import java.net.URISyntaxException

/** A pin and opaque credential obtained from the host over a trusted channel. */
class LanInvitation(
    val host: String,
    val port: Int,
    val roomId: String,
    val token: String,
    val certificatePin: String,
    val expiresAtEpochSeconds: Long,
) {
    init {
        require(validHost(host) && port in 1..65535)
        require(roomId.matches(ROOM) && token.matches(TOKEN))
        require(certificatePin.matches(PIN) && expiresAtEpochSeconds > 0)
    }

    fun encode(): String = URI(
        "cameramatch", null, host, port, "/join",
        "v=1&room=$roomId&token=$token&pin=${certificatePin.lowercase()}&exp=$expiresAtEpochSeconds", null,
    ).toASCIIString()

    // Avoid revealing credentials when diagnostic code prints a containing object.
    override fun toString(): String = "LanInvitation(roomId=$roomId)"

    companion object {
        private val ROOM = Regex("[A-Za-z0-9_-]{1,128}")
        private val TOKEN = Regex("[A-Za-z0-9_-]{1,256}")
        private val PIN = Regex("[A-Fa-f0-9]{64}")
        private val V4 = Regex("[0-9]{1,3}(\\.[0-9]{1,3}){3}")
        private val V6 = Regex("[A-Fa-f0-9:.]{2,45}")
        private val KEYS = setOf("v", "room", "token", "pin", "exp")

        fun parse(text: String): LanInvitation? {
            if (text.length > 1024) return null
            return try {
                val uri = URI(text.trim())
                if (uri.scheme != "cameramatch" || uri.path != "/join" || uri.rawUserInfo != null ||
                    uri.rawFragment != null
                ) return null
                val parts = uri.rawQuery?.split('&') ?: return null
                if (parts.size != KEYS.size) return null
                val fields = parts.associate { item -> item.substringBefore('=') to item.substringAfter('=', "") }
                if (fields.keys != KEYS || fields["v"] != "1") return null
                LanInvitation(
                    uri.host?.removeSurrounding("[", "]") ?: return null,
                    uri.port, fields.getValue("room"), fields.getValue("token"), fields.getValue("pin").lowercase(),
                    fields.getValue("exp").toLongOrNull() ?: return null,
                )
            } catch (_: URISyntaxException) {
                null
            } catch (_: IllegalArgumentException) {
                null
            }
        }

        private fun validHost(host: String): Boolean =
            if (':' in host) {
                V6.matches(host) && runCatching { URI("http://[$host]").host != null }.getOrDefault(false)
            } else {
                V4.matches(host) && host.split('.').all { it.toInt() in 0..255 }
            }
    }
}
