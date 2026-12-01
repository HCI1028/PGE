package com.pge.emulator.core

import org.json.JSONArray
import org.json.JSONObject

/**
 * PEP 503 normalized package requirement parsed from packages.txt.
 */
data class PackageRequirement(
    val raw: String,
    val name: String,
    val normalizedName: String,
    val specifier: String = ""
) {
    val isPrebundled: Boolean
        get() = normalizedName in ManifestParser.PREBUNDLED_PACKAGES

    fun toJson(): JSONObject = JSONObject().apply {
        put("raw", raw)
        put("name", name)
        put("normalizedName", normalizedName)
        put("specifier", specifier)
    }

    companion object {
        fun fromJson(obj: JSONObject): PackageRequirement = PackageRequirement(
            raw = obj.optString("raw", obj.optString("name")),
            name = obj.getString("name"),
            normalizedName = obj.getString("normalizedName"),
            specifier = obj.optString("specifier", "")
        )
    }
}

/**
 * Parsed representation of the three root manifest files:
 *  - main.txt      (required)
 *  - packages.txt  (optional)
 *  - editable.txt  (optional)
 */
data class GameManifest(
    val entryScript: String,
    val packages: List<PackageRequirement>,
    val editableFiles: List<String>
) {
    val allowPlayerEdit: Boolean
        get() = editableFiles.isNotEmpty()
}

/**
 * Persistent record of an imported Pygame game stored in internal app storage.
 */
data class GameRecord(
    val id: String,
    val name: String,
    val entryScript: String,
    val packages: List<PackageRequirement>,
    val editableFiles: List<String>,
    val installedPackages: List<String> = emptyList(),
    val orientation: String = ORIENTATION_LANDSCAPE,
    val importedAtEpochMs: Long = System.currentTimeMillis()
) {
    val allowPlayerEdit: Boolean
        get() = editableFiles.isNotEmpty()

    val hasExternalPackages: Boolean
        get() = packages.any { !it.isPrebundled }

    val packagesReady: Boolean
        get() = packages.all { it.isPrebundled || it.normalizedName in installedPackages }

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("name", name)
        put("entryScript", entryScript)
        put("packages", JSONArray().apply { packages.forEach { put(it.toJson()) } })
        put("editableFiles", JSONArray(editableFiles))
        put("installedPackages", JSONArray(installedPackages))
        put("orientation", orientation)
        put("importedAtEpochMs", importedAtEpochMs)
    }

    companion object {
        const val ORIENTATION_LANDSCAPE = "landscape"
        const val ORIENTATION_PORTRAIT = "portrait"

        fun fromJson(obj: JSONObject): GameRecord {
            val pkgArr = obj.optJSONArray("packages") ?: JSONArray()
            val pkgs = buildList {
                for (i in 0 until pkgArr.length()) {
                    add(PackageRequirement.fromJson(pkgArr.getJSONObject(i)))
                }
            }
            val editArr = obj.optJSONArray("editableFiles") ?: JSONArray()
            val edits = buildList {
                for (i in 0 until editArr.length()) {
                    add(editArr.getString(i))
                }
            }
            val instArr = obj.optJSONArray("installedPackages") ?: JSONArray()
            val installed = buildList {
                for (i in 0 until instArr.length()) {
                    add(instArr.getString(i))
                }
            }
            return GameRecord(
                id = obj.getString("id"),
                name = obj.getString("name"),
                entryScript = obj.getString("entryScript"),
                packages = pkgs,
                editableFiles = edits,
                installedPackages = installed,
                orientation = obj.optString("orientation", ORIENTATION_LANDSCAPE),
                importedAtEpochMs = obj.optLong("importedAtEpochMs", 0L)
            )
        }
    }
}
