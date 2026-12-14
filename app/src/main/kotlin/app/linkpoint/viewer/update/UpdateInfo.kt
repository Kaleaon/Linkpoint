package app.linkpoint.viewer.update

import org.json.JSONObject

/** One downloadable asset attached to a GitHub release. */
data class ReleaseAsset(
    val name: String,
    val downloadUrl: String,
    /** Byte size reported by the API, or -1 when the payload carried none. */
    val sizeBytes: Long,
    /** Lower-case hex SHA-256 from the asset's `digest` field ("sha256:<hex>"), or null when absent. */
    val sha256: String?,
)

/** The subset of a GitHub release the self-updater needs. */
data class ReleaseInfo(
    val tag: String,
    /** Human-readable release name, or null when the release has none. */
    val name: String?,
    /** Publish run parsed from the tag (`v2.0.0.<run>`), or null when the tag carries no run number. */
    val run: Int?,
    /** The installable APK asset, or null when the release carries none. */
    val apk: ReleaseAsset?,
)

/**
 * Extract the publish run from a release tag or a versionName:
 * `"v2.0.0.15"` / `"2.0.0.15"` -> 15. A leading `v` is optional.
 * Returns null when the last dotted component is not a number.
 */
fun runFromVersion(version: String?): Int? {
    val clean = version?.trim()?.removePrefix("v")?.removePrefix("V") ?: return null
    if (clean.isEmpty()) return null
    return clean.substringAfterLast('.').toIntOrNull()
}

/**
 * The installed build's publish run. CI stamps versionName `2.0.<run-102>`
 * (pre-roll builds used `2.0.0.<run>`) and versionCode `1000 + <run>`, with
 * release tags staying `v2.0.0.<run>`; when the name carries no run, fall back to the
 * versionCode. Plain local builds (versionName `"2.0.0"`, versionCode 1)
 * yield run 0, so every published release counts as newer.
 */
fun installedRun(versionName: String?, versionCode: Int): Int =
    runFromVersion(versionName)?.takeIf { versionNameHasRun(versionName) }
        ?: if (versionCode >= 1000) versionCode - 1000 else 0

/**
 * True when [versionName] is a full CI stamp (`2.0.0.<run>`), false for the
 * bare local default `"2.0.0"` whose trailing 0 is the patch number, not a run.
 */
private fun versionNameHasRun(versionName: String?): Boolean {
    val clean = versionName?.trim()?.removePrefix("v")?.removePrefix("V") ?: return false
    return clean.count { it == '.' } >= 3
}

/** First asset whose name ends in `.apk` (the published installer), or null. */
fun selectApkAsset(assets: List<ReleaseAsset>): ReleaseAsset? =
    assets.firstOrNull { it.name.endsWith(".apk", ignoreCase = true) }

/**
 * An update is offered iff the release run is strictly newer than the
 * installed run, the release actually carries an APK, and the user has not
 * skipped exactly this tag. A newer release has a different tag, so a skip
 * never hides future releases.
 */
fun isUpdateAvailable(release: ReleaseInfo, installedRun: Int, skippedTag: String?): Boolean {
    val run = release.run ?: return false
    if (run <= installedRun) return false
    if (release.apk == null) return false
    if (!skippedTag.isNullOrBlank() && release.tag == skippedTag) return false
    return true
}

/**
 * Parse a GitHub `GET /repos/Kaleaon/Linkpoint-Android/releases/latest`
 * payload. Returns null on any malformed input — a bad payload must read as
 * "no update", never as a crash.
 */
fun parseReleaseJson(json: String): ReleaseInfo? = runCatching {
    val root = JSONObject(json)
    val tag = root.optString("tag_name").takeIf { it.isNotBlank() } ?: return null
    val assets = ArrayList<ReleaseAsset>()
    val assetsJson = root.optJSONArray("assets")
    if (assetsJson != null) {
        for (i in 0 until assetsJson.length()) {
            val a = assetsJson.optJSONObject(i) ?: continue
            val name = a.optString("name")
            val url = a.optString("browser_download_url")
            if (name.isBlank() || url.isBlank()) continue
            val digest = a.optString("digest")
            val sha = digest
                .takeIf { it.startsWith("sha256:") }
                ?.removePrefix("sha256:")
                ?.lowercase()
                ?.takeIf { it.isNotBlank() }
            assets += ReleaseAsset(
                name = name,
                downloadUrl = url,
                sizeBytes = a.optLong("size", -1L),
                sha256 = sha,
            )
        }
    }
    ReleaseInfo(
        tag = tag,
        name = root.optString("name").takeIf { it.isNotBlank() },
        run = runFromVersion(tag),
        apk = selectApkAsset(assets),
    )
}.getOrNull()
