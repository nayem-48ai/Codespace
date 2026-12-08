package gh.codespace.ssh.data

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

class SecureCredentialStore(context: Context) {

    private val appContext = context.applicationContext

    private val prefs: SharedPreferences by lazy {
        runCatching {
            val masterKey = MasterKey.Builder(appContext)
                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                .build()
            EncryptedSharedPreferences.create(
                appContext,
                "codespace_secure_prefs",
                masterKey,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
            )
        }.getOrElse {
            appContext.getSharedPreferences("codespace_fallback_prefs", Context.MODE_PRIVATE)
        }
    }

    fun getGitHubToken(): String = prefs.getString(KEY_GITHUB_TOKEN, "") ?: ""

    fun saveGitHubToken(token: String) {
        prefs.edit().putString(KEY_GITHUB_TOKEN, token.trim()).apply()
    }

    fun clearAuth() {
        prefs.edit()
            .remove(KEY_GITHUB_TOKEN)
            .remove(KEY_USER_LOGIN)
            .remove(KEY_USER_NAME)
            .remove(KEY_USER_AVATAR)
            .remove(KEY_ACTIVE_CODESPACE)
            .apply()
    }

    fun saveUser(user: GitHubUser) {
        prefs.edit()
            .putString(KEY_USER_LOGIN, user.login)
            .putString(KEY_USER_NAME, user.name)
            .putString(KEY_USER_AVATAR, user.avatarUrl)
            .apply()
    }

    fun getCachedUser(): GitHubUser? {
        val login = prefs.getString(KEY_USER_LOGIN, "") ?: ""
        if (login.isBlank()) return null
        return GitHubUser(
            login = login,
            name = prefs.getString(KEY_USER_NAME, login) ?: login,
            avatarUrl = prefs.getString(KEY_USER_AVATAR, "") ?: ""
        )
    }

    fun getLastActiveCodespace(): String = prefs.getString(KEY_ACTIVE_CODESPACE, "") ?: ""

    fun saveLastActiveCodespace(name: String) {
        prefs.edit().putString(KEY_ACTIVE_CODESPACE, name.trim()).apply()
    }

    fun getLocalFolderUri(): String = prefs.getString(KEY_LOCAL_TREE_URI, "") ?: ""

    fun saveLocalFolderUri(uriString: String) {
        prefs.edit().putString(KEY_LOCAL_TREE_URI, uriString).apply()
    }

    fun getOrCreatePersistKey(): String {
        val existing = prefs.getString(KEY_PERSIST_PASSPHRASE, "") ?: ""
        if (existing.isNotBlank()) return existing
        val alphabet = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789"
        val rnd = java.security.SecureRandom()
        val generated = buildString(32) {
            repeat(32) { append(alphabet[rnd.nextInt(alphabet.length)]) }
        }
        prefs.edit().putString(KEY_PERSIST_PASSPHRASE, generated).apply()
        return generated
    }

    fun savePersistKey(key: String) {
        val cleaned = key.trim()
        if (cleaned.isNotEmpty()) {
            prefs.edit().putString(KEY_PERSIST_PASSPHRASE, cleaned).apply()
        }
    }

    companion object {
        private const val KEY_GITHUB_TOKEN = "github_oauth_token"
        private const val KEY_USER_LOGIN = "github_user_login"
        private const val KEY_USER_NAME = "github_user_name"
        private const val KEY_USER_AVATAR = "github_user_avatar"
        private const val KEY_ACTIVE_CODESPACE = "active_codespace"
        private const val KEY_LOCAL_TREE_URI = "local_tree_uri"
        private const val KEY_PERSIST_PASSPHRASE = "codespace_persist_passkey"
    }
}
