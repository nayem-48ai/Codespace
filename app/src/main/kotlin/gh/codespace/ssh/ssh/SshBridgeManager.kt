package gh.codespace.ssh.ssh

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import com.jcraft.jsch.ChannelExec
import com.jcraft.jsch.ChannelSftp
import com.jcraft.jsch.ChannelShell
import com.jcraft.jsch.HostKey
import com.jcraft.jsch.HostKeyRepository
import com.jcraft.jsch.JSch
import com.jcraft.jsch.Session
import com.jcraft.jsch.SftpATTRS
import com.jcraft.jsch.SftpProgressMonitor
import com.jcraft.jsch.UserInfo
import gh.codespace.ssh.data.RemoteEntry
import gh.codespace.ssh.data.SshProfile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.util.Collections
import java.util.Properties
import java.util.Vector
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.coroutineContext

data class SshIdentityMaterial(
    val name: String,
    val privateKeyPem: String,
    val publicKeyLine: String = "",
    val passphrase: String = ""
)

data class ShellCloseInfo(
    val exitCode: Int,
    val reason: String?,
    val sessionStillConnected: Boolean
)

class SshBridgeManager {

    @Volatile
    private var session: Session? = null

    @Volatile
    private var activeStdioProxy: GhStdioJschProxy? = null

    @Volatile
    private var shellChannel: ChannelShell? = null

    @Volatile
    private var shellOut: OutputStream? = null

    @Volatile
    private var activeIntentionalClose: AtomicBoolean? = null

    @Volatile
    private var lastKeepAliveFailure: String? = null

    private var lastPtyCols = -1
    private var lastPtyRows = -1
    private var lastPtyWidthPx = -1
    private var lastPtyHeightPx = -1

