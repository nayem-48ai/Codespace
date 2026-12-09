package gh.codespace.ssh.bootstrap

import android.content.Context
import android.os.Build
import android.system.Os
import com.jcraft.jsch.JSch
import com.jcraft.jsch.KeyPair
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyStore
import java.security.MessageDigest
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.Base64
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream

data class BootstrapProgress(
    val progress: Float,
    val stepTitle: String,
    val detail: String,
    val ghVersion: String = ""
)

class BootstrapManager(context: Context) {

    private val appContext = context.applicationContext
    private val filesDir = appContext.filesDir

    val usrDir = File(filesDir, "usr")
    val usrBinDir = File(usrDir, "bin")
    val tlsDir = File(usrDir, "etc/tls")
    val homeDir = File(filesDir, "home")
    val sshDir = File(homeDir, ".ssh")
    val ghConfigDir = File(homeDir, ".config/gh")
    val tmpDir = File(filesDir, "tmp")

    val ghBinary = File(usrBinDir, "gh")
    val certPemFile = File(tlsDir, "cert.pem")
    val privateKeyFile = File(sshDir, "id_ed25519")
    val publicKeyFile = File(sshDir, "id_ed25519.pub")
    val ghAutoPrivateKeyFile = File(sshDir, "codespaces.auto")
    val ghAutoPublicKeyFile = File(sshDir, "codespaces.auto.pub")
    val ghHostsFile = File(ghConfigDir, "hosts.yml")

    fun isReady(): Boolean {
        return ghBinary.exists() && ghBinary.canExecute() && ghBinary.length() > 1_000_000L &&
            certPemFile.exists() && certPemFile.length() > 1_000L &&
            hasValidPrivateKey(privateKeyFile) &&
            publicKeyFile.exists() && publicKeyFile.length() > 32L &&
            hasValidPrivateKey(ghAutoPrivateKeyFile) &&
            ghAutoPublicKeyFile.exists() &&
            ghAutoPublicKeyFile.length() > 32L
    }

    suspend fun isEnvironmentHealthy(): Boolean = withContext(Dispatchers.IO) {
        isReady() && checkGhVersionQuick().isSuccess
    }

    fun checkGhVersionQuick(timeoutMs: Long = 4_000L): Result<String> = runCatching {
        check(ghBinary.exists() && ghBinary.canExecute()) { "gh binary missing or not executable" }
        val pb = ProcessBuilder(ghBinary.absolutePath, "--version")
        pb.environment().putAll(buildGhEnvironment("", 0))
        pb.redirectErrorStream(true)
        val proc = pb.start()
        val output = StringBuilder()
        val readerThread = Thread {
            runCatching {
                proc.inputStream.bufferedReader(Charsets.UTF_8).use { r ->
                    output.append(r.readText())
                }
            }
        }.apply {
            isDaemon = true
            start()
        }
        val finished = proc.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
        if (!finished) {
            runCatching { proc.destroyForcibly() }
            error("gh --version timed out after ${timeoutMs / 1000L}s")
        }
        runCatching { readerThread.join(300) }
        val out = output.toString().trim()
        val exit = proc.exitValue()
        check(exit == 0 && out.contains("gh version", ignoreCase = true)) {
            "gh --version failed (exit $exit): $out"
        }
        out.lineSequence().firstOrNull().orEmpty().trim()
    }

    private fun hasValidPrivateKey(file: File): Boolean {
        if (!file.exists() || file.length() < 120L) return false
        return runCatching {
            val text = file.readText(Charsets.UTF_8)
            if (!text.contains("PRIVATE KEY")) return@runCatching false
            val normalized = if (text.endsWith("\n")) text else "$text\n"
            val jsch = JSch()
            val kp = KeyPair.load(jsch, normalized.toByteArray(Charsets.UTF_8), null)
            val ok = kp != null
            kp?.dispose()
            ok
        }.getOrDefault(false)
    }

    fun readPublicKey(): String =
        if (publicKeyFile.exists()) publicKeyFile.readText(Charsets.UTF_8).trim() else ""

