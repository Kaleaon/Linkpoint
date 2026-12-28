package app.linkpoint.core.tools

import app.linkpoint.core.WornAttachmentTracker
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.model.WearableType
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.PI
import kotlin.math.floor

/** Policy controlling which object owners are allowed to issue RLVa `@commands`. */
enum class RlvaOwnerVerificationMode {
    /** Only execute RLVa commands from objects owned by the local agent (default). */
    OWNER_ONLY,

    /** Allow commands from the local agent or explicitly trusted owner UUIDs. */
    TRUSTED_OWNERS,

    /** Disable the owner check so RLVa commands from any object are accepted. */
    ALLOW_ALL,
    ;

    companion object {
        fun fromKey(raw: String?): RlvaOwnerVerificationMode = entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: OWNER_ONLY
    }
}

/** One active RLVa restriction entry owned by an in-world object. */
data class RlvaRestriction(
    val objectId: UUID,
    val objectName: String,
    val behaviour: String,
    val option: String = "",
)

/** Pre-sit world position captured for RLVa `@standtp=n` return teleports. */
data class RlvaStandOrigin(
    val regionHandle: Long,
    val localX: Float,
    val localY: Float,
    val localZ: Float,
)

/** Active RLVa `@setsphere` vision-sphere vignette state (matching Firestorm `RlvSphereEffect`). */
data class RlvaVisionSphereState(
    val active: Boolean = false,
    val distMinMeters: Float = DEFAULT_DIST_MIN,
    val distMaxMeters: Float = DEFAULT_DIST_MAX,
    val valueMin: Float = 0f,
    val valueMax: Float = 1f,
    val tintRed: Float = 0f,
    val tintGreen: Float = 0f,
    val tintBlue: Float = 0f,
    val mode: Int = 0,
) {
    /**
     * Compute translucent vignette alpha `[0, 0.94]` for the given [cameraDistanceMeters].
     * Returns `0f` when inactive so the 3D viewport is completely unobstructed.
     */
    fun computeOverlayAlpha(cameraDistanceMeters: Float): Float {
        if (!active) return 0f
        val dMin = distMinMeters.coerceAtLeast(0f)
        val dMax = distMaxMeters.coerceAtLeast(dMin + 0.01f)
        val t = ((cameraDistanceMeters - dMin) / (dMax - dMin)).coerceIn(0f, 1f)
        val vMin = valueMin.coerceIn(0f, 1f)
        val vMax = valueMax.coerceIn(0f, 1f)
        return (vMin + (vMax - vMin) * t).coerceIn(0f, 0.94f)
    }

    companion object {
        const val DEFAULT_DIST_MIN = 0f
        const val DEFAULT_DIST_MAX = 10f
        val INACTIVE = RlvaVisionSphereState(active = false)
    }
}

/** Action produced by the RLVa engine when an incoming `@command` requires a viewer response. */
sealed class RlvaEffect {
    data class ReplyOnChannel(val channel: Int, val message: String) : RlvaEffect()
    data class ForceSit(val targetId: UUID) : RlvaEffect()
    data object ForceUnsit : RlvaEffect()
    data class ForceTeleport(
        val regionHandle: Long,
        val localX: Float,
        val localY: Float,
        val localZ: Float,
    ) : RlvaEffect()
    data class ForceYaw(val yawRadians: Float) : RlvaEffect()
    data class QuerySharedFolder(val channel: Int, val subPath: String, val includeWornState: Boolean) : RlvaEffect()
    data class FindSharedFolder(val channel: Int, val criteria: String) : RlvaEffect()
    data class AttachSharedFolder(
        val subPath: String,
        val recursive: Boolean,
        val replaceExisting: Boolean,
    ) : RlvaEffect()
    data class DetachSharedFolder(
        val subPath: String,
        val recursive: Boolean,
    ) : RlvaEffect()
    data class ForceDetachAttachments(val pointName: String = "") : RlvaEffect()
    data class ForceRemoveOutfit(val layerName: String = "") : RlvaEffect()
    data class ForceDetachSelf(val objectId: UUID) : RlvaEffect()
    data class QueryAttachments(val channel: Int, val pointName: String = "") : RlvaEffect()
    data class QueryOutfit(val channel: Int, val layerName: String = "") : RlvaEffect()
}

/**
 * Firestorm-compatible **RLVa (RestrainedLove Viewer API)** command parser and restriction
 * state tracker.
 *
 * **Disabled by default** (`enabled = false`): when disabled, [processCommand] is a strict
 * no-op and every permission check returns `true` (unrestricted).
 */
