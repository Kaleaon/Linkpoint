package app.linkpoint.core.scene

/**
 * Resolved alpha rendering mode for a single prim or attachment face, shared across Filament
 * (`WorldRenderer`), `WorldRenderOptimization`, and OpenGL ES (`GlesWorldRenderer`).
 */
enum class ResolvedAlphaKind {
    /** Completely discarded / hidden face (non-HUD). */
    HIDDEN,

    /** Rendered opaque, ignoring texture alpha channel. */
    OPAQUE,

    /** Rendered with binary alpha cutout at [ResolvedFaceAlpha.alphaCutoff]. */
    MASK,

    /** Rendered with smooth alpha blending. */
    BLEND,
}

/** Output of [AlphaResolver.resolve]: the exact alpha routing decision and mask cutoff. */
data class ResolvedFaceAlpha(
    val kind: ResolvedAlphaKind,
    val alphaCutoff: Float = 0f,
) {
    val isHidden: Boolean get() = kind == ResolvedAlphaKind.HIDDEN
    val isOpaque: Boolean get() = kind == ResolvedAlphaKind.OPAQUE
    val isMasked: Boolean get() = kind == ResolvedAlphaKind.MASK
    val isBlended: Boolean get() = kind == ResolvedAlphaKind.BLEND
}

/**
 * Unified pure-Kotlin alpha-resolution policy for Second Life prims, mesh attachments, and
 * Bakes on Mesh (BoM) faces.
 *
 * Strict precedence:
 * 1. Explicit glTF PBR [AlphaMode] (`ResolvedPbr`) first.
 * 2. Legacy `RenderMaterials` [LegacyAlphaMode] (`DiffuseAlphaMode` + `AlphaMaskCutoff`) second.
 * 3. BoM / prim fallback third:
 *    - Fully transparent baked textures on BoM faces stay [ResolvedAlphaKind.OPAQUE] so classic
 *      alpha wearables never turn BoM mesh bodies invisible.
 *    - Partial-alpha BoM textures without an explicit mask mode default to [ResolvedAlphaKind.BLEND]
 *      instead of a forced 0.5 cutout.
 */
object AlphaResolver {
    private const val HIDE_ALPHA_EPSILON = 0.01f
    private const val OPAQUE_ALPHA_THRESHOLD = 0.99f

    /**
     * Whether a non-HUD face should be completely hidden (discarded) rather than drawn:
     * - HUDs are never hidden here (handled by the HUD blend path).
     * - Explicit glTF PBR `AlphaMode.OPAQUE` never hides on invisible textures, face alpha, or
     *   texture transparency.
     * - Built-in invisible textures (`IMG_INVISIBLE` / `TEXTURE_TRANSPARENT`) hide non-opaque faces.
     * - `faceAlpha <= 0.01f` hides.
     * - Legacy `NONE` / `EMISSIVE` ignore the diffuse texture alpha channel (so `textureFullyTransparent`
     *   does not hide them).
     * - Otherwise, `textureFullyTransparent` hides non-BoM faces while keeping BoM skin faces visible.
     */
    fun shouldHideTransparentFace(
        hud: Boolean,
        isInvisibleTexture: Boolean,
        faceAlpha: Float,
        isBom: Boolean,
        pbrAlphaMode: AlphaMode? = null,
        textureFullyTransparent: Boolean = false,
        legacyAlphaMode: LegacyAlphaMode? = null,
    ): Boolean {
        if (hud) return false
        if (pbrAlphaMode == AlphaMode.OPAQUE) return false
        if (isInvisibleTexture) return true
        if (faceAlpha <= HIDE_ALPHA_EPSILON) return true
        if (pbrAlphaMode == null && (legacyAlphaMode == LegacyAlphaMode.NONE || legacyAlphaMode == LegacyAlphaMode.EMISSIVE)) {
            return false
        }
        return !isBom && textureFullyTransparent
    }