    private val ptyWriteLock = Any()
    private val ptyExecutor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "CodespacePtyIo").apply { isDaemon = true }
    }

    val isConnected: Boolean
        get() = session?.isConnected == true

    val isShellActive: Boolean
        get() = shellChannel?.isConnected == true

    suspend fun connect(profile: SshProfile): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            disconnectSync()
            val jsch = createConfiguredJsch()
            if (profile.privateKeyPem.isNotBlank()) {
                val keyBytes = profile.privateKeyPem.toByteArray(Charsets.UTF_8)
                val passBytes = if (profile.passphrase.isNotEmpty()) {
                    profile.passphrase.toByteArray(Charsets.UTF_8)
                } else {
                    null
                }
                jsch.addIdentity(
                    profile.keyDisplayName.ifBlank { "id_ed25519" },
                    keyBytes,
                    null,
                    passBytes
                )
            }

            val newSession = jsch.getSession(profile.username.trim(), profile.host.trim(), profile.port)
            if (profile.password.isNotEmpty()) {
                newSession.setPassword(profile.password)
            }
            newSession.userInfo = createPassphraseUserInfo(profile.passphrase)
            configureSessionKeepAlive(newSession)
            newSession.connect(20_000)
            newSession.timeout = 0
            session = newSession
            lastKeepAliveFailure = null
            startKeepAliveLoop(newSession, null)
            "${profile.username}@${profile.host}:${profile.port}"
        }
    }

    private fun createConfiguredJsch(): JSch {
        JSch.setConfig("keypairgen.eddsa", "com.jcraft.jsch.bc.KeyPairGenEdDSA")
        JSch.setConfig("keypairgen_fromprivate.eddsa", "com.jcraft.jsch.bc.KeyPairGenEdDSA")
        JSch.setConfig("ssh-ed25519", "com.jcraft.jsch.bc.SignatureEd25519")
        JSch.setConfig("ssh-ed448", "com.jcraft.jsch.bc.SignatureEd448")
        JSch.setConfig("xdh", "com.jcraft.jsch.bc.XDH")
        val jsch = JSch()
        // Never use stale on-disk known_hosts entries for ephemeral Codespace relays
        jsch.hostKeyRepository = object : HostKeyRepository {
            override fun check(host: String?, key: ByteArray?): Int = HostKeyRepository.OK
            override fun add(hostkey: HostKey?, ui: UserInfo?) {}
            override fun remove(host: String?, type: String?) {}
            override fun remove(host: String?, type: String?, key: ByteArray?) {}
            override fun getKnownHostsRepositoryID(): String = "ephemeral-codespace-memory"
            override fun getHostKey(): Array<HostKey> = emptyArray()
            override fun getHostKey(host: String?, type: String?): Array<HostKey> = emptyArray()
        }
        return jsch
    }

    private fun configureSessionKeepAlive(newSession: Session) {
        val config = Properties().apply {
            put("StrictHostKeyChecking", "no")
            put("PreferredAuthentications", "publickey,keyboard-interactive,password")
            put(
                "PubkeyAcceptedAlgorithms",
                "ssh-ed25519,ecdsa-sha2-nistp256,ecdsa-sha2-nistp384,ecdsa-sha2-nistp521,rsa-sha2-512,rsa-sha2-256,ssh-rsa"
            )
            put(
                "PubkeyAcceptedKeyTypes",
                "ssh-ed25519,ecdsa-sha2-nistp256,ecdsa-sha2-nistp384,ecdsa-sha2-nistp521,rsa-sha2-512,rsa-sha2-256,ssh-rsa"
            )
            put("MaxAuthTries", "6")
            put("TCPKeepAlive", "yes")
            put("compression.s2c", "none")
            put("compression.c2s", "none")
        }
        newSession.setConfig(config)
        newSession.setServerAliveInterval(15_000)
        newSession.setServerAliveCountMax(6)
    }

    private fun createPassphraseUserInfo(passphrase: String): UserInfo = object : UserInfo {
        override fun getPassphrase(): String? = passphrase.takeIf { it.isNotEmpty() }
        override fun getPassword(): String? = null
        override fun promptPassword(message: String?): Boolean = false
        override fun promptPassphrase(message: String?): Boolean = passphrase.isNotEmpty()
        override fun promptYesNo(message: String?): Boolean = true
        override fun showMessage(message: String?) {}
    }

    private fun startKeepAliveLoop(targetSession: Session, stdioProxy: GhStdioJschProxy?) {
        Thread {
            var consecutiveFailures = 0
            while (session === targetSession && targetSession.isConnected) {
                try {
                    Thread.sleep(15_000)
                } catch (_: InterruptedException) {
                    break
                }
                if (session !== targetSession || !targetSession.isConnected) break
                if (stdioProxy != null && !stdioProxy.isAlive()) {
                    val exit = stdioProxy.exitCodeOrNull()
                    val err = stdioProxy.recentStderr()
                    lastKeepAliveFailure = "gh tunnel stopped (code ${exit ?: -1})${if (err.isNotBlank()) ": $err" else ""}"
                    break
                }
                try {
                    targetSession.sendKeepAliveMsg()
                    consecutiveFailures = 0
                } catch (e: Exception) {
                    consecutiveFailures++
                    lastKeepAliveFailure = e.message ?: e.javaClass.simpleName
                    if (consecutiveFailures >= 3) {
                        break
                    }
                }
            }
        }.apply {
            name = "CodespaceSshKeepAlive"
            isDaemon = true
            start()
        }
    }

    suspend fun connectViaGhStdio(
        username: String,
        codespaceName: String,
        privateKeyPem: String,
        stdioProxy: GhStdioJschProxy,
        identities: List<SshIdentityMaterial> = emptyList(),
        passphrase: String = "",
        timeoutMs: Long = 35_000L,
        onStage: (String) -> Unit = {}
    ): Result<String> = withContext(Dispatchers.IO) {
        val parentJob = coroutineContext[Job]
        runCatching {
            disconnectSync()
            val jsch = createConfiguredJsch()
            val authLogTail = Collections.synchronizedList(mutableListOf<String>())
            jsch.instanceLogger = object : com.jcraft.jsch.Logger {
                override fun isEnabled(level: Int): Boolean = level >= com.jcraft.jsch.Logger.INFO
                override fun log(level: Int, message: String?) {
                    val m = message?.trim().orEmpty()
                    if (m.isEmpty()) return
                    if (m.contains("auth", ignoreCase = true) ||
                        m.contains("key", ignoreCase = true) ||
                        m.contains("disconnect", ignoreCase = true) ||
                        level >= com.jcraft.jsch.Logger.WARN
                    ) {
                        synchronized(authLogTail) {
                            if (authLogTail.size >= 16) authLogTail.removeAt(0)
                            authLogTail.add(m)
                        }
                    }
                }
            }

            val toLoad = if (identities.isNotEmpty()) {
                identities
            } else if (privateKeyPem.isNotBlank()) {
                listOf(SshIdentityMaterial("codespaces.auto", privateKeyPem, passphrase = passphrase))
            } else {
                emptyList()
            }

            var effectivePassphrase = passphrase
            val loadedNames = mutableListOf<String>()
            for (id in toLoad) {
                if (id.privateKeyPem.isBlank()) continue
                val idPass = id.passphrase.ifEmpty { passphrase }
                if (effectivePassphrase.isEmpty() && idPass.isNotEmpty()) {
                    effectivePassphrase = idPass
                }
                val privBytes = id.privateKeyPem.toByteArray(Charsets.UTF_8)
                val pubBytes = id.publicKeyLine.trim().takeIf { it.isNotBlank() }
                    ?.let { "$it\n".toByteArray(Charsets.UTF_8) }
                val passBytes = idPass.takeIf { it.isNotEmpty() }?.toByteArray(Charsets.UTF_8)

                val loaded = runCatching {
                    jsch.addIdentity(id.name, privBytes, pubBytes, passBytes)
                }.isSuccess || (passBytes != null && runCatching {
                    jsch.addIdentity(id.name, privBytes, pubBytes, null)
                }.isSuccess) || runCatching {
                    jsch.addIdentity(id.name, privBytes, null, passBytes)
                }.isSuccess || (passBytes != null && runCatching {
                    jsch.addIdentity(id.name, privBytes, null, null)
                }.isSuccess)

                if (loaded) {
                    loadedNames.add(id.name)
                }
            }
            if (loadedNames.isNotEmpty()) {
                synchronized(authLogTail) {
                    authLogTail.add("identities=${loadedNames.joinToString(",")}")
                }
            }

            val resolvedUser = username.trim().ifBlank { "codespace" }
            val newSession = jsch.getSession(resolvedUser, codespaceName, 22)
            newSession.setProxy(stdioProxy)
            newSession.userInfo = createPassphraseUserInfo(effectivePassphrase)
            configureSessionKeepAlive(newSession)

            onStage("Tunneling port...")
            val completed = AtomicBoolean(false)
            val timedOut = AtomicBoolean(false)

            val cancelHandle = parentJob?.invokeOnCompletion { cause ->
                if (cause != null && !completed.get()) {
                    stdioProxy.close()
                    runCatching { newSession.disconnect() }
                }
            }

            val watchdog = Thread {
                try {
                    Thread.sleep(timeoutMs)
                } catch (_: InterruptedException) {
                    return@Thread
                }
                if (!completed.get()) {
                    timedOut.set(true)
                    stdioProxy.close()
                    runCatching { newSession.disconnect() }
                }
            }.apply {
                name = "SshConnectWatchdog-$codespaceName"
                isDaemon = true
                start()
            }

            val authStageHint = Thread {
                try {
                    Thread.sleep(1_200L)
                } catch (_: InterruptedException) {
                    return@Thread
                }
                if (!completed.get() && stdioProxy.isAlive()) {
                    onStage("SSH auth ($resolvedUser)...")
                }
            }.apply {
                name = "SshStageHint-$codespaceName"
                isDaemon = true
                start()
            }

            try {
                newSession.connect(timeoutMs.toInt())
                completed.set(true)
                watchdog.interrupt()
                authStageHint.interrupt()
                // Clear connect socket/read timeout after handshake so idle PTY sessions never hit timeout
                newSession.timeout = 0
            } catch (e: Exception) {
                completed.set(true)
                watchdog.interrupt()
                authStageHint.interrupt()
                stdioProxy.close()
                runCatching { newSession.disconnect() }
                val stderr = stdioProxy.recentStderr()
                val exit = stdioProxy.exitCodeOrNull()
                val authInfo = synchronized(authLogTail) {
                    authLogTail.takeLast(4).joinToString(" | ")
                }
                val detail = buildString {
                    if (timedOut.get()) {
                        append("SSH tunnel handshake timed out after ${timeoutMs / 1000L}s")
                    } else {
                        append(e.message ?: "Tunnel handshake failed")
                    }
                    if (exit != null) append(" [gh exit $exit]")
                    if (stderr.isNotBlank()) append(" ($stderr)")
                    if (authInfo.isNotBlank()) append(" [ssh: $authInfo]")
                }
                throw IllegalStateException(detail, e)
            } finally {
                cancelHandle?.dispose()
            }

            activeStdioProxy = stdioProxy
            session = newSession
            lastKeepAliveFailure = null
            startKeepAliveLoop(newSession, stdioProxy)
            "${newSession.userName}@$codespaceName"
        }
    }

    suspend fun startPtyShell(
        cols: Int,
        rows: Int,
        widthPx: Int = 0,
        heightPx: Int = 0,
        onBytesReceived: (ByteArray, Int) -> Unit,
        onClosed: (ShellCloseInfo) -> Unit
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val parentJob = coroutineContext[Job]
        runCatching {
            closeShellSync()
            val activeSession = requireSession()
            val safeCols = cols.coerceIn(20, 260)
            val safeRows = rows.coerceIn(8, 140)
            val safeW = widthPx.coerceAtLeast(0)
            val safeH = heightPx.coerceAtLeast(0)

            val channel = activeSession.openChannel("shell") as ChannelShell
            channel.setPty(true)
            channel.setPtyType("xterm-256color", safeCols, safeRows, safeW, safeH)
            channel.setEnv("TERM", "xterm-256color")
            channel.setEnv("COLORTERM", "truecolor")

            val input: InputStream = channel.inputStream
            val errInput: InputStream? = runCatching { channel.extInputStream }.getOrNull()
            val output: OutputStream = channel.outputStream

            val shellOpened = AtomicBoolean(false)
            val cancelHandle = parentJob?.invokeOnCompletion { cause ->
                if (cause != null && !shellOpened.get()) {
                    runCatching { channel.disconnect() }
                }
            }
            val watchdog = Thread {
                try {
                    Thread.sleep(15_000L)
                } catch (_: InterruptedException) {
                    return@Thread
                }
                if (!shellOpened.get()) {
                    runCatching { channel.disconnect() }
                }
            }.apply {
                name = "CodespacePtyConnectWatchdog"
                isDaemon = true
                start()
            }
            try {
                channel.connect(12_000)
                shellOpened.set(true)
            } finally {
                shellOpened.set(true)
                watchdog.interrupt()
                cancelHandle?.dispose()
            }

            val intentionalClose = AtomicBoolean(false)
            synchronized(ptyWriteLock) {
                activeIntentionalClose = intentionalClose
                shellChannel = channel
                shellOut = output
                lastPtyCols = safeCols
                lastPtyRows = safeRows
                lastPtyWidthPx = safeW
                lastPtyHeightPx = safeH
            }

            val stderrBuf = StringBuilder()
            if (errInput != null) {
                Thread {
                    val errBytes = ByteArray(2048)
                    runCatching {
                        while (true) {
                            val n = errInput.read(errBytes)
                            if (n <= 0) break
                            val text = String(errBytes, 0, n, Charsets.UTF_8)
                            synchronized(stderrBuf) {
                                if (stderrBuf.length < 1024) {
                                    stderrBuf.append(text)
                                }
                            }
                        }
                    }
                }.apply {
                    name = "CodespacePtyStderr"
                    isDaemon = true
                    start()
                }
            }

            Thread {
                val buf = ByteArray(16_384)
                var streamError: Throwable? = null
                try {
                    while (true) {
                        val read = input.read(buf)
                        if (read == -1) break
                        if (read > 0) {
                            onBytesReceived(buf.copyOf(read), read)
                        }
                    }
                } catch (e: Throwable) {
                    streamError = e
                } finally {
                    if (!intentionalClose.get()) {
                        // Allow JSch up to ~400ms to process the SSH exit-status packet after EOF
                        var waitMs = 0
                        while (!channel.isClosed && activeSession.isConnected && waitMs < 400) {
                            runCatching { Thread.sleep(20) }
                            waitMs += 20
                        }

                        val rawCode = runCatching { channel.exitStatus }.getOrDefault(-1)
                        val proxy = activeStdioProxy
                        val proxyExit = proxy?.exitCodeOrNull()
                        val proxyStderr = proxy?.recentStderr().orEmpty()
                        val channelStderr = synchronized(stderrBuf) { stderrBuf.toString().trim() }
                        val sessionAlive = activeSession.isConnected

                        synchronized(ptyWriteLock) {
                            if (shellChannel === channel) {
                                shellOut = null
                                shellChannel = null
                                activeIntentionalClose = null
                            }
                        }
                        runCatching { channel.disconnect() }

                        val reason = when {
                            proxyExit != null -> buildString {
                                append("gh tunnel exited (code $proxyExit)")
                                if (proxyStderr.isNotBlank()) append(": $proxyStderr")
                            }
                            !sessionAlive -> buildString {
                                append("SSH session disconnected")
                                val ka = lastKeepAliveFailure
                                if (!ka.isNullOrBlank()) append(" ($ka)")
                                else if (proxyStderr.isNotBlank()) append(" ($proxyStderr)")
                                else if (streamError?.message != null) append(" (${streamError.message})")
                            }
                            streamError != null -> "${streamError.javaClass.simpleName}: ${streamError.message ?: "PTY stream closed"}"
                            channelStderr.isNotBlank() && rawCode != 0 -> channelStderr
                            rawCode == -1 -> "Remote PTY closed without exit status (network drop or remote idle timeout)"
                            else -> null
                        }

                        onClosed(
                            ShellCloseInfo(
                                exitCode = rawCode,
                                reason = reason,
                                sessionStillConnected = sessionAlive
                            )
                        )
                    }
                }
            }.apply {
                name = "CodespacePtyReader"
                isDaemon = true
                start()
            }
            Unit
        }
    }

    fun enqueueShellBytes(bytes: ByteArray) {
        if (bytes.isEmpty()) return
        val copy = bytes.copyOf()
        runCatching {
            ptyExecutor.execute {
                writeToShellSync(copy)
            }
        }
    }

    suspend fun writeToShell(bytes: ByteArray) = withContext(Dispatchers.IO) {
        writeToShellSync(bytes)
    }

    private fun writeToShellSync(bytes: ByteArray) {
        synchronized(ptyWriteLock) {
            val out = shellOut ?: return
            val ch = shellChannel ?: return
            if (!ch.isConnected) return
            runCatching {
                out.write(bytes)
                out.flush()
            }
        }
    }

    fun enqueueResizeShell(
        cols: Int,
        rows: Int,
        widthPx: Int = 0,
        heightPx: Int = 0
    ) {
        val safeCols = cols.coerceIn(20, 260)
        val safeRows = rows.coerceIn(8, 140)
        val safeW = widthPx.coerceAtLeast(0)
        val safeH = heightPx.coerceAtLeast(0)
        runCatching {
            ptyExecutor.execute {
                synchronized(ptyWriteLock) {
                    val ch = shellChannel ?: return@synchronized
                    if (!ch.isConnected) return@synchronized
                    if (safeCols == lastPtyCols && safeRows == lastPtyRows &&
                        safeW == lastPtyWidthPx && safeH == lastPtyHeightPx
                    ) {
                        return@synchronized
                    }
                    lastPtyCols = safeCols
                    lastPtyRows = safeRows
                    lastPtyWidthPx = safeW
                    lastPtyHeightPx = safeH
                    runCatching {
                        ch.setPtySize(safeCols, safeRows, safeW, safeH)
                    }
                }
            }
        }
    }

    suspend fun resizeShell(
        cols: Int,
        rows: Int,
        widthPx: Int = 0,
        heightPx: Int = 0
    ) = withContext(Dispatchers.IO) {
        enqueueResizeShell(cols, rows, widthPx, heightPx)
    }

    suspend fun closeShell() = withContext(Dispatchers.IO) {
        closeShellSync()
    }

    private fun closeShellSync() {
        synchronized(ptyWriteLock) {
            activeIntentionalClose?.set(true)
            activeIntentionalClose = null
            runCatching { shellOut?.close() }
            runCatching { shellChannel?.disconnect() }
            shellOut = null
            shellChannel = null
            lastPtyCols = -1
            lastPtyRows = -1
            lastPtyWidthPx = -1
            lastPtyHeightPx = -1
        }
    }

    suspend fun disconnect() = withContext(Dispatchers.IO) {
        disconnectSync()
    }

    private fun disconnectSync() {
        closeShellSync()
        val s = session
        session = null
        runCatching { s?.disconnect() }
        val p = activeStdioProxy
        activeStdioProxy = null
        runCatching { p?.close() }
    }

    suspend fun listDirectory(remotePath: String): Result<List<RemoteEntry>> = withContext(Dispatchers.IO) {
        runCatching {
            val activeSession = requireSession()
            val sftp = activeSession.openChannel("sftp") as ChannelSftp
            try {
                sftp.connect(10_000)
                val normalized = normalizePath(remotePath)
                @Suppress("UNCHECKED_CAST")
                val entries = sftp.ls(normalized) as Vector<ChannelSftp.LsEntry>
                entries
                    .filter { it.filename != "." && it.filename != ".." }
                    .map { item ->
                        val attrs: SftpATTRS = item.attrs
                        val full = if (normalized == "/") "/${item.filename}" else "$normalized/${item.filename}"
                        RemoteEntry(
                            name = item.filename,
                            fullPath = full,
                            isDirectory = attrs.isDir,
                            sizeBytes = attrs.size,
                            permissions = attrs.permissionsString,
                            modifiedEpochSec = attrs.mTime.toLong()
                        )
                    }
                    .sortedWith(compareByDescending<RemoteEntry> { it.isDirectory }.thenBy { it.name.lowercase() })
            } finally {
                sftp.disconnect()
            }
        }
    }

    suspend fun uploadFromUri(
        context: Context,
        localUri: Uri,
        remoteDir: String,
        fileName: String,
        onProgress: (bytesTransferred: Long) -> Unit
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val activeSession = requireSession()
            val sftp = activeSession.openChannel("sftp") as ChannelSftp
            try {
                sftp.connect(10_000)
                val targetPath = "${normalizePath(remoteDir)}/${fileName.trim()}"
                val inputStream = if (localUri.scheme == "file") {
                    val path = localUri.path ?: error("Invalid file path")
                    java.io.File(path).inputStream()
                } else {
                    context.contentResolver.openInputStream(localUri)
                        ?: error("Cannot open selected Android file")
                }
                inputStream.use { stream ->
                    sftp.put(stream, targetPath, object : SftpProgressMonitor {
                        private var transferred = 0L
                        override fun init(op: Int, src: String?, dest: String?, max: Long) {}
                        override fun count(count: Long): Boolean {
                            transferred += count
                            onProgress(transferred)
                            return true
                        }
                        override fun end() {}
                    }, ChannelSftp.OVERWRITE)
                }
                targetPath
            } finally {
                sftp.disconnect()
            }
        }
    }

    suspend fun uploadFolder(
        context: Context,
        folderDoc: DocumentFile,
        remoteDir: String,
        onProgress: (bytesTransferred: Long) -> Unit
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val activeSession = requireSession()
            val sftp = activeSession.openChannel("sftp") as ChannelSftp
            try {
                sftp.connect(10_000)
                val folderName = folderDoc.name?.trim()?.ifEmpty { "folder" } ?: "folder"
                val baseRemote = "${normalizePath(remoteDir)}/$folderName"
                var totalUploaded = 0L

                fun uploadRecursive(doc: DocumentFile, currentRemoteDir: String) {
                    runCatching { sftp.mkdir(currentRemoteDir) }
                    for (child in doc.listFiles()) {
                        val name = child.name ?: continue
                        if (child.isDirectory) {
                            uploadRecursive(child, "$currentRemoteDir/$name")
                        } else {
                            val childUri = child.uri
                            val stream = if (childUri.scheme == "file") {
                                childUri.path?.let { java.io.File(it).inputStream() }
                            } else {
                                context.contentResolver.openInputStream(childUri)
                            } ?: continue
                            stream.use { input ->
                                sftp.put(input, "$currentRemoteDir/$name", object : SftpProgressMonitor {
                                    override fun init(op: Int, src: String?, dest: String?, max: Long) {}
                                    override fun count(count: Long): Boolean {
                                        totalUploaded += count
                                        onProgress(totalUploaded)
                                        return true
                                    }
                                    override fun end() {}
                                }, ChannelSftp.OVERWRITE)
                            }
                        }
                    }
                }

                uploadRecursive(folderDoc, baseRemote)
                baseRemote
            } finally {
                sftp.disconnect()
            }
        }
    }

    suspend fun downloadToUri(
        context: Context,
        remoteFilePath: String,
        destinationUri: Uri,
        onProgress: (bytesTransferred: Long) -> Unit
    ): Result<Long> = withContext(Dispatchers.IO) {
        runCatching {
            val activeSession = requireSession()
            val sftp = activeSession.openChannel("sftp") as ChannelSftp
            try {
                sftp.connect(10_000)
                val outStream = if (destinationUri.scheme == "file") {
                    val destFile = java.io.File(destinationUri.path ?: error("Invalid destination file path"))
                    destFile.parentFile?.mkdirs()
                    destFile.outputStream()
                } else {
                    context.contentResolver.openOutputStream(destinationUri, "w")
                        ?: error("Cannot open destination URI for writing")
                }
                var total = 0L
                outStream.use { out ->
                    sftp.get(remoteFilePath, out, object : SftpProgressMonitor {
                        override fun init(op: Int, src: String?, dest: String?, max: Long) {}
                        override fun count(count: Long): Boolean {
                            total += count
                            onProgress(total)
                            return true
                        }
                        override fun end() {}
                    })
                }
                total
            } finally {
                sftp.disconnect()
            }
        }
    }

    suspend fun downloadToCacheFile(
        remoteFilePath: String,
        destFile: java.io.File,
        onProgress: (bytesTransferred: Long) -> Unit
    ): Result<java.io.File> = withContext(Dispatchers.IO) {
        runCatching {
            val activeSession = requireSession()
            val sftp = activeSession.openChannel("sftp") as ChannelSftp
            try {
                sftp.connect(10_000)
                destFile.parentFile?.mkdirs()
                var total = 0L
                destFile.outputStream().use { out ->
                    sftp.get(remoteFilePath, out, object : SftpProgressMonitor {
                        override fun init(op: Int, src: String?, dest: String?, max: Long) {}
                        override fun count(count: Long): Boolean {
                            total += count
                            onProgress(total)
                            return true
                        }
                        override fun end() {}
                    })
                }
                destFile
            } finally {
                sftp.disconnect()
            }
        }
    }

    suspend fun makeDirectory(remotePath: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val activeSession = requireSession()
            val sftp = activeSession.openChannel("sftp") as ChannelSftp
            try {
                sftp.connect(10_000)
                sftp.mkdir(normalizePath(remotePath))
            } finally {
                sftp.disconnect()
            }
        }
    }

    suspend fun renameEntry(oldFullPath: String, newName: String): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val cleanedName = newName.trim()
            require(cleanedName.isNotEmpty() && !cleanedName.contains('/')) {
                "Invalid file or folder name"
            }
            val normalizedOld = normalizePath(oldFullPath)
            val parent = normalizedOld.substringBeforeLast('/', "")
            val newFullPath = if (parent.isEmpty()) "/$cleanedName" else "$parent/$cleanedName"
            val activeSession = requireSession()
            val sftp = activeSession.openChannel("sftp") as ChannelSftp
            try {
                sftp.connect(10_000)
                sftp.rename(normalizedOld, newFullPath)
                newFullPath
            } finally {
                sftp.disconnect()
            }
        }
    }

    suspend fun deleteEntry(remotePath: String, isDirectory: Boolean): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val activeSession = requireSession()
            val sftp = activeSession.openChannel("sftp") as ChannelSftp
            try {
                sftp.connect(10_000)
                val target = normalizePath(remotePath)
                if (isDirectory) {
                    deleteDirectoryRecursive(sftp, target)
                } else {
                    sftp.rm(target)
                }
            } finally {
                sftp.disconnect()
            }
        }
    }

    private fun deleteDirectoryRecursive(sftp: ChannelSftp, dirPath: String) {
        @Suppress("UNCHECKED_CAST")
        val children = sftp.ls(dirPath) as Vector<ChannelSftp.LsEntry>
        for (item in children) {
            val name = item.filename
            if (name == "." || name == "..") continue
            val childPath = if (dirPath == "/") "/$name" else "$dirPath/$name"
            if (item.attrs.isDir) {
                deleteDirectoryRecursive(sftp, childPath)
            } else {
                sftp.rm(childPath)
            }
        }
        sftp.rmdir(dirPath)
    }

    suspend fun compressEntries(
        remoteDir: String,
        entryNames: List<String>,
        archiveBaseName: String
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            require(entryNames.isNotEmpty()) { "Select at least one item to compress" }
            val cleanBase = archiveBaseName.trim()
                .removeSuffix(".zip")
                .removeSuffix(".tar.gz")
                .ifBlank { "archive" }
            val zipName = "$cleanBase.zip"
            val tarName = "$cleanBase.tar.gz"
            val quotedDir = shellQuote(normalizePath(remoteDir))
            val quotedItems = entryNames.joinToString(" ") { shellQuote(it) }
            val cmd = "cd $quotedDir && if command -v zip >/dev/null 2>&1; then zip -r ${shellQuote(zipName)} $quotedItems >/dev/null && echo __CREATED__:$zipName; else tar -czf ${shellQuote(tarName)} $quotedItems && echo __CREATED__:$tarName; fi"
            val outLines = mutableListOf<String>()
            val errLines = mutableListOf<String>()
            val exitCode = executeCommand(cmd) { line, isErr ->
                if (isErr) errLines.add(line) else outLines.add(line)
            }.getOrThrow()
            if (exitCode != 0) {
                error(errLines.lastOrNull() ?: "Compression failed with exit code $exitCode")
            }
            outLines.firstOrNull { it.startsWith("__CREATED__:") }
                ?.removePrefix("__CREATED__:")
                ?: zipName
        }
    }

    suspend fun extractArchive(remoteDir: String, archiveEntry: RemoteEntry): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val lower = archiveEntry.name.lowercase()
            val quotedDir = shellQuote(normalizePath(remoteDir))
            val quotedFile = shellQuote(archiveEntry.name)
            val extractCmd = when {
                lower.endsWith(".zip") || lower.endsWith(".apks") ->
                    "unzip -o $quotedFile >/dev/null"
                lower.endsWith(".tar.gz") || lower.endsWith(".tgz") ->
                    "tar -xzf $quotedFile"
                lower.endsWith(".tar.bz2") || lower.endsWith(".tbz2") ->
                    "tar -xjf $quotedFile"
                lower.endsWith(".tar.xz") || lower.endsWith(".txz") ->
                    "tar -xJf $quotedFile"
                lower.endsWith(".tar") ->
                    "tar -xf $quotedFile"
                else -> error("Unsupported archive format: ${archiveEntry.name}")
            }
            val errLines = mutableListOf<String>()
            val exitCode = executeCommand("cd $quotedDir && $extractCmd") { line, isErr ->
                if (isErr) errLines.add(line)
            }.getOrThrow()
            if (exitCode != 0) {
                error(errLines.lastOrNull() ?: "Extraction failed with exit code $exitCode")
            }
            archiveEntry.name
        }
    }

    private fun shellQuote(arg: String): String = "'" + arg.replace("'", "'\"'\"'") + "'"

    suspend fun executeCommand(
        command: String,
        onLine: (text: String, isError: Boolean) -> Unit
    ): Result<Int> = withContext(Dispatchers.IO) {
        runCatching {
            val activeSession = requireSession()
            val exec = activeSession.openChannel("exec") as ChannelExec
            exec.setCommand(command)
            exec.inputStream = null
            val stdout = exec.inputStream
            val stderr = exec.errStream
            try {
                exec.connect(10_000)
                val outReader = BufferedReader(InputStreamReader(stdout, Charsets.UTF_8))
                val errReader = BufferedReader(InputStreamReader(stderr, Charsets.UTF_8))

                while (true) {
                    while (outReader.ready()) {
                        val line = outReader.readLine() ?: break
                        onLine(line, false)
                    }
                    while (errReader.ready()) {
                        val line = errReader.readLine() ?: break
                        onLine(line, true)
                    }
                    if (exec.isClosed) {
                        var line = outReader.readLine()
                        while (line != null) {
                            onLine(line, false)
                            line = outReader.readLine()
                        }
                        var errLine = errReader.readLine()
                        while (errLine != null) {
                            onLine(errLine, true)
                            errLine = errReader.readLine()
                        }
                        break
                    }
                    Thread.sleep(50)
                }
                exec.exitStatus
            } finally {
                exec.disconnect()
            }
        }
    }

    suspend fun authorizeLocalPublicKeysOnRemote(publicKeys: List<String>): Result<Int> {
        val cleanKeys = publicKeys.map { it.trim() }.filter { it.isNotBlank() }.distinct()
        if (cleanKeys.isEmpty()) return Result.success(0)
        val appendStatements = cleanKeys.joinToString(" ; ") { key ->
            val q = shellQuote(key)
            "(grep -Fqx $q \"\$AUTH\" 2>/dev/null || printf '%s\\n' $q >> \"\$AUTH\")"
        }
        val cmd = """
            for h in "${'$'}HOME" /home/codespace /home/vscode /home/node /root; do
              [ -d "${'$'}h" ] && [ -w "${'$'}h" ] || continue
              chmod go-w "${'$'}h" 2>/dev/null || true
              mkdir -p "${'$'}h/.ssh" 2>/dev/null || continue
              chmod 700 "${'$'}h/.ssh" 2>/dev/null || true
              AUTH="${'$'}h/.ssh/authorized_keys"
              touch "${'$'}AUTH" 2>/dev/null || continue
              $appendStatements
              chmod 600 "${'$'}AUTH" 2>/dev/null || true
            done
        """.trimIndent().replace("\n", " ")
        return executeCommand(cmd) { _, _ -> }.map { code ->
            if (code == 0) cleanKeys.size else 0
        }
    }

    private fun requireSession(): Session {
        val current = session
        if (current == null || !current.isConnected) {
            error("SSH session is not connected")
        }
        return current
    }

    private fun normalizePath(path: String): String {
        val trimmed = path.trim()
        if (trimmed.isEmpty() || trimmed == "/") return "/"
        return trimmed.trimEnd('/')
    }
}
