package gh.codespace.ssh.ssh

import com.jcraft.jsch.Proxy
import com.jcraft.jsch.SocketFactory
import gh.codespace.ssh.bootstrap.BootstrapManager
import gh.codespace.ssh.network.LocalConnectProxy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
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
    val hostname: String? = null,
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

    suspend fun checkProxyHealthy(): Pair<Int, Boolean> = withContext(Dispatchers.IO) {
        val port = ensureProxyPort()
        if (port <= 0) return@withContext 0 to false
        val reachable = runCatching {
            Socket().use { sock ->
                sock.connect(InetSocketAddress("127.0.0.1", port), 1500)
                true
            }
        }.getOrDefault(false)
        if (!reachable) {
            val restarted = restartProxy()
            val retryOk = runCatching {
                Socket().use { sock ->
                    sock.connect(InetSocketAddress("127.0.0.1", restarted), 1500)
                    true
                }
            }.getOrDefault(false)
            restarted to retryOk
        } else {
            port to true
        }
    }

    suspend fun resolveSshConfig(
        codespaceName: String,
        token: String,
        timeoutMs: Long = 6_000L
    ): SshConfigResolution = withContext(Dispatchers.IO) {
        val res = runGhCommand(
            args = listOf("codespace", "ssh", "-c", codespaceName, "--config"),
            token = token,
            timeoutMs = timeoutMs
        )
        val text = res.output
        val userRegex = Regex("""^\s*User\s+(\S+)""", RegexOption.MULTILINE)
        val hostRegex = Regex("""^\s*HostName\s+(\S+)""", setOf(RegexOption.MULTILINE, RegexOption.IGNORE_CASE))
        val idRegex = Regex("""^\s*IdentityFile\s+(.+)$""", RegexOption.MULTILINE)
        val parsedUser = userRegex.find(text)?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotBlank() }
        val parsedHost = hostRegex.find(text)?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotBlank() }
        val parsedIdentity = idRegex.find(text)?.groupValues?.getOrNull(1)?.trim()?.removeSurrounding("\"")?.takeIf { it.isNotBlank() }
        SshConfigResolution(
            user = parsedUser ?: "codespace",
            isExplicitUser = parsedUser != null,
            hostname = parsedHost,
            identityFile = parsedIdentity,
            rawOutput = text.trim(),
            errorMessage = if (!res.success && parsedUser == null) res.errorMessage else null
        )
    }

    suspend fun resolveRemoteUser(
        codespaceName: String,
        token: String,
        timeoutMs: Long = 10_000L
    ): String = resolveSshConfig(codespaceName, token, timeoutMs).user

    suspend fun runGhCommand(
        args: List<String>,
        token: String,
        timeoutMs: Long = 12_000L
    ): GhExecResult = withContext(Dispatchers.IO) {
        val proxyPort = ensureProxyPort()
        val env = bootstrapManager.buildGhEnvironment(token, proxyPort)
        var proc: Process? = null
        try {
            val cmd = listOf(bootstrapManager.ghBinary.absolutePath) + args
            val pb = ProcessBuilder(cmd)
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
                name = "GhCmd-${args.take(2).joinToString("_")}"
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
                    errorMessage = "gh ${args.take(2).joinToString(" ")} timed out after ${timeoutMs / 1000L}s",
                    proxyPort = proxyPort
                )
            }
            runCatching { readerThread.join(400) }
            val text = output.toString().trim()
            val exitCode = runCatching { activeProc.exitValue() }.getOrDefault(-1)
            GhExecResult(
                success = exitCode == 0,
                exitCode = exitCode,
                output = text,
                errorMessage = if (exitCode == 0) null else text.ifBlank { "gh exited with code $exitCode" },
                proxyPort = proxyPort
            )
        } catch (e: Exception) {
            runCatching { proc?.destroyForcibly() }
            GhExecResult(
                success = false,
                exitCode = -1,
                output = "",
                errorMessage = e.message ?: "gh execution failed",
                proxyPort = proxyPort
            )
        }
    }

    suspend fun authorizePublicKeysViaGhExec(
        codespaceName: String,
        token: String,
        publicKeys: List<String>,
        timeoutMs: Long = 20_000L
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
        val appendStatements = cleanKeys.joinToString(" ; ") { key ->
            val q = shellQuote(key)
            "(grep -Fqx $q \"\$AUTH\" 2>/dev/null || printf '%s\\n' $q >> \"\$AUTH\")"
        }
        val remoteCmd = "for h in \"\$HOME\" /home/codespace /home/vscode /home/node /root; do [ -d \"\$h\" ] && [ -w \"\$h\" ] || continue; chmod go-w \"\$h\" 2>/dev/null || true; mkdir -p \"\$h/.ssh\" 2>/dev/null || continue; chmod 700 \"\$h/.ssh\" 2>/dev/null || true; AUTH=\"\$h/.ssh/authorized_keys\"; touch \"\$AUTH\" 2>/dev/null || continue; $appendStatements; chmod 600 \"\$AUTH\" 2>/dev/null || true; done; if ! pgrep -x sshd >/dev/null 2>&1; then (mkdir -p /var/run/sshd 2>/dev/null || sudo -n mkdir -p /var/run/sshd 2>/dev/null || true); (ls /etc/ssh/ssh_host_*_key >/dev/null 2>&1 || ssh-keygen -A 2>/dev/null || sudo -n ssh-keygen -A 2>/dev/null || true); (/usr/sbin/sshd 2>/dev/null || sudo -n /usr/sbin/sshd 2>/dev/null || service ssh start 2>/dev/null || sudo -n service ssh start 2>/dev/null || true); fi"
        runGhCommand(
            args = listOf("codespace", "ssh", "-c", codespaceName, "--", remoteCmd),
            token = token,
            timeoutMs = timeoutMs
        )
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
    val errorMessage: String? = null,
    val proxyPort: Int = 0
)