    fun readAllPublicKeys(): List<String> {
        val result = linkedSetOf<String>()
        val candidates = mutableListOf<File>()
        if (ghAutoPublicKeyFile.exists()) candidates.add(ghAutoPublicKeyFile)
        if (publicKeyFile.exists()) candidates.add(publicKeyFile)
        sshDir.listFiles()
            ?.filter { it.isFile && it.name.endsWith(".pub") }
            ?.sortedBy { it.name }
            ?.forEach { candidates.add(it) }

        for (pubFile in candidates) {
            val content = runCatching { pubFile.readText(Charsets.UTF_8) }.getOrDefault("")
            content.lineSequence()
                .map { it.trim() }
                .filter {
                    it.startsWith("ssh-ed25519 ") ||
                        it.startsWith("ssh-rsa ") ||
                        it.startsWith("ecdsa-sha2-")
                }
                .forEach { result.add(it) }
        }
        return result.toList()
    }

    fun readPrivateKey(): String =
        if (privateKeyFile.exists()) privateKeyFile.readText(Charsets.UTF_8) else ""

    fun computeKeyFingerprints(): List<Pair<String, String>> {
        val out = mutableListOf<Pair<String, String>>()
        val files = linkedSetOf<File>().apply {
            if (ghAutoPublicKeyFile.exists()) add(ghAutoPublicKeyFile)
            if (publicKeyFile.exists()) add(publicKeyFile)
            sshDir.listFiles()?.filter { it.isFile && it.name.endsWith(".pub") }?.sortedBy { it.name }?.forEach { add(it) }
        }
        for (file in files) {
            if (!file.exists()) continue
            val line = runCatching { file.readText(Charsets.UTF_8).trim() }.getOrDefault("")
            val parts = line.split(Regex("\\s+"))
            if (parts.size < 2) continue
            val fp = runCatching {
                val decoded = Base64.getDecoder().decode(parts[1])
                val digest = MessageDigest.getInstance("SHA-256").digest(decoded)
                "SHA256:" + Base64.getEncoder().withoutPadding().encodeToString(digest)
            }.getOrNull() ?: continue
            out.add(file.name to fp)
        }
        return out
    }

    fun importCustomSshKeyPair(
        privateKeyPem: String,
        publicKeyLine: String? = null,
        passphrase: String = ""
    ): Result<String> = runCatching {
        val trimmedPriv = privateKeyPem.trim()
        require(trimmedPriv.contains("PRIVATE KEY")) {
            "Paste a valid OpenSSH or PEM private key block"
        }
        val normalizedPriv = "$trimmedPriv\n"
        val jsch = JSch()
        val kp = KeyPair.load(jsch, normalizedPriv.toByteArray(Charsets.UTF_8), null)
            ?: error("Unable to parse SSH private key")
        try {
            if (kp.isEncrypted) {
                val passBytes = passphrase.takeIf { it.isNotEmpty() }?.toByteArray(Charsets.UTF_8)
                require(passBytes != null && kp.decrypt(passBytes)) {
                    "Private key is encrypted — provide its passphrase first"
                }
            }
            val resolvedPub = publicKeyLine?.trim()?.takeIf {
                it.startsWith("ssh-ed25519 ") || it.startsWith("ssh-rsa ") || it.startsWith("ecdsa-sha2-")
            } ?: run {
                val baos = ByteArrayOutputStream()
                kp.writePublicKey(baos, "codespace@android")
                baos.toString(Charsets.UTF_8).trim()
            }
            require(resolvedPub.isNotBlank()) { "Could not derive SSH public key from private key" }
            sshDir.mkdirs()
            runCatching { Os.chmod(sshDir.absolutePath, 448) } // 0700
            privateKeyFile.writeText(normalizedPriv, Charsets.UTF_8)
            publicKeyFile.writeText("$resolvedPub\n", Charsets.UTF_8)
            runCatching { Os.chmod(privateKeyFile.absolutePath, 384) } // 0600
            runCatching { Os.chmod(publicKeyFile.absolutePath, 420) }  // 0644
            clearStaleKnownHosts()
            writeDefaultSshConfig()
            resolvedPub
        } finally {
            kp.dispose()
        }
    }

    private fun ensureTrailingNewline(file: File) {
        if (!file.exists()) return
        runCatching {
            val raw = file.readText(Charsets.UTF_8)
            if (raw.isNotEmpty() && !raw.endsWith("\n")) {
                file.writeText("$raw\n", Charsets.UTF_8)
            }
        }
    }

