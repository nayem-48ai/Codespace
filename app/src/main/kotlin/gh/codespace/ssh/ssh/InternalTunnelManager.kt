package gh.codespace.ssh.ssh

import com.jcraft.jsch.Proxy
import com.jcraft.jsch.SocketFactory
import gh.codespace.ssh.bootstrap.BootstrapManager
import gh.codespace.ssh.network.LocalConnectProxy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.io.OutputStream
import java.net.Socket
import java.util.Collections
import java.util.concurrent.TimeUnit

class GhStdioJschProxy(
    private val ghBinaryPath: String,
    private val codespaceName: String,
    private val environment: Map<String, String>,
    private val onStderrLine: (String) -> Unit = {}
) : Proxy {

    @Volatile
    private var process: Process? = null
    private val stderrTail = Collections.synchronizedList(mutableListOf<String>())

    override fun connect(socketFactory: SocketFactory?, host: String?, port: Int, timeout: Int) {
        val pb = ProcessBuilder(
            ghBinaryPath,
            "codespace",
            "ssh",
            "-c",
            codespaceName,
            "--stdio"
        )
        val envMap = pb.environment()
        envMap.putAll(environment)
        envMap.remove("SSH_AUTH_SOCK")
        envMap["GH_HOST"] = "github.com"
        val proc = pb.start()
        process = proc

        Thread {
            runCatching {
                proc.errorStream.bufferedReader(Charsets.UTF_8).use { reader ->
                    while (true) {
                        val line = reader.readLine() ?: break
                        synchronized(stderrTail) {
                            if (stderrTail.size >= 40) stderrTail.removeAt(0)
                            stderrTail.add(line)
                        }
                        onStderrLine(line)
                    }
                }
            }
        }.apply {
            name = "GhStdioErr-$codespaceName"
            isDaemon = true
            start()
        }

        // Brief check so immediate startup failures surface clearly instead of opaque EOF
        Thread.sleep(100)
        if (!proc.isAlive) {
            val code = runCatching { proc.exitValue() }.getOrDefault(-1)
            val err = recentStderr()
            throw IllegalStateException(
                if (err.isNotBlank()) "gh tunnel exited ($code): $err"
                else "gh codespace ssh --stdio exited immediately with code $code"
            )
        }
    }

    override fun getInputStream(): InputStream? = process?.inputStream

    override fun getOutputStream(): OutputStream? = process?.outputStream

    override fun getSocket(): Socket? = null

    fun isAlive(): Boolean = process?.isAlive == true

    fun exitCodeOrNull(): Int? {
        val proc = process ?: return null
        return if (proc.isAlive) null else runCatching { proc.exitValue() }.getOrNull()
    }

    override fun close() {
        val proc = process ?: return
        process = null
        runCatching { proc.outputStream?.close() }
        runCatching { proc.inputStream?.close() }
        runCatching { proc.errorStream?.close() }
        runCatching { proc.destroy() }
        runCatching {
            if (!proc.waitFor(250, TimeUnit.MILLISECONDS) && proc.isAlive) {
                proc.destroyForcibly()
            }
        }
    }

    fun recentStderr(): String = synchronized(stderrTail) {
        stderrTail.takeLast(5).joinToString(" | ")
    }
}

data class SshConfigResolution(
    val user: String,
    val isExplicitUser: Boolean,
    val identityFile: String?,
    val rawOutput: String,
    val errorMessage: String? = null
)

