package gh.codespace.ssh.bootstrap

import com.jcraft.jsch.JSch
import com.jcraft.jsch.KeyPair
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File

class BootstrapCryptoTest {

    @Test
    fun generatedEd25519KeyLoadsAndSignsInJschWithBcConfig() {
        JSch.setConfig("keypairgen.eddsa", "com.jcraft.jsch.bc.KeyPairGenEdDSA")
        JSch.setConfig("keypairgen_fromprivate.eddsa", "com.jcraft.jsch.bc.KeyPairGenEdDSA")
        JSch.setConfig("ssh-ed25519", "com.jcraft.jsch.bc.SignatureEd25519")
        JSch.setConfig("xdh", "com.jcraft.jsch.bc.XDH")

        val generated = OpenSshEd25519KeyGenerator.generate("codespace@test")
        assertTrue(generated.privateKeyOpenSshPem.contains("BEGIN OPENSSH PRIVATE KEY"))
        assertTrue(generated.publicKeyOpenSshLine.startsWith("ssh-ed25519 "))

        val jsch = JSch()
        val privBytes = generated.privateKeyOpenSshPem.toByteArray(Charsets.UTF_8)
        val pubBlob = OpenSshEd25519KeyGenerator.extractPublicKeyBlob(generated.publicKeyOpenSshLine)
        assertNotNull(pubBlob)

        val kp = KeyPair.load(jsch, privBytes, pubBlob)
        assertNotNull(kp)
        assertEquals("ssh-ed25519", kp.keyTypeString)
        assertArrayEquals(pubBlob, kp.publicKeyBlob)

        val payload = "hello-codespace".toByteArray(Charsets.UTF_8)
        val sig = kp.getSignature(payload)
        assertNotNull(sig)
        assertTrue(sig.isNotEmpty())

        // Verify raw 32-byte Ed25519 public key inside pubBlob verifies the JSch signature
        val pubVerifier = com.jcraft.jsch.bc.SignatureEd25519()
        pubVerifier.init()
        // OpenSSH blob format: uint32 len("ssh-ed25519") + "ssh-ed25519" + uint32 32 + pub32
        val pubKeyRaw = pubBlob!!.copyOfRange(pubBlob.size - 32, pubBlob.size)
        pubVerifier.setPubKey(pubKeyRaw)
        pubVerifier.update(payload)
        assertTrue(pubVerifier.verify(sig))
        kp.dispose()

        // Test dual private + public addIdentity paths used by SshBridgeManager
        val generated2 = OpenSshEd25519KeyGenerator.generate("codespace@android")
        val privBytes2 = generated2.privateKeyOpenSshPem.toByteArray(Charsets.UTF_8)
        val pubLineBytes2 = "${generated2.publicKeyOpenSshLine}\n".toByteArray(Charsets.UTF_8)
        jsch.addIdentity("codespaces.auto", privBytes2, pubLineBytes2, null)
        jsch.addIdentity("id_ed25519", privBytes, pubBlob, null)
        assertEquals(2, jsch.identityNames.size)
    }

    @Test
    fun tarExtractorExtractsBinGhSkippingDirectoriesAndPaxHeaders() {
        val payload = ByteArray(4096) { (it % 251).toByte() }
        val tarStream = ByteArrayOutputStream().apply {
            // PAX header entry
            write(buildTarHeader("pax_global_header", 12, 'g'))
            write("12 comment=x".toByteArray(Charsets.US_ASCII))
            write(ByteArray(512 - 12))
            // Directory entry
            write(buildTarHeader("gh_2.0_linux_arm64/bin/", 0, '5'))
            // Target gh binary entry
            write(buildTarHeader("gh_2.0_linux_arm64/bin/gh", payload.size.toLong(), '0'))
            write(payload)
            val rem = payload.size % 512
            if (rem != 0) write(ByteArray(512 - rem))
            // End-of-archive blocks
            write(ByteArray(1024))
        }.toByteArray()

        val outFile = File.createTempFile("gh_extract_test", ".bin")
        try {
            val found = BootstrapManager.extractGhFromTarStream(ByteArrayInputStream(tarStream), outFile)
            assertTrue(found)
            assertArrayEquals(payload, outFile.readBytes())
        } finally {
            outFile.delete()
        }
    }

    private fun buildTarHeader(name: String, size: Long, typeFlag: Char): ByteArray {
        val h = ByteArray(512)
        val nameBytes = name.toByteArray(Charsets.US_ASCII)
        System.arraycopy(nameBytes, 0, h, 0, nameBytes.size.coerceAtMost(100))
        val sizeOctal = String.format("%011o\u0000", size).toByteArray(Charsets.US_ASCII)
        System.arraycopy(sizeOctal, 0, h, 124, 12)
        h[156] = typeFlag.code.toByte()
        return h
    }
}
