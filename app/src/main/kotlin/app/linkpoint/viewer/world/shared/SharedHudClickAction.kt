package app.linkpoint.viewer.world.shared

import app.linkpoint.core.scene.ClickAction
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.SimObject

/**
 * Attachment-safe effective [ClickAction] resolver for worn HUD prims.
 *
 * Inherits the HUD linkset root's [SimObject.clickAction] only when [obj] uses the default
 * [ClickAction.TOUCH] and is a child of a non-avatar linkset root. A HUD root prim (whose
 * `parentId` is the wearing avatar's `localId`) never inherits from the avatar.
 */
internal fun resolveEffectiveHudClickAction(
    obj: SimObject,
    scene: SceneStore,
    fallbackRoot: SimObject? = null,
): Int = resolveEffectiveHudClickAction(
    obj = obj,
    linksetRootProvider = scene::linksetRoot,
    fallbackRoot = fallbackRoot,
)

internal fun resolveEffectiveHudClickAction(
    obj: SimObject,
    linksetRootProvider: (SimObject) -> SimObject?,
    fallbackRoot: SimObject? = null,
): Int {
    if (obj.clickAction != ClickAction.TOUCH) return obj.clickAction
    val root = linksetRootProvider(obj)
        ?: fallbackRoot?.takeIf { !it.isAvatar && obj.parentId != 0L }
    if (root != null && !root.isAvatar && root.localId != obj.localId) {
        return root.clickAction
    }
    return obj.clickAction
}

/** Classification of an effective [ClickAction] for worn HUD interactions. */
internal enum class HudClickActionDisposition {
    /** Suppress interaction: no grab/touch packet, no haptic, return false. */
    SUPPRESS,

    /** Route through `onHudClickAction` without sending `ObjectGrab`/`ObjectDeGrab`. */
    ROUTE_CALLBACK,

    /** Standard LSL touch/grab interaction. */
    TOUCH,
}

internal fun classifyHudClickAction(effectiveClickAction: Int): HudClickActionDisposition = when (effectiveClickAction) {
    ClickAction.DISABLED,
    ClickAction.IGNORE,
    ClickAction.SIT,
    ClickAction.ZOOM,
    -> HudClickActionDisposition.SUPPRESS

    ClickAction.PAY,
    ClickAction.BUY,
    ClickAction.OPEN,
    ClickAction.PLAY,
    ClickAction.OPEN_MEDIA,
    -> HudClickActionDisposition.ROUTE_CALLBACK

    ClickAction.TOUCH -> HudClickActionDisposition.TOUCH

    else -> HudClickActionDisposition.TOUCH
}