    fun ensureSshKeysHealthy(): Boolean {
        sshDir.mkdirs()
        runCatching { Os.chmod(sshDir.absolutePath, 448) } // 0700
        clearStaleKnownHosts()

        val mainPrivValid = hasValidPrivateKey(privateKeyFile) && publicKeyFile.exists() && publicKeyFile.length() > 32L
        val autoPrivValid = hasValidPrivateKey(ghAutoPrivateKeyFile) && ghAutoPublicKeyFile.exists() && ghAutoPublicKeyFile.length() > 32L

        if (!mainPrivValid && autoPrivValid) {
            // Restore id_ed25519 from valid codespaces.auto if missing
            privateKeyFile.writeText(ghAutoPrivateKeyFile.readText(Charsets.UTF_8), Charsets.UTF_8)
            publicKeyFile.writeText(ghAutoPublicKeyFile.readText(Charsets.UTF_8), Charsets.UTF_8)
        } else if (mainPrivValid && !autoPrivValid) {
            // Seed codespaces.auto once if missing/corrupt, without ever overwriting an existing valid gh codespaces.auto key
            ghAutoPrivateKeyFile.writeText(privateKeyFile.readText(Charsets.UTF_8), Charsets.UTF_8)
            ghAutoPublicKeyFile.writeText(publicKeyFile.readText(Charsets.UTF_8), Charsets.UTF_8)
        } else if (!mainPrivValid && !autoPrivValid) {
            generateEd25519Keypair()
        }

        ensureTrailingNewline(privateKeyFile)
        ensureTrailingNewline(ghAutoPrivateKeyFile)
        ensureTrailingNewline(publicKeyFile)
        ensureTrailingNewline(ghAutoPublicKeyFile)

        runCatching { Os.chmod(privateKeyFile.absolutePath, 384) }       // 0600
        runCatching { Os.chmod(ghAutoPrivateKeyFile.absolutePath, 384) } // 0600
        runCatching { Os.chmod(publicKeyFile.absolutePath, 420) }        // 0644
        runCatching { Os.chmod(ghAutoPublicKeyFile.absolutePath, 420) }  // 0644
        writeDefaultSshConfig()
        return hasValidPrivateKey(privateKeyFile) && hasValidPrivateKey(ghAutoPrivateKeyFile)
    }

    fun clearStaleKnownHosts() {
        runCatching { File(sshDir, "known_hosts").delete() }
        runCatching { File(sshDir, "known_hosts.old").delete() }
    }

    private fun writeDefaultSshConfig() {
        val cfg = File(sshDir, "config")
        val content = buildString {
            appendLine("Host *")
            appendLine("    StrictHostKeyChecking no")
            appendLine("    UserKnownHostsFile /dev/null")
            appendLine("    IdentitiesOnly yes")
            appendLine("    IdentityFile ${ghAutoPrivateKeyFile.absolutePath}")
            appendLine("    IdentityFile ${privateKeyFile.absolutePath}")
        }
        runCatching {
            cfg.writeText(content, Charsets.UTF_8)
            Os.chmod(cfg.absolutePath, 384) // 0600
        }
    }

    fun readIdentityMaterials(preferredIdentityPath: String? = null): List<Pair<String, Pair<String, String>>> {
        val out = mutableListOf<Pair<String, Pair<String, String>>>()
        val seenPriv = HashSet<String>()
        val candidates = mutableListOf<Triple<String, File, File>>()

        val normalizedPref = preferredIdentityPath?.trim()?.takeIf { it.isNotBlank() }
            ?.let { raw ->
                if (raw.startsWith("~/")) File(homeDir, raw.removePrefix("~/")) else File(raw)
            }
        if (normalizedPref != null && normalizedPref.exists()) {
            candidates.add(Triple(normalizedPref.name, normalizedPref, File("${normalizedPref.absolutePath}.pub")))
        }
        candidates.add(Triple("codespaces.auto", ghAutoPrivateKeyFile, ghAutoPublicKeyFile))
        candidates.add(Triple("id_ed25519", privateKeyFile, publicKeyFile))

        sshDir.listFiles()
            ?.filter { file ->
                file.isFile &&
                    !file.name.endsWith(".pub") &&
                    file.name != "config" &&
                    !file.name.startsWith("known_hosts") &&
                    file.name != "codespaces.auto" &&
                    file.name != "id_ed25519"
            }
            ?.sortedBy { it.name }
            ?.forEach { extraPriv ->
                candidates.add(Triple(extraPriv.name, extraPriv, File("${extraPriv.absolutePath}.pub")))
            }

        for ((name, privFile, pubFile) in candidates) {
            if (!privFile.exists()) continue
            val priv = runCatching { privFile.readText(Charsets.UTF_8) }.getOrDefault("")
            if (!priv.contains("PRIVATE KEY")) continue
            if (!seenPriv.add(priv.trim())) continue
            val pub = if (pubFile.exists()) runCatching { pubFile.readText(Charsets.UTF_8).trim() }.getOrDefault("") else ""
            out.add(name to (priv to pub))
        }
        return out
    }

