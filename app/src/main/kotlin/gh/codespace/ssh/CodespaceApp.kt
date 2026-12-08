package gh.codespace.ssh

import android.app.Application
import com.jcraft.jsch.JSch
import org.bouncycastle.jce.provider.BouncyCastleProvider
import java.security.Security

class CodespaceApp : Application() {
    override fun onCreate() {
        super.onCreate()
        configureSecurityProviders()
    }

    private fun configureSecurityProviders() {
        // Append full BouncyCastle after Android's Conscrypt TLS provider so HTTPS stays untouched
        runCatching {
            val existing = Security.getProvider(BouncyCastleProvider.PROVIDER_NAME)
            if (existing != null && existing.javaClass != BouncyCastleProvider::class.java) {
                Security.removeProvider(BouncyCastleProvider.PROVIDER_NAME)
                Security.addProvider(BouncyCastleProvider())
            } else if (existing == null) {
                Security.addProvider(BouncyCastleProvider())
            }
        }
        // Ensure JSch uses BouncyCastle implementations on Android (avoids JDK 15+ EdEC classes)
        JSch.setConfig("keypairgen.eddsa", "com.jcraft.jsch.bc.KeyPairGenEdDSA")
        JSch.setConfig("keypairgen_fromprivate.eddsa", "com.jcraft.jsch.bc.KeyPairGenEdDSA")
        JSch.setConfig("ssh-ed25519", "com.jcraft.jsch.bc.SignatureEd25519")
        JSch.setConfig("ssh-ed448", "com.jcraft.jsch.bc.SignatureEd448")
        JSch.setConfig("xdh", "com.jcraft.jsch.bc.XDH")
    }
}
