package gh.codespace.ssh.network

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Lightweight in-process HTTP CONNECT loopback proxy.
 *
 * Go binaries (including GitHub CLI `gh`) on unrooted Android cannot read `/etc/resolv.conf`
 * and fail native DNS resolution (`127.0.0.1:53: connection refused`). Setting
 * `HTTPS_PROXY=http://127.0.0.1:<port>` causes `gh` to delegate both HTTPS and `wss://`
 * TCP connections to this proxy, which resolves hostnames via Android's `netd` DNS stack.
 */
class LocalConnectProxy {

    private var serverSocket: ServerSocket? = null
    private var acceptThread: Thread? = null
    private val running = AtomicBoolean(false)

    @Volatile
    var port: Int = 0
        private set

    fun ensureStarted(): Int {
        if (running.get() && port > 0 && serverSocket?.isClosed == false) {
            return port
        }
        synchronized(this) {
            if (running.get() && port > 0 && serverSocket?.isClosed == false) {
                return port
            }
            val server = ServerSocket(0, 64, InetAddress.getByName("127.0.0.1"))
            serverSocket = server
            port = server.localPort
            running.set(true)

            acceptThread = Thread {
                while (running.get() && !server.isClosed) {
                    try {
                        val client = server.accept()
                        Thread {
                            handleClient(client)
                        }.apply {
                            name = "ProxyClient-${client.port}"
                            isDaemon = true
                            start()
                        }
                    } catch (_: IOException) {
                        if (!running.get()) break
                    }
                }
            }.apply {
                name = "LocalConnectProxyAccept"
                isDaemon = true
                start()
            }
            return port
        }
    }

    fun stop() {
        running.set(false)
        port = 0
        runCatching { serverSocket?.close() }
        serverSocket = null
    }

    fun restart(): Int {
        synchronized(this) {
            stop()
            return ensureStarted()
        }
    }

    private fun handleClient(client: Socket) {
        var upstream: Socket? = null
        try {
            client.soTimeout = 30_000
            client.tcpNoDelay = true
            val clientIn = client.getInputStream()
            val clientOut = client.getOutputStream()

            val headerBytes = readHttpHeader(clientIn) ?: return
            val headerText = headerBytes.toString(Charsets.ISO_8859_1)
            val lines = headerText.split("\r\n")
            val requestLine = lines.firstOrNull().orEmpty().trim()
            val parts = requestLine.split(" ")
            if (parts.size < 2) {
                writeError(clientOut, "400 Bad Request")
                return
            }

            val method = parts[0].uppercase()
            val target = parts[1]

            if (method == "CONNECT") {
                val (host, targetPort) = parseHostPort(target, 443)
                if (host.isBlank() || targetPort !in 1..65535) {
                    writeError(clientOut, "400 Bad Request")
                    return
                }
                val targetSocket = connectWithFailover(host, targetPort, timeoutMs = 15_000)
                upstream = targetSocket

                client.soTimeout = 0
                clientOut.write("HTTP/1.1 200 Connection Established\r\nProxy-Agent: CodespaceProxy/1.0\r\n\r\n".toByteArray(Charsets.US_ASCII))
                clientOut.flush()

                relayBidirectional(client, targetSocket)
            } else {
                // Fallback for plain HTTP URLs
                val uri = java.net.URI(target)
                val host = uri.host ?: return writeError(clientOut, "400 Bad Request")
                val targetPort = if (uri.port > 0) uri.port else 80
                val targetSocket = connectWithFailover(host, targetPort, timeoutMs = 15_000)
                upstream = targetSocket

                val path = buildString {
                    append(uri.rawPath?.ifEmpty { "/" } ?: "/")
                    if (!uri.rawQuery.isNullOrEmpty()) {
                        append("?").append(uri.rawQuery)
                    }
                }
                val rebuilt = buildString {
                    append(method).append(" ").append(path).append(" HTTP/1.1\r\n")
                    for (i in 1 until lines.size) {
                        val line = lines[i]
                        if (line.isBlank()) continue
                        if (line.startsWith("Proxy-Connection:", ignoreCase = true)) continue
                        append(line).append("\r\n")
                    }
                    append("Connection: close\r\n\r\n")
                }
                val upOut = targetSocket.getOutputStream()
                upOut.write(rebuilt.toByteArray(Charsets.ISO_8859_1))
                upOut.flush()

                client.soTimeout = 0
                relayBidirectional(client, targetSocket)
            }
        } catch (_: Exception) {
            runCatching {
                writeError(client.getOutputStream(), "502 Bad Gateway")
            }
        } finally {
            runCatching { upstream?.close() }
            runCatching { client.close() }
        }
    }

    private fun connectWithFailover(host: String, port: Int, timeoutMs: Int = 10_000): Socket {
        val addresses = InetAddress.getAllByName(host)
            .sortedBy { if (it is java.net.Inet4Address) 0 else 1 }
        var lastEx: Exception? = null
        for (addr in addresses) {
            val sock = Socket()
            try {
                sock.tcpNoDelay = true
                sock.keepAlive = true
                sock.connect(InetSocketAddress(addr, port), timeoutMs)
                return sock
            } catch (e: Exception) {
                runCatching { sock.close() }
                lastEx = e
            }
        }
        throw lastEx ?: IOException("Unable to connect to $host:$port")
    }

    private fun readHttpHeader(input: InputStream): ByteArray? {
        val out = ByteArrayOutputStream(512)
        var state = 0
        while (out.size() < 16_384) {
            val b = input.read()
            if (b == -1) return null
            out.write(b)
            state = when (state) {
                0 -> if (b == '\r'.code) 1 else 0
                1 -> if (b == '\n'.code) 2 else if (b == '\r'.code) 1 else 0
                2 -> if (b == '\r'.code) 3 else 0
                3 -> if (b == '\n'.code) return out.toByteArray() else if (b == '\r'.code) 1 else 0
                else -> 0
            }
        }
        return null
    }

    private fun parseHostPort(target: String, defaultPort: Int): Pair<String, Int> {
        return if (target.startsWith("[")) {
            val endBracket = target.indexOf(']')
            if (endBracket == -1) return "" to -1
            val host = target.substring(1, endBracket)
            val portPart = target.substring(endBracket + 1).removePrefix(":")
            host to (portPart.toIntOrNull() ?: defaultPort)
        } else {
            val colon = target.lastIndexOf(':')
            if (colon > 0) {
                val host = target.substring(0, colon)
                val port = target.substring(colon + 1).toIntOrNull() ?: defaultPort
                host to port
            } else {
                target to defaultPort
            }
        }
    }

    private fun writeError(out: OutputStream, status: String) {
        runCatching {
            out.write("HTTP/1.1 $status\r\nConnection: close\r\n\r\n".toByteArray(Charsets.US_ASCII))
            out.flush()
        }
    }

    private fun relayBidirectional(a: Socket, b: Socket) {
        val t1 = Thread {
            pipe(a.getInputStream(), b.getOutputStream())
            runCatching { b.shutdownOutput() }
        }.apply {
            name = "ProxyPipe-Up"
            isDaemon = true
            start()
        }
        pipe(b.getInputStream(), a.getOutputStream())
        runCatching { a.shutdownOutput() }
        runCatching { t1.join(5_000) }
    }

    private fun pipe(input: InputStream, output: OutputStream) {
        val buf = ByteArray(16_384)
        try {
            while (true) {
                val read = input.read(buf)
                if (read == -1) break
                output.write(buf, 0, read)
                output.flush()
            }
        } catch (_: IOException) {
        }
    }
}
