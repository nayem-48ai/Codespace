package gh.codespace.ssh.bootstrap

import android.util.Base64
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.security.SecureRandom

data class GeneratedOpenSshKeyPair(
    val privateKeyOpenSshPem: String,
    val publicKeyOpenSshLine: String
)

/**
 * Generates an OpenSSH `openssh-key-v1` Ed25519 keypair purely via BouncyCastle lightweight APIs.
 *
 * Avoids `com.jcraft.jsch.KeyPairEdDSA.writePrivateKey()` which throws
 * `UnsupportedOperationException` (with null message) on JSch 0.2.21, and avoids JDK 15+
 * `java.security.interfaces.EdECKey` classes unavailable on Android.
 */
object OpenSshEd25519KeyGenerator {

    private const val KEY_TYPE = "ssh-ed25519"
    private const val OPENSSH_MAGIC = "openssh-key-v1\u0000"

    fun generate(comment: String = "codespace@android"): GeneratedOpenSshKeyPair {
        val random = SecureRandom()
        val privParams = Ed25519PrivateKeyParameters(random)
        val seed32 = privParams.encoded
        val pub32 = privParams.generatePublicKey().encoded

        val pubBlob = ByteArrayOutputStream().apply {
            val out = DataOutputStream(this)
            writeSshString(out, KEY_TYPE.toByteArray(Charsets.US_ASCII))
            writeSshString(out, pub32)
        }.toByteArray()

        val pubBase64 = encodeBase64NoWrap(pubBlob)
        val publicKeyLine = "$KEY_TYPE $pubBase64 $comment"

        val checkInt = random.nextInt()
        val privSectionRaw = ByteArrayOutputStream().apply {
            val out = DataOutputStream(this)
            out.writeInt(checkInt)
            out.writeInt(checkInt)
            writeSshString(out, KEY_TYPE.toByteArray(Charsets.US_ASCII))
            writeSshString(out, pub32)
            val combined64 = ByteArray(64)
            System.arraycopy(seed32, 0, combined64, 0, 32)
            System.arraycopy(pub32, 0, combined64, 32, 32)
            writeSshString(out, combined64)
            writeSshString(out, comment.toByteArray(Charsets.UTF_8))

            var pad = 1
            while (size() % 8 != 0) {
                out.write(pad++)
            }
        }.toByteArray()

        val fullPacket = ByteArrayOutputStream().apply {
            val out = DataOutputStream(this)
            out.write(OPENSSH_MAGIC.toByteArray(Charsets.US_ASCII))
            writeSshString(out, "none".toByteArray(Charsets.US_ASCII)) // ciphername
            writeSshString(out, "none".toByteArray(Charsets.US_ASCII)) // kdfname
            writeSshString(out, ByteArray(0))                        // kdfoptions
            out.writeInt(1)                                          // key count
            writeSshString(out, pubBlob)                             // public key blob
            writeSshString(out, privSectionRaw)                      // private key block
        }.toByteArray()

        val pem = buildString {
            append("-----BEGIN OPENSSH PRIVATE KEY-----\n")
            val b64 = encodeBase64NoWrap(fullPacket)
            var idx = 0
            while (idx < b64.length) {
                val end = (idx + 70).coerceAtMost(b64.length)
                append(b64, idx, end).append('\n')
                idx = end
            }
            append("-----END OPENSSH PRIVATE KEY-----\n")
        }

        return GeneratedOpenSshKeyPair(
            privateKeyOpenSshPem = pem,
            publicKeyOpenSshLine = publicKeyLine
        )
    }

    fun extractPublicKeyBlob(openSshPublicKeyLine: String): ByteArray? {
        val parts = openSshPublicKeyLine.trim().split(Regex("\\s+"))
        if (parts.size < 2) return null
        return runCatching {
            java.util.Base64.getDecoder().decode(parts[1])
        }.getOrNull()
    }

    private fun writeSshString(out: DataOutputStream, bytes: ByteArray) {
        out.writeInt(bytes.size)
        out.write(bytes)
    }

    private fun encodeBase64NoWrap(bytes: ByteArray): String {
        // java.util.Base64 works on both JVM unit tests and Android API 26+ (minSdk = 26)
        return runCatching {
            java.util.Base64.getEncoder().encodeToString(bytes)
        }.getOrElse {
            Base64.encodeToString(bytes, Base64.NO_WRAP)
        }
    }
}
