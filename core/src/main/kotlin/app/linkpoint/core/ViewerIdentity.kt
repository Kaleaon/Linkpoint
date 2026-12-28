package app.linkpoint.core

/**
 * Viewer identity (TPV_COMPLIANCE.md section 1). The login channel must be our own registered
 * name and the version must reflect the actual build.
 *
 * Canonical version source (mirror cycle 452 audit): the publish workflow
 * (.github/workflows/publish.yml) stamps every release from its run number —
 * versionName `2.((run-102)/1000).((run-102)%1000)` (2.0.999 -> 2.1.0),
 * versionCode `1000 + <run>`, release tag
 * `v2.0.0.<run>` (e.g. run 143 = Linkpoint 2.0.41, versionCode 1143, tag
 * v2.0.0.143). The README latest-release line is rewritten by that workflow
 * and is the only static file that names the current release; no other
 * source file may pin a release number, because it would silently go stale
 * on the next publish (the previous `2.0.0.27` / 1027 pin here did exactly
 * that, and the login/bug-report screens displayed it as current).
 *
 * [VERSION] is therefore only the FALLBACK for a caller that does not supply
 * a build version, and it matches the plain local-build defaults in
 * app/build.gradle.kts (versionName `2.0.0`, versionCode 1, publish run 0).
 * Shipping shells pass their real stamped build version (Android:
 * `BuildConfig.VERSION_NAME`) through `LoginRequest.viewerVersion`, and that
 * is what login actually sends; screens display `BuildConfig.VERSION_NAME`
 * directly rather than [IDENTITY].
 */
object ViewerIdentity {
    const val CHANNEL = "Linkpoint Viewer"
    const val BASE_VERSION = "2.0.0"
    const val BUILD_RUN = 0
    const val VERSION = BASE_VERSION
    const val VERSION_CODE = 1
    const val IDENTITY = "$CHANNEL $VERSION"
}