class InternalTunnelManager(
    private val bootstrapManager: BootstrapManager
) {
    private val proxyServer = LocalConnectProxy()

    fun ensureProxyPort(): Int = proxyServer.ensureStarted()

    fun restartProxy(): Int = proxyServer.restart()

    fun shutdownProxy() {
        proxyServer.stop()
    }

    suspend fun resolveSshConfig(
        codespaceName: String,
        token: String,
        timeoutMs: Long = 10_000L
    ): SshConfigResolution = withContext(Dispatchers.IO) {
        val proxyPort = ensureProxyPort()
        val env = bootstrapManager.buildGhEnvironment(token, proxyPort)
        var proc: Process? = null
        try {
            val pb = ProcessBuilder(
                bootstrapManager.ghBinary.absolutePath,
                "codespace",
                "ssh",
                "-c",
                codespaceName,
                "--config"
            )
            pb.environment().putAll(env)
            pb.environment().remove("SSH_AUTH_SOCK")
            pb.environment()["GH_HOST"] = "github.com"
            pb.redirectErrorStream(true)
            proc = pb.start()

            val activeProc = proc
            val output = StringBuilder()
            val readerThread = Thread {
                runCatching {
                    activeProc.inputStream.bufferedReader(Charsets.UTF_8).use { r ->
                        val buf = CharArray(1024)
                        while (true) {
                            val n = r.read(buf)
                            if (n <= 0) break
                            if (output.length < 16_384) {
                                output.append(buf, 0, n)
                            }
                        }
                    }
                }
            }.apply {
                name = "GhConfigReader-$codespaceName"
                isDaemon = true
                start()
            }

            val finished = activeProc.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
            if (!finished) {
                runCatching { activeProc.destroyForcibly() }
                runCatching { activeProc.inputStream?.close() }
                return@withContext SshConfigResolution(
                    user = "codespace",
                    isExplicitUser = false,
                    identityFile = null,
                    rawOutput = output.toString().trim(),
                    errorMessage = "gh codespace ssh --config timed out after ${timeoutMs / 1000L}s"
                )
            }
            runCatching { readerThread.join(400) }
            val text = output.toString()
            val userRegex = Regex("""^\s*User\s+(\S+)""", RegexOption.MULTILINE)
            val idRegex = Regex("""^\s*IdentityFile\s+(.+)$""", RegexOption.MULTILINE)
            val parsedUser = userRegex.find(text)?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotBlank() }
            val parsedIdentity = idRegex.find(text)?.groupValues?.getOrNull(1)?.trim()?.removeSurrounding("\"")?.takeIf { it.isNotBlank() }
            val exitCode = runCatching { activeProc.exitValue() }.getOrDefault(-1)
            SshConfigResolution(
                user = parsedUser ?: "codespace",
                isExplicitUser = parsedUser != null,
                identityFile = parsedIdentity,
                rawOutput = text.trim(),
                errorMessage = if (exitCode != 0 && parsedUser == null) "gh --config exit $exitCode: ${text.trim().take(200)}" else null
            )
        } catch (e: Exception) {
            runCatching { proc?.destroyForcibly() }
            SshConfigResolution(
                user = "codespace",
                isExplicitUser = false,
                identityFile = null,
                rawOutput = "",
                errorMessage = e.message ?: "gh --config failed"
            )
        }
    }

    suspend fun resolveRemoteUser(
        codespaceName: String,
        token: String,
        timeoutMs: Long = 10_000L
    ): String = resolveSshConfig(codespaceName, token, timeoutMs).user

    suspend fun authorizePublicKeysViaGhExec(
        codespaceName: String,
        token: String,
        publicKeys: List<String>,
        timeoutMs: Long = 15_000L
    ): GhExecResult = withContext(Dispatchers.IO) {
        val cleanKeys = publicKeys.map { it.trim() }.filter { it.isNotBlank() }.distinct()
        if (cleanKeys.isEmpty()) {
            return@withContext GhExecResult(
                success = false,
                exitCode = -1,
                output = "",
                errorMessage = "No public keys to authorize"
            )
        }
        val proxyPort = ensureProxyPort()
        val env = bootstrapManager.buildGhEnvironment(token, proxyPort)
        val appendStatements = cleanKeys.joinToString(" && ") { key ->
            val q = shellQuote(key)
            "(grep -Fqx $q ~/.ssh/authorized_keys 2>/dev/null || printf '%s\\n' $q >> ~/.ssh/authorized_keys)"
        }
        val remoteCmd = "chmod go-w \"\$HOME\" 2>/dev/null || true && mkdir -p ~/.ssh && chmod 700 ~/.ssh && touch ~/.ssh/authorized_keys && $appendStatements && chmod 600 ~/.ssh/authorized_keys"
        var proc: Process? = null
        try {
            val pb = ProcessBuilder(
                bootstrapManager.ghBinary.absolutePath,
                "codespace",
                "ssh",
                "-c",
                codespaceName,
                "--",
                remoteCmd
            )
            pb.environment().putAll(env)
            pb.environment().remove("SSH_AUTH_SOCK")
            pb.environment()["GH_HOST"] = "github.com"
            pb.redirectErrorStream(true)
            proc = pb.start()

            val activeProc = proc
            val output = StringBuilder()
            val readerThread = Thread {
                runCatching {
                    activeProc.inputStream.bufferedReader(Charsets.UTF_8).use { r ->
                        val buf = CharArray(1024)
                        while (true) {
                            val n = r.read(buf)
                            if (n <= 0) break
                            if (output.length < 8_192) {
                                output.append(buf, 0, n)
                            }
                        }
                    }
                }
            }.apply {
                name = "GhAuthKeyExec-$codespaceName"
                isDaemon = true
                start()
            }

            val finished = activeProc.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
            if (!finished) {
                runCatching { activeProc.destroyForcibly() }
                runCatching { activeProc.inputStream?.close() }
                return@withContext GhExecResult(
                    success = false,
                    exitCode = -1,
                    output = output.toString().trim(),
                    errorMessage = "gh codespace ssh key authorization timed out after ${timeoutMs / 1000L}s"
                )
            }
            runCatching { readerThread.join(400) }
            val text = output.toString().trim()
            val exitCode = runCatching { activeProc.exitValue() }.getOrDefault(-1)
            GhExecResult(
                success = exitCode == 0,
                exitCode = exitCode,
                output = text,
                errorMessage = if (exitCode == 0) null else text.ifBlank { "gh codespace ssh exited with code $exitCode" }
            )
        } catch (e: Exception) {
            runCatching { proc?.destroyForcibly() }
            GhExecResult(
                success = false,
                exitCode = -1,
                output = "",
                errorMessage = e.message ?: "gh codespace ssh exec failed"
            )
        }
    }

    private fun shellQuote(arg: String): String = "'" + arg.replace("'", "'\"'\"'") + "'"

    fun createStdioProxy(
        codespaceName: String,
        token: String,
        onStderrLine: (String) -> Unit = {}
    ): GhStdioJschProxy {
        val proxyPort = ensureProxyPort()
        val env = bootstrapManager.buildGhEnvironment(token, proxyPort)
        return GhStdioJschProxy(
            ghBinaryPath = bootstrapManager.ghBinary.absolutePath,
            codespaceName = codespaceName,
            environment = env,
            onStderrLine = onStderrLine
        )
    }
}

data class GhExecResult(
    val success: Boolean,
    val exitCode: Int,
    val output: String,
    val errorMessage: String? = null
)
