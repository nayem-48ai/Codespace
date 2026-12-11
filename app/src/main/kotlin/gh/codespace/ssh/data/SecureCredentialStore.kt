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

    fun getSshKeyPassphrase(): String = prefs.getString(KEY_SSH_KEY_PASSPHRASE, "") ?: ""

    fun saveSshKeyPassphrase(passphrase: String) {
        prefs.edit().putString(KEY_SSH_KEY_PASSPHRASE, passphrase).apply()
    }

    fun getTerminalFontSizeSp(): Float {
        migrateLegacyAutoFitDefaultIfNeeded()
        return prefs.getFloat(KEY_TERMINAL_FONT_SIZE_SP, DEFAULT_TERMINAL_FONT_SIZE_SP).coerceIn(6.5f, 18.0f)
    }

    fun saveTerminalFontSizeSp(sizeSp: Float) {
        prefs.edit()
            .putBoolean(KEY_FONT_DEFAULT_V2_MIGRATED, true)
            .putFloat(KEY_TERMINAL_FONT_SIZE_SP, sizeSp.coerceIn(6.5f, 18.0f))
            .apply()
    }

    fun getTerminalAutoFit(): Boolean {
        migrateLegacyAutoFitDefaultIfNeeded()
        return prefs.getBoolean(KEY_TERMINAL_AUTO_FIT, false)
    }

    fun saveTerminalAutoFit(autoFit: Boolean) {
        prefs.edit()
            .putBoolean(KEY_FONT_DEFAULT_V2_MIGRATED, true)
            .putBoolean(KEY_TERMINAL_AUTO_FIT, autoFit)
            .apply()
    }

    private fun migrateLegacyAutoFitDefaultIfNeeded() {
        if (prefs.getBoolean(KEY_FONT_DEFAULT_V2_MIGRATED, false)) return
        val editor = prefs.edit().putBoolean(KEY_FONT_DEFAULT_V2_MIGRATED, true)
        if (prefs.getBoolean(KEY_TERMINAL_AUTO_FIT, false)) {
            editor.putBoolean(KEY_TERMINAL_AUTO_FIT, false)
            editor.putFloat(KEY_TERMINAL_FONT_SIZE_SP, DEFAULT_TERMINAL_FONT_SIZE_SP)
        }
        editor.apply()
    }

    fun getTerminalTextColorArgb(): Int =
        prefs.getInt(KEY_TERMINAL_TEXT_COLOR_ARGB, DEFAULT_TERMINAL_TEXT_COLOR_ARGB)

    fun saveTerminalTextColorArgb(argb: Int) {
        prefs.edit().putInt(KEY_TERMINAL_TEXT_COLOR_ARGB, argb).apply()
    }

    companion object {
        const val DEFAULT_TERMINAL_FONT_SIZE_SP = 10.0f
        const val DEFAULT_TERMINAL_TEXT_COLOR_ARGB = 0xFFE6EDF3.toInt()

        private const val KEY_GITHUB_TOKEN = "github_oauth_token"
        private const val KEY_USER_LOGIN = "github_user_login"
        private const val KEY_USER_NAME = "github_user_name"
        private const val KEY_USER_AVATAR = "github_user_avatar"
        private const val KEY_ACTIVE_CODESPACE = "active_codespace"
        private const val KEY_LOCAL_TREE_URI = "local_tree_uri"
        private const val KEY_PERSIST_PASSPHRASE = "codespace_persist_passkey"
        private const val KEY_SSH_KEY_PASSPHRASE = "ssh_private_key_passphrase"
        private const val KEY_TERMINAL_FONT_SIZE_SP = "terminal_font_size_sp"
        private const val KEY_TERMINAL_AUTO_FIT = "terminal_auto_fit"
        private const val KEY_FONT_DEFAULT_V2_MIGRATED = "terminal_font_default_10sp_migrated"
        private const val KEY_TERMINAL_TEXT_COLOR_ARGB = "terminal_text_color_argb"
    }
}
