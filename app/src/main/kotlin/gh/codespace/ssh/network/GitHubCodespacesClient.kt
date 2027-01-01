package gh.codespace.ssh.network

import gh.codespace.ssh.data.CodespaceInfo
import gh.codespace.ssh.data.CodespaceMachine
import gh.codespace.ssh.data.CodespaceState
import gh.codespace.ssh.data.DevcontainerConfigOption
import gh.codespace.ssh.data.GitHubUser
import gh.codespace.ssh.data.PersistenceInjectSummary
import gh.codespace.ssh.data.RepoSummary
import gh.codespace.ssh.persistence.CodespacePersistenceTemplates
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import org.bouncycastle.crypto.digests.Blake2bDigest
import org.bouncycastle.crypto.engines.XSalsa20Engine
import org.bouncycastle.crypto.macs.Poly1305
import org.bouncycastle.crypto.params.KeyParameter
import org.bouncycastle.crypto.params.ParametersWithIV
import org.bouncycastle.math.ec.rfc7748.X25519
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.io.OutputStreamWriter
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.NoRouteToHostException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.URL
import java.net.URLEncoder
import java.net.UnknownHostException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

sealed class ApiResult<out T> {
    data class Success<T>(val data: T) : ApiResult<T>()
    data class Error(
        val message: String,
        val code: Int = -1,
        val isNetworkError: Boolean = false,
        val isQuotaOrLimitError: Boolean = GitHubCodespacesClient.isQuotaLimitError(code, message)
    ) : ApiResult<Nothing>() {
        val isNotFound: Boolean get() = code == 404
        val isRateLimited: Boolean
            get() = code == 429 || (code == 403 && message.contains("rate limit", ignoreCase = true))
    }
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

data class CodespaceSecretsSyncResult(
    val persistKeySynced: Boolean,
    val tokenSynced: Boolean,
    val notes: List<String> = emptyList()
)

data class PersistRemoteVerification(
    val commitSha: String? = null,
    val commitMessage: String? = null,
    val hasSyncCommit: Boolean = false,
    val manifestFound: Boolean = false,
    val secretsEncrypted: Boolean = false,
    val homeSha256: String? = null,
    val updatedAt: String? = null
) {
    val isComplete: Boolean
        get() = hasSyncCommit && manifestFound && secretsEncrypted
}

object GitHubCodespacesClient {

    private const val API_BASE = "https://api.github.com"
    // GitHub CLI public OAuth app client ID (supports Device Flow without a client secret)
    private const val OAUTH_CLIENT_ID = "178c6fc778ccc68e1d6a"
    private const val OAUTH_SCOPE = "codespace repo read:org write:public_key"

    const val MIN_IDLE_TIMEOUT_MINUTES = 5
    const val MAX_IDLE_TIMEOUT_MINUTES = 240
    const val DEFAULT_IDLE_TIMEOUT_MINUTES = 15
    const val QUOTA_LIMIT_MESSAGE =
        "GitHub Codespaces usage or spending limit reached. Wait for your monthly reset or update billing limits on GitHub."

    private val QUOTA_LIMIT_PHRASES = listOf(
        "spending limit",
        "usage limit",
        "quota exceeded",
        "exceeded your quota",
        "quota has been exceeded",
        "out of quota",
        "free quota",
        "codespaces quota",
        "monthly quota",
        "core-hour",
        "core hour",
        "included usage",
        "codespaces limit",
        "reached your limit",
        "account limit",
        "payment required",
        "unpaid balance",
        "account is locked",
        "codespaces are disabled",
        "disabled for your account",
        "budget exceeded",
        "budget limit"
    )

    private val BILLING_QUALIFIERS = listOf(
        "limit",
        "error",
        "locked",
        "suspended",
        "unpaid",
        "disabled",
        "issue",
        "plan",
        "update",
        "past due",
        "problem",
        "failed",
        "exceeded",
        "insufficient"
    )

    fun isQuotaLimitError(code: Int, message: String?): Boolean {
        if (code == 402) return true
        val lower = message?.lowercase().orEmpty()
        if (lower.isBlank()) return false
        // Exclude transient API/secondary rate limits so they aren't confused with monthly Codespaces quota.
        if (lower.contains("api rate limit") || lower.contains("secondary rate limit")) return false
        if (QUOTA_LIMIT_PHRASES.any { lower.contains(it) }) return true
        if (lower.contains("billing") && BILLING_QUALIFIERS.any { lower.contains(it) }) return true
        return false
    }

    fun isQuotaLimitErrorText(message: String?): Boolean = isQuotaLimitError(-1, message)

    fun formatQuotaLimitError(rawMessage: String?): String {
        val cleaned = rawMessage?.trim().orEmpty()
        if (cleaned.isBlank() ||
            cleaned.equals("GitHub API HTTP 402", ignoreCase = true) ||
            cleaned.equals(QUOTA_LIMIT_MESSAGE, ignoreCase = true)
        ) {
            return QUOTA_LIMIT_MESSAGE
        }
        if (cleaned.startsWith("GitHub Codespaces limit reached:", ignoreCase = true)) {
            return cleaned
        }
        return "GitHub Codespaces limit reached: $cleaned. Stopping retries — wait for monthly reset or check GitHub Billing settings."
    }

    internal fun parseApiErrorMessage(body: String, code: Int): String {
        val obj = runCatching { Json.parseToJsonElement(body).jsonObject }.getOrNull()
        val primary = obj?.get("message")
            ?.let { runCatching { it.jsonPrimitive.contentOrNull }.getOrNull() }
            ?.trim()
            .orEmpty()
        val detail = runCatching {
            val arr = obj?.get("errors")?.jsonArray ?: return@runCatching ""
            buildList {
                for (item in arr) {
                    when (item) {
                        is JsonObject -> {
                            val m = item["message"]
                                ?.let { runCatching { it.jsonPrimitive.contentOrNull }.getOrNull() }
                                ?.trim()
                                .orEmpty()
                            if (m.isNotBlank()) add(m)
                        }
                        is JsonPrimitive -> {
                            val m = item.contentOrNull?.trim().orEmpty()
                            if (m.isNotBlank()) add(m)
                        }
                        else -> Unit
                    }
                }
            }.firstOrNull().orEmpty()
        }.getOrNull().orEmpty()

        return when {
            primary.isNotBlank() && detail.isNotBlank() && !primary.contains(detail, ignoreCase = true) ->
                "$primary ($detail)"
            primary.isNotBlank() -> primary
            detail.isNotBlank() -> detail
            else -> "GitHub API HTTP $code"
        }
    }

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
            ApiResult.Error(
                message = formatNetworkError(e, fallback = "Unable to start GitHub Device Flow"),
                isNetworkError = isConnectivityException(e)
            )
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

