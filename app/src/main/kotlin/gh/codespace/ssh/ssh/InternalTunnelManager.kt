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
        pb.environment().putAll(environment)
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
        Thread.sleep(80)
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

    suspend fun resolveRemoteUser(codespaceName: String, token: String): String = withContext(Dispatchers.IO) {
        val proxyPort = ensureProxyPort()
        val env = bootstrapManager.buildGhEnvironment(token, proxyPort)
        runCatching {
            val pb = ProcessBuilder(
                bootstrapManager.ghBinary.absolutePath,
                "codespace",
                "ssh",
                "-c",
                codespaceName,
                "--config"
            )
            pb.environment().putAll(env)
            pb.redirectErrorStream(true)
            val proc = pb.start()
            val out = proc.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            proc.waitFor(25, TimeUnit.SECONDS)
            val regex = Regex("""^\s*User\s+(\S+)""", RegexOption.MULTILINE)
            regex.find(out)?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotBlank() } ?: "codespace"
        }.getOrDefault("codespace")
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
