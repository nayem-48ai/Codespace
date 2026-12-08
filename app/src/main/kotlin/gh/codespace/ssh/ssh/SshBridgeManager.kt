package gh.codespace.ssh.ssh

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import com.jcraft.jsch.ChannelExec
import com.jcraft.jsch.ChannelSftp
import com.jcraft.jsch.ChannelShell
import com.jcraft.jsch.JSch
import com.jcraft.jsch.Session
import com.jcraft.jsch.SftpATTRS
import com.jcraft.jsch.SftpProgressMonitor
import gh.codespace.ssh.data.RemoteEntry
import gh.codespace.ssh.data.SshProfile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.util.Properties
import java.util.Vector

class SshBridgeManager {

    private var session: Session? = null
    private var shellChannel: ChannelShell? = null
    private var shellOut: OutputStream? = null

    val isConnected: Boolean
        get() = session?.isConnected == true

    val isShellActive: Boolean
        get() = shellChannel?.isConnected == true

    suspend fun connect(profile: SshProfile): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            disconnectSync()
            val jsch = JSch()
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
            val config = Properties().apply {
                put("StrictHostKeyChecking", "no")
                put("PreferredAuthentications", "publickey,keyboard-interactive,password")
                put("ServerAliveInterval", "30")
                put("ServerAliveCountMax", "6")
            }
            newSession.setConfig(config)
            newSession.connect(15_000)
            session = newSession
            "${profile.username}@${profile.host}:${profile.port}"
        }
    }

    private fun createConfiguredJsch(): JSch {
        JSch.setConfig("keypairgen.eddsa", "com.jcraft.jsch.bc.KeyPairGenEdDSA")
        JSch.setConfig("keypairgen_fromprivate.eddsa", "com.jcraft.jsch.bc.KeyPairGenEdDSA")
        JSch.setConfig("ssh-ed25519", "com.jcraft.jsch.bc.SignatureEd25519")
        JSch.setConfig("ssh-ed448", "com.jcraft.jsch.bc.SignatureEd448")
        JSch.setConfig("xdh", "com.jcraft.jsch.bc.XDH")
        return JSch()
    }

    suspend fun connectViaGhStdio(
        username: String,
        codespaceName: String,
        privateKeyPem: String,
        stdioProxy: GhStdioJschProxy
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            disconnectSync()
            val jsch = createConfiguredJsch()
            if (privateKeyPem.isNotBlank()) {
                jsch.addIdentity(
                    "codespaces.auto",
                    privateKeyPem.toByteArray(Charsets.UTF_8),
                    null,
                    null
                )
            }

            val newSession = jsch.getSession(username.trim().ifBlank { "codespace" }, codespaceName, 22)
            newSession.setProxy(stdioProxy)
            val config = Properties().apply {
                put("StrictHostKeyChecking", "no")
                put("PreferredAuthentications", "publickey,keyboard-interactive,password")
                put("ServerAliveInterval", "25")
                put("ServerAliveCountMax", "6")
            }
            newSession.setConfig(config)
            try {
                newSession.connect(30_000)
            } catch (e: Exception) {
                val stderr = stdioProxy.recentStderr()
                val detail = if (stderr.isNotBlank()) "${e.message} ($stderr)" else (e.message ?: "Tunnel handshake failed")
                throw IllegalStateException(detail, e)
            }
            session = newSession
            "${newSession.userName}@$codespaceName"
        }
    }

    suspend fun startPtyShell(
        cols: Int,
        rows: Int,
        onBytesReceived: (ByteArray, Int) -> Unit,
        onClosed: (Int) -> Unit
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            closeShellSync()
            val activeSession = requireSession()
            val channel = activeSession.openChannel("shell") as ChannelShell
            channel.setPty(true)
            channel.setPtyType("xterm-256color", cols.coerceAtLeast(20), rows.coerceAtLeast(8), 0, 0)
            channel.setEnv("TERM", "xterm-256color")
            channel.setEnv("COLORTERM", "truecolor")

            val input: InputStream = channel.inputStream
            val output: OutputStream = channel.outputStream
            channel.connect(10_000)

            shellChannel = channel
            shellOut = output

            Thread {
                val buf = ByteArray(8192)
                try {
                    while (channel.isConnected) {
                        val read = input.read(buf)
                        if (read == -1) break
                        if (read > 0) {
                            onBytesReceived(buf.copyOf(read), read)
                        }
                    }
                } catch (_: Exception) {
                } finally {
                    val code = runCatching { channel.exitStatus }.getOrDefault(0)
                    onClosed(code)
                }
            }.apply {
                name = "CodespacePtyReader"
                isDaemon = true
                start()
            }
            Unit
        }
    }

    suspend fun writeToShell(bytes: ByteArray) = withContext(Dispatchers.IO) {
        val out = shellOut ?: return@withContext
        runCatching {
            out.write(bytes)
            out.flush()
        }
    }

    suspend fun resizeShell(
        cols: Int,
        rows: Int,
        widthPx: Int = 0,
        heightPx: Int = 0
    ) = withContext(Dispatchers.IO) {
        val ch = shellChannel ?: return@withContext
        if (ch.isConnected) {
            runCatching {
                ch.setPtySize(
                    cols.coerceAtLeast(20),
                    rows.coerceAtLeast(8),
                    widthPx.coerceAtLeast(0),
                    heightPx.coerceAtLeast(0)
                )
            }
        }
    }

    suspend fun closeShell() = withContext(Dispatchers.IO) {
        closeShellSync()
    }

    private fun closeShellSync() {
        runCatching { shellOut?.close() }
        runCatching { shellChannel?.disconnect() }
        shellOut = null
        shellChannel = null
    }

    suspend fun disconnect() = withContext(Dispatchers.IO) {
        disconnectSync()
    }

    private fun disconnectSync() {
        closeShellSync()
        runCatching { session?.disconnect() }
        session = null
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
                val inputStream = context.contentResolver.openInputStream(localUri)
                    ?: error("Cannot open selected Android file")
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
                            val stream = context.contentResolver.openInputStream(child.uri) ?: continue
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
                val outStream = context.contentResolver.openOutputStream(destinationUri, "w")
                    ?: error("Cannot open destination URI for writing")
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
