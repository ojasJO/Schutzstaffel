package dev.cameramatch.lan

import dev.cameramatch.transport.RoomTls
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.asn1.x509.BasicConstraints
import org.bouncycastle.asn1.x509.ExtendedKeyUsage
import org.bouncycastle.asn1.x509.Extension
import org.bouncycastle.asn1.x509.KeyPurposeId
import org.bouncycastle.asn1.x509.KeyUsage
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.SecureRandom
import java.security.spec.ECGenParameterSpec
import java.util.Date
import javax.net.ssl.SSLContext

/** Ephemeral server identity for one LAN room. The certificate pin is verified through an invitation. */
class LanIdentity private constructor(val context: SSLContext, val fingerprint: String) {
    companion object {
        fun create(): LanIdentity {
            val random = SecureRandom()
            val keys = KeyPairGenerator.getInstance("EC").apply {
                initialize(ECGenParameterSpec("secp256r1"), random)
            }.generateKeyPair()
            val now = System.currentTimeMillis()
            val name = X500Name("CN=Camera Multiplayer LAN")
            val certificateBuilder = JcaX509v3CertificateBuilder(
                name,
                BigInteger(159, random).setBit(158),
                Date(now - 10 * 60_000L),
                Date(now + 2 * 60 * 60_000L),
                name,
                keys.public,
            )
            certificateBuilder.addExtension(Extension.basicConstraints, true, BasicConstraints(false))
            certificateBuilder.addExtension(Extension.keyUsage, true, KeyUsage(KeyUsage.digitalSignature))
            certificateBuilder.addExtension(Extension.extendedKeyUsage, false, ExtendedKeyUsage(KeyPurposeId.id_kp_serverAuth))
            val signer = JcaContentSignerBuilder("SHA256withECDSA").build(keys.private)
            val certificate = JcaX509CertificateConverter().getCertificate(certificateBuilder.build(signer))
            val password = CharArray(32) { ('a'.code + random.nextInt(26)).toChar() }
            return try {
                val store = KeyStore.getInstance("PKCS12").apply {
                    load(null, password)
                    setKeyEntry("lan-room", keys.private, password, arrayOf(certificate))
                }
                LanIdentity(RoomTls.server(store, password), RoomTls.fingerprint(certificate))
            } finally {
                password.fill('\u0000')
            }
        }
    }
}