    /** Resolve the unified alpha kind and cutoff for one face. */
    fun resolve(
        hud: Boolean = false,
        isInvisibleTexture: Boolean = false,
        faceAlpha: Float = 1f,
        isBom: Boolean = false,
        textureHasAlpha: Boolean = false,
        textureFullyTransparent: Boolean = false,
        pbrAlphaMode: AlphaMode? = null,
        pbrAlphaCutoff: Float = 0.5f,
        legacyAlphaMode: LegacyAlphaMode? = null,
        legacyAlphaCutoff: Float = 0f,
    ): ResolvedFaceAlpha {
        if (hud) {
            if (isInvisibleTexture && pbrAlphaMode != AlphaMode.OPAQUE) {
                return ResolvedFaceAlpha(ResolvedAlphaKind.BLEND)
            }
            if (pbrAlphaMode != null) {
                return when (pbrAlphaMode) {
                    AlphaMode.OPAQUE -> ResolvedFaceAlpha(ResolvedAlphaKind.OPAQUE)
                    AlphaMode.MASK -> ResolvedFaceAlpha(ResolvedAlphaKind.MASK, alphaCutoff = pbrAlphaCutoff.coerceIn(0f, 1f))
                    AlphaMode.BLEND -> ResolvedFaceAlpha(ResolvedAlphaKind.BLEND)
                }
            }
            if (legacyAlphaMode != null) {
                return when (legacyAlphaMode) {
                    LegacyAlphaMode.NONE, LegacyAlphaMode.EMISSIVE ->
                        if (faceAlpha < OPAQUE_ALPHA_THRESHOLD) {
                            ResolvedFaceAlpha(ResolvedAlphaKind.BLEND)
                        } else {
                            ResolvedFaceAlpha(ResolvedAlphaKind.OPAQUE)
                        }

                    LegacyAlphaMode.MASK ->
                        ResolvedFaceAlpha(ResolvedAlphaKind.MASK, alphaCutoff = legacyAlphaCutoff.coerceIn(0f, 1f))

                    LegacyAlphaMode.BLEND -> {
                        val blend = faceAlpha < OPAQUE_ALPHA_THRESHOLD || textureHasAlpha
                        ResolvedFaceAlpha(if (blend) ResolvedAlphaKind.BLEND else ResolvedAlphaKind.OPAQUE)
                    }
                }
            }
            val blend = faceAlpha < OPAQUE_ALPHA_THRESHOLD || textureHasAlpha
            return ResolvedFaceAlpha(if (blend) ResolvedAlphaKind.BLEND else ResolvedAlphaKind.OPAQUE)
        }
        if (shouldHideTransparentFace(
                hud = false,
                isInvisibleTexture = isInvisibleTexture,
                faceAlpha = faceAlpha,
                isBom = isBom,
                pbrAlphaMode = pbrAlphaMode,
                textureFullyTransparent = textureFullyTransparent,
                legacyAlphaMode = legacyAlphaMode,
            )
        ) {
            return ResolvedFaceAlpha(ResolvedAlphaKind.HIDDEN, alphaCutoff = 1.0f)
        }

        // 1. Explicit glTF PBR alpha mode takes strict precedence.
        if (pbrAlphaMode != null) {
            return when (pbrAlphaMode) {
                AlphaMode.OPAQUE -> ResolvedFaceAlpha(ResolvedAlphaKind.OPAQUE)
                AlphaMode.MASK -> ResolvedFaceAlpha(ResolvedAlphaKind.MASK, alphaCutoff = pbrAlphaCutoff.coerceIn(0f, 1f))
                AlphaMode.BLEND -> ResolvedFaceAlpha(ResolvedAlphaKind.BLEND)
            }
        }

        // 2. Legacy Blinn-Phong RenderMaterials DiffuseAlphaMode takes second precedence.
        if (legacyAlphaMode != null) {
            return when (legacyAlphaMode) {
                LegacyAlphaMode.NONE, LegacyAlphaMode.EMISSIVE ->
                    if (faceAlpha < OPAQUE_ALPHA_THRESHOLD) {
                        ResolvedFaceAlpha(ResolvedAlphaKind.BLEND)
                    } else {
                        ResolvedFaceAlpha(ResolvedAlphaKind.OPAQUE)
                    }

                LegacyAlphaMode.MASK ->
                    ResolvedFaceAlpha(ResolvedAlphaKind.MASK, alphaCutoff = legacyAlphaCutoff.coerceIn(0f, 1f))

                LegacyAlphaMode.BLEND ->
                    resolveBlendOrFallback(
                        faceAlpha = faceAlpha,
                        isBom = isBom,
                        textureHasAlpha = textureHasAlpha,
                        textureFullyTransparent = textureFullyTransparent,
                    )
            }
        }

        // 3. BoM / prim fallback when neither glTF PBR nor legacy RenderMaterials is present.
        return resolveBlendOrFallback(
            faceAlpha = faceAlpha,
            isBom = isBom,
            textureHasAlpha = textureHasAlpha,
            textureFullyTransparent = textureFullyTransparent,
        )
    }

    private fun resolveBlendOrFallback(
        faceAlpha: Float,
        isBom: Boolean,
        textureHasAlpha: Boolean,
        textureFullyTransparent: Boolean,
    ): ResolvedFaceAlpha {
        if (faceAlpha < OPAQUE_ALPHA_THRESHOLD) {
            return ResolvedFaceAlpha(ResolvedAlphaKind.BLEND)
        }
        // Preserve clear-alpha BoM skin rule: classic alpha wearables clear alpha to 0 while
        // RGB still holds baked skin, so render OPAQUE on the BoM mesh.
        if (isBom && textureFullyTransparent) {
            return ResolvedFaceAlpha(ResolvedAlphaKind.OPAQUE)
        }
        // Partial-alpha BoM textures (eyelashes, sheer makeup, layered clothing) and regular
        // alpha-bearing prim textures without an explicit mask mode default to smooth blending.
        if (textureHasAlpha) {
            return ResolvedFaceAlpha(ResolvedAlphaKind.BLEND)
        }
        return ResolvedFaceAlpha(ResolvedAlphaKind.OPAQUE)
    }
}
