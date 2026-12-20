package app.linkpoint.viewer.update

import android.content.Context
import android.content.pm.PackageManager
import app.linkpoint.viewer.getPackageArchiveInfoCompat
import app.linkpoint.viewer.getPackageInfoCompat
import java.io.File
import java.security.MessageDigest

/**
 * Signer-match half of the self-update verify gate — the same gate
 * TeleFlip applies before install: the downloaded APK must be signed
 * with the same key as the installed app, checked BEFORE the system
 * installer is invoked, so a wrong-key download fails here with a
 * plain-language error (and the caller deletes the file) instead of
 * surfacing as an opaque installer refusal.
 *
 * The comparison itself is pure: two lists of raw signature bytes
 * match when the sets of their SHA-256 digests are equal and neither
 * side is empty. The PackageManager reads (installed app vs downloaded
 * APK) live in [apkMatchesInstalledSigner]; a signature read that
 * fails or comes back empty never verifies.
 *
 * Uses `GET_SIGNING_CERTIFICATES` and `SigningInfo.apkContentsSigners`
 * directly (minSdk 29+).
 */
object UpdateSigner {

    /** Lower-case hex SHA-256 of [bytes]. */
    fun sha256Hex(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it) }

    /**
     * True only when both sides carry at least one signature and the
     * sets of SHA-256 digests of the raw signature bytes are equal.
     * Order does not matter; an empty side never matches.
     */
    fun signaturesMatch(
        installed: List<ByteArray>,
        apk: List<ByteArray>,
    ): Boolean {
        if (installed.isEmpty() || apk.isEmpty()) return false
        val installedDigests = installed.map { sha256Hex(it) }.toSet()
        val apkDigests = apk.map { sha256Hex(it) }.toSet()
        return installedDigests == apkDigests
    }

    /**
     * True when the APK at [apkFile] is signed with the installed app's
     * key. Any failure — unknown package, unreadable APK, missing
     * signing info — returns false, never throws.
     */
    fun apkMatchesInstalledSigner(ctx: Context, apkFile: File): Boolean = runCatching {
        val installed = installedSignatures(ctx) ?: return false
        val apk = apkSignatures(ctx, apkFile) ?: return false
        signaturesMatch(installed, apk)
    }.getOrDefault(false)

    private fun installedSignatures(ctx: Context): List<ByteArray>? {
        val info = ctx.packageManager.getPackageInfoCompat(
            ctx.packageName,
            PackageManager.GET_SIGNING_CERTIFICATES,
        )
        return info?.signingInfo?.apkContentsSigners?.map { it.toByteArray() }
    }

    private fun apkSignatures(ctx: Context, apkFile: File): List<ByteArray>? {
        val info = ctx.packageManager.getPackageArchiveInfoCompat(
            apkFile.path,
            PackageManager.GET_SIGNING_CERTIFICATES,
        )
        return info?.signingInfo?.apkContentsSigners?.map { it.toByteArray() }
    }
}