    fun writeGhHostsYml(token: String, username: String) {
        ghConfigDir.mkdirs()
        val safeUser = username.trim().ifBlank { "github" }
        val yaml = buildString {
            appendLine("github.com:")
            appendLine("    user: $safeUser")
            appendLine("    oauth_token: ${token.trim()}")
            appendLine("    git_protocol: https")
        }
        ghHostsFile.writeText(yaml, Charsets.UTF_8)
        runCatching { Os.chmod(ghHostsFile.absolutePath, 384) } // 0600
    }

    fun clearGhHostsYml() {
        runCatching { ghHostsFile.delete() }
    }

    fun buildGhEnvironment(token: String, proxyPort: Int): Map<String, String> {
        val env = linkedMapOf(
            "HOME" to homeDir.absolutePath,
            "XDG_CONFIG_HOME" to File(homeDir, ".config").absolutePath,
            "TMPDIR" to tmpDir.absolutePath,
            "PATH" to "${usrBinDir.absolutePath}:/system/bin:/system/xbin",
            "SSL_CERT_FILE" to certPemFile.absolutePath,
            "GH_PROMPT_DISABLED" to "1",
            "GH_NO_UPDATE_NOTIFIER" to "1",
            "TERM" to "xterm-256color"
        )
        if (token.isNotBlank()) {
            env["GH_TOKEN"] = token.trim()
            env["GITHUB_TOKEN"] = token.trim()
        }
        if (proxyPort > 0) {
            val proxyUrl = "http://127.0.0.1:$proxyPort"
            env["HTTP_PROXY"] = proxyUrl
            env["HTTPS_PROXY"] = proxyUrl
            env["http_proxy"] = proxyUrl
            env["https_proxy"] = proxyUrl
            env["NO_PROXY"] = "127.0.0.1,localhost"
            env["no_proxy"] = "127.0.0.1,localhost"
        }
        return env
    }

