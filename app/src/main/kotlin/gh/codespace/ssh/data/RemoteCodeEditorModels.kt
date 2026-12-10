package gh.codespace.ssh.data

data class CodeEditorState(
    val remotePath: String,
    val fileName: String,
    val initialContent: String = "",
    val content: String = "",
    val isNewFile: Boolean = false,
    val isLoading: Boolean = false,
    val isSaving: Boolean = false,
    val wordWrap: Boolean = false,
    val errorMessage: String? = null
) {
    val isDirty: Boolean
        get() = isNewFile || content != initialContent

    val lineCount: Int
        get() = if (content.isEmpty()) 1 else content.count { it == '\n' } + 1

    val languageLabel: String
        get() = RemoteFileTypeClassifier.detectLanguageLabel(fileName)
}

object RemoteFileTypeClassifier {

    private val binaryExtensions = setOf(
        // Audio
        "mp3", "wav", "ogg", "flac", "aac", "m4a", "opus", "wma", "mid", "midi",
        // Video
        "mp4", "mkv", "webm", "avi", "mov", "flv", "wmv", "m4v", "3gp",
        // Archives & Packages
        "zip", "apks", "apk", "aab", "tar", "gz", "tgz", "bz2", "tbz2", "xz", "txz",
        "7z", "rar", "zst", "deb", "rpm", "jar", "war", "ear", "iso", "dmg",
        // Images
        "png", "jpg", "jpeg", "gif", "webp", "bmp", "ico", "heic", "heif", "tiff", "tif", "avif", "psd",
        // Compiled binaries, fonts, office docs, SQLite/encrypted vaults
        "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "odt",
        "db", "sqlite", "sqlite3", "db-wal", "db-shm",
        "so", "dll", "exe", "bin", "o", "a", "class", "dex", "pyc", "pyo", "wasm",
        "ttf", "otf", "woff", "woff2", "eot", "enc"
    )

    private val editableExtensions = setOf(
        "html", "htm", "css", "scss", "sass", "less",
        "js", "mjs", "cjs", "jsx", "ts", "mts", "cts", "tsx",
        "json", "jsonc", "jsonl", "ndjson",
        "md", "markdown", "mdx", "rst", "adoc", "tex",
        "sh", "bash", "zsh", "fish", "ksh",
        "py", "pyw", "pyi", "kt", "kts", "java", "gradle",
        "xml", "xsl", "xsd", "plist", "svg",
        "yml", "yaml", "toml", "env", "ini", "cfg", "conf", "config", "properties",
        "txt", "log", "csv", "tsv", "sql",
        "c", "h", "cpp", "hpp", "cc", "hh", "rs", "go", "mod", "sum",
        "rb", "php", "pl", "lua", "r", "swift", "dart",
        "vue", "svelte", "astro", "graphql", "gql", "proto",
        "tf", "tfvars", "hcl", "dockerfile", "makefile", "cmake",
        "gitignore", "gitattributes", "gitmodules", "editorconfig",
        "eslintrc", "prettierrc", "babelrc", "npmrc", "nvmrc", "lock",
        "patch", "diff"
    )

    fun isEditableCodeOrTextFile(fileName: String, sizeBytes: Long = 0L): Boolean {
        if (fileName.isBlank()) return false
        val trimmed = fileName.trim()
        val lower = trimmed.lowercase()
        if (lower.endsWith(".tar.gz") || lower.endsWith(".tar.bz2") || lower.endsWith(".tar.xz") ||
            lower.endsWith(".db-wal") || lower.endsWith(".db-shm")
        ) {
            return false
        }
        val dotIndex = lower.lastIndexOf('.')
        // Dotfiles with no secondary extension (e.g. .env, .bashrc, .gitignore, .profile, .zshrc)
        if (dotIndex <= 0) {
            val bare = lower.removePrefix(".")
            return bare !in binaryExtensions
        }
        val ext = lower.substring(dotIndex + 1)
        if (ext in binaryExtensions) return false
        if (ext in editableExtensions) return true
        // Fallback: allow custom config extensions if not binary and reasonably sized
        return sizeBytes <= 2 * 1024 * 1024L && ext !in binaryExtensions
    }

    fun isExplicitBinaryOrMedia(fileName: String): Boolean = !isEditableCodeOrTextFile(fileName, 0L)

    fun detectLanguageLabel(fileName: String): String {
        val lower = fileName.trim().lowercase()
        val dotIndex = lower.lastIndexOf('.')
        if (dotIndex <= 0) {
            return when (lower) {
                "dockerfile" -> "Dockerfile"
                "makefile", "gnumakefile" -> "Makefile"
                ".bashrc", ".bash_profile", ".profile", ".zshrc" -> "Shell"
                ".env" -> "ENV"
                else -> "Text"
            }
        }
        return when (lower.substring(dotIndex + 1)) {
            "kt", "kts" -> "Kotlin"
            "java" -> "Java"
            "py", "pyw", "pyi" -> "Python"
            "js", "mjs", "cjs", "jsx" -> "JavaScript"
            "ts", "mts", "cts", "tsx" -> "TypeScript"
            "html", "htm" -> "HTML"
            "css", "scss", "sass", "less" -> "CSS"
            "json", "jsonc", "jsonl" -> "JSON"
            "md", "markdown", "mdx" -> "Markdown"
            "sh", "bash", "zsh", "fish" -> "Shell"
            "xml", "svg", "plist" -> "XML"
            "yml", "yaml" -> "YAML"
            "toml" -> "TOML"
            "env" -> "ENV"
            "sql" -> "SQL"
            "go" -> "Go"
            "rs" -> "Rust"
            "c", "h", "cpp", "hpp" -> "C/C++"
            "ini", "conf", "cfg", "properties" -> "Config"
            else -> "Text"
        }
    }
}