    suspend fun inspectTokenAndUser(token: String): Pair<ApiResult<GitHubUser>, String> = withContext(Dispatchers.IO) {
        if (token.isBlank()) {
            return@withContext ApiResult.Error("GitHub sign-in required.") to ""
        }
        var conn: HttpURLConnection? = null
        try {
            conn = (URL("$API_BASE/user").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 15_000
                readTimeout = 20_000
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("Authorization", "Bearer ${token.trim()}")
                setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
                setRequestProperty("User-Agent", "Codespace-Android/1.0")
            }
            val code = conn.responseCode
            val scopes = conn.getHeaderField("X-OAuth-Scopes").orEmpty().trim()
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            if (code in 200..299) {
                val json = JSONObject(body)
                val user = GitHubUser(
                    login = json.optString("login", ""),
                    name = json.optString("name").ifBlank { json.optString("login", "") },
                    avatarUrl = json.optString("avatar_url", "")
                )
                ApiResult.Success(user) to scopes
            } else {
                val msg = parseApiErrorMessage(body, code)
                ApiResult.Error(msg, code) to scopes
            }
        } catch (e: Exception) {
            ApiResult.Error(
                message = formatNetworkError(e, fallback = "Network request failed"),
                isNetworkError = isConnectivityException(e)
            ) to ""
        } finally {
            conn?.disconnect()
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

    suspend fun listRepoMachines(
        token: String,
        repoFullName: String,
        ref: String? = null
    ): ApiResult<List<CodespaceMachine>> = withContext(Dispatchers.IO) {
        val parts = repoFullName.trim().split("/")
        if (parts.size != 2 || parts[0].isBlank() || parts[1].isBlank()) {
            return@withContext ApiResult.Error("Repository must be owner/repo")
        }
        val query = if (!ref.isNullOrBlank()) "?ref=${encode(ref.trim())}" else ""
        when (val res = request("GET", "/repos/${parts[0]}/${parts[1]}/codespaces/machines$query", token)) {
            is ApiResult.Error -> res
            is ApiResult.Success -> ApiResult.Success(parseMachinesResponse(res.data))
        }
    }

    suspend fun listRepoDevcontainers(
        token: String,
        repoFullName: String
    ): ApiResult<List<DevcontainerConfigOption>> = withContext(Dispatchers.IO) {
        val parts = repoFullName.trim().split("/")
        if (parts.size != 2 || parts[0].isBlank() || parts[1].isBlank()) {
            return@withContext ApiResult.Error("Repository must be owner/repo")
        }
        when (val res = request("GET", "/repos/${parts[0]}/${parts[1]}/codespaces/devcontainers", token)) {
            is ApiResult.Error -> res
            is ApiResult.Success -> {
                val arr = runCatching { JSONObject(res.data).optJSONArray("devcontainers") }.getOrNull() ?: JSONArray()
                val items = buildList {
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        val path = o.optString("path", "").trim()
                        if (path.isBlank()) continue
                        val name = o.optString("name", "").ifBlank { path }
                        val display = o.optString("display_name", "").ifBlank { name }
                        add(DevcontainerConfigOption(path = path, name = name, displayName = display))
                    }
                }
                ApiResult.Success(items)
            }
        }
    }

    suspend fun listCodespaceMachines(
        token: String,
        codespaceName: String
    ): ApiResult<List<CodespaceMachine>> = withContext(Dispatchers.IO) {
        when (val res = request("GET", "/user/codespaces/$codespaceName/machines", token)) {
            is ApiResult.Error -> res
            is ApiResult.Success -> ApiResult.Success(parseMachinesResponse(res.data))
        }
    }

    suspend fun updateCodespaceMachine(
        token: String,
        codespaceName: String,
        machineName: String
    ): ApiResult<CodespaceInfo> = withContext(Dispatchers.IO) {
        val payload = JSONObject()
            .put("machine", machineName.trim())
            .toString()
        when (val res = request("PATCH", "/user/codespaces/$codespaceName", token, payload)) {
            is ApiResult.Error -> res
            is ApiResult.Success -> ApiResult.Success(parseCodespace(JSONObject(res.data)))
        }
    }

    suspend fun updateCodespaceIdleTimeout(
        token: String,
        codespaceName: String,
        idleTimeoutMinutes: Int = DEFAULT_IDLE_TIMEOUT_MINUTES
    ): ApiResult<CodespaceInfo> = withContext(Dispatchers.IO) {
        val clamped = idleTimeoutMinutes.coerceIn(MIN_IDLE_TIMEOUT_MINUTES, MAX_IDLE_TIMEOUT_MINUTES)
        val payload = JSONObject()
            .put("idle_timeout_minutes", clamped)
            .toString()
        when (val res = request("PATCH", "/user/codespaces/$codespaceName", token, payload)) {
            is ApiResult.Error -> res
            is ApiResult.Success -> ApiResult.Success(parseCodespace(JSONObject(res.data)))
        }
    }

    internal fun buildCreateCodespacePayload(
        ref: String? = null,
        machine: String? = null,
        devcontainerPath: String? = null,
        location: String? = null,
        idleTimeoutMinutes: Int? = DEFAULT_IDLE_TIMEOUT_MINUTES,
        includeIdleTimeout: Boolean = true
    ): String = buildJsonObject {
        if (!ref.isNullOrBlank()) {
            put("ref", ref.trim())
        }
        if (!machine.isNullOrBlank()) {
            put("machine", machine.trim())
        }
        if (!devcontainerPath.isNullOrBlank()) {
            put("devcontainer_path", devcontainerPath.trim())
        }
        if (!location.isNullOrBlank()) {
            put("location", location.trim())
        }
        if (includeIdleTimeout && idleTimeoutMinutes != null && idleTimeoutMinutes > 0) {
            put(
                "idle_timeout_minutes",
                idleTimeoutMinutes.coerceIn(MIN_IDLE_TIMEOUT_MINUTES, MAX_IDLE_TIMEOUT_MINUTES)
            )
        }
    }.toString()

    suspend fun createCodespace(
        token: String,
        repoFullName: String,
        ref: String? = null,
        machine: String? = null,
        devcontainerPath: String? = null,
        location: String? = null,
        idleTimeoutMinutes: Int? = DEFAULT_IDLE_TIMEOUT_MINUTES
    ): ApiResult<CodespaceInfo> = withContext(Dispatchers.IO) {
        val parts = repoFullName.trim().split("/")
        if (parts.size != 2 || parts[0].isBlank() || parts[1].isBlank()) {
            return@withContext ApiResult.Error("Repository must be owner/repo")
        }

        var includeIdleTimeout = true
        var lastError: ApiResult.Error? = null
        repeat(3) { attempt ->
            val payload = buildCreateCodespacePayload(
                ref = ref,
                machine = machine,
                devcontainerPath = devcontainerPath,
                location = location,
                idleTimeoutMinutes = idleTimeoutMinutes,
                includeIdleTimeout = includeIdleTimeout
            )
            when (val res = request("POST", "/repos/${parts[0]}/${parts[1]}/codespaces", token, payload)) {
                is ApiResult.Success -> return@withContext ApiResult.Success(parseCodespace(JSONObject(res.data)))
                is ApiResult.Error -> {
                    lastError = res
                    if (res.isQuotaOrLimitError || res.isRateLimited) {
                        return@withContext res
                    }
                    if (includeIdleTimeout && res.code == 422 &&
                        (res.message.contains("idle_timeout", ignoreCase = true) ||
                            res.message.contains("timeout", ignoreCase = true))
                    ) {
                        includeIdleTimeout = false
                        return@repeat
                    }
                    if (res.code !in listOf(409, 422, 502, 503) || attempt == 2) {
                        return@withContext res
                    }
                    delay(1_200L)
                }
            }
        }
        lastError ?: ApiResult.Error("Unable to create Codespace")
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

    suspend fun waitForBranchCommitReady(
        token: String,
        repoFullName: String,
        branch: String,
        expectedSha: String? = null,
        maxAttempts: Int = 14
    ): ApiResult<String> = withContext(Dispatchers.IO) {
        val parts = repoFullName.trim().split("/")
        if (parts.size != 2) return@withContext ApiResult.Error("Repository must be owner/repo")
        val encodedBranch = branch.split("/").joinToString("/") { encode(it) }
        var lastErr = "Branch $branch not initialized yet"
        repeat(maxAttempts) { idx ->
            when (val res = request("GET", "/repos/${parts[0]}/${parts[1]}/git/ref/heads/$encodedBranch", token)) {
                is ApiResult.Success -> {
                    val obj = runCatching { JSONObject(res.data) }.getOrNull()
                    val sha = obj?.optJSONObject("object")?.optString("sha", "").orEmpty()
                    if (sha.isNotBlank() && (expectedSha == null || sha == expectedSha)) {
                        return@withContext ApiResult.Success(sha)
                    }
                    lastErr = "Waiting for commit propagation on $branch..."
                }
                is ApiResult.Error -> {
                    lastErr = res.message
                    if (res.code !in listOf(404, 409, 422, 502, 503)) {
                        return@withContext res
                    }
                }
            }
            if (idx < maxAttempts - 1) delay(750L)
        }
        ApiResult.Error(lastErr)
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
        onStep("Waiting for $branch branch on ${repoInfo.fullName}...")

        val baseHeadRes = waitForBranchCommitReady(
            token = token,
            repoFullName = repoInfo.fullName,
            branch = branch,
            maxAttempts = 8
        )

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

        if (baseHeadRes is ApiResult.Success) {
            val baseCommitSha = baseHeadRes.data
            val treeInfo = getCommitTreeShaAndEntries(token, repoInfo.fullName, baseCommitSha)
            if (treeInfo != null) {
                val (baseTreeSha, existingEntries) = treeInfo
                val changedFiles = templates.filter { file ->
                    val mode = if (file.path.endsWith(".sh")) "100755" else "100644"
                    val expectedBlobSha = computeGitBlobSha1(file.content)
                    val cur = existingEntries[file.path]
                    cur == null || cur.first != expectedBlobSha || cur.second != mode
                }
                val legacyPathsToRemove = buildList {
                    for (legacyPath in listOf(
                        ".persist/sync.sh",
                        ".persist/auto-backup.sh",
                        ".persist/sync.log",
                        ".devcontainer/setup-ssh.sh",
                        ".devcontainer/post-start.sh"
                    )) {
                        if (existingEntries.containsKey(legacyPath)) add(legacyPath)
                    }
                }

                if (changedFiles.isEmpty() && legacyPathsToRemove.isEmpty()) {
                    val verifiedPaths = templates.map { it.path }
                    onStep("Verified ${verifiedPaths.size} persistence files up to date.")
                    return@withContext ApiResult.Success(
                        PersistenceInjectSummary(
                            repoFullName = repoInfo.fullName,
                            branch = branch,
                            isPrivate = repoInfo.isPrivate,
                            filesUpdated = 0,
                            totalFiles = verifiedPaths.size,
                            writtenPaths = emptyList(),
                            verifiedPaths = verifiedPaths,
                            commitSha = baseCommitSha
                        )
                    )
                }

                onStep("Committing ${changedFiles.size.coerceAtLeast(1)} persistence changes atomically...")
                val treeArray = JSONArray()
                for (file in changedFiles) {
                    val mode = if (file.path.endsWith(".sh")) "100755" else "100644"
                    val blobSha = createGitBlob(token, repoInfo.fullName, file.content)
                    if (blobSha is ApiResult.Error) return@withContext blobSha
                    val shaVal = (blobSha as ApiResult.Success).data
                    treeArray.put(
                        JSONObject()
                            .put("path", file.path)
                            .put("mode", mode)
                            .put("type", "blob")
                            .put("sha", shaVal)
                    )
                }
                for (legacyPath in legacyPathsToRemove) {
                    treeArray.put(
                        JSONObject()
                            .put("path", legacyPath)
                            .put("mode", "100644")
                            .put("type", "blob")
                            .put("sha", JSONObject.NULL)
                    )
                }

                val treeBody = JSONObject()
                    .put("base_tree", baseTreeSha)
                    .put("tree", treeArray)
                    .toString()
                val newTreeRes = request("POST", "/repos/${repoInfo.fullName}/git/trees", token, treeBody)
                if (newTreeRes is ApiResult.Error) return@withContext newTreeRes
                val newTreeSha = JSONObject((newTreeRes as ApiResult.Success).data).optString("sha", "")
                if (newTreeSha.isBlank()) {
                    return@withContext ApiResult.Error("GitHub returned empty tree SHA")
                }

                val commitBody = JSONObject()
                    .put("message", "chore(persist): install .devcontainer & .persist architecture")
                    .put("tree", newTreeSha)
                    .put("parents", JSONArray().put(baseCommitSha))
                    .toString()
                val newCommitRes = request("POST", "/repos/${repoInfo.fullName}/git/commits", token, commitBody)
                if (newCommitRes is ApiResult.Error) return@withContext newCommitRes
                val newCommitSha = JSONObject((newCommitRes as ApiResult.Success).data).optString("sha", "")
                if (newCommitSha.isBlank()) {
                    return@withContext ApiResult.Error("GitHub returned empty commit SHA")
                }

                val encodedBranch = branch.split("/").joinToString("/") { encode(it) }
                val patchBody = JSONObject()
                    .put("sha", newCommitSha)
                    .put("force", false)
                    .toString()
                val refRes = request("PATCH", "/repos/${repoInfo.fullName}/git/refs/heads/$encodedBranch", token, patchBody)
                if (refRes is ApiResult.Error) return@withContext refRes

                onStep("Verifying commit ${newCommitSha.take(7)} on $branch...")
                val verifyRes = waitForBranchCommitReady(
                    token = token,
                    repoFullName = repoInfo.fullName,
                    branch = branch,
                    expectedSha = newCommitSha,
                    maxAttempts = 10
                )
                if (verifyRes is ApiResult.Error) return@withContext verifyRes

                val writtenPaths = changedFiles.map { it.path }
                val verifiedPaths = templates.map { it.path }
                return@withContext ApiResult.Success(
                    PersistenceInjectSummary(
                        repoFullName = repoInfo.fullName,
                        branch = branch,
                        isPrivate = repoInfo.isPrivate,
                        filesUpdated = writtenPaths.size,
                        totalFiles = verifiedPaths.size,
                        writtenPaths = writtenPaths,
                        verifiedPaths = verifiedPaths,
                        commitSha = newCommitSha
                    )
                )
            }
        }

        // Sequential Contents API fallback (also supports completely empty uninitialized repos)
        val writtenPaths = mutableListOf<String>()
        var lastCommitSha: String? = null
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
                is ApiResult.Success -> {
                    writtenPaths.add(file.path)
                    if (!putRes.data.isNullOrBlank()) {
                        lastCommitSha = putRes.data
                    }
                }
            }
        }

        val verifyFallback = waitForBranchCommitReady(
            token = token,
            repoFullName = repoInfo.fullName,
            branch = branch,
            expectedSha = lastCommitSha,
            maxAttempts = 8
        )
        if (verifyFallback is ApiResult.Error && writtenPaths.isNotEmpty()) {
            return@withContext verifyFallback
        }

        val verifiedPaths = templates.map { it.path }
        ApiResult.Success(
            PersistenceInjectSummary(
                repoFullName = repoInfo.fullName,
                branch = branch,
                isPrivate = repoInfo.isPrivate,
                filesUpdated = writtenPaths.size,
                totalFiles = verifiedPaths.size,
                writtenPaths = writtenPaths,
                verifiedPaths = verifiedPaths,
                commitSha = lastCommitSha ?: (verifyFallback as? ApiResult.Success)?.data
            )
        )
    }

