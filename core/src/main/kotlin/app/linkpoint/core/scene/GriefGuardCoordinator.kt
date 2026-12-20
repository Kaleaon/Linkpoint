package app.linkpoint.core.scene

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/** Anomaly category detected by [GriefGuardCoordinator]. */
enum class GriefGuardAnomalyKind {
    PARTICLE_FLOOD,
    SOUND_SPAM,
    AVATAR_CRASHER_ARC,
    AVATAR_ATTACHMENT_BURST,
}

/** Tunable thresholds for automated GriefGuard anomaly detection and temporary quarantine. */
data class GriefGuardConfig(
    /** Rolling detection window in milliseconds (default 2 seconds). */
    val windowMs: Long = 2_000L,
    /** Per-emitter sprite count that qualifies as a particle flood when sustained. */
    val particleSpriteCountThreshold: Int = 280,
    /** Fraction of global `maxParticles` budget occupied by a single emitter to qualify as a flood. */
    val particleBudgetShareThreshold: Float = 0.65f,
    /** Minimum global `maxParticles` budget required before budget-share checks apply. */
    val particleBudgetShareMinCap: Int = 64,
    /** How long an emitter must exceed particle thresholds before auto-quarantine (ms). */
    val particleSustainedDurationMs: Long = 1_000L,
    /** Instant flood sprite threshold when emitter also consumes >= 80% of budget. */
    val particleInstantFloodSpriteThreshold: Int = 360,
    /** Number of `SoundEvent.Trigger` bursts from one object or owner inside [windowMs] to quarantine. */
    val soundTriggerBurstThreshold: Int = 12,
    /** Extreme Avatar Rendering Cost (ARC) ceiling that triggers crasher quarantine. */
    val crasherArcThreshold: Int = AvatarComplexity.DEFAULT_CRASHER_COMPLEXITY_THRESHOLD,
    /** Rapid net positive attachment count burst inside [windowMs] that triggers quarantine. */
    val attachmentBurstThreshold: Int = 15,
    /** Maximum number of retained incident snapshots. */
    val maxIncidents: Int = 64,
    /** Maximum tracked telemetry keys per channel to bound memory on crowded regions. */
    val maxTrackedSources: Int = 512,
)

/**
 * Structured incident snapshot captured when [GriefGuardCoordinator] automatically quarantines
 * a griefing source, ready for Undo/Restore, permanent blacklist promotion, or pre-filling
 * `ReportAbuseDialog` without auto-submitting.
 */
data class GriefGuardIncident(
    val id: Long,
    val targetId: UUID,
    val targetType: AssetBlacklistType,
    val offenderId: UUID? = null,
    val offenderName: String? = null,
    val objectId: UUID? = null,
    val objectName: String? = null,
    val soundId: UUID? = null,
    val reason: GriefGuardAnomalyKind,
    val detail: String,
    val timestampMs: Long,
    val regionName: String,
    val regionId: UUID? = null,
    val position: Vec3? = null,
    val restored: Boolean = false,
    val promotedPermanent: Boolean = false,
)

/** Immutable reactive state snapshot exposed by [GriefGuardCoordinator]. */
data class GriefGuardState(
    val incidents: List<GriefGuardIncident> = emptyList(),
    val latestBannerIncident: GriefGuardIncident? = null,
    val sessionExemptIds: Set<UUID> = emptySet(),
    val quarantinedAvatarIds: Set<UUID> = emptySet(),
) {
    val activeIncidentCount: Int
        get() = incidents.count { !it.restored && !it.promotedPermanent }
}

/**
 * Thread-safe unified anomaly detector and auto-quarantine coordinator tracking rolling-window
 * telemetry per object UUID and owner UUID across particles, 3D audio triggers, and avatar
 * complexity / attachment bursts.
 *
 * Guardrails:
 * - Never quarantines `selfAvatarId` or worn local HUD attachments, enforcing
 *   [AssetBlacklistStore.isValidTarget].
 * - Writes only session-only temporary entries via [AssetBlacklistStore.addTemporary].
 * - Keeps per-frame telemetry hooks O(1) with lock-free fast paths for normal sources.
 * - Restoring a quarantined UUID removes it from [AssetBlacklistStore] and marks it session-exempt
 *   so legitimate venues/emitters are not re-quarantined during the same session.
 */
