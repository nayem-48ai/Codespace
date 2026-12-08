package gh.codespace.ssh.network

import gh.codespace.ssh.data.CodespaceInfo
import gh.codespace.ssh.data.CodespaceState
import gh.codespace.ssh.data.GitHubUser
import gh.codespace.ssh.data.PersistenceInjectSummary
import gh.codespace.ssh.data.RepoSummary
import gh.codespace.ssh.persistence.CodespacePersistenceTemplates
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Base64

sealed class ApiResult<out T> {
    data class Success<T>(val data: T) : ApiResult<T>()
    data class Error(val message: String, val code: Int = -1) : ApiResult<Nothing>()
}

data class DeviceCodeResponse(
    val deviceCode: String,
    val userCode: String,
    val verificationUri: String,
    val expiresInSeconds: Int,
    val intervalSeconds: Int
)

sealed class TokenPollResult {
    data class Authorized(val accessToken: String) : TokenPollResult()
    data object Pending : TokenPollResult()
    data class SlowDown(val extraSeconds: Int = 5) : TokenPollResult()
    data class Failed(val message: String) : TokenPollResult()
}

object GitHubCodespacesClient {

    private const val API_BASE = "https://api.github.com"
    // GitHub CLI public OAuth app client ID (supports Device Flow without a client secret)
    private const val OAUTH_CLIENT_ID = "178c6fc778ccc68e1d6a"
    private const val OAUTH_SCOPE = "codespace repo read:org write:public_key"

