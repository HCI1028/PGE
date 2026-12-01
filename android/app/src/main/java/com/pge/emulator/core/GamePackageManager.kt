package com.pge.emulator.core

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import java.util.zip.ZipInputStream

/**
 * Manages importing .zip Pygame projects, normalizing directory layouts,
 * backing up original editable.txt files, storing metadata, and preparing launch JSON.
 */
class GamePackageManager(private val context: Context) {

    private val gamesRootDir: File
        get() = File(context.filesDir, "games").apply { mkdirs() }

    fun getGameRoot(gameId: String): File = File(gamesRootDir, gameId)
    fun getGameContentDir(gameId: String): File = File(getGameRoot(gameId), "content")
    fun getGameOriginalsDir(gameId: String): File = File(getGameRoot(gameId), "originals")
    fun getGameSitePackagesDir(gameId: String): File = File(getGameRoot(gameId), "site-packages")
    fun getGameLogFile(gameId: String): File = File(getGameRoot(gameId), "last_run.log")
    fun getLaunchConfigFile(): File = File(context.filesDir, "pge_launch.json")

    fun listGames(): List<GameRecord> {
        val dirs = gamesRootDir.listFiles { f -> f.isDirectory } ?: return emptyList()
        return dirs.mapNotNull { dir ->
            val metaFile = File(dir, META_FILENAME)
            if (!metaFile.isFile) return@mapNotNull null
            runCatching { GameRecord.fromJson(JSONObject(metaFile.readText(Charsets.UTF_8))) }.getOrNull()
        }.sortedByDescending { it.importedAtEpochMs }
    }

    fun getGame(gameId: String): GameRecord? {
        val metaFile = File(getGameRoot(gameId), META_FILENAME)
        if (!metaFile.isFile) return null
        return runCatching {
            GameRecord.fromJson(JSONObject(metaFile.readText(Charsets.UTF_8)))
        }.getOrNull()
    }

    fun saveGameRecord(record: GameRecord) {
        val root = getGameRoot(record.id).apply { mkdirs() }
        File(root, META_FILENAME).writeText(record.toJson().toString(2), Charsets.UTF_8)
    }

    fun deleteGame(gameId: String): Boolean {
        return getGameRoot(gameId).deleteRecursively()
    }

    /**
     * Imports a .zip archive selected by the user via Storage Access Framework.
     * Supports both flat root ZIPs (main.txt at root) and single-folder wrapped ZIPs
     * (e.g. MyGame/main.txt).
     */
    fun importGameZip(zipUri: Uri): GameRecord {
        val displayName = resolveDisplayName(zipUri).removeSuffix(".zip").ifBlank { "Pygame 遊戲" }
        val gameId = UUID.randomUUID().toString().replace("-", "").take(12)
        val gameRoot = getGameRoot(gameId)
        val stagingDir = File(gameRoot, "staging")
        val contentDir = getGameContentDir(gameId)
        val originalsDir = getGameOriginalsDir(gameId)
        val sitePackagesDir = getGameSitePackagesDir(gameId)

        try {
            stagingDir.mkdirs()
            extractZipSafely(zipUri, stagingDir)

            // Auto-unwrap if the ZIP contains a single top-level directory with main.txt inside
            val resolvedRoot = unwrapSingleTopFolderIfNeeded(stagingDir)
            if (!resolvedRoot.renameTo(contentDir)) {
                resolvedRoot.copyRecursively(contentDir, overwrite = true)
            }
            stagingDir.deleteRecursively()

            // Parse & validate main.txt, packages.txt, editable.txt
            val manifest = ManifestParser.loadFromDirectory(contentDir)

            // Backup original editable files so players can reset modifications anytime
            originalsDir.mkdirs()
            manifest.editableFiles.forEach { relPath ->
                val src = File(contentDir, relPath)
                val dst = File(originalsDir, relPath)
                dst.parentFile?.mkdirs()
                src.copyTo(dst, overwrite = true)
            }

            sitePackagesDir.mkdirs()

            val record = GameRecord(
                id = gameId,
                name = displayName,
                entryScript = manifest.entryScript,
                packages = manifest.packages,
                editableFiles = manifest.editableFiles
            )
            saveGameRecord(record)
            return record
        } catch (e: Exception) {
            gameRoot.deleteRecursively()
            throw e
        }
    }

    /**
     * Writes pge_launch.json that runtime/pge_bootstrap/main.py reads upon starting SDLActivity.
     */
    fun prepareLaunchConfig(record: GameRecord): File {
        val contentDir = getGameContentDir(record.id).canonicalFile
        val sitePackagesDir = getGameSitePackagesDir(record.id).apply { mkdirs() }.canonicalFile
        val logFile = getGameLogFile(record.id).canonicalFile

        val payload = JSONObject().apply {
            put("game_id", record.id)
            put("game_name", record.name)
            put("game_dir", contentDir.absolutePath)
            put("entry_script", record.entryScript)
            put("site_packages_dir", sitePackagesDir.absolutePath)
            put("log_file", logFile.absolutePath)
        }

        val launchFile = getLaunchConfigFile()
        launchFile.writeText(payload.toString(2), Charsets.UTF_8)

        // Also mirror into files/app/pge_launch.json if p4a extracts its app bundle there
        val p4aAppDir = File(context.filesDir, "app")
        if (p4aAppDir.isDirectory) {
            File(p4aAppDir, "pge_launch.json").writeText(payload.toString(2), Charsets.UTF_8)
        }
        return launchFile
    }