class GriefGuardCoordinator(
    private val blacklistStore: AssetBlacklistStore,
    private val clock: () -> Long = System::currentTimeMillis,
    val config: GriefGuardConfig = GriefGuardConfig(),
    private val selfAvatarIdProvider: () -> UUID? = { null },
    private val regionNameProvider: () -> String = { "—" },
    private val regionIdProvider: () -> UUID? = { null },
    private val nameResolver: (UUID) -> String? = { null },
) {
    private class ParticleStreak(
        @Volatile var firstExceedMs: Long,
        @Volatile var lastSeenMs: Long,
    )

    private class SoundRing(capacity: Int) {
        val timestamps = LongArray(capacity.coerceAtLeast(1))
        var head = 0
        var count = 0

        fun recordAndCountWithinWindow(nowMs: Long, windowMs: Long): Int {
            timestamps[head] = nowMs
            head = (head + 1) % timestamps.size
            if (count < timestamps.size) count++
            val cutoff = nowMs - windowMs
            var inWindow = 0
            for (i in 0 until count) {
                if (timestamps[i] >= cutoff) inWindow++
            }
            return inWindow
        }
    }

    private class AttachmentBurstTracker(
        var lastAttachmentCount: Int,
        var windowStartMs: Long,
        var positiveDeltaInWindow: Int,
    )

    private val stateLock = Any()
    private val nextIncidentId = AtomicLong(1L)

    // Fast lock-free lookup sets for hot per-frame paths.
    private val exemptIds = ConcurrentHashMap.newKeySet<UUID>()
    private val quarantinedTargets = ConcurrentHashMap.newKeySet<UUID>()
    private val quarantinedAvatars = ConcurrentHashMap.newKeySet<UUID>()

    // Bounded rolling-window telemetry maps.
    private val particleStreaks = ConcurrentHashMap<UUID, ParticleStreak>()
    private val soundObjectRings = ConcurrentHashMap<UUID, SoundRing>()
    private val soundOwnerRings = ConcurrentHashMap<UUID, SoundRing>()
    private val avatarBurstTrackers = ConcurrentHashMap<UUID, AttachmentBurstTracker>()

    private val incidentList = ArrayList<GriefGuardIncident>()
    private var bannerIncident: GriefGuardIncident? = null

    private val _state = MutableStateFlow(GriefGuardState())
    val state: StateFlow<GriefGuardState> = _state.asStateFlow()

    /** Lock-free check whether [id] was restored by the user and exempted for this session. */
    fun isSessionExempt(id: UUID?): Boolean = id != null && id in exemptIds

    /** Lock-free check whether [id] is currently auto-quarantined in this session. */
    fun isQuarantined(id: UUID?): Boolean = id != null && id in quarantinedTargets

    /** Lock-free check whether [avatarId] is currently forced into JellyDoll quarantine. */
    fun isAvatarQuarantined(avatarId: UUID?): Boolean = avatarId != null && avatarId in quarantinedAvatars

    /**
     * Records per-frame particle emitter telemetry from `SharedParticleStepCoordinator.step`.
     *
     * O(1) per emitter. Returns a newly created [GriefGuardIncident] if the emitter crossed
     * the flood threshold and was temporarily quarantined on this frame, or `null` otherwise.
     */
    fun recordParticleEmission(
        objectId: UUID?,
        ownerId: UUID?,
        spriteCount: Int,
        maxParticles: Int,
        objectName: String? = null,
        position: Vec3? = null,
        isSelfAttachment: Boolean = false,
    ): GriefGuardIncident? {
        if (isSelfAttachment || objectId == null || spriteCount <= 0) return null
        val selfId = selfAvatarIdProvider()
        if (!AssetBlacklistStore.isValidTarget(objectId, selfId)) return null
        if (objectId in exemptIds || (ownerId != null && ownerId in exemptIds)) return null
        if (objectId in quarantinedTargets) return null

        val budgetShare = if (maxParticles >= config.particleBudgetShareMinCap) {
            spriteCount.toFloat() / maxParticles.toFloat()
        } else {
            0f
        }
        val exceedsCount = spriteCount >= config.particleSpriteCountThreshold
        val exceedsShare = budgetShare >= config.particleBudgetShareThreshold

        if (!exceedsCount && !exceedsShare) {
            val _ = particleStreaks.remove(objectId)
            return null
        }

        val now = clock()
        if (particleStreaks.size >= config.maxTrackedSources && !particleStreaks.containsKey(objectId)) {
            pruneStaleParticleStreaks(now)
        }
        val streak = particleStreaks.compute(objectId) { _, existing ->
            if (existing == null || now - existing.lastSeenMs > config.windowMs) {
                ParticleStreak(firstExceedMs = now, lastSeenMs = now)
            } else {
                existing.lastSeenMs = now
                existing
            }
        } ?: return null

        val sustainedMs = now - streak.firstExceedMs
        val instantFlood = spriteCount >= config.particleInstantFloodSpriteThreshold && budgetShare >= 0.80f
        if (!instantFlood && sustainedMs < config.particleSustainedDurationMs) {
            return null
        }

        val _ = particleStreaks.remove(objectId)
        val sharePct = (budgetShare * 100f).toInt().coerceIn(0, 100)
        val detail = if (sharePct > 0) {
            "$spriteCount sprites ($sharePct% budget)"
        } else {
            "$spriteCount sprites"
        }
        return quarantineSource(
            targetId = objectId,
            targetType = AssetBlacklistType.OBJECT,
            offenderId = ownerId?.takeIf { AssetBlacklistStore.isValidTarget(it, selfId) },
            objectId = objectId,
            objectName = objectName,
            soundId = null,
            reason = GriefGuardAnomalyKind.PARTICLE_FLOOD,
            detail = detail,
            nowMs = now,
            position = position,
            selfId = selfId,
            forceAvatarJellyDoll = false,
        )
    }

    /**
     * Records a `SoundEvent.Trigger` occurrence from `SoundScene.onEvent`.
     *
     * O(1) bounded ring buffer per object/owner. Never quarantines worn local HUDs or
     * `selfAvatarId`. Returns a [GriefGuardIncident] when the burst threshold is exceeded.
     */
    fun recordSoundTrigger(
        objectId: UUID?,
        ownerId: UUID?,
        soundId: UUID,
        position: Vec3? = null,
        objectName: String? = null,
        isLocalHud: Boolean = false,
    ): GriefGuardIncident? {
        if (isLocalHud) return null
        val selfId = selfAvatarIdProvider()
        // Never quarantine the resident's own avatar or sound triggers emitted by self.
        if (selfId != null && (objectId == selfId || (objectId == null && ownerId == selfId))) {
            return null
        }

        val validObjectId = objectId?.takeIf { AssetBlacklistStore.isValidTarget(it, selfId) }
        val validOwnerId = ownerId?.takeIf { AssetBlacklistStore.isValidTarget(it, selfId) }
        val validSoundId = soundId.takeIf { AssetBlacklistStore.isValidTarget(it, selfId) }

        if (
            (validObjectId != null && validObjectId in exemptIds) ||
            (validOwnerId != null && validOwnerId in exemptIds) ||
            (validSoundId != null && validSoundId in exemptIds)
        ) {
            return null
        }
        if (
            (validObjectId != null && validObjectId in quarantinedTargets) ||
            (validOwnerId != null && validOwnerId in quarantinedTargets) ||
            (validSoundId != null && validSoundId in quarantinedTargets)
        ) {
            return null
        }

        val now = clock()
        var triggeredCount = 0
        var targetId: UUID? = null
        var targetType = AssetBlacklistType.OBJECT

        if (validObjectId != null) {
            if (soundObjectRings.size >= config.maxTrackedSources && !soundObjectRings.containsKey(validObjectId)) {
                soundObjectRings.clear()
            }
            val ring = soundObjectRings.computeIfAbsent(validObjectId) { SoundRing(config.soundTriggerBurstThreshold) }
            val count = synchronized(ring) { ring.recordAndCountWithinWindow(now, config.windowMs) }
            if (count >= config.soundTriggerBurstThreshold) {
                triggeredCount = count
                targetId = validObjectId
                targetType = AssetBlacklistType.OBJECT
            }
        }

        if (targetId == null && validOwnerId != null) {
            if (soundOwnerRings.size >= config.maxTrackedSources && !soundOwnerRings.containsKey(validOwnerId)) {
                soundOwnerRings.clear()
            }
            val ring = soundOwnerRings.computeIfAbsent(validOwnerId) { SoundRing(config.soundTriggerBurstThreshold) }
            val count = synchronized(ring) { ring.recordAndCountWithinWindow(now, config.windowMs) }
            if (count >= config.soundTriggerBurstThreshold) {
                triggeredCount = count
                targetId = validOwnerId
                targetType = AssetBlacklistType.AVATAR
            }
        }

        if (targetId == null && validObjectId == null && validOwnerId == null && validSoundId != null) {
            if (soundObjectRings.size >= config.maxTrackedSources && !soundObjectRings.containsKey(validSoundId)) {
                soundObjectRings.clear()
            }
            val ring = soundObjectRings.computeIfAbsent(validSoundId) { SoundRing(config.soundTriggerBurstThreshold) }
            val count = synchronized(ring) { ring.recordAndCountWithinWindow(now, config.windowMs) }
            if (count >= config.soundTriggerBurstThreshold) {
                triggeredCount = count
                targetId = validSoundId
                targetType = AssetBlacklistType.SOUND
            }
        }

        val resolvedTarget = targetId ?: return null
        val _ = soundObjectRings.remove(resolvedTarget)
        val _ = soundOwnerRings.remove(resolvedTarget)

        val windowSec = (config.windowMs / 1000L).coerceAtLeast(1L)
        return quarantineSource(
            targetId = resolvedTarget,
            targetType = targetType,
            offenderId = validOwnerId,
            objectId = validObjectId,
            objectName = objectName,
            soundId = validSoundId,
            reason = GriefGuardAnomalyKind.SOUND_SPAM,
            detail = "$triggeredCount triggers/${windowSec}s",
            nowMs = now,
            position = position,
            selfId = selfId,
            forceAvatarJellyDoll = false,
        )
    }

    /**
     * Records an evaluated [AvatarComplexityReport] from `SharedAvatarPoseCoordinator`.
     *
     * Flags extreme crasher ARC spikes or rapid body-attachment bursts, forcing JellyDoll
     * fallback and writing a temporary quarantine record. Never quarantines `selfAvatarId`.
     */
    fun recordAvatarComplexity(
        avatarId: UUID,
        report: AvatarComplexityReport,
        avatarName: String? = null,
        position: Vec3? = null,
        isSelf: Boolean = false,
    ): GriefGuardIncident? {
        if (isSelf) return null
        val selfId = selfAvatarIdProvider()
        if (!AssetBlacklistStore.isValidTarget(avatarId, selfId)) return null
        if (avatarId in exemptIds || avatarId in quarantinedAvatars) return null

        val now = clock()
        val isCrasher = report.isCrasherSpike ||
            (config.crasherArcThreshold > 0 && report.score >= config.crasherArcThreshold)

        if (isCrasher) {
            val topAttachment = report.attachments.firstOrNull()
            return quarantineSource(
                targetId = avatarId,
                targetType = AssetBlacklistType.AVATAR,
                offenderId = avatarId,
                offenderNameOverride = avatarName,
                objectId = topAttachment?.fullId,
                objectName = topAttachment?.displayName,
                soundId = null,
                reason = GriefGuardAnomalyKind.AVATAR_CRASHER_ARC,
                detail = "ARC ${report.score} (${report.attachmentCount} attachments)",
                nowMs = now,
                position = position,
                selfId = selfId,
                forceAvatarJellyDoll = true,
            )
        }

        // Track rapid positive attachment bursts within rolling window.
        if (avatarBurstTrackers.size >= config.maxTrackedSources && !avatarBurstTrackers.containsKey(avatarId)) {
            avatarBurstTrackers.clear()
        }
        val tracker = avatarBurstTrackers.computeIfAbsent(avatarId) {
            AttachmentBurstTracker(
                lastAttachmentCount = report.attachmentCount,
                windowStartMs = now,
                positiveDeltaInWindow = 0,
            )
        }
        val burstDelta = synchronized(tracker) {
            if (now - tracker.windowStartMs > config.windowMs) {
                tracker.windowStartMs = now
                tracker.positiveDeltaInWindow = 0
            }
            val delta = report.attachmentCount - tracker.lastAttachmentCount
            tracker.lastAttachmentCount = report.attachmentCount
            if (delta > 0) {
                tracker.positiveDeltaInWindow += delta
            }
            tracker.positiveDeltaInWindow
        }

        if (burstDelta >= config.attachmentBurstThreshold) {
            val _ = avatarBurstTrackers.remove(avatarId)
            val topAttachment = report.attachments.firstOrNull()
            return quarantineSource(
                targetId = avatarId,
                targetType = AssetBlacklistType.AVATAR,
                offenderId = avatarId,
                offenderNameOverride = avatarName,
                objectId = topAttachment?.fullId,
                objectName = topAttachment?.displayName,
                soundId = null,
                reason = GriefGuardAnomalyKind.AVATAR_ATTACHMENT_BURST,
                detail = "+$burstDelta attachments",
                nowMs = now,
                position = position,
                selfId = selfId,
                forceAvatarJellyDoll = true,
            )
        }

        return null
    }

    /**
     * Restores a previously quarantined [targetId], removing it from [AssetBlacklistStore]
     * (via [removeFromBlacklist]) and exempting it for the rest of the session so it is not
     * re-quarantined.
     */
    fun restoreIncident(
        targetId: UUID,
        removeFromBlacklist: (UUID) -> Boolean = { blacklistStore.remove(it) },
    ): Boolean {
        val removed = removeFromBlacklist(targetId)
        val _ = exemptIds.add(targetId)
        val _ = quarantinedTargets.remove(targetId)
        val _ = quarantinedAvatars.remove(targetId)
        val _ = particleStreaks.remove(targetId)
        val _ = soundObjectRings.remove(targetId)
        val _ = soundOwnerRings.remove(targetId)
        val _ = avatarBurstTrackers.remove(targetId)

        var updatedAny = false
        synchronized(stateLock) {
            for (i in incidentList.indices) {
                val inc = incidentList[i]
                if (inc.targetId == targetId && !inc.restored) {
                    incidentList[i] = inc.copy(restored = true)
                    updatedAny = true
                }
            }
            if (bannerIncident?.targetId == targetId) {
                bannerIncident = null
            }
            publishStateLocked()
        }
        return removed || updatedAny
    }

    /** Marks a quarantined UUID as exempted if removed manually outside [restoreIncident]. */
    fun markSessionExempt(targetId: UUID) {
        if (targetId !in quarantinedTargets && targetId !in quarantinedAvatars) return
        val _ = exemptIds.add(targetId)
        val _ = quarantinedTargets.remove(targetId)
        val _ = quarantinedAvatars.remove(targetId)
        synchronized(stateLock) {
            for (i in incidentList.indices) {
                val inc = incidentList[i]
                if (inc.targetId == targetId && !inc.restored) {
                    incidentList[i] = inc.copy(restored = true)
                }
            }
            if (bannerIncident?.targetId == targetId) {
                bannerIncident = null
            }
            publishStateLocked()
        }
    }

    /** Records that the user promoted a staged quarantine incident to the permanent blacklist. */
    fun markPromotedPermanent(targetId: UUID) {
        synchronized(stateLock) {
            var changed = false
            for (i in incidentList.indices) {
                val inc = incidentList[i]
                if (inc.targetId == targetId && !inc.promotedPermanent) {
                    incidentList[i] = inc.copy(promotedPermanent = true, restored = false)
                    changed = true
                }
            }
            if (bannerIncident?.targetId == targetId) {
                bannerIncident = null
                changed = true
            }
            if (changed) {
                publishStateLocked()
            }
        }
    }

    /** Dismisses the currently visible HUD quarantine toast/banner without restoring the item. */
    fun dismissLatestBanner() {
        synchronized(stateLock) {
            if (bannerIncident != null) {
                bannerIncident = null
                publishStateLocked()
            }
        }
    }

    /**
     * Clears session-only rolling telemetry, temporary quarantine markers, incidents, and
     * session exemptions on logout or region change (aligned with [AssetBlacklistStore.clearTemporary]).
     */
    fun onSessionOrRegionReset() {
        exemptIds.clear()
        quarantinedTargets.clear()
        quarantinedAvatars.clear()
        particleStreaks.clear()
        soundObjectRings.clear()
        soundOwnerRings.clear()
        avatarBurstTrackers.clear()
        synchronized(stateLock) {
            incidentList.clear()
            bannerIncident = null
            publishStateLocked()
        }
    }

    private fun quarantineSource(
        targetId: UUID,
        targetType: AssetBlacklistType,
        offenderId: UUID?,
        offenderNameOverride: String? = null,
        objectId: UUID?,
        objectName: String?,
        soundId: UUID?,
        reason: GriefGuardAnomalyKind,
        detail: String,
        nowMs: Long,
        position: Vec3?,
        selfId: UUID?,
        forceAvatarJellyDoll: Boolean,
    ): GriefGuardIncident? {
        if (!AssetBlacklistStore.isValidTarget(targetId, selfId)) return null
        if (targetId in exemptIds) return null
        if (!quarantinedTargets.add(targetId)) return null

        val resolvedRegion = regionNameProvider().takeIf { it.isNotBlank() } ?: "—"
        val resolvedOffenderName = offenderNameOverride?.takeIf { it.isNotBlank() }
            ?: offenderId?.let(nameResolver)?.takeIf { it.isNotBlank() }
        val resolvedObjectName = objectName?.takeIf { it.isNotBlank() }
        val entryName = resolvedObjectName ?: resolvedOffenderName ?: targetId.toString().take(8)

        val added = blacklistStore.addTemporary(
            entry = AssetBlacklistEntry(
                id = targetId,
                name = entryName,
                type = targetType,
                regionName = resolvedRegion,
                timestampMs = nowMs,
            ),
            selfAvatarId = selfId,
        )
        if (!added && !blacklistStore.isBlacklisted(targetId)) {
            val _ = quarantinedTargets.remove(targetId)
            return null
        }

        if (forceAvatarJellyDoll) {
            val _ = quarantinedAvatars.add(targetId)
        }

        val incident = GriefGuardIncident(
            id = nextIncidentId.getAndIncrement(),
            targetId = targetId,
            targetType = targetType,
            offenderId = offenderId,
            offenderName = resolvedOffenderName,
            objectId = objectId,
            objectName = resolvedObjectName,
            soundId = soundId,
            reason = reason,
            detail = detail,
            timestampMs = nowMs,
            regionName = resolvedRegion,
            regionId = regionIdProvider(),
            position = position,
        )
        synchronized(stateLock) {
            incidentList.add(0, incident)
            while (incidentList.size > config.maxIncidents) {
                val _ = incidentList.removeAt(incidentList.lastIndex)
            }
            bannerIncident = incident
            publishStateLocked()
        }
        return incident
    }

    private fun pruneStaleParticleStreaks(nowMs: Long) {
        val cutoff = nowMs - config.windowMs
        val iter = particleStreaks.entries.iterator()
        while (iter.hasNext()) {
            if (iter.next().value.lastSeenMs < cutoff) {
                iter.remove()
            }
        }
    }

    private fun publishStateLocked() {
        _state.value = GriefGuardState(
            incidents = incidentList.toList(),
            latestBannerIncident = bannerIncident,
            sessionExemptIds = exemptIds.toSet(),
            quarantinedAvatarIds = quarantinedAvatars.toSet(),
        )
    }
}