    suspend fun startDeviceFlow(): ApiResult<DeviceCodeResponse> = withContext(Dispatchers.IO) {
        val form = "client_id=${encode(OAUTH_CLIENT_ID)}&scope=${encode(OAUTH_SCOPE)}"
        var conn: HttpURLConnection? = null
        try {
            conn = (URL("https://github.com/login/device/code").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 15_000
                readTimeout = 15_000
                doOutput = true
                setRequestProperty("Accept", "application/json")
                setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
                setRequestProperty("User-Agent", "Codespace-Android/1.0")
            }
            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use {
                it.write(form)
                it.flush()
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            if (code !in 200..299) {
                return@withContext ApiResult.Error("GitHub Device Flow failed (HTTP $code): $body", code)
            }
            val json = JSONObject(body)
            val deviceCode = json.optString("device_code", "")
            val userCode = json.optString("user_code", "")
            val verificationUri = json.optString("verification_uri", "https://github.com/login/device")
            if (deviceCode.isBlank() || userCode.isBlank()) {
                return@withContext ApiResult.Error(json.optString("error_description", "Invalid device code response"))
            }
            ApiResult.Success(
                DeviceCodeResponse(
                    deviceCode = deviceCode,
                    userCode = userCode,
                    verificationUri = verificationUri,
                    expiresInSeconds = json.optInt("expires_in", 900),
                    intervalSeconds = json.optInt("interval", 5).coerceAtLeast(5)
                )
            )
        } catch (e: Exception) {
            ApiResult.Error(e.message ?: "Unable to start GitHub Device Flow")
        } finally {
            conn?.disconnect()
        }
    }

    suspend fun pollDeviceAccessToken(deviceCode: String): TokenPollResult = withContext(Dispatchers.IO) {
        val form = "client_id=${encode(OAUTH_CLIENT_ID)}" +
            "&device_code=${encode(deviceCode)}" +
            "&grant_type=${encode("urn:ietf:params:oauth:grant-type:device_code")}"
        var conn: HttpURLConnection? = null
        try {
            conn = (URL("https://github.com/login/oauth/access_token").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 15_000
                readTimeout = 15_000
                doOutput = true
                setRequestProperty("Accept", "application/json")
                setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
                setRequestProperty("User-Agent", "Codespace-Android/1.0")
            }
            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use {
                it.write(form)
                it.flush()
            }
            val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val json = JSONObject(body)
            val token = json.optString("access_token", "")
            if (token.isNotBlank()) {
                return@withContext TokenPollResult.Authorized(token)
            }
            when (val err = json.optString("error", "")) {
                "authorization_pending" -> TokenPollResult.Pending
                "slow_down" -> TokenPollResult.SlowDown()
                "expired_token" -> TokenPollResult.Failed("Login code expired. Request a new code.")
                "access_denied" -> TokenPollResult.Failed("GitHub authorization was cancelled.")
                else -> TokenPollResult.Failed(
                    json.optString("error_description").ifBlank { err.ifBlank { "OAuth polling error" } }
                )
            }
        } catch (e: Exception) {
            TokenPollResult.Pending
        } finally {
            conn?.disconnect()
        }
    }

    suspend fun fetchUser(token: String): ApiResult<GitHubUser> = withContext(Dispatchers.IO) {
        when (val res = request("GET", "/user", token)) {
            is ApiResult.Error -> res
            is ApiResult.Success -> {
                val json = JSONObject(res.data)
                ApiResult.Success(
                    GitHubUser(
                        login = json.optString("login", ""),
                        name = json.optString("name").ifBlank { json.optString("login", "") },
                        avatarUrl = json.optString("avatar_url", "")
                    )
                )
            }
        }
    }

    suspend fun ensurePublicKeyRegistered(
        token: String,
        publicKeyLine: String,
        title: String
    ): ApiResult<Boolean> = withContext(Dispatchers.IO) {
        val targetCore = publicKeyLine.trim().split(Regex("\\s+")).take(2).joinToString(" ")
        if (targetCore.isBlank()) return@withContext ApiResult.Error("SSH public key is empty")

        when (val listRes = request("GET", "/user/keys?per_page=100", token)) {
            is ApiResult.Success -> {
                val arr = runCatching { JSONArray(listRes.data) }.getOrNull() ?: JSONArray()
                for (i in 0 until arr.length()) {
                    val existing = arr.getJSONObject(i).optString("key", "")
                    val core = existing.trim().split(Regex("\\s+")).take(2).joinToString(" ")
                    if (core == targetCore) {
                        return@withContext ApiResult.Success(false) // Already registered
                    }
                }
            }
            is ApiResult.Error -> {
                // Continue to attempt POST if read wasn't permitted
            }
        }

        val body = JSONObject()
            .put("title", title)
            .put("key", publicKeyLine.trim())
            .toString()
        when (val postRes = request("POST", "/user/keys", token, body)) {
            is ApiResult.Success -> ApiResult.Success(true)
            is ApiResult.Error -> {
                // 422 often means key is already in use / already registered
                if (postRes.code == 422) ApiResult.Success(false) else postRes
            }
        }
    }

    suspend fun listCodespaces(token: String): ApiResult<List<CodespaceInfo>> = withContext(Dispatchers.IO) {
        when (val res = request("GET", "/user/codespaces?per_page=100", token)) {
            is ApiResult.Error -> res
            is ApiResult.Success -> {
                val root = JSONObject(res.data)
                val arr = root.optJSONArray("codespaces") ?: JSONArray()
                val items = buildList {
                    for (i in 0 until arr.length()) {
                        add(parseCodespace(arr.getJSONObject(i)))
                    }
                }
                ApiResult.Success(items)
            }
        }
    }

    suspend fun getCodespace(token: String, codespaceName: String): ApiResult<CodespaceInfo> =
        withContext(Dispatchers.IO) {
            when (val res = request("GET", "/user/codespaces/$codespaceName", token)) {
                is ApiResult.Error -> res
                is ApiResult.Success -> ApiResult.Success(parseCodespace(JSONObject(res.data)))
            }
        }

    suspend fun startCodespace(token: String, codespaceName: String): ApiResult<CodespaceInfo> =
        withContext(Dispatchers.IO) {
            when (val res = request("POST", "/user/codespaces/$codespaceName/start", token, "{}")) {
                is ApiResult.Error -> res
                is ApiResult.Success -> ApiResult.Success(parseCodespace(JSONObject(res.data)))
            }
        }

    suspend fun stopCodespace(token: String, codespaceName: String): ApiResult<CodespaceInfo> =
        withContext(Dispatchers.IO) {
            when (val res = request("POST", "/user/codespaces/$codespaceName/stop", token, "{}")) {
                is ApiResult.Error -> res
                is ApiResult.Success -> ApiResult.Success(parseCodespace(JSONObject(res.data)))
            }
        }

    suspend fun deleteCodespace(token: String, codespaceName: String): ApiResult<Unit> =
        withContext(Dispatchers.IO) {
            when (val res = request("DELETE", "/user/codespaces/$codespaceName", token)) {
                is ApiResult.Error -> res
                is ApiResult.Success -> ApiResult.Success(Unit)
            }
        }

    suspend fun listUserRepositories(token: String): ApiResult<List<RepoSummary>> =
        withContext(Dispatchers.IO) {
            when (val res = request("GET", "/user/repos?sort=pushed&per_page=60", token)) {
                is ApiResult.Error -> res
                is ApiResult.Success -> {
                    val arr = JSONArray(res.data)
                    val list = buildList {
                        for (i in 0 until arr.length()) {
                            val o = arr.getJSONObject(i)
                            add(
                                RepoSummary(
                                    fullName = o.optString("full_name", ""),
                                    defaultBranch = o.optString("default_branch", "main"),
                                    isPrivate = o.optBoolean("private", false),
                                    description = o.optString("description", "")
                                )
                            )
                        }
                    }
                    ApiResult.Success(list)
                }
            }
        }

    suspend fun createCodespace(
        token: String,
        repoFullName: String,
        ref: String? = null
    ): ApiResult<CodespaceInfo> = withContext(Dispatchers.IO) {
        val parts = repoFullName.trim().split("/")
        if (parts.size != 2 || parts[0].isBlank() || parts[1].isBlank()) {
            return@withContext ApiResult.Error("Repository must be owner/repo")
        }
        val bodyObj = JSONObject()
        if (!ref.isNullOrBlank()) {
            bodyObj.put("ref", ref.trim())
        }
        when (val res = request("POST", "/repos/${parts[0]}/${parts[1]}/codespaces", token, bodyObj.toString())) {
            is ApiResult.Error -> res
            is ApiResult.Success -> ApiResult.Success(parseCodespace(JSONObject(res.data)))
        }
    }

    suspend fun getRepository(token: String, repoFullName: String): ApiResult<RepoSummary> =
        withContext(Dispatchers.IO) {
            val parts = repoFullName.trim().split("/")
            if (parts.size != 2 || parts[0].isBlank() || parts[1].isBlank()) {
                return@withContext ApiResult.Error("Repository must be owner/repo")
            }
            when (val res = request("GET", "/repos/${parts[0]}/${parts[1]}", token)) {
                is ApiResult.Error -> res
                is ApiResult.Success -> {
                    val o = JSONObject(res.data)
                    ApiResult.Success(
                        RepoSummary(
                            fullName = o.optString("full_name", repoFullName),
                            defaultBranch = o.optString("default_branch", "main"),
                            isPrivate = o.optBoolean("private", false),
                            description = o.optString("description", "")
                        )
                    )
                }
            }
        }

    suspend fun createRepository(
        token: String,
        repoName: String,
        isPrivate: Boolean = true,
        description: String = "Persistent Codespace workspace"
    ): ApiResult<RepoSummary> = withContext(Dispatchers.IO) {
        val cleanName = repoName.trim().substringAfterLast('/')
        if (cleanName.isBlank()) {
            return@withContext ApiResult.Error("Repository name cannot be empty")
        }
        val payload = JSONObject()
            .put("name", cleanName)
            .put("private", isPrivate)
            .put("auto_init", true)
            .put("description", description)
            .toString()
        when (val res = request("POST", "/user/repos", token, payload)) {
            is ApiResult.Error -> res
            is ApiResult.Success -> {
                val o = JSONObject(res.data)
                ApiResult.Success(
                    RepoSummary(
                        fullName = o.optString("full_name", ""),
                        defaultBranch = o.optString("default_branch", "main"),
                        isPrivate = o.optBoolean("private", isPrivate),
                        description = o.optString("description", "")
                    )
                )
            }
        }
    }

    suspend fun injectPersistenceIntoRepo(
        token: String,
        repoFullName: String,
        targetBranch: String? = null,
        onStep: (String) -> Unit = {}
    ): ApiResult<PersistenceInjectSummary> = withContext(Dispatchers.IO) {
        val repoInfo = when (val r = getRepository(token, repoFullName)) {
            is ApiResult.Error -> return@withContext r
            is ApiResult.Success -> r.data
        }
        val branch = targetBranch?.takeIf { it.isNotBlank() } ?: repoInfo.defaultBranch.ifBlank { "main" }
        onStep("Checking existing .devcontainer config on ${repoInfo.fullName} ($branch)...")

        val existingDevcontainer = getRepoFileContentAndSha(
            token = token,
            repoFullName = repoInfo.fullName,
            branch = branch,
            filePath = ".devcontainer/devcontainer.json"
        )
        val existingText = (existingDevcontainer as? ApiResult.Success)?.data?.first
        val templates = CodespacePersistenceTemplates.buildTemplateFiles(
            existingDevcontainerJson = existingText,
            isPrivateRepo = repoInfo.isPrivate
        )

        var updatedCount = 0
        for (file in templates) {
            onStep("Injecting ${file.path}...")
            val current = getRepoFileContentAndSha(token, repoInfo.fullName, branch, file.path)
            val existingContent = (current as? ApiResult.Success)?.data?.first
            val existingSha = (current as? ApiResult.Success)?.data?.second
            if (existingContent == file.content) {
                continue
            }
            when (
                val putRes = upsertRepoFile(
                    token = token,
                    repoFullName = repoInfo.fullName,
                    branch = branch,
                    filePath = file.path,
                    content = file.content,
                    commitMessage = "chore(persist): configure ${file.path}",
                    existingSha = existingSha
                )
            ) {
                is ApiResult.Error -> return@withContext putRes
                is ApiResult.Success -> updatedCount++
            }
        }

        ApiResult.Success(
            PersistenceInjectSummary(
                repoFullName = repoInfo.fullName,
                branch = branch,
                isPrivate = repoInfo.isPrivate,
                filesUpdated = updatedCount
            )
        )
    }

    private fun getRepoFileContentAndSha(
        token: String,
        repoFullName: String,
        branch: String,
        filePath: String
    ): ApiResult<Pair<String?, String?>> {
        val encodedRef = encode(branch)
        val encodedPath = filePath.split("/").joinToString("/") { encode(it) }
        return when (val res = request("GET", "/repos/$repoFullName/contents/$encodedPath?ref=$encodedRef", token)) {
            is ApiResult.Error -> {
                if (res.code == 404) ApiResult.Success(null to null) else res
            }
            is ApiResult.Success -> {
                val obj = JSONObject(res.data)
                val sha = obj.optString("sha", "").ifBlank { null }
                val rawB64 = obj.optString("content", "").replace("\n", "").replace("\r", "")
                val decoded = if (rawB64.isNotBlank()) {
                    runCatching { String(Base64.getDecoder().decode(rawB64), Charsets.UTF_8) }.getOrNull()
                } else null
                ApiResult.Success(decoded to sha)
            }
        }
    }

    private fun upsertRepoFile(
        token: String,
        repoFullName: String,
        branch: String,
        filePath: String,
        content: String,
        commitMessage: String,
        existingSha: String?
    ): ApiResult<Unit> {
        val encodedPath = filePath.split("/").joinToString("/") { encode(it) }
        val b64 = Base64.getEncoder().encodeToString(content.toByteArray(Charsets.UTF_8))
        val body = JSONObject()
            .put("message", commitMessage)
            .put("content", b64)
            .put("branch", branch)
        if (!existingSha.isNullOrBlank()) {
            body.put("sha", existingSha)
        }
        return when (val res = request("PUT", "/repos/$repoFullName/contents/$encodedPath", token, body.toString())) {
            is ApiResult.Error -> res
            is ApiResult.Success -> ApiResult.Success(Unit)
        }
    }

    private fun parseCodespace(obj: JSONObject): CodespaceInfo {
        val repoObj = obj.optJSONObject("repository")
        val gitObj = obj.optJSONObject("git_status")
        val machineObj = obj.optJSONObject("machine")
        val memoryBytes = machineObj?.optLong("memory_in_bytes", 0L) ?: 0L
        val storageBytes = machineObj?.optLong("storage_in_bytes", 0L) ?: 0L

        return CodespaceInfo(
            id = obj.optLong("id", 0L),
            name = obj.optString("name", ""),
            displayName = obj.optString("display_name").ifBlank { obj.optString("name", "") },
            repoFullName = repoObj?.optString("full_name", "") ?: "",
            branch = gitObj?.optString("ref", "main") ?: "main",
            state = CodespaceState.fromApi(obj.optString("state")),
            machineName = machineObj?.optString("display_name", "Standard") ?: "Standard",
            cpus = machineObj?.optInt("cpus", 2) ?: 2,
            memoryGb = (memoryBytes / (1024L * 1024L * 1024L)).toInt().coerceAtLeast(1),
            storageGb = (storageBytes / (1024L * 1024L * 1024L)).toInt().coerceAtLeast(1),
            webUrl = obj.optString("web_url", ""),
            idleTimeoutMinutes = obj.optInt("idle_timeout_minutes", 30),
            lastUsedAt = obj.optString("last_used_at", ""),
            repoPrivate = repoObj?.optBoolean("private", true) ?: true
        )
    }

    private fun request(
        method: String,
        path: String,
        token: String,
        jsonBody: String? = null
    ): ApiResult<String> {
        if (token.isBlank()) {
            return ApiResult.Error("GitHub sign-in required.")
        }
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL("$API_BASE$path").openConnection() as HttpURLConnection).apply {
                requestMethod = method
                connectTimeout = 15_000
                readTimeout = 20_000
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("Authorization", "Bearer ${token.trim()}")
                setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
                setRequestProperty("User-Agent", "Codespace-Android/1.0")
                if (jsonBody != null) {
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json; charset=utf-8")
                }
            }
            if (jsonBody != null) {
                OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use {
                    it.write(jsonBody)
                    it.flush()
                }
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            if (code in 200..299) {
                ApiResult.Success(body)
            } else {
                val msg = runCatching { JSONObject(body).optString("message") }
                    .getOrNull()
                    ?.takeIf { it.isNotBlank() }
                    ?: "GitHub API HTTP $code"
                ApiResult.Error(msg, code)
            }
        } catch (e: Exception) {
            ApiResult.Error(e.message ?: "Network request failed")
        } finally {
            conn?.disconnect()
        }
    }

    private fun encode(value: String): String = URLEncoder.encode(value, "UTF-8")
}