    private fun computeGitBlobSha1(content: String): String {
        val bytes = content.toByteArray(Charsets.UTF_8)
        val header = "blob ${bytes.size}\u0000".toByteArray(Charsets.UTF_8)
        val digest = MessageDigest.getInstance("SHA-1").apply {
            update(header)
            update(bytes)
        }.digest()
        return digest.joinToString("") { "%02x".format(it) }
    }

    private fun getCommitTreeShaAndEntries(
        token: String,
        repoFullName: String,
        commitSha: String
    ): Pair<String, Map<String, Pair<String, String>>>? {
        val commitRes = request("GET", "/repos/$repoFullName/git/commits/$commitSha", token)
        if (commitRes !is ApiResult.Success) return null
        val treeSha = runCatching { JSONObject(commitRes.data).optJSONObject("tree")?.optString("sha", "") }
            .getOrNull()
            .orEmpty()
        if (treeSha.isBlank()) return null
        val treeRes = request("GET", "/repos/$repoFullName/git/trees/$treeSha?recursive=1", token)
        if (treeRes !is ApiResult.Success) return treeSha to emptyMap()
        val entries = mutableMapOf<String, Pair<String, String>>()
        val arr = runCatching { JSONObject(treeRes.data).optJSONArray("tree") }.getOrNull() ?: JSONArray()
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val path = item.optString("path", "")
            val sha = item.optString("sha", "")
            val mode = item.optString("mode", "100644")
            if (path.isNotBlank() && sha.isNotBlank()) {
                entries[path] = sha to mode
            }
        }
        return treeSha to entries
    }