    suspend fun ensureBootstrapped(
        forceReinstall: Boolean = false,
        onProgress: (BootstrapProgress) -> Unit
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            onProgress(BootstrapProgress(0.05f, "Preparing directories", "Initializing private workspace..."))
            usrBinDir.mkdirs()
            tlsDir.mkdirs()
            sshDir.mkdirs()
            ghConfigDir.mkdirs()
            tmpDir.mkdirs()
            runCatching { Os.chmod(sshDir.absolutePath, 448) } // 0700

            onProgress(BootstrapProgress(0.15f, "Configuring TLS trust store", "Exporting Android system root certificates..."))
            if (forceReinstall || !certPemFile.exists() || certPemFile.length() < 1_000L) {
                buildCaBundle()
            }

            onProgress(BootstrapProgress(0.28f, "Generating Ed25519 SSH identity", "Creating ~/.ssh/id_ed25519..."))
            if (forceReinstall || !ensureSshKeysHealthy()) {
                generateEd25519Keypair()
                ensureSshKeysHealthy()
            }

            if (forceReinstall || !ghBinary.exists() || !ghBinary.canExecute() || ghBinary.length() < 1_000_000L) {
                installLatestGhBinary(onProgress)
            }

            onProgress(BootstrapProgress(0.95f, "Verifying GitHub CLI binary", "Checking gh --version..."))
            val version = checkGhVersion()
            onProgress(BootstrapProgress(1.0f, "Environment Ready", version, ghVersion = version))
            version
        }
    }

    private fun buildCaBundle() {
        val sb = StringBuilder()
        val certDirs = listOf(
            File("/system/etc/security/cacerts"),
            File("/apex/com.android.conscrypt/cacerts")
        )
        val cf = CertificateFactory.getInstance("X.509")
        var count = 0

        for (dir in certDirs) {
            val files = dir.listFiles() ?: continue
            for (f in files) {
                if (!f.isFile) continue
                runCatching {
                    val raw = f.readBytes()
                    val text = raw.toString(Charsets.UTF_8)
                    val beginIdx = text.indexOf("-----BEGIN CERTIFICATE-----")
                    val endIdx = text.indexOf("-----END CERTIFICATE-----")
                    if (beginIdx >= 0 && endIdx > beginIdx) {
                        sb.append(text.substring(beginIdx, endIdx + "-----END CERTIFICATE-----".length))
                        sb.append('\n')
                        count++
                    } else {
                        val cert = cf.generateCertificate(raw.inputStream()) as? X509Certificate
                        if (cert != null) {
                            appendPemCert(sb, cert)
                            count++
                        }
                    }
                }
            }
        }

        if (count == 0) {
            val ks = KeyStore.getInstance("AndroidCAStore")
            ks.load(null, null)
            val aliases = ks.aliases()
            while (aliases.hasMoreElements()) {
                val alias = aliases.nextElement()
                val cert = ks.getCertificate(alias) as? X509Certificate ?: continue
                appendPemCert(sb, cert)
                count++
            }
        }

        check(count > 0) { "Failed to export system CA certificates" }
        certPemFile.writeText(sb.toString(), Charsets.UTF_8)
    }

    private fun appendPemCert(sb: StringBuilder, cert: X509Certificate) {
        val b64 = Base64.getEncoder().encodeToString(cert.encoded)
        sb.append("-----BEGIN CERTIFICATE-----\n")
        var idx = 0
        while (idx < b64.length) {
            val end = (idx + 64).coerceAtMost(b64.length)
            sb.append(b64, idx, end).append('\n')
            idx = end
        }
        sb.append("-----END CERTIFICATE-----\n")
    }

    private fun generateEd25519Keypair() {
        val generated = OpenSshEd25519KeyGenerator.generate(comment = "codespace@android")

        // Verify JSch can parse the generated OpenSSH keypair cleanly right away
        val jsch = JSch()
        val parsed = KeyPair.load(
            jsch,
            generated.privateKeyOpenSshPem.toByteArray(Charsets.UTF_8),
            null
        )
        check(parsed != null) { "Generated Ed25519 key could not be loaded by JSch" }
        parsed.dispose()

        privateKeyFile.writeText(generated.privateKeyOpenSshPem, Charsets.UTF_8)
        publicKeyFile.writeText(generated.publicKeyOpenSshLine + "\n", Charsets.UTF_8)
        ghAutoPrivateKeyFile.writeText(generated.privateKeyOpenSshPem, Charsets.UTF_8)
        ghAutoPublicKeyFile.writeText(generated.publicKeyOpenSshLine + "\n", Charsets.UTF_8)

        runCatching { Os.chmod(privateKeyFile.absolutePath, 384) }       // 0600
        runCatching { Os.chmod(ghAutoPrivateKeyFile.absolutePath, 384) } // 0600
        runCatching { Os.chmod(publicKeyFile.absolutePath, 420) }        // 0644
        runCatching { Os.chmod(ghAutoPublicKeyFile.absolutePath, 420) }  // 0644
    }

    private fun detectGhArchSuffix(): String {
        for (abi in Build.SUPPORTED_ABIS) {
            when (abi.lowercase()) {
                "arm64-v8a" -> return "linux_arm64"
                "armeabi-v7a", "armeabi" -> return "linux_armv6"
                "x86_64" -> return "linux_amd64"
                "x86" -> return "linux_386"
            }
        }
        return "linux_arm64"
    }

    private fun resolveLatestVersionAndUrl(archSuffix: String): Pair<String, String> {
        // 1. Fast redirect lookup on github.com (immune to api.github.com anonymous rate limits)
        val redirectTag = runCatching {
            val conn = (URL("https://github.com/cli/cli/releases/latest").openConnection() as HttpURLConnection).apply {
                requestMethod = "HEAD"
                connectTimeout = 12_000
                readTimeout = 15_000
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", "Codespace-Android/1.0")
            }
            try {
                val code = conn.responseCode
                val loc = conn.getHeaderField("Location").orEmpty()
                if (code in 300..399 && loc.contains("/tag/v")) {
                    loc.substringAfter("/tag/v").substringBefore("?").trim()
                } else {
                    ""
                }
            } finally {
                conn.disconnect()
            }
        }.getOrDefault("")

        if (redirectTag.isNotBlank()) {
            val name = "gh_${redirectTag}_${archSuffix}.tar.gz"
            return redirectTag to "https://github.com/cli/cli/releases/download/v$redirectTag/$name"
        }

        // 2. Fallback to GitHub Releases JSON API
        val apiResult = runCatching {
            val releaseJson = fetchJson("https://api.github.com/repos/cli/cli/releases/latest")
            val tagName = releaseJson.optString("tag_name", "").removePrefix("v")
            val assets = releaseJson.optJSONArray("assets")
            var downloadUrl = ""
            if (assets != null) {
                for (i in 0 until assets.length()) {
                    val asset = assets.getJSONObject(i)
                    val name = asset.optString("name", "")
                    if (name.endsWith("_${archSuffix}.tar.gz")) {
                        downloadUrl = asset.optString("browser_download_url", "")
                        break
                    }
                }
            }
            if (downloadUrl.isBlank() && tagName.isNotBlank()) {
                downloadUrl = "https://github.com/cli/cli/releases/download/v$tagName/gh_${tagName}_${archSuffix}.tar.gz"
            }
            tagName to downloadUrl
        }.getOrNull()

        if (apiResult != null && apiResult.second.isNotBlank()) {
            return apiResult
        }

        // 3. Verified static fallback release if both metadata checks are throttled
        val fallbackTag = FALLBACK_GH_VERSION
        return fallbackTag to "https://github.com/cli/cli/releases/download/v$fallbackTag/gh_${fallbackTag}_${archSuffix}.tar.gz"
    }

    private fun installLatestGhBinary(onProgress: (BootstrapProgress) -> Unit) {
        val archSuffix = detectGhArchSuffix()
        onProgress(BootstrapProgress(0.36f, "Resolving GitHub CLI ($archSuffix)", "Locating latest cli/cli release..."))

        val (tagName, downloadUrl) = resolveLatestVersionAndUrl(archSuffix)
        val assetName = "gh_${tagName}_${archSuffix}.tar.gz"

        val archiveFile = File(tmpDir, assetName)
        try {
            downloadFileWithProgress(downloadUrl, archiveFile) { downloaded, total ->
                val pct = if (total > 0) (downloaded.toFloat() / total.toFloat()).coerceIn(0f, 1f) else 0.5f
                val mapped = 0.40f + pct * 0.45f
                val mbDown = String.format("%.1f", downloaded / (1024.0 * 1024.0))
                val mbTotal = if (total > 0) String.format("%.1f MB", total / (1024.0 * 1024.0)) else "..."
                onProgress(
                    BootstrapProgress(
                        progress = mapped,
                        stepTitle = "Downloading GitHub CLI ($tagName)",
                        detail = "$mbDown MB / $mbTotal ($archSuffix)"
                    )
                )
            }

            onProgress(BootstrapProgress(0.88f, "Extracting gh binary", "Unpacking bin/gh to private usr/bin..."))
            val tempBin = File(usrBinDir, "gh.tmp")
            val extracted = GZIPInputStream(BufferedInputStream(archiveFile.inputStream(), 32_768)).use { tarIn ->
                extractGhFromTarStream(tarIn, tempBin)
            }
            check(extracted && tempBin.length() > 1_000_000L) { "bin/gh not found inside $assetName" }

            if (ghBinary.exists()) ghBinary.delete()
            check(tempBin.renameTo(ghBinary)) { "Failed to finalize gh binary" }
            Os.chmod(ghBinary.absolutePath, 493) // 0755
            ghBinary.setExecutable(true, false)
        } finally {
            runCatching { archiveFile.delete() }
        }
    }

    private fun fetchJson(urlStr: String): JSONObject {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 15_000
            readTimeout = 20_000
            instanceFollowRedirects = true
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", "Codespace-Android/1.0")
        }
        return try {
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            check(code in 200..299) { "GitHub release check failed (HTTP $code): $body" }
            JSONObject(body)
        } finally {
            conn.disconnect()
        }
    }

    private fun downloadFileWithProgress(
        urlStr: String,
        target: File,
        onProgress: (Long, Long) -> Unit
    ) {
        var currentUrl = urlStr
        var redirects = 0
        var conn: HttpURLConnection? = null
        while (redirects < 6) {
            val c = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 20_000
                readTimeout = 60_000
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", "Codespace-Android/1.0")
            }
            val code = c.responseCode
            if (code in 300..399) {
                val loc = c.getHeaderField("Location")
                c.disconnect()
                check(!loc.isNullOrBlank()) { "Empty redirect while downloading gh" }
                currentUrl = loc
                redirects++
            } else {
                conn = c
                break
            }
        }
        val active = conn ?: error("Too many redirects downloading gh")
        try {
            val code = active.responseCode
            check(code in 200..299) { "Failed to download gh archive (HTTP $code)" }
            val total = active.contentLengthLong
            BufferedInputStream(active.inputStream, 32_768).use { input ->
                FileOutputStream(target).use { output ->
                    val buf = ByteArray(16_384)
                    var downloaded = 0L
                    var lastReport = 0L
                    while (true) {
                        val read = input.read(buf)
                        if (read == -1) break
                        output.write(buf, 0, read)
                        downloaded += read
                        val now = System.currentTimeMillis()
                        if (now - lastReport > 120) {
                            lastReport = now
                            onProgress(downloaded, total)
                        }
                    }
                    onProgress(downloaded, total)
                }
            }
        } finally {
            active.disconnect()
        }
    }

    private fun checkGhVersion(): String {
        val pb = ProcessBuilder(ghBinary.absolutePath, "--version")
        pb.environment().putAll(buildGhEnvironment("", 0))
        pb.redirectErrorStream(true)
        val proc = pb.start()
        val out = proc.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }.trim()
        val exit = proc.waitFor()
        check(exit == 0 && out.contains("gh version", ignoreCase = true)) {
            "gh execution check failed (exit $exit): $out"
        }
        return out.lineSequence().firstOrNull().orEmpty().trim()
    }

    companion object {
        private const val FALLBACK_GH_VERSION = "2.106.1"

        internal fun extractGhFromTarStream(tarIn: InputStream, targetBinary: File): Boolean {
            val header = ByteArray(512)
            while (true) {
                if (!readExact(tarIn, header, 512)) return false
                if (header.all { it == 0.toByte() }) return false

                val rawName = extractAscii(header, 0, 100)
                val prefix = extractAscii(header, 345, 155)
                val fullName = if (prefix.isNotEmpty()) "$prefix/$rawName" else rawName
                val fileSize = parseTarSize(header)
                val typeFlag = header[156].toInt().toChar()

                val isRegular = typeFlag == '0' || typeFlag == '\u0000'
                if (isRegular && (fullName == "gh" || fullName.endsWith("/bin/gh"))) {
                    FileOutputStream(targetBinary).use { out ->
                        var remaining = fileSize
                        val buf = ByteArray(16_384)
                        while (remaining > 0L) {
                            val toRead = minOf(buf.size.toLong(), remaining).toInt()
                            val n = tarIn.read(buf, 0, toRead)
                            check(n > 0) { "Unexpected EOF inside tar archive" }
                            out.write(buf, 0, n)
                            remaining -= n
                        }
                    }
                    return true
                } else {
                    val padded = ((fileSize + 511L) / 512L) * 512L
                    skipExact(tarIn, padded)
                }
            }
        }

        private fun parseTarSize(header: ByteArray): Long {
            val first = header[124].toInt() and 0xFF
            if ((first and 0x80) != 0) {
                var size = 0L
                for (i in 125 until 136) {
                    size = (size shl 8) or (header[i].toLong() and 0xFFL)
                }
                return size
            }
            val sizeStr = extractAscii(header, 124, 12).trim()
            return sizeStr.toLongOrNull(8) ?: 0L
        }

        private fun readExact(input: InputStream, buf: ByteArray, len: Int): Boolean {
            var offset = 0
            while (offset < len) {
                val n = input.read(buf, offset, len - offset)
                if (n == -1) return false
                offset += n
            }
            return true
        }

        private fun skipExact(input: InputStream, bytes: Long) {
            var remaining = bytes
            val scratch = ByteArray(8192)
            while (remaining > 0L) {
                val toRead = minOf(scratch.size.toLong(), remaining).toInt()
                val n = input.read(scratch, 0, toRead)
                if (n <= 0) break
                remaining -= n
            }
        }

        private fun extractAscii(buf: ByteArray, offset: Int, len: Int): String {
            var end = offset
            val limit = (offset + len).coerceAtMost(buf.size)
            while (end < limit && buf[end] != 0.toByte()) {
                end++
            }
            return String(buf, offset, end - offset, Charsets.US_ASCII)
        }
    }
}
