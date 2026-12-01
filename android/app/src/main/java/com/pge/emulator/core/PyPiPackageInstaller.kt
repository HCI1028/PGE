package com.pge.emulator.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.zip.ZipInputStream

class PackageInstallException(message: String) : Exception(message)

data class PackageInstallSummary(
    val installedPurePython: List<String>,
    val skippedPrebundled: List<String>
)

/**
 * Runtime PyPI pure-Python wheel installer for Android.
 *
 * Strategy:
 *  - Skips packages already compiled into the APK (pygame, numpy, pillow, certifi, etc.).
 *  - For additional packages in packages.txt, queries PyPI JSON API and downloads
 *    architecture-independent wheels (*-py3-none-any.whl / *-py2.py3-none-any.whl),
 *    verifying SHA-256 digests and resolving transitive pure-Python dependencies.
 *  - Extracts wheels into the game's isolated site-packages directory.
 */
class PyPiPackageInstaller {

    private data class WheelCandidate(
        val packageName: String,
        val version: String,
        val filename: String,
        val url: String,
        val sha256: String,
        val requiresDist: List<String>
    )

    private val exactPinRegex = Regex("""^==\s*([A-Za-z0-9_.+-]+)\s*$""")
    private val depRegex = Regex("""^\s*([A-Za-z0-9][A-Za-z0-9._-]*)(?:\[[^\]]*\])?\s*([^;]*)(?:;(.*))?$""")
    private val pyVerLtRegex = Regex("""python_version\s*<\s*['"](\d+)\.(\d+)['"]""")

    suspend fun installPackages(
        requirements: List<PackageRequirement>,
        targetSitePackages: File,
        onProgress: (String) -> Unit
    ): PackageInstallSummary = withContext(Dispatchers.IO) {
        targetSitePackages.mkdirs()

        val visited = mutableSetOf<String>()
        val installed = mutableListOf<String>()
        val skipped = mutableListOf<String>()
        val queue = ArrayDeque<PackageRequirement>().apply { addAll(requirements) }

        while (queue.isNotEmpty()) {
            val req = queue.removeFirst()
            val norm = req.normalizedName
            if (!visited.add(norm)) continue

            if (req.isPrebundled) {
                skipped.add(norm)
                onProgress("略過內建套件：${req.name}（APK 已預編譯）")
                continue
            }

            val pinnedVersion = exactPinRegex.matchEntire(req.specifier)?.groupValues?.get(1)
            val metaUrl = if (pinnedVersion != null) {
                "https://pypi.org/pypi/$norm/$pinnedVersion/json"
            } else {
                "https://pypi.org/pypi/$norm/json"
            }

            onProgress("查詢 PyPI：${req.raw} ...")
            val jsonText = fetchText(metaUrl, req.name)
            val candidate = selectPurePythonWheel(req.name, JSONObject(jsonText), pinnedVersion)

            onProgress("下載套件：${candidate.filename} ...")
            val wheelBytes = fetchBytes(candidate.url)

            if (candidate.sha256.isNotEmpty()) {
                val actualSha = sha256Hex(wheelBytes)
                if (!actualSha.equals(candidate.sha256, ignoreCase = true)) {
                    throw PackageInstallException(
                        "套件 ${candidate.filename} SHA-256 驗證失敗，已中止安裝。"
                    )
                }
            }

            onProgress("安裝中：${candidate.packageName} ${candidate.version} ...")
            extractWheelSafely(wheelBytes, targetSitePackages)
            installed.add(candidate.packageName)

            for (dep in parseDependencies(candidate.requiresDist)) {
                if (dep.normalizedName !in visited) {
                    queue.addLast(dep)
                }
            }
        }

        PackageInstallSummary(
            installedPurePython = installed,
            skippedPrebundled = skipped
        )
    }