    private fun createGitBlob(
        token: String,
        repoFullName: String,
        content: String
    ): ApiResult<String> {
        val b64 = Base64.getEncoder().encodeToString(content.toByteArray(Charsets.UTF_8))
        val body = JSONObject()
            .put("content", b64)
            .put("encoding", "base64")
            .toString()
        return when (val res = request("POST", "/repos/$repoFullName/git/blobs", token, body)) {
            is ApiResult.Error -> res
            is ApiResult.Success -> {
                val sha = JSONObject(res.data).optString("sha", "")
                if (sha.isBlank()) ApiResult.Error("Failed to create git blob")
                else ApiResult.Success(sha)
            }
        }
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
    ): ApiResult<String?> {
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
            is ApiResult.Success -> {
                val commitSha = runCatching {
                    JSONObject(res.data).optJSONObject("commit")?.optString("sha", "")
                }.getOrNull()?.takeIf { it.isNotBlank() }
                ApiResult.Success(commitSha)
            }
        }
    }

    internal fun parseMachinesResponse(body: String): List<CodespaceMachine> {
        val root = runCatching { Json.parseToJsonElement(body).jsonObject }.getOrNull() ?: return emptyList()
        val arr = runCatching { root["machines"]?.jsonArray }.getOrNull() ?: return emptyList()
        return buildList {
            for (el in arr) {
                val m = runCatching { el.jsonObject }.getOrNull() ?: continue
                val name = m["name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                if (name.isBlank()) continue
                val memoryBytes = m["memory_in_bytes"]?.jsonPrimitive?.longOrNull ?: 0L
                val storageBytes = m["storage_in_bytes"]?.jsonPrimitive?.longOrNull ?: 0L
                add(
                    CodespaceMachine(
                        name = name,
                        displayName = m["display_name"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: name,
                        operatingSystem = m["operating_system"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: "linux",
                        cpus = m["cpus"]?.jsonPrimitive?.intOrNull ?: 2,
                        memoryGb = (memoryBytes / (1024L * 1024L * 1024L)).toInt().coerceAtLeast(1),
                        storageGb = (storageBytes / (1024L * 1024L * 1024L)).toInt().coerceAtLeast(1),
                        prebuildAvailability = m["prebuild_availability"]?.jsonPrimitive?.contentOrNull ?: "none"
                    )
                )
            }
        }
    }

    internal fun parseCodespace(obj: JSONObject): CodespaceInfo {
        val repoObj = obj.optJSONObject("repository")
        val gitObj = obj.optJSONObject("git_status")
        val machineObj = obj.optJSONObject("machine")
        val memoryBytes = machineObj?.optLong("memory_in_bytes", 0L) ?: 0L
        val storageBytes = machineObj?.optLong("storage_in_bytes", 0L) ?: 0L

        val rawStateStr = obj.optString("state", "").ifBlank { "Unknown" }
        return CodespaceInfo(
            id = obj.optLong("id", 0L),
            name = obj.optString("name", ""),
            displayName = obj.optString("display_name").ifBlank { obj.optString("name", "") },
            repoFullName = repoObj?.optString("full_name", "") ?: "",
            branch = gitObj?.optString("ref", "main") ?: "main",
            state = CodespaceState.fromApi(rawStateStr),
            machineName = machineObj?.optString("display_name", "Standard") ?: "Standard",
            cpus = machineObj?.optInt("cpus", 2) ?: 2,
            memoryGb = (memoryBytes / (1024L * 1024L * 1024L)).toInt().coerceAtLeast(1),
            storageGb = (storageBytes / (1024L * 1024L * 1024L)).toInt().coerceAtLeast(1),
            webUrl = obj.optString("web_url", ""),
            idleTimeoutMinutes = obj.optInt("idle_timeout_minutes", DEFAULT_IDLE_TIMEOUT_MINUTES),
            lastUsedAt = obj.optString("last_used_at", ""),
            repoPrivate = repoObj?.optBoolean("private", true) ?: true,
            rawState = rawStateStr,
            machineCode = machineObj?.optString("name", "") ?: ""
        )
    }

    suspend fun syncCodespaceSecrets(
        token: String,
        persistKey: String,
        repoFullName: String? = null
    ): CodespaceSecretsSyncResult = withContext(Dispatchers.IO) {
        if (token.isBlank()) {
            return@withContext CodespaceSecretsSyncResult(
                persistKeySynced = false,
                tokenSynced = false,
                notes = listOf("GitHub sign-in required for Codespaces secret sync.")
            )
        }
        val notes = mutableListOf<String>()
        var persistKeySynced = false
        var tokenSynced = false

        val cleanRepo = repoFullName?.trim()?.takeIf { it.contains("/") }
        var repoId: Long? = null
        if (cleanRepo != null) {
            val parts = cleanRepo.split("/", limit = 2)
            val owner = encode(parts[0].trim())
            val repo = encode(parts[1].trim())
            val repoObjRes = request("GET", "/repos/$owner/$repo", token)
            if (repoObjRes is ApiResult.Success) {
                repoId = runCatching { JSONObject(repoObjRes.data).optLong("id", 0L) }
                    .getOrNull()
                    ?.takeIf { it > 0L }
            }
        }

        val scopesToTry = buildList {
            if (cleanRepo != null) {
                val parts = cleanRepo.split("/", limit = 2)
                val owner = encode(parts[0].trim())
                val repo = encode(parts[1].trim())
                add("/repos/$owner/$repo/codespaces/secrets" to null)
            }
            add("/user/codespaces/secrets" to repoId)
        }

        for ((scopePrefix, targetRepoId) in scopesToTry) {
            val pubKeyRes = fetchPublicKeyForSecrets(token, scopePrefix)
            if (pubKeyRes !is ApiResult.Success) {
                val errMsg = (pubKeyRes as ApiResult.Error).message
                notes.add("Secrets key ($scopePrefix): ${redactSensitive(errMsg, token, persistKey)}")
                continue
            }
            val (keyId, publicKeyB64) = pubKeyRes.data

            if (persistKey.isNotBlank()) {
                val keyPut = upsertEncryptedSecret(
                    token = token,
                    scopePrefix = scopePrefix,
                    secretName = "CODESPACE_PERSIST_KEY",
                    secretPlaintext = persistKey,
                    keyId = keyId,
                    publicKeyB64 = publicKeyB64,
                    selectedRepoId = targetRepoId
                )
                if (keyPut is ApiResult.Success) {
                    persistKeySynced = true
                } else if (keyPut is ApiResult.Error) {
                    notes.add("CODESPACE_PERSIST_KEY ($scopePrefix): ${redactSensitive(keyPut.message, token, persistKey)}")
                }
            }

            // Try GITHUB_TOKEN first; if GitHub reserves the GITHUB_* secret prefix (HTTP 422), also set CODESPACE_GIT_TOKEN
            val ghTokPut = upsertEncryptedSecret(
                token = token,
                scopePrefix = scopePrefix,
                secretName = "GITHUB_TOKEN",
                secretPlaintext = token,
                keyId = keyId,
                publicKeyB64 = publicKeyB64,
                selectedRepoId = targetRepoId
            )
            if (ghTokPut is ApiResult.Success) {
                tokenSynced = true
            } else if (ghTokPut is ApiResult.Error) {
                if (ghTokPut.code != 422) {
                    notes.add("GITHUB_TOKEN ($scopePrefix): ${redactSensitive(ghTokPut.message, token, persistKey)}")
                }
            }

            val altTokPut = upsertEncryptedSecret(
                token = token,
                scopePrefix = scopePrefix,
                secretName = "CODESPACE_GIT_TOKEN",
                secretPlaintext = token,
                keyId = keyId,
                publicKeyB64 = publicKeyB64,
                selectedRepoId = targetRepoId
            )
            if (altTokPut is ApiResult.Success) {
                tokenSynced = true
            } else if (altTokPut is ApiResult.Error && ghTokPut is ApiResult.Error) {
                notes.add("CODESPACE_GIT_TOKEN ($scopePrefix): ${redactSensitive(altTokPut.message, token, persistKey)}")
            }
        }

        CodespaceSecretsSyncResult(
            persistKeySynced = persistKeySynced,
            tokenSynced = tokenSynced,
            notes = notes
        )
    }

    private fun fetchPublicKeyForSecrets(token: String, scopePrefix: String): ApiResult<Pair<String, String>> {
        return when (val res = request("GET", "$scopePrefix/public-key", token)) {
            is ApiResult.Error -> res
            is ApiResult.Success -> {
                val obj = runCatching { JSONObject(res.data) }.getOrNull()
                    ?: return ApiResult.Error("Malformed Codespaces public key JSON")
                val keyId = obj.optString("key_id", "").trim()
                val key = obj.optString("key", "").trim()
                if (keyId.isBlank() || key.isBlank()) {
                    ApiResult.Error("GitHub returned empty Codespaces public key")
                } else {
                    ApiResult.Success(keyId to key)
                }
            }
        }
    }

    private fun upsertEncryptedSecret(
        token: String,
        scopePrefix: String,
        secretName: String,
        secretPlaintext: String,
        keyId: String,
        publicKeyB64: String,
        selectedRepoId: Long?
    ): ApiResult<Unit> {
        val sealedB64 = runCatching { sealSecretForGitHub(publicKeyB64, secretPlaintext) }
            .getOrElse { return ApiResult.Error("Secret encryption error: ${it.message}") }
        val payloadObj = JSONObject()
            .put("encrypted_value", sealedB64)
            .put("key_id", keyId)
        if (scopePrefix.startsWith("/user/") && selectedRepoId != null) {
            payloadObj.put("selected_repository_ids", JSONArray().put(selectedRepoId))
        }
        return when (val res = request("PUT", "$scopePrefix/$secretName", token, payloadObj.toString())) {
            is ApiResult.Success -> ApiResult.Success(Unit)
            is ApiResult.Error -> {
                if (res.code == 422 && scopePrefix.startsWith("/user/") && selectedRepoId != null) {
                    val fallbackObj = JSONObject()
                        .put("encrypted_value", sealedB64)
                        .put("key_id", keyId)
                    when (val retry = request("PUT", "$scopePrefix/$secretName", token, fallbackObj.toString())) {
                        is ApiResult.Success -> ApiResult.Success(Unit)
                        is ApiResult.Error -> retry
                    }
                } else {
                    res
                }
            }
        }
    }

    suspend fun verifyPersistSnapshotOnRemote(
        token: String,
        repoFullName: String,
        branch: String = "main"
    ): ApiResult<PersistRemoteVerification> = withContext(Dispatchers.IO) {
        val parts = repoFullName.trim().split("/")
        if (parts.size != 2 || parts[0].isBlank() || parts[1].isBlank()) {
            return@withContext ApiResult.Error("Repository must be owner/repo")
        }
        val cleanBranch = branch.trim().ifBlank { "main" }
        val encodedBranch = encode(cleanBranch)
        val owner = encode(parts[0].trim())
        val repo = encode(parts[1].trim())

        var syncSha: String? = null
        var syncMsg: String? = null
        val commitsRes = request("GET", "/repos/$owner/$repo/commits?sha=$encodedBranch&per_page=8", token)
        if (commitsRes is ApiResult.Success) {
            val arr = runCatching { JSONArray(commitsRes.data) }.getOrNull() ?: JSONArray()
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val msg = item.optJSONObject("commit")?.optString("message", "")?.trim().orEmpty()
                if (msg.contains("chore(persist): sync snapshot", ignoreCase = true)) {
                    syncSha = item.optString("sha", "").ifBlank { null }
                    syncMsg = msg
                    break
                }
            }
        } else if (commitsRes is ApiResult.Error && commitsRes.code == 401) {
            return@withContext commitsRes
        }

        val manifestRes = getRepoFileContentAndSha(
            token = token,
            repoFullName = "${parts[0].trim()}/${parts[1].trim()}",
            branch = cleanBranch,
            filePath = ".persist/manifest.json"
        )
        if (manifestRes is ApiResult.Error) {
            return@withContext ApiResult.Error(redactSensitive(manifestRes.message, token), manifestRes.code)
        }
        val manifestText = (manifestRes as ApiResult.Success).data.first
        val manifestJson = manifestText?.let { runCatching { JSONObject(it) }.getOrNull() }
        val manifestFound = manifestJson != null
        val secretsEncrypted = manifestJson?.optBoolean("secretsEncrypted", false) ?: false
        val homeSha256 = manifestJson?.optString("homeSha256", "")?.takeIf { it.isNotBlank() }
        val updatedAt = manifestJson?.optString("updatedAt", "")?.takeIf { it.isNotBlank() }

        ApiResult.Success(
            PersistRemoteVerification(
                commitSha = syncSha,
                commitMessage = syncMsg,
                hasSyncCommit = !syncSha.isNullOrBlank(),
                manifestFound = manifestFound,
                secretsEncrypted = secretsEncrypted,
                homeSha256 = homeSha256,
                updatedAt = updatedAt
            )
        )
    }

    internal fun sealSecretForGitHub(publicKeyBase64: String, plaintext: String): String {
        val recipientPk = Base64.getDecoder().decode(publicKeyBase64.trim())
        require(recipientPk.size == 32) { "Expected 32-byte X25519 public key, got ${recipientPk.size}" }
        val sealed = sealBoxBytes(recipientPk, plaintext.toByteArray(Charsets.UTF_8))
        return Base64.getEncoder().encodeToString(sealed)
    }

    internal fun sealBoxBytes(
        recipientPublicKey: ByteArray,
        plaintext: ByteArray,
        ephemeralPrivateKeyOverride: ByteArray? = null
    ): ByteArray {
        require(recipientPublicKey.size == 32) { "Recipient key must be 32 bytes" }
        val esk = if (ephemeralPrivateKeyOverride != null) {
            require(ephemeralPrivateKeyOverride.size == 32) { "Ephemeral private key must be 32 bytes" }
            ephemeralPrivateKeyOverride.copyOf()
        } else {
            ByteArray(32).also { X25519.generatePrivateKey(SecureRandom(), it) }
        }
        val epk = ByteArray(32)
        X25519.generatePublicKey(esk, 0, epk, 0)

        val sharedDh = ByteArray(32)
        X25519.calculateAgreement(esk, 0, recipientPublicKey, 0, sharedDh, 0)
        require(!sharedDh.all { it == 0.toByte() }) { "Invalid X25519 key agreement" }

        val kBox = hsalsa20(sharedDh, ByteArray(16))

        val blake = Blake2bDigest(192)
        blake.update(epk, 0, epk.size)
        blake.update(recipientPublicKey, 0, recipientPublicKey.size)
        val nonce = ByteArray(24)
        blake.doFinal(nonce, 0)

        val boxed = xsalsa20Poly1305Encrypt(plaintext, nonce, kBox)
        return epk + boxed
    }

    internal fun unsealBoxBytes(
        recipientPrivateKey: ByteArray,
        recipientPublicKey: ByteArray,
        sealedBox: ByteArray
    ): ByteArray {
        require(recipientPrivateKey.size == 32 && recipientPublicKey.size == 32)
        require(sealedBox.size >= 48) { "Sealed box too short (${sealedBox.size} bytes)" }
        val epk = sealedBox.copyOfRange(0, 32)
        val mac = sealedBox.copyOfRange(32, 48)
        val ciphertext = sealedBox.copyOfRange(48, sealedBox.size)

        val sharedDh = ByteArray(32)
        X25519.calculateAgreement(recipientPrivateKey, 0, epk, 0, sharedDh, 0)
        val kBox = hsalsa20(sharedDh, ByteArray(16))

        val blake = Blake2bDigest(192)
        blake.update(epk, 0, epk.size)
        blake.update(recipientPublicKey, 0, recipientPublicKey.size)
        val nonce = ByteArray(24)
        blake.doFinal(nonce, 0)

        val input = ByteArray(32 + ciphertext.size)
        ciphertext.copyInto(input, destinationOffset = 32)
        val output = ByteArray(input.size)
        val engine = XSalsa20Engine()
        engine.init(true, ParametersWithIV(KeyParameter(kBox), nonce))
        engine.processBytes(input, 0, input.size, output, 0)

        val polyKey = output.copyOfRange(0, 32)
        val plaintext = output.copyOfRange(32, output.size)

        val computedMac = ByteArray(16)
        val poly = Poly1305()
        poly.init(KeyParameter(polyKey))
        poly.update(ciphertext, 0, ciphertext.size)
        poly.doFinal(computedMac, 0)

        require(MessageDigest.isEqual(mac, computedMac)) { "Poly1305 tag verification failed" }
        return plaintext
    }

    private fun xsalsa20Poly1305Encrypt(plaintext: ByteArray, nonce24: ByteArray, key32: ByteArray): ByteArray {
        val input = ByteArray(32 + plaintext.size)
        plaintext.copyInto(input, destinationOffset = 32)
        val output = ByteArray(input.size)
        val engine = XSalsa20Engine()
        engine.init(true, ParametersWithIV(KeyParameter(key32), nonce24))
        engine.processBytes(input, 0, input.size, output, 0)

        val polyKey = output.copyOfRange(0, 32)
        val ciphertext = output.copyOfRange(32, output.size)

        val mac = ByteArray(16)
        val poly = Poly1305()
        poly.init(KeyParameter(polyKey))
        poly.update(ciphertext, 0, ciphertext.size)
        poly.doFinal(mac, 0)

        return mac + ciphertext
    }

    private fun hsalsa20(key32: ByteArray, in16: ByteArray): ByteArray {
        val x = IntArray(16)
        x[0] = 0x61707865
        x[5] = 0x3320646e
        x[10] = 0x79622d32
        x[15] = 0x6b206574
        x[1] = le32(key32, 0)
        x[2] = le32(key32, 4)
        x[3] = le32(key32, 8)
        x[4] = le32(key32, 12)
        x[11] = le32(key32, 16)
        x[12] = le32(key32, 20)
        x[13] = le32(key32, 24)
        x[14] = le32(key32, 28)
        x[6] = le32(in16, 0)
        x[7] = le32(in16, 4)
        x[8] = le32(in16, 8)
        x[9] = le32(in16, 12)

        repeat(10) {
            // Column rounds
            x[4] = x[4] xor Integer.rotateLeft(x[0] + x[12], 7)
            x[8] = x[8] xor Integer.rotateLeft(x[4] + x[0], 9)
            x[12] = x[12] xor Integer.rotateLeft(x[8] + x[4], 13)
            x[0] = x[0] xor Integer.rotateLeft(x[12] + x[8], 18)

            x[9] = x[9] xor Integer.rotateLeft(x[5] + x[1], 7)
            x[13] = x[13] xor Integer.rotateLeft(x[9] + x[5], 9)
            x[1] = x[1] xor Integer.rotateLeft(x[13] + x[9], 13)
            x[5] = x[5] xor Integer.rotateLeft(x[1] + x[13], 18)

            x[14] = x[14] xor Integer.rotateLeft(x[10] + x[6], 7)
            x[2] = x[2] xor Integer.rotateLeft(x[14] + x[10], 9)
            x[6] = x[6] xor Integer.rotateLeft(x[2] + x[14], 13)
            x[10] = x[10] xor Integer.rotateLeft(x[6] + x[2], 18)

            x[3] = x[3] xor Integer.rotateLeft(x[15] + x[11], 7)
            x[7] = x[7] xor Integer.rotateLeft(x[3] + x[15], 9)
            x[11] = x[11] xor Integer.rotateLeft(x[7] + x[3], 13)
            x[15] = x[15] xor Integer.rotateLeft(x[11] + x[7], 18)

            // Row rounds
            x[1] = x[1] xor Integer.rotateLeft(x[0] + x[3], 7)
            x[2] = x[2] xor Integer.rotateLeft(x[1] + x[0], 9)
            x[3] = x[3] xor Integer.rotateLeft(x[2] + x[1], 13)
            x[0] = x[0] xor Integer.rotateLeft(x[3] + x[2], 18)

            x[6] = x[6] xor Integer.rotateLeft(x[5] + x[4], 7)
            x[7] = x[7] xor Integer.rotateLeft(x[6] + x[5], 9)
            x[4] = x[4] xor Integer.rotateLeft(x[7] + x[6], 13)
            x[5] = x[5] xor Integer.rotateLeft(x[4] + x[7], 18)

            x[11] = x[11] xor Integer.rotateLeft(x[10] + x[9], 7)
            x[8] = x[8] xor Integer.rotateLeft(x[11] + x[10], 9)
            x[9] = x[9] xor Integer.rotateLeft(x[8] + x[11], 13)
            x[10] = x[10] xor Integer.rotateLeft(x[9] + x[8], 18)

            x[12] = x[12] xor Integer.rotateLeft(x[15] + x[14], 7)
            x[13] = x[13] xor Integer.rotateLeft(x[12] + x[15], 9)
            x[14] = x[14] xor Integer.rotateLeft(x[13] + x[12], 13)
            x[15] = x[15] xor Integer.rotateLeft(x[14] + x[13], 18)
        }

        val out = ByteArray(32)
        writeLe32(x[0], out, 0)
        writeLe32(x[5], out, 4)
        writeLe32(x[10], out, 8)
        writeLe32(x[15], out, 12)
        writeLe32(x[6], out, 16)
        writeLe32(x[7], out, 20)
        writeLe32(x[8], out, 24)
        writeLe32(x[9], out, 28)
        return out
    }

    private fun le32(src: ByteArray, off: Int): Int {
        return (src[off].toInt() and 0xff) or
            ((src[off + 1].toInt() and 0xff) shl 8) or
            ((src[off + 2].toInt() and 0xff) shl 16) or
            ((src[off + 3].toInt() and 0xff) shl 24)
    }

    private fun writeLe32(value: Int, dst: ByteArray, off: Int) {
        dst[off] = (value and 0xff).toByte()
        dst[off + 1] = ((value ushr 8) and 0xff).toByte()
        dst[off + 2] = ((value ushr 16) and 0xff).toByte()
        dst[off + 3] = ((value ushr 24) and 0xff).toByte()
    }

    fun redactSensitive(text: String, vararg secrets: String): String {
        if (text.isEmpty()) return text
        var clean = text
        for (secret in secrets) {
            val trimmed = secret.trim()
            if (trimmed.length >= 4) {
                clean = clean.replace(trimmed, "***")
            }
        }
        clean = clean
            .replace(Regex("""github_pat_[A-Za-z0-9_]{8,}"""), "github_pat_***")
            .replace(Regex("""\bgh[pouasr]_[A-Za-z0-9_]{8,}\b"""), "gh***")
            .replace(Regex("""x-access-token:[^@\s"']+"""), "x-access-token:***")
            .replace(Regex("""(?i)(Authorization:\s*Bearer\s+)[^\s"']+"""), "$1***")
            .replace(Regex("""(?i)\b(CODESPACE_PERSIST_KEY|GITHUB_TOKEN|CODESPACE_GIT_TOKEN|PERSIST_PASSKEY)\s*=\s*[^\s"']+"""), "$1=***")
        return clean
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
                val msg = parseApiErrorMessage(body, code)
                ApiResult.Error(redactSensitive(msg, token), code)
            }
        } catch (e: Exception) {
            val formatted = formatNetworkError(e, fallback = "Network request failed")
            ApiResult.Error(
                message = redactSensitive(formatted, token),
                isNetworkError = isConnectivityException(e)
            )
        } finally {
            conn?.disconnect()
        }
    }

    private fun isConnectivityException(e: Throwable): Boolean {
        return e is UnknownHostException ||
            e is NoRouteToHostException ||
            e is ConnectException ||
            e is SocketTimeoutException ||
            e is SocketException ||
            e is IOException && (
                e.message?.contains("Unable to resolve host", ignoreCase = true) == true ||
                    e.message?.contains("Network is unreachable", ignoreCase = true) == true ||
                    e.message?.contains("Software caused connection abort", ignoreCase = true) == true
                )
    }

    private fun formatNetworkError(e: Throwable, fallback: String): String {
        val msg = e.message.orEmpty()
        return when {
            e is UnknownHostException ||
                e is NoRouteToHostException ||
                msg.contains("Unable to resolve host", ignoreCase = true) ||
                msg.contains("No address associated with hostname", ignoreCase = true) ||
                msg.contains("Network is unreachable", ignoreCase = true) ->
                "No internet connection"
            e is SocketTimeoutException ->
                "Connection timed out"
            msg.isNotBlank() -> msg
            else -> fallback
        }
    }

    private fun encode(value: String): String = URLEncoder.encode(value, "UTF-8")
}