class RlvaEngine(
    @Volatile var enabled: Boolean = false,
    @Volatile var ownerVerificationMode: RlvaOwnerVerificationMode = RlvaOwnerVerificationMode.OWNER_ONLY,
) {
    /** Map of issuing object UUID -> set of active `"behaviour"` or `"behaviour:option"` keys. */
    private val byObject = ConcurrentHashMap<UUID, MutableSet<String>>()
    private val objectNames = ConcurrentHashMap<UUID, String>()
    private val sphereParamsByObject = ConcurrentHashMap<UUID, RlvaVisionSphereState>()
    private val standOrigin = AtomicReference<RlvaStandOrigin?>(null)

    @Volatile private var trustedOwnerIds: Set<UUID> = emptySet()

    /** Snapshot of explicitly trusted foreign owner UUIDs (used when [ownerVerificationMode] is [RlvaOwnerVerificationMode.TRUSTED_OWNERS]). */
    fun trustedOwners(): Set<UUID> = trustedOwnerIds

    /** Replace the allowlist of trusted foreign owner UUIDs, discarding the null UUID. */
    fun setTrustedOwners(owners: Set<UUID>) {
        trustedOwnerIds = owners.filterTo(LinkedHashSet()) { it != NULL_UUID }
    }

    /**
     * Return true if an incoming RLVa command from an object owned by [ownerId] is authorized
     * for the local [agentId] under the current [ownerVerificationMode].
     */
    fun isAuthorizedOwner(ownerId: UUID, agentId: UUID): Boolean = when (ownerVerificationMode) {
        RlvaOwnerVerificationMode.ALLOW_ALL -> true

        RlvaOwnerVerificationMode.OWNER_ONLY ->
            ownerId != NULL_UUID && ownerId == agentId

        RlvaOwnerVerificationMode.TRUSTED_OWNERS ->
            ownerId != NULL_UUID && (ownerId == agentId || ownerId in trustedOwnerIds)
    }

    /** True if [rawMessage] looks like an RLVa owner-say command (`@cmd=param,...`). */
    fun isRlvaCommand(rawMessage: String): Boolean = rawMessage.length >= 2 && rawMessage[0] == '@'

    /**
     * Parse and apply one incoming RLVa command string (e.g. `@sit=n,tplm=n` or `@version=2222`).
     * Returns any side effects the session should dispatch (such as channel replies or force-sit).
     */
    fun processCommand(
        objectId: UUID,
        objectName: String,
        rawMessage: String,
    ): List<RlvaEffect> {
        if (!enabled || !isRlvaCommand(rawMessage)) return emptyList()
        if (objectName.isNotBlank()) objectNames[objectId] = objectName

        val effects = ArrayList<RlvaEffect>()
        val tokens = rawMessage.substring(1).split(',')
        for (rawToken in tokens) {
            val token = rawToken.trim()
            if (token.isEmpty()) continue
            val eqIdx = token.indexOf('=')
            val lhs = if (eqIdx >= 0) token.substring(0, eqIdx).trim() else token
            val param = if (eqIdx >= 0) token.substring(eqIdx + 1).trim() else ""

            val colonIdx = lhs.indexOf(':')
            val behaviour = (if (colonIdx >= 0) lhs.substring(0, colonIdx) else lhs).lowercase()
            val option = if (colonIdx >= 0) lhs.substring(colonIdx + 1).trim() else ""

            when (behaviour) {
                "clear" -> {
                    if (option.isEmpty()) {
                        byObject.remove(objectId)
                        sphereParamsByObject.remove(objectId)
                    } else {
                        byObject[objectId]?.removeIf { it.contains(option, ignoreCase = true) }
                        if (byObject[objectId]?.isEmpty() == true) byObject.remove(objectId)
                        if (option.contains("setsphere", ignoreCase = true) || option.contains("sphere", ignoreCase = true)) {
                            sphereParamsByObject.remove(objectId)
                        }
                    }
                }

                "version" -> param.toIntOrNull()?.takeIf { it > 0 }?.let { ch ->
                    effects += RlvaEffect.ReplyOnChannel(ch, RLV_VERSION_STRING)
                }

                "versionnew" -> param.toIntOrNull()?.takeIf { it > 0 }?.let { ch ->
                    effects += RlvaEffect.ReplyOnChannel(ch, RLVA_VERSION_NEW_STRING)
                }

                "versionnum" -> param.toIntOrNull()?.takeIf { it > 0 }?.let { ch ->
                    effects += RlvaEffect.ReplyOnChannel(ch, RLVA_VERSION_NUM)
                }

                "getstatus" -> param.toIntOrNull()?.takeIf { it > 0 }?.let { ch ->
                    val filter = option.lowercase()
                    val list = byObject[objectId].orEmpty()
                        .filter { filter.isEmpty() || it.contains(filter) }
                        .sorted()
                    effects += RlvaEffect.ReplyOnChannel(ch, if (list.isEmpty()) "/" else "/" + list.joinToString("/"))
                }

                "getstatusall" -> param.toIntOrNull()?.takeIf { it > 0 }?.let { ch ->
                    val filter = option.lowercase()
                    val list = byObject.values.flatten().distinct()
                        .filter { filter.isEmpty() || it.contains(filter) }
                        .sorted()
                    effects += RlvaEffect.ReplyOnChannel(ch, if (list.isEmpty()) "/" else "/" + list.joinToString("/"))
                }

                "sit" -> {
                    if (param.equals("force", ignoreCase = true) && option.isNotEmpty()) {
                        runCatching { UUID.fromString(option) }.getOrNull()?.let { target ->
                            effects += RlvaEffect.ForceSit(target)
                        }
                    } else {
                        applyRestriction(objectId, behaviour, option, param)
                    }
                }

                "unsit" -> {
                    if (param.equals("force", ignoreCase = true)) {
                        effects += RlvaEffect.ForceUnsit
                    } else {
                        applyRestriction(objectId, behaviour, option, param)
                    }
                }

                "tpto" -> {
                    if (param.equals("force", ignoreCase = true) && option.isNotEmpty()) {
                        val coordPart = option.substringBefore(';').trim()
                        val rawParts = coordPart.split('/')
                        if (rawParts.size == 3) {
                            val globalX = rawParts[0].trim().toDoubleOrNull()
                            val globalY = rawParts[1].trim().toDoubleOrNull()
                            val globalZ = rawParts[2].trim().toDoubleOrNull()
                            if (
                                globalX != null && globalY != null && globalZ != null &&
                                globalX.isFinite() && globalY.isFinite() && globalZ.isFinite() &&
                                globalX >= 0.0 && globalY >= 0.0 && globalZ >= 0.0
                            ) {
                                val regionX = floor(globalX / 256.0).toLong() * 256L
                                val regionY = floor(globalY / 256.0).toLong() * 256L
                                val regionHandle = (regionX shl 32) or (regionY and 0xFFFFFFFFL)
                                val localX = (globalX % 256.0).toFloat().coerceIn(0f, 256f)
                                val localY = (globalY % 256.0).toFloat().coerceIn(0f, 256f)
                                val localZ = globalZ.toFloat().coerceIn(0f, 4096f)
                                effects += RlvaEffect.ForceTeleport(regionHandle, localX, localY, localZ)
                            }
                        }
                    }
                }

                "setrot" -> {
                    if (param.equals("force", ignoreCase = true) && option.isNotEmpty()) {
                        option.toDoubleOrNull()?.takeIf { it.isFinite() }?.let { rlvaRad ->
                            val slYaw = wrapAngle((PI / 2.0 - rlvaRad).toFloat())
                            effects += RlvaEffect.ForceYaw(slYaw)
                        }
                    }
                }

                "getinv" -> param.toIntOrNull()?.takeIf { it > 0 }?.let { ch ->
                    effects += RlvaEffect.QuerySharedFolder(channel = ch, subPath = option, includeWornState = false)
                }

                "getinvworn" -> param.toIntOrNull()?.takeIf { it > 0 }?.let { ch ->
                    effects += RlvaEffect.QuerySharedFolder(channel = ch, subPath = option, includeWornState = true)
                }

                "findfolder" -> param.toIntOrNull()?.takeIf { it > 0 }?.let { ch ->
                    effects += RlvaEffect.FindSharedFolder(channel = ch, criteria = option)
                }

                "attach" -> {
                    if (param.equals("force", ignoreCase = true)) {
                        effects += RlvaEffect.AttachSharedFolder(subPath = option, recursive = false, replaceExisting = true)
                    } else {
                        applyRestriction(objectId, behaviour, option, param)
                    }
                }

                "attachover" -> {
                    if (param.equals("force", ignoreCase = true)) {
                        effects += RlvaEffect.AttachSharedFolder(subPath = option, recursive = false, replaceExisting = false)
                    } else {
                        applyRestriction(objectId, "attach", option, param)
                    }
                }

                "attachall" -> {
                    if (param.equals("force", ignoreCase = true)) {
                        effects += RlvaEffect.AttachSharedFolder(subPath = option, recursive = true, replaceExisting = true)
                    } else {
                        applyRestriction(objectId, "attach", option, param)
                    }
                }

                "attachallover" -> {
                    if (param.equals("force", ignoreCase = true)) {
                        effects += RlvaEffect.AttachSharedFolder(subPath = option, recursive = true, replaceExisting = false)
                    } else {
                        applyRestriction(objectId, "attach", option, param)
                    }
                }

                "detach" -> {
                    if (param.equals("force", ignoreCase = true)) {
                        when {
                            option.isEmpty() -> effects += RlvaEffect.ForceDetachAttachments()

                            WornAttachmentTracker.isKnownPointName(option) -> {
                                effects += RlvaEffect.ForceDetachAttachments(
                                    pointName = WornAttachmentTracker.normalizePointName(option),
                                )
                            }

                            else -> effects += RlvaEffect.DetachSharedFolder(subPath = option, recursive = false)
                        }
                    } else {
                        applyRestriction(objectId, behaviour, option, param)
                    }
                }

                "detachall" -> {
                    if (param.equals("force", ignoreCase = true)) {
                        effects += RlvaEffect.DetachSharedFolder(subPath = option, recursive = true)
                    } else {
                        applyRestriction(objectId, "detach", option, param)
                    }
                }

                "remattach" -> {
                    if (param.equals("force", ignoreCase = true)) {
                        when {
                            option.isEmpty() -> effects += RlvaEffect.ForceDetachAttachments()

                            WornAttachmentTracker.isKnownPointName(option) -> {
                                effects += RlvaEffect.ForceDetachAttachments(
                                    pointName = WornAttachmentTracker.normalizePointName(option),
                                )
                            }
                        }
                    } else {
                        applyRestriction(objectId, behaviour, option, param)
                    }
                }

                "remoutfit" -> {
                    if (param.equals("force", ignoreCase = true)) {
                        if (option.isEmpty()) {
                            effects += RlvaEffect.ForceRemoveOutfit()
                        } else {
                            val normLayer = option.trim().lowercase()
                            if (WearableType.entries.any { it.rlvaName == normLayer }) {
                                effects += RlvaEffect.ForceRemoveOutfit(layerName = normLayer)
                            }
                        }
                    } else {
                        applyRestriction(objectId, behaviour, option, param)
                    }
                }

                "detachme" -> {
                    if (param.equals("force", ignoreCase = true)) {
                        effects += RlvaEffect.ForceDetachSelf(objectId = objectId)
                    }
                }

                "getattach" -> param.toIntOrNull()?.takeIf { it > 0 }?.let { ch ->
                    val normPoint = if (option.isEmpty()) "" else WornAttachmentTracker.normalizePointName(option)
                    effects += RlvaEffect.QueryAttachments(channel = ch, pointName = normPoint)
                }

                "getoutfit" -> param.toIntOrNull()?.takeIf { it > 0 }?.let { ch ->
                    effects += RlvaEffect.QueryOutfit(channel = ch, layerName = option.trim().lowercase())
                }

                "setsphere" -> {
                    handleSetSphereCommand(objectId, option, param)
                }

                "setsphere_distmin",
                "setsphere_distmax",
                "setsphere_valuemin",
                "setsphere_valuemax",
                "setsphere_tint",
                "setsphere_mode",
                -> {
                    handleSetSphereParam(objectId, behaviour, option, param)
                }

                else -> applyRestriction(objectId, behaviour, option, param)
            }
        }
        return effects
    }

    private fun handleSetSphereCommand(objectId: UUID, option: String, param: String) {
        when (param.lowercase()) {
            "n", "add" -> {
                applyRestriction(objectId, "setsphere", "", "n")
                val cur = sphereParamsByObject[objectId] ?: RlvaVisionSphereState(active = true)
                var updated = cur.copy(active = true)
                if (option.isNotEmpty()) {
                    val parts = option.split('/').mapNotNull { it.toFloatOrNull() }
                    when {
                        parts.size >= 2 -> updated = updated.copy(
                            distMinMeters = parts[0].coerceAtLeast(0f),
                            distMaxMeters = parts[1].coerceAtLeast(parts[0].coerceAtLeast(0f)),
                        )

                        parts.size == 1 -> updated = updated.copy(
                            distMaxMeters = parts[0].coerceAtLeast(0.1f),
                        )
                    }
                }
                sphereParamsByObject[objectId] = updated
            }

            "y", "rem" -> {
                byObject[objectId]?.removeIf { it == "setsphere" || it.startsWith("setsphere:") }
                if (byObject[objectId]?.isEmpty() == true) byObject.remove(objectId)
                sphereParamsByObject.remove(objectId)
            }
        }
    }

    private fun handleSetSphereParam(objectId: UUID, behaviour: String, option: String, param: String) {
        val p = param.lowercase()
        if (p != "force" && p != "n" && p != "add") return
        val cur = sphereParamsByObject[objectId] ?: RlvaVisionSphereState(active = true)
        val updated = when (behaviour) {
            "setsphere_distmin" -> option.toFloatOrNull()?.let { cur.copy(distMinMeters = it.coerceAtLeast(0f)) } ?: cur

            "setsphere_distmax" -> option.toFloatOrNull()?.let { cur.copy(distMaxMeters = it.coerceAtLeast(0f)) } ?: cur

            "setsphere_valuemin" -> option.toFloatOrNull()?.let { cur.copy(valueMin = it.coerceIn(0f, 1f)) } ?: cur

            "setsphere_valuemax" -> option.toFloatOrNull()?.let { cur.copy(valueMax = it.coerceIn(0f, 1f)) } ?: cur

            "setsphere_mode" -> option.toIntOrNull()?.let { cur.copy(mode = it.coerceIn(0, 2)) } ?: cur

            "setsphere_tint" -> {
                val rgb = option.split('/').mapNotNull { it.toFloatOrNull() }
                if (rgb.size >= 3) {
                    cur.copy(
                        tintRed = rgb[0].coerceIn(0f, 1f),
                        tintGreen = rgb[1].coerceIn(0f, 1f),
                        tintBlue = rgb[2].coerceIn(0f, 1f),
                    )
                } else {
                    cur
                }
            }

            else -> cur
        }
        sphereParamsByObject[objectId] = updated
    }

    private fun applyRestriction(objectId: UUID, behaviour: String, option: String, param: String) {
        val normOption = normalizeOption(option)
        val key = if (normOption.isEmpty()) behaviour else "$behaviour:$normOption"
        when (param.lowercase()) {
            "n", "add" -> {
                val set = byObject.computeIfAbsent(objectId) { ConcurrentHashMap.newKeySet() }
                set += key
            }

            "y", "rem" -> {
                byObject[objectId]?.remove(key)
                if (byObject[objectId]?.isEmpty() == true) byObject.remove(objectId)
            }
        }
    }

    private fun normalizeOption(option: String): String = option.trim().trim('/').lowercase()

    /** Remove all restrictions owned by a detached/deleted object. */
    fun releaseObject(objectId: UUID) {
        byObject.remove(objectId)
        objectNames.remove(objectId)
        sphereParamsByObject.remove(objectId)
    }

    /** Clear every restriction (e.g. on logout or when user disables RLVa). */
    fun clearAll() {
        byObject.clear()
        objectNames.clear()
        sphereParamsByObject.clear()
        standOrigin.set(null)
    }

    /**
     * Record the avatar's pre-sit world position for `@standtp=n`.
     * Preserves any already-stored origin so seat-to-seat switches keep the initial standing spot.
     */
    fun recordStandOrigin(
        regionHandle: Long,
        localX: Float,
        localY: Float,
        localZ: Float,
    ) {
        if (regionHandle == 0L) return
        if (!localX.isFinite() || !localY.isFinite() || !localZ.isFinite()) return
        val _ = standOrigin.compareAndSet(
            null,
            RlvaStandOrigin(
                regionHandle = regionHandle,
                localX = localX,
                localY = localY,
                localZ = localZ,
            ),
        )
    }

    /** Return the currently stored pre-sit origin, if any. */
    fun currentStandOrigin(): RlvaStandOrigin? = standOrigin.get()

    /** Clear any stored pre-sit origin without triggering a teleport. */
    fun clearStandOrigin() {
        standOrigin.set(null)
    }

    /**
     * Atomically consume the stored pre-sit origin and return a [RlvaEffect.ForceTeleport]
     * if and only if `@standtp=n` is currently active.
     */
    fun consumeStandTeleportEffect(): RlvaEffect.ForceTeleport? {
        val origin = standOrigin.getAndSet(null) ?: return null
        if (!requiresStandTeleport()) return null
        return RlvaEffect.ForceTeleport(
            regionHandle = origin.regionHandle,
            localX = origin.localX,
            localY = origin.localY,
            localZ = origin.localZ,
        )
    }

    /** True if [behaviour] is actively restricted by any object while RLVa is enabled. */
    fun isRestricted(behaviour: String, option: String = ""): Boolean {
        if (!enabled) return false
        val b = behaviour.lowercase()
        val normOpt = normalizeOption(option)
        val exact = if (normOpt.isEmpty()) b else "$b:$normOpt"
        return byObject.values.any { set -> b in set || exact in set }
    }

    /** True if an explicit per-option exception (`@behaviour:option=add`) is registered. */
    fun hasException(behaviour: String, option: String): Boolean {
        if (!enabled) return false
        val normOpt = normalizeOption(option)
        if (normOpt.isEmpty()) return false
        val exact = "${behaviour.lowercase()}:$normOpt"
        return byObject.values.any { set -> exact in set }
    }

    // ---- High-level enforcement gates ----
    fun canSit(): Boolean = !isRestricted("sit")
    fun canSitGround(): Boolean = !isRestricted("sitground")
    fun canUnsit(): Boolean = !isRestricted("unsit")
    fun requiresStandTeleport(): Boolean = isRestricted("standtp")
    fun canAlwaysRun(): Boolean = !isRestricted("alwaysrun")
    fun canTempRun(): Boolean = !isRestricted("temprun")
    fun canTeleportLandmark(): Boolean = !isRestricted("tplm")
    fun canTeleportLocation(): Boolean = !isRestricted("tploc")
    fun canAcceptTeleportLure(senderId: UUID? = null): Boolean = !isRestricted("tplure") || (senderId != null && hasException("tplure", senderId.toString()))
    fun canSendChat(channel: Int = 0): Boolean = if (channel == 0) !isRestricted("sendchat") else true
    fun canReceiveChat(): Boolean = !isRestricted("recvchat")
    fun canSendIm(targetId: UUID? = null): Boolean = !isRestricted("sendim") || (targetId != null && hasException("sendim", targetId.toString()))
    fun canReceiveIm(senderId: UUID? = null): Boolean = !isRestricted("recvim") || (senderId != null && hasException("recvim", senderId.toString()))
    fun canFly(): Boolean = !isRestricted("fly")
    fun canOpenInventory(): Boolean = !isRestricted("showinv")
    fun canOpenWorldMap(): Boolean = !isRestricted("showworldmap")
    fun canShowMinimap(): Boolean = !isRestricted("showminimap")
    fun canShowNames(): Boolean = !isRestricted("shownames") && !isRestricted("shownametags")
    fun canShowLocation(): Boolean = !isRestricted("showloc")
    fun canSetEnvironment(): Boolean = !isRestricted("setenv")
    fun canUnlockCamera(): Boolean = !isRestricted("camunlock")
    fun canRez(): Boolean = !isRestricted("rez")
    fun canShare(recipientId: UUID? = null): Boolean = !isRestricted("share") || (recipientId != null && hasException("share", recipientId.toString()))

    /**
     * True if inventory sharing is unrestricted (`@share=n` inactive) or if at least one
     * per-resident `@share:<uuid>=add` exception is active so the user can still choose an
     * exempted recipient.
     */
    fun canShareWithAnyResident(): Boolean {
        if (!isRestricted("share")) return true
        for (set in byObject.values) {
            for (key in set) {
                if (!key.startsWith("share:")) continue
                val option = key.substringAfter(':')
                if (option.isNotEmpty() && runCatching { UUID.fromString(option) }.isSuccess) {
                    return true
                }
            }
        }
        return false
    }

    /**
     * True if worn HUDs may be displayed (`@showhud=n` hides all worn HUDs).
     * Allocation-free fast path for per-frame render checks.
     */
    fun canShowHud(): Boolean {
        if (!enabled || byObject.isEmpty()) return true
        for (set in byObject.values) {
            if ("showhud" in set) return false
        }
        return true
    }

    /**
     * True if the user may touch/interact with the worn HUD identified by [hudObjectId].
     * Blocked while `@showhud=n` is active, or while `@touchhud=n` / `@touchall=n` is active
     * without a matching `@touchhud:<uuid>=add` exception.
     */
    fun canTouchHud(hudObjectId: UUID? = null): Boolean {
        if (!enabled) return true
        if (!canShowHud()) return false
        if (!isRestricted("touchhud") && !isRestricted("touchall")) return true
        return hudObjectId != null && hasException("touchhud", hudObjectId.toString())
    }

    /** True if [objectId] holds a bare `@detach=n` self-lock while RLVa is enabled. */
    fun isObjectDetachLocked(objectId: UUID): Boolean = enabled && byObject[objectId]?.contains("detach") == true

    /** True if any UUID in [objectIds] holds a bare `@detach=n` self-lock while RLVa is enabled. */
    fun isAnyObjectDetachLocked(objectIds: Collection<UUID>): Boolean {
        if (!enabled || objectIds.isEmpty()) return false
        for (id in objectIds) {
            if (byObject[id]?.contains("detach") == true) return true
        }
        return false
    }

    /** True if any object currently holds a bare `@detach=n` self-lock while RLVa is enabled. */
    fun hasAnySelfDetachLock(): Boolean {
        if (!enabled) return false
        return byObject.values.any { "detach" in it }
    }

    /** Snapshot of object UUIDs currently holding a bare `@detach=n` self-lock. */
    fun selfDetachLockedObjectIds(): Set<UUID> {
        if (!enabled) return emptySet()
        val out = LinkedHashSet<UUID>()
        for ((id, set) in byObject) {
            if ("detach" in set) out += id
        }
        return out
    }

    /**
     * True if any active `@remattach:<point>=n` or `@detach:<point>=n` restriction targets a
     * recognized attachment point (distinguishing point locks from `#RLV` folder locks).
     */
    fun hasAnyPointDetachLock(isKnownPointName: (String) -> Boolean): Boolean {
        if (!enabled) return false
        for (set in byObject.values) {
            for (key in set) {
                val option = when {
                    key.startsWith("remattach:") -> key.substringAfter(':')
                    key.startsWith("detach:") -> key.substringAfter(':')
                    else -> continue
                }
                if (option.isNotEmpty() && isKnownPointName(option)) return true
            }
        }
        return false
    }

    /**
     * True if detaching is permitted by global `@remattach=n`, per-object `@detach=n` self-locks
     * matching [objectIds], and per-point `@remattach:<point>=n` / `@detach:<point>=n` locks.
     */
    fun canDetach(
        attachPointName: String = "",
        objectIds: Collection<UUID> = emptyList(),
    ): Boolean {
        if (!enabled) return true
        if (isRestricted("remattach")) return false
        if (isAnyObjectDetachLocked(objectIds)) return false
        if (attachPointName.isNotBlank() && !canDetachPoint(attachPointName)) return false
        return true
    }

    /** True if global `@remattach=n` and optional per-point `@remattach:<point>=n` / `@detach:<point>=n` allow detaching. */
    fun canRemoveAttach(attachPointName: String = ""): Boolean {
        if (!enabled) return true
        if (isRestricted("remattach")) return false
        if (attachPointName.isNotBlank() && !canDetachPoint(attachPointName)) return false
        return true
    }

    /** True if [attachPointName] has no per-point `@remattach:<point>=n` or `@detach:<point>=n` lock. */
    fun canDetachPoint(attachPointName: String): Boolean {
        if (!enabled) return true
        if (attachPointName.isBlank()) return true
        return !isRestrictedExact("remattach", attachPointName) && !isRestrictedExact("detach", attachPointName)
    }

    /** True if [attachPointName] has no per-point `@addattach:<point>=n` or `@attach:<point>=n` lock. */
    fun canAddAttachPoint(attachPointName: String): Boolean {
        if (!enabled) return true
        if (attachPointName.isBlank()) return true
        return !isRestrictedExact("addattach", attachPointName) && !isRestrictedExact("attach", attachPointName)
    }

    /** True if attaching/adding attachments is permitted by `@addattach=n`, `@addattach:<point>=n`, and `@attach:<point>=n`. */
    fun canAddAttach(attachPointName: String = ""): Boolean {
        if (!enabled) return true
        if (isRestricted("addattach")) return false
        if (attachPointName.isNotBlank()) {
            if (isRestrictedExact("addattach", attachPointName) || isRestrictedExact("attach", attachPointName)) {
                return false
            }
        }
        return true
    }

    /** True if wearing/attaching to default attachment point `0` is permitted (`@defaultwear=n`). */
    fun canDefaultWear(): Boolean = !isRestricted("defaultwear")

    /** True if [layerName] has no per-layer `@addoutfit:<layer>=n` lock. */
    fun canAddOutfitLayer(layerName: String): Boolean {
        if (!enabled) return true
        if (layerName.isBlank()) return true
        return !isRestrictedExact("addoutfit", layerName)
    }

    /** True if [layerName] has no per-layer `@remoutfit:<layer>=n` lock. */
    fun canRemoveOutfitLayer(layerName: String): Boolean {
        if (!enabled) return true
        if (layerName.isBlank()) return true
        return !isRestrictedExact("remoutfit", layerName)
    }

    fun canAddOutfit(layerName: String = ""): Boolean = !isRestricted("addoutfit") && (layerName.isEmpty() || !isRestricted("addoutfit", layerName))
    fun canRemoveOutfit(layerName: String = ""): Boolean = !isRestricted("remoutfit") && (layerName.isEmpty() || !isRestricted("remoutfit", layerName))
    fun canModifyOutfit(): Boolean = canAddOutfit() && canRemoveOutfit()

    /** True if attaching items from `#RLV/<folderPath>` is permitted (respecting folder and ancestor locks). */
    fun canAttachSharedFolder(folderPath: String): Boolean {
        if (!enabled) return true
        if (isRestricted("sharedwear")) return false
        for (prefix in folderPathPrefixes(folderPath)) {
            if (isRestrictedExact("attach", prefix) || isRestrictedExact("sharedwear", prefix)) {
                return false
            }
        }
        return true
    }

    /** True if detaching items from `#RLV/<folderPath>` is permitted (respecting folder and ancestor locks). */
    fun canDetachSharedFolder(folderPath: String): Boolean {
        if (!enabled) return true
        if (isRestricted("sharedunwear")) return false
        for (prefix in folderPathPrefixes(folderPath)) {
            if (isRestrictedExact("detach", prefix) || isRestrictedExact("sharedunwear", prefix)) {
                return false
            }
        }
        return true
    }

    /** True if `#RLV/<folderPath>` has any active attach or detach folder lock. */
    fun isFolderLocked(folderPath: String): Boolean = !canAttachSharedFolder(folderPath) || !canDetachSharedFolder(folderPath)

    private fun isRestrictedExact(behaviour: String, option: String): Boolean {
        val normOpt = normalizeOption(option)
        if (normOpt.isEmpty()) return false
        val exact = "${behaviour.lowercase()}:$normOpt"
        return byObject.values.any { set -> exact in set }
    }

    private fun folderPathPrefixes(folderPath: String): List<String> {
        val segments = normalizeOption(folderPath).split('/').filter { it.isNotEmpty() }
        if (segments.isEmpty()) return emptyList()
        val out = ArrayList<String>(segments.size)
        var acc = ""
        for (seg in segments) {
            acc = if (acc.isEmpty()) seg else "$acc/$seg"
            out += acc
        }
        return out
    }

    /** Maximum allowed camera distance in meters (`@camdistmax:<dist>` / `@camzoommax`), or null if unrestricted. */
    fun maxCameraDistanceMeters(): Float? {
        if (!enabled) return null
        var limit: Float? = null
        for (set in byObject.values) {
            for (k in set) {
                if (k.startsWith("camdistmax:") || k.startsWith("camzoommax:")) {
                    val d = k.substringAfter(':').toFloatOrNull()
                    if (d != null && d >= 0f) {
                        limit = minOf(limit ?: d, d)
                    }
                }
            }
        }
        return limit
    }

    /** Minimum allowed camera distance in meters (`@camdistmin:<dist>` / `@camzoommin`), or null if unrestricted. */
    fun minCameraDistanceMeters(): Float? {
        if (!enabled) return null
        var limit: Float? = null
        for (set in byObject.values) {
            for (k in set) {
                if (k.startsWith("camdistmin:") || k.startsWith("camzoommin:")) {
                    val d = k.substringAfter(':').toFloatOrNull()
                    if (d != null && d >= 0f) {
                        limit = maxOf(limit ?: d, d)
                    }
                }
            }
        }
        return limit
    }

    /** Current aggregated `@setsphere` vision-sphere state, or [RlvaVisionSphereState.INACTIVE] when disabled/clear. */
    fun visionSphereState(): RlvaVisionSphereState {
        if (!enabled || !isRestricted("setsphere")) return RlvaVisionSphereState.INACTIVE
        val activeConfigs = byObject.entries
            .filter { (_, set) -> "setsphere" in set }
            .map { (objId, _) -> sphereParamsByObject[objId] ?: RlvaVisionSphereState(active = true) }
        if (activeConfigs.isEmpty()) return RlvaVisionSphereState(active = true)
        val first = activeConfigs.first()
        var distMin = first.distMinMeters
        var distMax = first.distMaxMeters
        var valueMin = first.valueMin
        var valueMax = first.valueMax
        var tintR = first.tintRed
        var tintG = first.tintGreen
        var tintB = first.tintBlue
        var mode = first.mode
        for (cfg in activeConfigs.drop(1)) {
            distMin = minOf(distMin, cfg.distMinMeters)
            distMax = minOf(distMax, cfg.distMaxMeters)
            valueMin = maxOf(valueMin, cfg.valueMin)
            valueMax = maxOf(valueMax, cfg.valueMax)
            tintR = cfg.tintRed
            tintG = cfg.tintGreen
            tintB = cfg.tintBlue
            mode = cfg.mode
        }
        return RlvaVisionSphereState(
            active = true,
            distMinMeters = distMin,
            distMaxMeters = distMax.coerceAtLeast(distMin),
            valueMin = valueMin,
            valueMax = valueMax,
            tintRed = tintR,
            tintGreen = tintG,
            tintBlue = tintB,
            mode = mode,
        )
    }

    /** Maximum touch distance in meters (`@fartouch` / `@fartouch:<dist>`), or null if unrestricted. */
    fun maxTouchDistanceMeters(): Float? {
        if (!enabled) return null
        var limit: Float? = null
        for (set in byObject.values) {
            for (k in set) {
                if (k == "fartouch") {
                    limit = minOf(limit ?: 1.5f, 1.5f)
                } else if (k.startsWith("fartouch:")) {
                    val d = k.substringAfter(':').toFloatOrNull()
                    if (d != null && d >= 0f) {
                        limit = minOf(limit ?: d, d)
                    }
                }
            }
        }
        return limit
    }

    /** Maximum sit-teleport distance in meters (`@sittp` / `@sittp:<dist>`), or null if unrestricted. */
    fun maxSitDistanceMeters(): Float? {
        if (!enabled) return null
        var limit: Float? = null
        for (set in byObject.values) {
            for (k in set) {
                if (k == "sittp") {
                    limit = minOf(limit ?: 1.5f, 1.5f)
                } else if (k.startsWith("sittp:")) {
                    val d = k.substringAfter(':').toFloatOrNull()
                    if (d != null && d >= 0f) {
                        limit = minOf(limit ?: d, d)
                    }
                }
            }
        }
        return limit
    }

    // ---- #RLV shared folder tree resolution, worn-state bitmasks, and queries ----

    /** Locate the `#RLV` root folder directly under `inv.rootId`, or null if absent. */
    fun findSharedRootFolder(inv: InventoryState): InventoryFolder? {
        val rootId = inv.rootId ?: return null
        return inv.children(rootId).firstOrNull {
            it.name.equals(SHARED_ROOT_NAME, ignoreCase = true)
        }
    }

    /**
     * Resolve `#RLV/<subPath>` inside [inv].
     * Strictly ignores any folder segment starting with `.` (dot-folders), matching Firestorm RLVa.
     */
    fun resolveSharedFolder(inv: InventoryState, subPath: String): InventoryFolder? {
        val rlvRoot = findSharedRootFolder(inv) ?: return null
        val segments = subPath.split('/').map { it.trim() }.filter { it.isNotEmpty() }
        if (segments.isEmpty()) return rlvRoot
        var current = rlvRoot
        for (seg in segments) {
            if (seg.startsWith(".")) return null
            val next = inv.children(current.id).firstOrNull {
                !it.name.startsWith(".") && it.name.equals(seg, ignoreCase = true)
            } ?: return null
            current = next
        }
        return current
    }

    /** Visible (non-dot) direct child folders of [folderId], sorted alphabetically. */
    fun visibleSharedSubfolders(inv: InventoryState, folderId: UUID): List<InventoryFolder> = inv.children(folderId).filter { it.name.isNotBlank() && !it.name.startsWith(".") }

    /**
     * Format `#RLV` reply for `@getinv` or `@getinvworn` against [inv] and [wornItemIds].
     * For `@getinvworn`, emits `|<self_digits>,<child>|<child_digits>,...` where each 2-digit mask is:
     * - first digit: direct wearable/attachable items (`0`=none, `1`=none worn, `2`=some worn, `3`=all worn)
     * - second digit: descendant visible subfolder items (`0`=none, `1`=none worn, `2`=some worn, `3`=all worn)
     */
    fun querySharedFolderReply(
        inv: InventoryState,
        subPath: String,
        includeWornState: Boolean,
        wornItemIds: Set<UUID>,
    ): String {
        val target = resolveSharedFolder(inv, subPath) ?: return ""
        val children = visibleSharedSubfolders(inv, target.id)
        if (!includeWornState) {
            return children.joinToString(",") { it.name }
        }
        val selfMask = computeFolderWornMask(inv, target.id, wornItemIds)
        val childMasks = children.associate { it.name to computeFolderWornMask(inv, it.id, wornItemIds) }
        return formatSharedFolderReply(
            subFolderNames = children.map { it.name },
            includeWornState = true,
            selfWornMask = selfMask,
            childWornMasks = childMasks,
        )
    }

    /** Compute the 2-digit RLVa `@getinvworn` worn-state mask (`00`..`33`) for [folderId]. */
    fun computeFolderWornMask(
        inv: InventoryState,
        folderId: UUID,
        wornItemIds: Set<UUID>,
    ): String {
        val directItems = wearableOrAttachableItems(inv, folderId)
        val directDigit = wornStateDigit(inv, directItems, wornItemIds)
        val descendantItems = collectDescendantWearableItems(inv, folderId)
        val descendantDigit = wornStateDigit(inv, descendantItems, wornItemIds)
        return "$directDigit$descendantDigit"
    }

    /**
     * Resolve `@findfolder:<criteria>=<channel>` where [criteria] is `&&`-separated keywords.
     * Excludes dot-folders and all folders beneath dot-folders. Returns relative path under `#RLV` or `""`.
     */
    fun findSharedFolderPath(inv: InventoryState, criteria: String): String {
        val rlvRoot = findSharedRootFolder(inv) ?: return ""
        val keywords = criteria.split("&&").map { it.trim().lowercase() }.filter { it.isNotEmpty() }
        if (keywords.isEmpty()) return ""

        val queue = ArrayDeque<Pair<InventoryFolder, String>>()
        for (child in visibleSharedSubfolders(inv, rlvRoot.id)) {
            queue.addLast(child to child.name)
        }
        val visited = HashSet<UUID>()
        while (queue.isNotEmpty()) {
            val (folder, relPath) = queue.removeFirst()
            if (!visited.add(folder.id)) continue
            val lowerPath = relPath.lowercase()
            if (keywords.all { lowerPath.contains(it) }) {
                return relPath
            }
            for (child in visibleSharedSubfolders(inv, folder.id)) {
                queue.addLast(child to "$relPath/${child.name}")
            }
        }
        return ""
    }

    /**
     * Collect wearable/attachable items from `#RLV/<subPath>` (and visible non-dot descendants when [recursive] is true),
     * paired with their relative `#RLV` folder path so per-folder lock rules can be evaluated.
     */
    fun collectSharedFolderItems(
        inv: InventoryState,
        subPath: String,
        recursive: Boolean,
    ): List<Pair<String, InventoryItem>> {
        val target = resolveSharedFolder(inv, subPath) ?: return emptyList()
        val basePath = normalizeOption(subPath)
        val out = ArrayList<Pair<String, InventoryItem>>()
        val visited = HashSet<UUID>()
        val queue = ArrayDeque<Pair<InventoryFolder, String>>()
        queue.addLast(target to basePath)
        while (queue.isNotEmpty()) {
            val (folder, relPath) = queue.removeFirst()
            if (!visited.add(folder.id)) continue
            for (item in wearableOrAttachableItems(inv, folder.id)) {
                out += relPath to item
            }
            if (recursive) {
                for (child in visibleSharedSubfolders(inv, folder.id)) {
                    val nextPath = if (relPath.isEmpty()) child.name.lowercase() else "$relPath/${child.name.lowercase()}"
                    queue.addLast(child to nextPath)
                }
            }
        }
        return out
    }

    private fun wearableOrAttachableItems(inv: InventoryState, folderId: UUID): List<InventoryItem> = inv.items[folderId].orEmpty().filter { item ->
        val eff = inv.effectiveAssetType(item)
        eff == 5 || eff == 13 || eff == 6 || eff == 49
    }

    private fun collectDescendantWearableItems(inv: InventoryState, folderId: UUID): List<InventoryItem> {
        val out = ArrayList<InventoryItem>()
        val visited = HashSet<UUID>()
        val queue = ArrayDeque<InventoryFolder>()
        for (child in visibleSharedSubfolders(inv, folderId)) {
            queue.addLast(child)
        }
        while (queue.isNotEmpty()) {
            val folder = queue.removeFirst()
            if (!visited.add(folder.id)) continue
            out += wearableOrAttachableItems(inv, folder.id)
            for (child in visibleSharedSubfolders(inv, folder.id)) {
                queue.addLast(child)
            }
        }
        return out
    }

    private fun wornStateDigit(
        inv: InventoryState,
        items: List<InventoryItem>,
        wornItemIds: Set<UUID>,
    ): Int {
        if (items.isEmpty()) return 0
        var wornCount = 0
        for (item in items) {
            val targetId = inv.linkTargetId(item)
            if (item.id in wornItemIds || targetId in wornItemIds) {
                wornCount++
            }
        }
        return when {
            wornCount == 0 -> 1
            wornCount == items.size -> 3
            else -> 2
        }
    }

    /** Format `#RLV` folder responses for `@getinv` and `@getinvworn`. */
    fun formatSharedFolderReply(
        subFolderNames: List<String>,
        includeWornState: Boolean,
        selfWornMask: String = "00",
        childWornMasks: Map<String, String> = emptyMap(),
    ): String {
        val clean = subFolderNames.map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith(".") }.sorted()
        return if (!includeWornState) {
            clean.joinToString(",")
        } else {
            (listOf("|$selfWornMask") + clean.map { "$it|${childWornMasks[it] ?: "00"}" }).joinToString(",")
        }
    }

    /** Snapshot of all active restrictions for the Settings / HUD RLVa audit sheet. */
    fun activeRestrictions(): List<RlvaRestriction> {
        if (!enabled) return emptyList()
        val out = ArrayList<RlvaRestriction>()
        for ((objId, set) in byObject) {
            val name = objectNames[objId] ?: objId.toString().take(8)
            for (k in set.sorted()) {
                val parts = k.split(':', limit = 2)
                out += RlvaRestriction(
                    objectId = objId,
                    objectName = name,
                    behaviour = parts[0],
                    option = parts.getOrElse(1) { "" },
                )
            }
        }
        return out
    }

    val activeCount: Int get() = if (!enabled) 0 else byObject.values.sumOf { it.size }

    companion object {
        val NULL_UUID: UUID = UUID(0L, 0L)
        const val SHARED_ROOT_NAME = "#RLV"
        const val RLV_VERSION_STRING = "RestrainedLove viewer v2.9.28 (Linkpoint RLVa 2.4.2)"
        const val RLVA_VERSION_NEW_STRING = "RestrainedLove viewer v2.9.28 (Linkpoint RLVa 2.4.2.0)"
        const val RLVA_VERSION_NUM = "2092800"
        const val MAX_ATTACHMENT_POINT_ID = 55

        /**
         * Canonical RLVa `@getoutfit` wearable order (RLV 2.9.28 / RLVa 2.4.2):
         * 9 alphabetical clothing layers, 4 mandatory body parts, and 4 BoM / physics layers.
         */
        val RLVA_OUTFIT_ORDER: List<WearableType> = listOf(
            WearableType.GLOVES,
            WearableType.JACKET,
            WearableType.PANTS,
            WearableType.SHIRT,
            WearableType.SHOES,
            WearableType.SKIRT,
            WearableType.SOCKS,
            WearableType.UNDERPANTS,
            WearableType.UNDERSHIRT,
            WearableType.SKIN,
            WearableType.EYES,
            WearableType.HAIR,
            WearableType.SHAPE,
            WearableType.ALPHA,
            WearableType.TATTOO,
            WearableType.PHYSICS,
            WearableType.UNIVERSAL,
        )

        /**
         * Format an RLVa `@getattach[:<point>]` reply from the set of occupied attachment point IDs (`1..55`).
         * When [pointName] is empty, returns a 56-character binary mask across point IDs `0..55` (index 0 is always `'0'`).
         * When [pointName] is non-empty, returns `"1"` if the named point is occupied or `"0"` otherwise.
         */
        fun formatGetAttachReply(
            wornPointIds: Set<Int>,
            pointName: String = "",
        ): String {
            if (pointName.isNotEmpty()) {
                val pt = WornAttachmentTracker.pointIdForName(pointName) ?: return "0"
                return if (pt in wornPointIds) "1" else "0"
            }
            val sb = StringBuilder(MAX_ATTACHMENT_POINT_ID + 1)
            for (pt in 0..MAX_ATTACHMENT_POINT_ID) {
                sb.append(if (pt > 0 && pt in wornPointIds) '1' else '0')
            }
            return sb.toString()
        }

        /**
         * Format an RLVa `@getoutfit[:<layer>]` reply from the set of currently worn [WearableType] slots.
         * When [layerName] is empty, returns a binary mask in [RLVA_OUTFIT_ORDER].
         * When [layerName] is non-empty, returns `"1"` if that layer is worn or `"0"` otherwise.
         */
        fun formatGetOutfitReply(
            wornTypes: Set<WearableType>,
            layerName: String = "",
        ): String {
            if (layerName.isNotEmpty()) {
                val target = WearableType.entries.firstOrNull { it.rlvaName == layerName.trim().lowercase() } ?: return "0"
                return if (target in wornTypes) "1" else "0"
            }
            val sb = StringBuilder(RLVA_OUTFIT_ORDER.size)
            for (type in RLVA_OUTFIT_ORDER) {
                sb.append(if (type in wornTypes) '1' else '0')
            }
            return sb.toString()
        }

        /** Wrap an angle in radians into `[-PI, PI]`. */
        internal fun wrapAngle(angle: Float): Float {
            val twoPi = (2.0 * PI).toFloat()
            var wrapped = angle % twoPi
            if (wrapped > PI) {
                wrapped -= twoPi
            } else if (wrapped < -PI) {
                wrapped += twoPi
            }
            return wrapped
        }
    }
}
