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

/** Tri-state outcome for a HUD tap dispatched through [SharedHudPassCoordinator.onTap]. */
enum class HudTapOutcome {
    /** A HUD prim handled the tap (Shared Media, click-action callback, or LSL touch). */
    HANDLED,

    /** A HUD prim absorbed the tap silently (e.g. `ClickAction.DISABLED`, `SIT`, `ZOOM`, or RLVa `@touchhud` lock). */
    CONSUMED_NO_OP,

    /** No opaque HUD prim consumed the tap; caller may fall through to 3D world picking. */
    MISS,
}

/** Classification of an effective [ClickAction] for worn HUD interactions. */
internal enum class HudClickActionDisposition {
    /** Consume interaction silently: no grab/touch packet, no callback, no haptic, block world fallthrough. */
    CONSUME_NO_OP,

    /** Do not consume interaction: allow pass-through to underlying HUD prims or the 3D world. */
    PASS_THROUGH,

    /** Route through `onHudClickAction` without sending `ObjectGrab`/`ObjectDeGrab`. */
    ROUTE_CALLBACK,

    /** Standard LSL touch/grab interaction. */
    TOUCH,
}

internal fun classifyHudClickAction(effectiveClickAction: Int): HudClickActionDisposition = when (effectiveClickAction) {
    ClickAction.DISABLED,
    ClickAction.SIT,
    ClickAction.ZOOM,
    -> HudClickActionDisposition.CONSUME_NO_OP

    ClickAction.IGNORE -> HudClickActionDisposition.PASS_THROUGH

    ClickAction.PAY,
    ClickAction.BUY,
    ClickAction.OPEN,
    ClickAction.PLAY,
    ClickAction.OPEN_MEDIA,
    -> HudClickActionDisposition.ROUTE_CALLBACK

    ClickAction.TOUCH -> HudClickActionDisposition.TOUCH

    else -> HudClickActionDisposition.TOUCH
}