    fun readEditableFile(gameId: String, relativePath: String): String {
        val safeRel = ManifestParser.sanitizeRelativePath(relativePath, ManifestParser.EDITABLE_TXT)
        val contentDir = getGameContentDir(gameId).canonicalFile
        val target = File(contentDir, safeRel).canonicalFile
        if (!ManifestParser.isWithinDirectory(target, contentDir) || !target.isFile) {
            throw ManifestException("無法讀取檔案：$relativePath")
        }
        return target.readText(Charsets.UTF_8)
    }

    fun writeEditableFile(gameId: String, relativePath: String, newContent: String) {
        val record = getGame(gameId) ?: throw ManifestException("找不到遊戲記錄。")
        val safeRel = ManifestParser.sanitizeRelativePath(relativePath, ManifestParser.EDITABLE_TXT)
        if (safeRel !in record.editableFiles) {
            throw ManifestException("此檔案未在 editable.txt 中授權修改：$safeRel")
        }
        val contentDir = getGameContentDir(gameId).canonicalFile
        val target = File(contentDir, safeRel).canonicalFile
        if (!ManifestParser.isWithinDirectory(target, contentDir)) {
            throw ManifestException("越權寫入路徑：$safeRel")
        }
        target.writeText(newContent, Charsets.UTF_8)
    }

    fun restoreEditableFile(gameId: String, relativePath: String): String {
        val safeRel = ManifestParser.sanitizeRelativePath(relativePath, ManifestParser.EDITABLE_TXT)
        val orig = File(getGameOriginalsDir(gameId), safeRel)
        if (!orig.isFile) {
            throw ManifestException("找不到原始備份檔案：$safeRel")
        }
        val originalText = orig.readText(Charsets.UTF_8)
        writeEditableFile(gameId, safeRel, originalText)
        return originalText
    }

    fun readLastLog(gameId: String): String? {
        val logFile = getGameLogFile(gameId)
        if (!logFile.isFile) return null
        return runCatching { logFile.readText(Charsets.UTF_8) }.getOrNull()
    }

    private fun extractZipSafely(zipUri: Uri, destDir: File) {
        val canonicalDest = destDir.canonicalFile
        val inputStream = context.contentResolver.openInputStream(zipUri)
            ?: throw ManifestException("無法開啟選擇的 ZIP 檔案。")

        var totalBytes = 0L
        var entryCount = 0

        inputStream.use { raw ->
            ZipInputStream(BufferedInputStream(raw)).use { zis ->
                val buffer = ByteArray(16 * 1024)
                while (true) {
                    val entry = zis.nextEntry ?: break
                    entryCount++
                    if (entryCount > MAX_ZIP_ENTRIES) {
                        throw ManifestException("ZIP 檔案項目數量超過上限（$MAX_ZIP_ENTRIES）。")
                    }
                    // Skip macOS metadata folders
                    if (entry.name.startsWith("__MACOSX/") || entry.name.endsWith("/.DS_Store")) {
                        zis.closeEntry()
                        continue
                    }

                    val outFile = File(canonicalDest, entry.name).canonicalFile
                    if (!ManifestParser.isWithinDirectory(outFile, canonicalDest)) {
                        throw ManifestException("偵測到不安全的 ZIP 路徑（Zip-Slip）：${entry.name}")
                    }

                    if (entry.isDirectory) {
                        outFile.mkdirs()
                    } else {
                        outFile.parentFile?.mkdirs()
                        FileOutputStream(outFile).use { fos ->
                            while (true) {
                                val count = zis.read(buffer)
                                if (count <= 0) break
                                totalBytes += count
                                if (totalBytes > MAX_ZIP_UNCOMPRESSED_BYTES) {
                                    throw ManifestException("解壓後檔案總大小超過上限（512 MB）。")
                                }
                                fos.write(buffer, 0, count)
                            }
                        }
                    }
                    zis.closeEntry()
                }
            }
        }
        if (entryCount == 0) {
            throw ManifestException("ZIP 檔案為空或格式損毀。")
        }
    }

    private fun unwrapSingleTopFolderIfNeeded(stagingDir: File): File {
        if (File(stagingDir, ManifestParser.MAIN_TXT).isFile) {
            return stagingDir
        }
        val visibleChildren = stagingDir.listFiles { f ->
            f.name != "__MACOSX" && !f.name.startsWith(".")
        } ?: return stagingDir

        if (visibleChildren.size == 1 && visibleChildren[0].isDirectory) {
            val inner = visibleChildren[0]
            if (File(inner, ManifestParser.MAIN_TXT).isFile) {
                return inner
            }
        }
        return stagingDir
    }

    private fun resolveDisplayName(uri: Uri): String {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) return cursor.getString(idx) ?: "game.zip"
                }
            }
        return uri.lastPathSegment?.substringAfterLast('/') ?: "game.zip"
    }

    companion object {
        private const val META_FILENAME = "pge_meta.json"
        private const val MAX_ZIP_ENTRIES = 10_000
        private const val MAX_ZIP_UNCOMPRESSED_BYTES = 512L * 1024L * 1024L
    }
}
