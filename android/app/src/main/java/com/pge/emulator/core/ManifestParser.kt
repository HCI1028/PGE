package com.pge.emulator.core

import java.io.File

class ManifestException(message: String) : Exception(message)

/**
 * Parses and validates main.txt, packages.txt, and editable.txt from an extracted game folder.
 * Mirrors runtime/pge_bootstrap/pge_manifest.py 1:1.
 */
object ManifestParser {
    const val MAIN_TXT = "main.txt"
    const val PACKAGES_TXT = "packages.txt"
    const val EDITABLE_TXT = "editable.txt"

    /**
     * Packages pre-compiled into the APK via python-for-android (including C-extension modules).
     */
    val PREBUNDLED_PACKAGES: Set<String> = setOf(
        "pygame",
        "pygame-ce",
        "numpy",
        "pillow",
        "pil",
        "certifi",
        "charset-normalizer",
        "idna",
        "urllib3",
        "six",
        "pyjnius",
        "android"
    )

    private val pkgLineRegex = Regex("""^\s*([A-Za-z0-9][A-Za-z0-9._-]*)\s*(.*)$""")
    private val normalizeRegex = Regex("""[-_.]+""")
    private val drivePrefixRegex = Regex("""^[A-Za-z]:""")

    fun normalizePackageName(name: String): String =
        normalizeRegex.replace(name.trim(), "-").lowercase()

    fun sanitizeRelativePath(rawPath: String, fieldName: String): String {
        val cleaned = rawPath.trim().replace('\\', '/')
        if (cleaned.isEmpty()) {
            throw ManifestException("$fieldName 包含空白路徑。")
        }
        if (cleaned.contains('\u0000')) {
            throw ManifestException("$fieldName 包含非法字元。")
        }
        if (cleaned.startsWith("/") || drivePrefixRegex.containsMatchIn(cleaned)) {
            throw ManifestException("$fieldName 必須為相對路徑，不可使用絕對路徑：$rawPath")
        }

        val stack = ArrayDeque<String>()
        for (segment in cleaned.split('/')) {
            when (segment) {
                "", "." -> continue
                ".." -> {
                    if (stack.isEmpty()) {
                        throw ManifestException("$fieldName 包含越權路徑 (..)：$rawPath")
                    }
                    stack.removeLast()
                }
                else -> stack.addLast(segment)
            }
        }
        if (stack.isEmpty()) {
            throw ManifestException("$fieldName 路徑無效：$rawPath")
        }
        return stack.joinToString("/")
    }

    private fun meaningfulLines(content: String): List<String> {
        val noBom = content.removePrefix("\uFEFF")
        return noBom.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .toList()
    }

    fun parseMainTxt(content: String): String {
        val lines = meaningfulLines(content)
        if (lines.isEmpty()) {
            throw ManifestException("main.txt 為空，請填寫主程式相對路徑（例如 main.py 或 src/game.py）。")
        }
        val entry = sanitizeRelativePath(lines.first(), MAIN_TXT)
        if (!entry.lowercase().endsWith(".py")) {
            throw ManifestException("main.txt 必須指向 .py 檔案，目前為：$entry")
        }
        return entry
    }

    fun parsePackagesTxt(content: String): List<PackageRequirement> {
        val result = mutableListOf<PackageRequirement>()
        val seen = mutableSetOf<String>()
        for (line in meaningfulLines(content)) {
            val noInlineComment = line.split(Regex("""\s+#"""), limit = 2).first().trim()
            if (noInlineComment.isEmpty()) continue
            val match = pkgLineRegex.matchEntire(noInlineComment)
                ?: throw ManifestException("packages.txt 套件格式錯誤：$line")
            val name = match.groupValues[1]
            val spec = match.groupValues[2].trim()
            val norm = normalizePackageName(name)
            if (seen.add(norm)) {
                result.add(
                    PackageRequirement(
                        raw = noInlineComment,
                        name = name,
                        normalizedName = norm,
                        specifier = spec
                    )
                )
            }
        }
        return result
    }

    fun parseEditableTxt(content: String): List<String> {
        val result = mutableListOf<String>()
        val seen = mutableSetOf<String>()
        for (line in meaningfulLines(content)) {
            val rel = sanitizeRelativePath(line, EDITABLE_TXT)
            if (seen.add(rel)) {
                result.add(rel)
            }
        }
        return result
    }

    fun loadFromDirectory(gameContentDir: File): GameManifest {
        val canonicalRoot = gameContentDir.canonicalFile
        val mainFile = File(canonicalRoot, MAIN_TXT)
        if (!mainFile.isFile) {
            throw ManifestException("專案根目錄缺少必要的 $MAIN_TXT 檔案，無法得知主程式位置。")
        }

        val entryScript = parseMainTxt(mainFile.readText(Charsets.UTF_8))
        val entryFile = File(canonicalRoot, entryScript).canonicalFile
        if (!isWithinDirectory(entryFile, canonicalRoot)) {
            throw ManifestException("主程式路徑超出遊戲目錄範圍：$entryScript")
        }
        if (!entryFile.isFile) {
            throw ManifestException("找不到 $MAIN_TXT 指定的主程式檔案：$entryScript")
        }

        val packagesFile = File(canonicalRoot, PACKAGES_TXT)
        val packages = if (packagesFile.isFile) {
            parsePackagesTxt(packagesFile.readText(Charsets.UTF_8))
        } else {
            emptyList()
        }

        val editableFile = File(canonicalRoot, EDITABLE_TXT)
        val editableFiles = if (editableFile.isFile) {
            val parsed = parseEditableTxt(editableFile.readText(Charsets.UTF_8))
            parsed.forEach { rel ->
                val target = File(canonicalRoot, rel).canonicalFile
                if (!isWithinDirectory(target, canonicalRoot)) {
                    throw ManifestException("$EDITABLE_TXT 包含越權路徑：$rel")
                }
                if (!target.isFile) {
                    throw ManifestException("找不到 $EDITABLE_TXT 指定的可修改檔案：$rel")
                }
            }
            parsed
        } else {
            emptyList()
        }

        return GameManifest(
            entryScript = entryScript,
            packages = packages,
            editableFiles = editableFiles
        )
    }

    fun isWithinDirectory(target: File, root: File): Boolean {
        val rootPath = root.canonicalPath
        val targetPath = target.canonicalPath
        return targetPath == rootPath || targetPath.startsWith(rootPath + File.separator)
    }
}
