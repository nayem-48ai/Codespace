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

class InternalTunnelManager(
    private val bootstrapManager: BootstrapManager
) {
    private val proxyServer = LocalConnectProxy()

    fun ensureProxyPort(): Int = proxyServer.ensureStarted()

    fun shutdownProxy() {
        proxyServer.stop()
    }

    suspend fun resolveRemoteUser(
        codespaceName: String,
        token: String,
        timeoutMs: Long = 7_000L
    ): String = withContext(Dispatchers.IO) {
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
                return@withContext "codespace"
            }
            runCatching { readerThread.join(400) }
            val regex = Regex("""^\s*User\s+(\S+)""", RegexOption.MULTILINE)
            regex.find(output.toString())?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotBlank() } ?: "codespace"
        } catch (_: Exception) {
            runCatching { proc?.destroyForcibly() }
            "codespace"
        }
    }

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