    private fun selectPurePythonWheel(
        packageName: String,
        root: JSONObject,
        pinnedVersion: String?
    ): WheelCandidate {
        val info = root.optJSONObject("info") ?: JSONObject()
        val version = pinnedVersion ?: info.optString("version", "")
        val urls = root.optJSONArray("urls")
            ?: root.optJSONObject("releases")?.optJSONArray(version)

        val requiresDist = buildList {
            val arr = info.optJSONArray("requires_dist")
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    add(arr.getString(i))
                }
            }
        }

        if (urls != null) {
            for (i in 0 until urls.length()) {
                val entry = urls.getJSONObject(i)
                if (entry.optBoolean("yanked", false)) continue
                val filename = entry.optString("filename", "")
                if (entry.optString("packagetype") == "bdist_wheel" && isPurePythonWheel(filename)) {
                    val digests = entry.optJSONObject("digests")
                    return WheelCandidate(
                        packageName = ManifestParser.normalizePackageName(
                            info.optString("name", packageName)
                        ),
                        version = version,
                        filename = filename,
                        url = entry.getString("url"),
                        sha256 = digests?.optString("sha256", "") ?: "",
                        requiresDist = requiresDist
                    )
                }
            }
        }

        throw PackageInstallException(
            "套件「$packageName」（$version）在 PyPI 上沒有純 Python Wheel（*-py3-none-any.whl）。\n" +
                "含有 C/C++ 原生擴充的套件無法在手機端即時編譯，需加入 runtime/build_runtime.sh 預先編譯進 APK。"
        )
    }

    private fun isPurePythonWheel(filename: String): Boolean {
        val lower = filename.lowercase()
        if (!lower.endsWith(".whl")) return false
        val parts = lower.removeSuffix(".whl").split('-')
        if (parts.size < 5) return false
        val pyTag = parts[parts.size - 3]
        val abiTag = parts[parts.size - 2]
        val platTag = parts[parts.size - 1]
        return "py3" in pyTag.split('.') && abiTag == "none" && platTag == "any"
    }

    private fun parseDependencies(requiresDist: List<String>): List<PackageRequirement> {
        val deps = mutableListOf<PackageRequirement>()
        for (raw in requiresDist) {
            val match = depRegex.matchEntire(raw) ?: continue
            val name = match.groupValues[1]
            val spec = match.groupValues[2].trim()
            val marker = match.groupValues[3].trim()
            if (!shouldIncludeMarker(marker)) continue
            deps.add(
                PackageRequirement(
                    raw = raw,
                    name = name,
                    normalizedName = ManifestParser.normalizePackageName(name),
                    specifier = spec
                )
            )
        }
        return deps
    }

    private fun shouldIncludeMarker(marker: String): Boolean {
        if (marker.isEmpty()) return true
        val m = marker.lowercase()
        if ("extra ==" in m || "extra==" in m) return false
        if (("win32" in m || "windows" in m || "darwin" in m || "cygwin" in m) && "!=" !in m) {
            return false
        }
        val pyMatch = pyVerLtRegex.find(m)
        if (pyMatch != null) {
            val major = pyMatch.groupValues[1].toIntOrNull() ?: 3
            val minor = pyMatch.groupValues[2].toIntOrNull() ?: 11
            if (major < 3 || (major == 3 && minor <= 11)) return false
        }
        return true
    }

    private fun extractWheelSafely(wheelBytes: ByteArray, destDir: File) {
        val canonicalDest = destDir.canonicalFile
        ZipInputStream(BufferedInputStream(ByteArrayInputStream(wheelBytes))).use { zis ->
            val buf = ByteArray(16 * 1024)
            while (true) {
                val entry = zis.nextEntry ?: break
                val outFile = File(canonicalDest, entry.name).canonicalFile
                if (!ManifestParser.isWithinDirectory(outFile, canonicalDest)) {
                    throw PackageInstallException("Wheel 包含不安全路徑：${entry.name}")
                }
                if (entry.isDirectory) {
                    outFile.mkdirs()
                } else {
                    outFile.parentFile?.mkdirs()
                    FileOutputStream(outFile).use { fos ->
                        while (true) {
                            val n = zis.read(buf)
                            if (n <= 0) break
                            fos.write(buf, 0, n)
                        }
                    }
                }
                zis.closeEntry()
            }
        }
    }

    private fun fetchText(urlString: String, packageName: String): String {
        val conn = openConnection(urlString)
        return try {
            val code = conn.responseCode
            if (code == 404) {
                throw PackageInstallException("在 PyPI 找不到套件「$packageName」。請檢查 packages.txt 拼寫。")
            }
            if (code !in 200..299) {
                throw PackageInstallException("查詢 PyPI 失敗（HTTP $code）：$packageName")
            }
            conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    private fun fetchBytes(urlString: String): ByteArray {
        val conn = openConnection(urlString)
        return try {
            val code = conn.responseCode
            if (code !in 200..299) {
                throw PackageInstallException("下載套件失敗（HTTP $code）：$urlString")
            }
            conn.inputStream.use { it.readBytes() }
        } finally {
            conn.disconnect()
        }
    }

    private fun openConnection(urlString: String): HttpURLConnection {
        return (URL(urlString).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 45_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "PGE-Android-Emulator/1.0")
        }
    }

    private fun sha256Hex(data: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(data)
        return digest.joinToString("") { "%02x".format(it) }
    }
}
