package app.linkpoint.core

import app.linkpoint.core.inventory.NotecardParser
import app.linkpoint.core.net.Caps
import app.linkpoint.core.net.Messages
import app.linkpoint.core.tools.AoAnimEntry
import app.linkpoint.core.tools.AoCodec
import app.linkpoint.core.tools.AoLocomotionState
import app.linkpoint.core.tools.AoProfile
import app.linkpoint.core.tools.AoSet
import app.linkpoint.core.tools.AoSitOverrideMode
import app.linkpoint.core.tools.AoSlot
import app.linkpoint.core.tools.AoSlotConfig
import app.linkpoint.core.tools.AoStepDirection
import app.linkpoint.core.tools.ClientAoController
import app.linkpoint.core.tools.PresenceAutoReplyDecision
import app.linkpoint.core.tools.PresenceAutoReplyMode
import app.linkpoint.core.tools.PresenceAutoReplyPolicy
import app.linkpoint.core.tools.PresenceConfig
import app.linkpoint.core.tools.PresenceInactivityTracker
import app.linkpoint.core.tools.PresenceStatus
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID
import kotlin.random.Random

class PresenceAndAoTest {

    @Test
    fun `PresenceConfig hasActiveOnlineAutoResponse reflects standalone, non-friend, and muted rules`() {
        val base = PresenceConfig()
        assertFalse(base.hasActiveOnlineAutoResponse())
        assertTrue(base.copy(autoResponseEnabled = true).hasActiveOnlineAutoResponse())
        assertTrue(base.copy(autoResponseNonFriendsEnabled = true).hasActiveOnlineAutoResponse())
        assertTrue(base.copy(autoResponseMutedEnabled = true).hasActiveOnlineAutoResponse())
        assertTrue(
            base.copy(
                autoResponseEnabled = true,
                autoResponseNonFriendsEnabled = true,
                autoResponseMutedEnabled = true,
            ).hasActiveOnlineAutoResponse(),
        )
    }

    @Test
    fun `PresenceConfig defaults friend teleport policies to opt-in false and preserves copy updates`() {
        val base = PresenceConfig()
        assertTrue(base.busyAutoDeclineTp)
        assertFalse(base.autoAcceptFriendTp)
        assertFalse(base.busyExemptFriendsFromTpDecline)

        val updated = base.copy(
            autoAcceptFriendTp = true,
            busyExemptFriendsFromTpDecline = true,
        )
        assertTrue(updated.autoAcceptFriendTp)
        assertTrue(updated.busyExemptFriendsFromTpDecline)
        assertFalse(base.autoAcceptFriendTp)
        assertFalse(base.busyExemptFriendsFromTpDecline)
    }

    @Test
    fun `PresenceAutoReplyPolicy respects status, cooldown, and loop safety`() {
        val policy = PresenceAutoReplyPolicy(cooldownMs = 10_000L)
        val selfId = UUID.randomUUID()
        val alice = UUID.randomUUID()
        val bob = UUID.randomUUID()

        val online = PresenceConfig(status = PresenceStatus.ONLINE)
        assertNull(policy.evaluateReply(online, alice, selfId, fromGroup = false, isStandardAgentIm = true, nowMs = 1_000L))

        val away = PresenceConfig(status = PresenceStatus.AWAY, awayMessage = "Grabbing coffee!")
        // First IM from Alice gets a reply
        assertEquals(
            PresenceAutoReplyDecision(PresenceAutoReplyMode.AWAY, "Grabbing coffee!"),
            policy.evaluateReply(away, alice, selfId, fromGroup = false, isStandardAgentIm = true, nowMs = 1_000L),
        )
        // Within cooldown: suppressed
        assertNull(policy.evaluateReply(away, alice, selfId, fromGroup = false, isStandardAgentIm = true, nowMs = 5_000L))
        // Different sender Bob: replied immediately
        assertEquals(
            PresenceAutoReplyDecision(PresenceAutoReplyMode.AWAY, "Grabbing coffee!"),
            policy.evaluateReply(away, bob, selfId, fromGroup = false, isStandardAgentIm = true, nowMs = 5_000L),
        )
        // After cooldown expires for Alice: replies again
        assertEquals(
            PresenceAutoReplyDecision(PresenceAutoReplyMode.AWAY, "Grabbing coffee!"),
            policy.evaluateReply(away, alice, selfId, fromGroup = false, isStandardAgentIm = true, nowMs = 12_000L),
        )

        val busy = PresenceConfig(status = PresenceStatus.BUSY, busyMessage = "In a build session")
        // Self, group, or non-standard IM dialogs (like BUSY_AUTO_RESPONSE) must never trigger a reply
        assertNull(policy.evaluateReply(busy, selfId, selfId, fromGroup = false, isStandardAgentIm = true, nowMs = 20_000L))
        assertNull(policy.evaluateReply(busy, UUID.randomUUID(), selfId, fromGroup = true, isStandardAgentIm = true, nowMs = 20_000L))
        assertNull(policy.evaluateReply(busy, UUID.randomUUID(), selfId, fromGroup = false, isStandardAgentIm = false, nowMs = 20_000L))
    }

    @Test
    fun `PresenceAutoReplyPolicy enforces deterministic precedence across muted, Busy, Away, standalone, and non-friend modes`() {
        val policy = PresenceAutoReplyPolicy(cooldownMs = 10_000L)
        val selfId = UUID.randomUUID()
        val allEnabled = PresenceConfig(
            status = PresenceStatus.BUSY,
            awayMessage = "Away msg",
            busyMessage = "Busy msg",
            autoResponseEnabled = true,
            autoResponseMessage = "Standalone msg",
            autoResponseNonFriendsEnabled = true,
            autoResponseNonFriendsMessage = "Non-friend msg",
            autoResponseMutedEnabled = true,
            autoResponseMutedMessage = "Muted msg",
        )

        // 1. Muted beats Busy, Away, Standalone, and Non-Friend
        assertEquals(
            PresenceAutoReplyDecision(PresenceAutoReplyMode.MUTED, "Muted msg"),
            policy.evaluateReply(
                config = allEnabled,
                senderId = UUID.randomUUID(),
                selfId = selfId,
                fromGroup = false,
                isStandardAgentIm = true,
                nowMs = 1_000L,
                isFriend = false,
                isMuted = true,
            ),
        )

        // Muted sender with muted autoresponse disabled must NOT fall through to Busy/Away/Standalone
        assertNull(
            policy.evaluateReply(
                config = allEnabled.copy(autoResponseMutedEnabled = false),
                senderId = UUID.randomUUID(),
                selfId = selfId,
                fromGroup = false,
                isStandardAgentIm = true,
                nowMs = 1_000L,
                isFriend = false,
                isMuted = true,
            ),
        )

        // 2. Busy beats Away, Standalone, and Non-Friend when not muted
        assertEquals(
            PresenceAutoReplyDecision(PresenceAutoReplyMode.BUSY, "Busy msg"),
            policy.evaluateReply(
                config = allEnabled,
                senderId = UUID.randomUUID(),
                selfId = selfId,
                fromGroup = false,
                isStandardAgentIm = true,
                nowMs = 1_000L,
                isFriend = false,
                isMuted = false,
            ),
        )

        // 3. Away beats Standalone and Non-Friend
        assertEquals(
            PresenceAutoReplyDecision(PresenceAutoReplyMode.AWAY, "Away msg"),
            policy.evaluateReply(
                config = allEnabled.copy(status = PresenceStatus.AWAY),
                senderId = UUID.randomUUID(),
                selfId = selfId,
                fromGroup = false,
                isStandardAgentIm = true,
                nowMs = 1_000L,
                isFriend = false,
                isMuted = false,
            ),
        )

        // 4. Standalone Autoresponse beats Non-Friend when Online (for both friends and non-friends)
        assertEquals(
            PresenceAutoReplyDecision(PresenceAutoReplyMode.AUTO_RESPONSE, "Standalone msg"),
            policy.evaluateReply(
                config = allEnabled.copy(status = PresenceStatus.ONLINE),
                senderId = UUID.randomUUID(),
                selfId = selfId,
                fromGroup = false,
                isStandardAgentIm = true,
                nowMs = 1_000L,
                isFriend = true,
                isMuted = false,
            ),
        )

        // 5. Non-Friend Autoresponse fires only for non-friends when Online and standalone is disabled
        val nonFriendOnly = allEnabled.copy(status = PresenceStatus.ONLINE, autoResponseEnabled = false)
        assertNull(
            policy.evaluateReply(
                config = nonFriendOnly,
                senderId = UUID.randomUUID(),
                selfId = selfId,
                fromGroup = false,
                isStandardAgentIm = true,
                nowMs = 1_000L,
                isFriend = true,
                isMuted = false,
            ),
        )
        assertEquals(
            PresenceAutoReplyDecision(PresenceAutoReplyMode.NON_FRIEND, "Non-friend msg"),
            policy.evaluateReply(
                config = nonFriendOnly,
                senderId = UUID.randomUUID(),
                selfId = selfId,
                fromGroup = false,
                isStandardAgentIm = true,
                nowMs = 1_000L,
                isFriend = false,
                isMuted = false,
            ),
        )
    }

    @Test
    fun `PresenceInactivityTracker handles timeout expiry, activity recovery, background away, and manual preservation`() {
        val tracker = PresenceInactivityTracker(initialActivityMs = 1_000L)
        val disabledCfg = PresenceConfig(status = PresenceStatus.ONLINE, autoAwayTimeoutSeconds = 0)
        val timeoutCfg = PresenceConfig(status = PresenceStatus.ONLINE, autoAwayTimeoutSeconds = 60)

        // Timeout 0 disables auto-away
        assertNull(tracker.remainingTimeoutMs(disabledCfg, PresenceStatus.ONLINE, nowMs = 999_000L))
        assertNull(tracker.evaluateTimeout(disabledCfg, PresenceStatus.ONLINE, nowMs = 999_000L))
        assertFalse(tracker.autoAwayActive)

        // Clock jitter below lastActivityMs never overflows or triggers early
        assertEquals(0L, tracker.elapsedInactivityMs(nowMs = 500L))
        assertEquals(60_000L, tracker.remainingTimeoutMs(timeoutCfg, PresenceStatus.ONLINE, nowMs = 500L))

        // Before expiry: still Online
        assertEquals(10_000L, tracker.remainingTimeoutMs(timeoutCfg, PresenceStatus.ONLINE, nowMs = 51_000L))
        assertNull(tracker.evaluateTimeout(timeoutCfg, PresenceStatus.ONLINE, nowMs = 51_000L))

        // At/after expiry: transitions to automatic Away
        assertEquals(PresenceStatus.AWAY, tracker.evaluateTimeout(timeoutCfg, PresenceStatus.ONLINE, nowMs = 61_000L))
        assertTrue(tracker.autoAwayActive)

        // Activity restores automatic Away back to Online
        assertEquals(PresenceStatus.ONLINE, tracker.recordActivity(nowMs = 65_000L, currentStatus = PresenceStatus.AWAY))
        assertFalse(tracker.autoAwayActive)
        assertEquals(65_000L, tracker.lastActivityMs)

        // Manual Away and manual Busy are never cleared by recordActivity
        tracker.onManualStatusSelected(PresenceStatus.AWAY, nowMs = 70_000L)
        assertFalse(tracker.autoAwayActive)
        assertNull(tracker.recordActivity(nowMs = 75_000L, currentStatus = PresenceStatus.AWAY))
        tracker.onManualStatusSelected(PresenceStatus.BUSY, nowMs = 80_000L)
        assertNull(tracker.recordActivity(nowMs = 85_000L, currentStatus = PresenceStatus.BUSY))

        // Background auto-away marks autoAwayActive + backgroundAutoAwayActive, ignores background
        // recordActivity while updating lastActivityMs, and recovers on onForegrounded
        val bgCfg = PresenceConfig(status = PresenceStatus.ONLINE, autoAwayOnBackground = true)
        assertTrue(tracker.inForeground)
        assertEquals(PresenceStatus.AWAY, tracker.onBackgrounded(bgCfg, PresenceStatus.ONLINE, nowMs = 90_000L))
        assertFalse(tracker.inForeground)
        assertTrue(tracker.autoAwayActive)
        assertTrue(tracker.backgroundAutoAwayActive)
        assertNull(tracker.recordActivity(nowMs = 95_000L, currentStatus = PresenceStatus.AWAY))
        assertEquals(95_000L, tracker.lastActivityMs)
        assertTrue(tracker.autoAwayActive)
        assertTrue(tracker.backgroundAutoAwayActive)
        assertEquals(PresenceStatus.ONLINE, tracker.onForegrounded(nowMs = 98_000L, currentStatus = PresenceStatus.AWAY))
        assertTrue(tracker.inForeground)
        assertFalse(tracker.autoAwayActive)
        assertFalse(tracker.backgroundAutoAwayActive)
        assertEquals(98_000L, tracker.lastActivityMs)
    }

    @Test
    fun `PresenceInactivityTracker preserves foreground state across reset, re-evaluates background away, and preserves manual status`() {
        val tracker = PresenceInactivityTracker(initialActivityMs = 1_000L)
        val bgEnabled = PresenceConfig(status = PresenceStatus.ONLINE, autoAwayOnBackground = true)
        val bgDisabled = PresenceConfig(status = PresenceStatus.ONLINE, autoAwayOnBackground = false, autoAwayTimeoutSeconds = 60)

        // Backgrounded with autoAwayOnBackground disabled -> inactivity timeout is NOT background-triggered
        assertNull(tracker.onBackgrounded(bgDisabled, PresenceStatus.ONLINE, nowMs = 2_000L))
        assertFalse(tracker.inForeground)
        assertFalse(tracker.autoAwayActive)
        assertFalse(tracker.backgroundAutoAwayActive)

        assertEquals(PresenceStatus.AWAY, tracker.evaluateTimeout(bgDisabled, PresenceStatus.ONLINE, nowMs = 62_000L))
        assertTrue(tracker.autoAwayActive)
        assertFalse(tracker.backgroundAutoAwayActive)
        // Inactivity-triggered auto-away (not background-triggered) still clears on recordActivity
        assertEquals(PresenceStatus.ONLINE, tracker.recordActivity(nowMs = 65_000L, currentStatus = PresenceStatus.AWAY))
        assertFalse(tracker.autoAwayActive)
        assertFalse(tracker.inForeground)

        // Enabling autoAwayOnBackground while already backgrounded evaluates immediately
        assertEquals(PresenceStatus.AWAY, tracker.evaluateBackgroundAutoAway(bgEnabled, PresenceStatus.ONLINE, nowMs = 70_000L))
        assertTrue(tracker.autoAwayActive)
        assertTrue(tracker.backgroundAutoAwayActive)

        // Reset preserves inForeground = false; subsequent reconnect re-evaluation re-enters background auto-away
        tracker.reset(nowMs = 75_000L)
        assertFalse(tracker.inForeground)
        assertFalse(tracker.autoAwayActive)
        assertFalse(tracker.backgroundAutoAwayActive)
        assertEquals(PresenceStatus.AWAY, tracker.evaluateBackgroundAutoAway(bgEnabled, PresenceStatus.ONLINE, nowMs = 76_000L))
        assertTrue(tracker.autoAwayActive)
        assertTrue(tracker.backgroundAutoAwayActive)

        // Manual AWAY and manual BUSY are untouched across background/foreground transitions and evaluateBackgroundAutoAway
        tracker.onManualStatusSelected(PresenceStatus.AWAY, nowMs = 80_000L)
        assertFalse(tracker.autoAwayActive)
        assertFalse(tracker.backgroundAutoAwayActive)
        assertNull(tracker.evaluateBackgroundAutoAway(bgEnabled, PresenceStatus.AWAY, nowMs = 81_000L))
        assertFalse(tracker.autoAwayActive)
        assertNull(tracker.onForegrounded(nowMs = 82_000L, currentStatus = PresenceStatus.AWAY))
        assertTrue(tracker.inForeground)
        assertFalse(tracker.autoAwayActive)

        tracker.onManualStatusSelected(PresenceStatus.BUSY, nowMs = 85_000L)
        assertNull(tracker.onBackgrounded(bgEnabled, PresenceStatus.BUSY, nowMs = 86_000L))
        assertFalse(tracker.inForeground)
        assertFalse(tracker.autoAwayActive)
        assertNull(tracker.onForegrounded(nowMs = 87_000L, currentStatus = PresenceStatus.BUSY))
        assertTrue(tracker.inForeground)
        assertFalse(tracker.autoAwayActive)
    }

    @Test
    fun `ClientAoController drives locomotion transitions, stand cycling, smart sit, and clean stop`() {
        val stand1 = AoAnimEntry(UUID.randomUUID(), UUID.randomUUID(), "Stand 1")
        val stand2 = AoAnimEntry(UUID.randomUUID(), UUID.randomUUID(), "Stand 2")
        val walk = AoAnimEntry(UUID.randomUUID(), UUID.randomUUID(), "Catwalk")
        val sit = AoAnimEntry(UUID.randomUUID(), UUID.randomUUID(), "Lounge Sit")

        val baseSet = AoSet(
            id = "set1",
            name = "Daily",
            slots = mapOf(
                AoSlot.STAND to listOf(stand1, stand2),
                AoSlot.WALK to listOf(walk),
                AoSlot.SIT to listOf(sit),
            ),
            standCycleSeconds = 10,
            randomizeStands = false,
            sitOverrideMode = AoSitOverrideMode.OFF,
        )
        val profile = AoProfile(enabled = true, activeSetId = "set1", sets = listOf(baseSet))
        val controller = ClientAoController(random = Random(42))

        // Standing starts stand1
        val (u1, r1) = controller.evaluate(profile, AoLocomotionState(), nowMs = 1_000L)
        assertEquals(listOf(stand1.assetId to true), u1)
        assertEquals(stand1.assetId, r1.playingAssetId)

        // Same stand within interval -> zero redundant packets
        val (u2, _) = controller.evaluate(profile, AoLocomotionState(), nowMs = 5_000L)
        assertTrue(u2.isEmpty())

        // After 10s interval -> cycles to stand2 (stops stand1, starts stand2)
        val (u3, r3) = controller.evaluate(profile, AoLocomotionState(), nowMs = 12_000L)
        assertEquals(listOf(stand1.assetId to false, stand2.assetId to true), u3)
        assertEquals(stand2.assetId, r3.playingAssetId)

        // Walking switches from stand2 to walk (and RUN falls back to WALK when RUN slot is empty)
        val (u4, r4) = controller.evaluate(profile, AoLocomotionState(forward = 1, isRunning = true), nowMs = 13_000L)
        assertEquals(listOf(stand2.assetId to false, walk.assetId to true), u4)
        assertEquals(walk.assetId, r4.playingAssetId)

        // Smart Sit Override OFF: sitting stops walk and yields to furniture animation
        val (u5, r5) = controller.evaluate(profile, AoLocomotionState(isSeated = true), nowMs = 14_000L)
        assertEquals(listOf(walk.assetId to false), u5)
        assertNull(r5.playingAssetId)

        // Sit Override ALWAYS: plays our SIT animation
        val overrideProfile = profile.copy(sets = listOf(baseSet.copy(sitOverrideMode = AoSitOverrideMode.ALWAYS)))
        val (u6, r6) = controller.evaluate(overrideProfile, AoLocomotionState(isSeated = true), nowMs = 15_000L)
        assertEquals(listOf(sit.assetId to true), u6)
        assertEquals(sit.assetId, r6.playingAssetId)

        // Disabling AO stops the active animation cleanly
        val (u7, r7) = controller.evaluate(overrideProfile.copy(enabled = false), AoLocomotionState(isSeated = true), nowMs = 16_000L)
        assertEquals(listOf(sit.assetId to false), u7)
        assertFalse(r7.enabled)
        assertNull(r7.playingAssetId)
    }

    @Test
    fun `ClientAoController activates GROUND_SIT slot when ground-sitting even when isSeated is true`() {
        val groundSit = AoAnimEntry(UUID.randomUUID(), UUID.randomUUID(), "Ground Sit 1")
        val sit = AoAnimEntry(UUID.randomUUID(), UUID.randomUUID(), "Chair Sit 1")
        val set = AoSet(
            id = "set1",
            name = "Default",
            slots = mapOf(
                AoSlot.SIT to listOf(sit),
                AoSlot.GROUND_SIT to listOf(groundSit),
            ),
            sitOverrideMode = AoSitOverrideMode.OFF,
        )
        val profile = AoProfile(enabled = true, activeSetId = "set1", sets = listOf(set))
        val controller = ClientAoController(random = Random(7))

        val locomotion = AoLocomotionState(isSeated = true, isGroundSitting = true)
        assertEquals(AoSlot.GROUND_SIT, locomotion.detectSlot())

        val (updates, runtime) = controller.evaluate(profile, locomotion, nowMs = 2_000L)
        assertEquals(listOf(groundSit.assetId to true), updates)
        assertEquals(AoSlot.GROUND_SIT, runtime.detectedSlot)
        assertEquals(groundSit.assetId, runtime.playingAssetId)
    }

    @Test
    fun `AoCodec round-trips multi-set AO profile with escaped names`() {
        val anim = AoAnimEntry(UUID.randomUUID(), UUID.randomUUID(), "Fancy | Stand \\ 1")
        val setA = AoSet(
            id = "a",
            name = "Casual | Everyday",
            slots = mapOf(AoSlot.STAND to listOf(anim)),
            standCycleSeconds = 45,
            randomizeStands = true,
            sitOverrideMode = AoSitOverrideMode.ALWAYS,
        )
        val setB = AoSet(id = "b", name = "Dance", standCycleSeconds = 15)
        val profile = AoProfile(enabled = true, activeSetId = "a", sets = listOf(setA, setB))

        val encoded = AoCodec.encode(profile)
        val decoded = AoCodec.decode(encoded)

        assertTrue(decoded.enabled)
        assertEquals("a", decoded.activeSetId)
        assertEquals(2, decoded.sets.size)
        val decodedA = decoded.sets.first { it.id == "a" }
        assertEquals("Casual | Everyday", decodedA.name)
        assertEquals(45, decodedA.standCycleSeconds)
        assertTrue(decodedA.randomizeStands)
        assertTrue(decodedA.overrideSits)
        assertEquals(listOf(anim), decodedA.animationsFor(AoSlot.STAND))
    }

    @Test
    fun `AoCodec round-trips FALL and CROUCH_WALK slots without bumping storage version`() {
        val fallAnim = AoAnimEntry(UUID.randomUUID(), UUID.randomUUID(), "Skydiver Fall")
        val crouchWalkAnim = AoAnimEntry(UUID.randomUUID(), UUID.randomUUID(), "Stealth Walk")
        val set = AoSet(
            id = "stealth",
            name = "Stealth",
            slots = mapOf(
                AoSlot.FALL to listOf(fallAnim),
                AoSlot.CROUCH_WALK to listOf(crouchWalkAnim),
            ),
        )
        val profile = AoProfile(enabled = true, activeSetId = "stealth", sets = listOf(set))

        val encoded = AoCodec.encode(profile)
        assertTrue(encoded.startsWith("v=1"))
        val decoded = AoCodec.decode(encoded)
        val decodedSet = decoded.sets.first { it.id == "stealth" }
        assertEquals(listOf(fallAnim), decodedSet.animationsFor(AoSlot.FALL))
        assertEquals(listOf(crouchWalkAnim), decodedSet.animationsFor(AoSlot.CROUCH_WALK))
        assertEquals(AoSlot.FALL, AoSlot.fromKey("FALL"))
        assertEquals(AoSlot.CROUCH_WALK, AoSlot.fromKey("CROUCH_WALK"))
    }

    @Test
    fun `AoLocomotionState detectSlot prioritizes FALL, JUMP, CROUCH_WALK, and CROUCH accurately`() {
        // Priority: GROUND_SIT > SIT > FLY > FALL > JUMP > CROUCH_WALK > CROUCH > RUN/WALK > TURN > STAND
        assertEquals(
            AoSlot.GROUND_SIT,
            AoLocomotionState(isGroundSitting = true, isSeated = true, isFlying = true, isFalling = true).detectSlot(),
        )
        assertEquals(
            AoSlot.SIT,
            AoLocomotionState(isSeated = true, isFlying = true, isFalling = true).detectSlot(),
        )
        assertEquals(
            AoSlot.HOVER,
            AoLocomotionState(isFlying = true, isFalling = true, isJumping = true).detectSlot(),
        )
        assertEquals(
            AoSlot.FALL,
            AoLocomotionState(isFalling = true, isJumping = true, up = 1, isCrouchWalking = true).detectSlot(),
        )
        assertEquals(AoSlot.JUMP, AoLocomotionState(isJumping = true).detectSlot())
        assertEquals(AoSlot.JUMP, AoLocomotionState(up = 1).detectSlot())
        assertEquals(AoSlot.JUMP, AoLocomotionState(isJumping = true, isCrouchWalking = true).detectSlot())
        assertEquals(AoSlot.CROUCH_WALK, AoLocomotionState(isCrouchWalking = true).detectSlot())
        assertEquals(AoSlot.CROUCH_WALK, AoLocomotionState(isCrouching = true, forward = 1).detectSlot())
        assertEquals(AoSlot.CROUCH_WALK, AoLocomotionState(up = -1, strafe = -1).detectSlot())
        assertEquals(AoSlot.CROUCH, AoLocomotionState(isCrouching = true).detectSlot())
        assertEquals(AoSlot.CROUCH, AoLocomotionState(up = -1).detectSlot())
        assertEquals(AoSlot.RUN, AoLocomotionState(forward = 1, isRunning = true).detectSlot())
        assertEquals(AoSlot.WALK, AoLocomotionState(strafe = 1).detectSlot())
        assertEquals(AoSlot.TURN_LEFT, AoLocomotionState(turn = 1).detectSlot())
        assertEquals(AoSlot.TURN_RIGHT, AoLocomotionState(turn = -1).detectSlot())
        assertEquals(AoSlot.STAND, AoLocomotionState().detectSlot())
    }

    @Test
    fun `ClientAoController falls back from empty CROUCH_WALK to CROUCH and stops override on empty FALL`() {
        val stand = AoAnimEntry(UUID.randomUUID(), UUID.randomUUID(), "Stand 1")
        val walk = AoAnimEntry(UUID.randomUUID(), UUID.randomUUID(), "Walk 1")
        val crouch = AoAnimEntry(UUID.randomUUID(), UUID.randomUUID(), "Crouch 1")
        val crouchWalk = AoAnimEntry(UUID.randomUUID(), UUID.randomUUID(), "Crouch Walk 1")
        val fall = AoAnimEntry(UUID.randomUUID(), UUID.randomUUID(), "Fall 1")

        val baseSet = AoSet(
            id = "s1",
            name = "Base",
            slots = mapOf(
                AoSlot.STAND to listOf(stand),
                AoSlot.WALK to listOf(walk),
                AoSlot.CROUCH to listOf(crouch),
            ),
        )
        val profile = AoProfile(enabled = true, activeSetId = "s1", sets = listOf(baseSet))
        val controller = ClientAoController(random = Random(11))

        // Start standing
        val (uStand, rStand) = controller.evaluate(profile, AoLocomotionState(), nowMs = 1_000L)
        assertEquals(listOf(stand.assetId to true), uStand)
        assertEquals(stand.assetId, rStand.playingAssetId)

        // Empty CROUCH_WALK falls back to CROUCH instead of standing up
        val (uCrouchWalk, rCrouchWalk) = controller.evaluate(
            profile,
            AoLocomotionState(forward = 1, isCrouching = true),
            nowMs = 2_000L,
        )
        assertEquals(AoSlot.CROUCH_WALK, rCrouchWalk.detectedSlot)
        assertEquals(listOf(stand.assetId to false, crouch.assetId to true), uCrouchWalk)
        assertEquals(crouch.assetId, rCrouchWalk.playingAssetId)

        // Walk then enter empty FALL: must stop WALK override so simulator fall animation plays
        val (uWalk, _) = controller.evaluate(profile, AoLocomotionState(forward = 1), nowMs = 3_000L)
        assertEquals(listOf(crouch.assetId to false, walk.assetId to true), uWalk)

        val (uEmptyFall, rEmptyFall) = controller.evaluate(
            profile,
            AoLocomotionState(isFalling = true),
            nowMs = 4_000L,
        )
        assertEquals(AoSlot.FALL, rEmptyFall.detectedSlot)
        assertEquals(listOf(walk.assetId to false), uEmptyFall)
        assertNull(rEmptyFall.playingAssetId)

        // When FALL and CROUCH_WALK are assigned, direct overrides play
        val fullProfile = profile.copy(
            sets = listOf(
                baseSet.copy(
                    slots = baseSet.slots + mapOf(
                        AoSlot.FALL to listOf(fall),
                        AoSlot.CROUCH_WALK to listOf(crouchWalk),
                    ),
                ),
            ),
        )
        val (uFall, rFall) = controller.evaluate(fullProfile, AoLocomotionState(isFalling = true), nowMs = 5_000L)
        assertEquals(listOf(fall.assetId to true), uFall)
        assertEquals(fall.assetId, rFall.playingAssetId)

        val (uDirectCw, rDirectCw) = controller.evaluate(
            fullProfile,
            AoLocomotionState(isCrouchWalking = true),
            nowMs = 6_000L,
        )
        assertEquals(listOf(fall.assetId to false, crouchWalk.assetId to true), uDirectCw)
        assertEquals(crouchWalk.assetId, rDirectCw.playingAssetId)
    }

    @Test
    fun `NotecardParser encodes and decodes Linden text round-trip with UTF-8`() {
        val body = "Welcome to Linkpoint!\nLine 2 — café & 3D worlds ✨\nsecondlife://Ahern/128/128/25"
        val encoded = NotecardParser.encodeLindenNotecard(body)
        val decoded = NotecardParser.extractBodyText(encoded)
        assertEquals(body, decoded)
    }

    @Test
    fun `Protocol capability and message builders cover AO batch animations, unpack copy, and notecard saves`() {
        assertTrue("UpdateNotecardAgentInventory" in Caps.WANTED)
        val agentId = UUID.randomUUID()
        val sessionId = UUID.randomUUID()
        val animMsg = Messages.agentAnimations(
            agentId = agentId,
            sessionId = sessionId,
            updates = listOf(UUID.randomUUID() to false, UUID.randomUUID() to true),
        )
        assertNotNull(animMsg)
        assertTrue(animMsg.body.isNotEmpty())

        val moveMsg = Messages.moveTaskInventory(
            agentId = agentId,
            sessionId = sessionId,
            folderId = UUID.randomUUID(),
            localId = 12345L,
            itemId = UUID.randomUUID(),
        )
        assertNotNull(moveMsg)
        assertTrue(moveMsg.body.isNotEmpty())
    }

    @Test
    fun `ClientAoController invalidateSimulatorState forces fresh start packet for same assetId without stop packet`() {
        val stand = AoAnimEntry(UUID.randomUUID(), UUID.randomUUID(), "Stand 1")
        val set = AoSet(
            id = "s1",
            name = "Daily",
            slots = mapOf(AoSlot.STAND to listOf(stand)),
            standCycleSeconds = 30,
        )
        val profile = AoProfile(enabled = true, activeSetId = "s1", sets = listOf(set))
        val controller = ClientAoController(random = Random(1))

        // Initial evaluation starts stand on simulator A.
        val (u1, r1) = controller.evaluate(profile, AoLocomotionState(), nowMs = 1_000L)
        assertEquals(listOf(stand.assetId to true), u1)
        assertEquals(stand.assetId, r1.playingAssetId)

        // Same state before region change emits no packets.
        val (uNoop, _) = controller.evaluate(profile, AoLocomotionState(), nowMs = 2_000L)
        assertTrue(uNoop.isEmpty())

        // After teleport or region crossing, invalidateSimulatorState clears local tracking
        // without emitting a stop packet to the previous simulator, and the next evaluate
        // immediately emits a fresh start packet for the same assetId on the destination simulator.
        controller.invalidateSimulatorState()
        assertNull(controller.currentPlayingAssetId())

        val (u2, r2) = controller.evaluate(profile, AoLocomotionState(), nowMs = 3_000L)
        assertEquals(listOf(stand.assetId to true), u2)
        assertEquals(stand.assetId, r2.playingAssetId)
    }

    @Test
    fun `ClientAoController clearPlayingAsset clears only matching asset and allows clean restart`() {
        val stand = AoAnimEntry(UUID.randomUUID(), UUID.randomUUID(), "Stand 1")
        val unrelatedAssetId = UUID.randomUUID()
        val set = AoSet(
            id = "s1",
            name = "Daily",
            slots = mapOf(AoSlot.STAND to listOf(stand)),
            standCycleSeconds = 30,
        )
        val profile = AoProfile(enabled = true, activeSetId = "s1", sets = listOf(set))
        val controller = ClientAoController(random = Random(1))

        val (u1, r1) = controller.evaluate(profile, AoLocomotionState(), nowMs = 1_000L)
        assertEquals(listOf(stand.assetId to true), u1)
        assertEquals(stand.assetId, r1.playingAssetId)
        assertEquals("Stand 1", r1.playingName)

        // Clearing an unrelated UUID leaves active AO playback untouched.
        assertFalse(controller.clearPlayingAsset(unrelatedAssetId))
        assertEquals(stand.assetId, controller.currentPlayingAssetId())

        // Clearing the matching UUID clears local tracking and returns true.
        assertTrue(controller.clearPlayingAsset(stand.assetId))
        assertNull(controller.currentPlayingAssetId())

        // Clearing again when nothing is tracked returns false.
        assertFalse(controller.clearPlayingAsset(stand.assetId))

        // Next evaluation emits a fresh start packet without a redundant stop packet.
        val (u2, r2) = controller.evaluate(profile, AoLocomotionState(), nowMs = 2_000L)
        assertEquals(listOf(stand.assetId to true), u2)
        assertEquals(stand.assetId, r2.playingAssetId)
        assertEquals("Stand 1", r2.playingName)
    }

    @Test
    fun `AoCodec remains backward-compatible with legacy 6-field v=1 profiles and round-trips new ZHAO-II slots`() {
        val legacyAnimId = UUID.randomUUID()
        val legacyItemId = UUID.randomUUID()
        val legacyEncoded =
            """
            v=1
            enabled=true
            active=legacy
            set|legacy|Legacy Set|45|true|true
            anim|legacy|STAND|$legacyItemId|$legacyAnimId|Legacy Stand
            """.trimIndent()
        val decodedLegacy = AoCodec.decode(legacyEncoded)
        assertTrue(decodedLegacy.enabled)
        assertEquals("legacy", decodedLegacy.activeSetId)
        val legacySet = decodedLegacy.activeSet()
        assertEquals(45, legacySet.standCycleSeconds)
        assertTrue(legacySet.randomizeStands)
        assertTrue(legacySet.overrideSits)
        assertFalse(legacySet.yieldToHudAo)
        assertEquals(listOf(AoAnimEntry(legacyItemId, legacyAnimId, "Legacy Stand")), legacySet.animationsFor(AoSlot.STAND))

        val typing = AoAnimEntry(UUID.randomUUID(), UUID.randomUUID(), "Type Fast")
        val swim = AoAnimEntry(UUID.randomUUID(), UUID.randomUUID(), "Swim Stroke")
        val softLand = AoAnimEntry(UUID.randomUUID(), UUID.randomUUID(), "Soft Touchdown")
        val modernSet = AoSet(
            id = "modern",
            name = "Full ZHAO",
            slots = mapOf(
                AoSlot.TYPING to listOf(typing),
                AoSlot.SWIM_FORWARD to listOf(swim),
                AoSlot.SOFT_LAND to listOf(softLand),
            ),
            yieldToHudAo = true,
        )
        val encodedModern = AoCodec.encode(AoProfile(enabled = true, activeSetId = "modern", sets = listOf(modernSet)))
        assertTrue(encodedModern.startsWith("v=1"))
        val decodedModern = AoCodec.decode(encodedModern)
        assertTrue(decodedModern.activeSet().yieldToHudAo)
        assertEquals(listOf(typing), decodedModern.activeSet().animationsFor(AoSlot.TYPING))
        assertEquals(listOf(swim), decodedModern.activeSet().animationsFor(AoSlot.SWIM_FORWARD))
        assertEquals(listOf(softLand), decodedModern.activeSet().animationsFor(AoSlot.SOFT_LAND))
    }

    @Test
    fun `SceneStore activeHudAnimationSources and ClientAoController flag worn HUD AO conflicts while ignoring furniture`() {
        val store = app.linkpoint.core.scene.SceneStore()
        val selfId = UUID.randomUUID()
        val hudRootId = UUID.randomUUID()
        val furnitureId = UUID.randomUUID()

        // Avatar object (localId 10)
        store.putForTest(
            app.linkpoint.core.scene.SimObject(
                localId = 10L,
                fullId = selfId,
                pcode = app.linkpoint.core.scene.PCode.AVATAR,
            ),
        )
        // Worn HUD root parented to self avatar (attachmentPoint 31 = HUD Center 2)
        store.putForTest(
            app.linkpoint.core.scene.SimObject(
                localId = 20L,
                fullId = hudRootId,
                parentId = 10L,
                attachmentPoint = 31,
            ),
        )
        // Non-HUD in-world furniture object (attachmentPoint 0, parentId 0)
        store.putForTest(
            app.linkpoint.core.scene.SimObject(
                localId = 30L,
                fullId = furnitureId,
                parentId = 0L,
                attachmentPoint = 0,
            ),
        )

        val stand = AoAnimEntry(UUID.randomUUID(), UUID.randomUUID(), "Stand 1")
        val setNoYield = AoSet(id = "s1", name = "Daily", slots = mapOf(AoSlot.STAND to listOf(stand)), yieldToHudAo = false)
        val setYield = setNoYield.copy(yieldToHudAo = true)
        val controller = ClientAoController(random = Random(3))

        // 1. In-world furniture animation source must NOT trigger HUD AO conflict.
        store.applyAvatarAnimation(selfId, listOf(UUID.randomUUID()), listOf(furnitureId))
        val furnitureHudMatches = store.activeHudAnimationSources(selfId)
        assertTrue("Non-HUD furniture must not be flagged as HUD AO conflict", furnitureHudMatches.isEmpty())
        val (_, rtFurniture) = controller.evaluate(
            profile = AoProfile(enabled = true, activeSetId = "s1", sets = listOf(setNoYield)),
            locomotion = AoLocomotionState(),
            nowMs = 1_000L,
            hudAoConflictDetected = furnitureHudMatches.isNotEmpty(),
            hudAoConflictSourceName = if (furnitureHudMatches.isNotEmpty()) "HUD AO" else null,
        )
        assertFalse(rtFurniture.hudAoConflictDetected)
        assertFalse(rtFurniture.yieldedToHudAo)
        assertEquals(stand.assetId, rtFurniture.playingAssetId)

        // 2. Worn HUD root in AvatarAnimation.animationSources MUST flag HUD conflict in AoRuntimeState.
        store.applyAvatarAnimation(selfId, listOf(UUID.randomUUID()), listOf(hudRootId))
        val hudMatches = store.activeHudAnimationSources(selfId)
        assertEquals(1, hudMatches.size)
        assertEquals(hudRootId, hudMatches.first().fullId)

        val (uFlagged, rtFlagged) = controller.evaluate(
            profile = AoProfile(enabled = true, activeSetId = "s1", sets = listOf(setNoYield)),
            locomotion = AoLocomotionState(),
            nowMs = 2_000L,
            hudAoConflictDetected = true,
            hudAoConflictSourceName = "Firestorm HUD AO",
        )
        assertTrue(uFlagged.isEmpty())
        assertTrue(rtFlagged.hudAoConflictDetected)
        assertEquals("Firestorm HUD AO", rtFlagged.hudAoConflictSourceName)
        assertFalse(rtFlagged.yieldedToHudAo)

        // 3. When yieldToHudAo is enabled, ClientAoController stops its active override cleanly.
        val (uYield, rtYield) = controller.evaluate(
            profile = AoProfile(enabled = true, activeSetId = "s1", sets = listOf(setYield)),
            locomotion = AoLocomotionState(),
            nowMs = 3_000L,
            hudAoConflictDetected = true,
            hudAoConflictSourceName = "Firestorm HUD AO",
        )
        assertEquals(listOf(stand.assetId to false), uYield)
        assertTrue(rtYield.hudAoConflictDetected)
        assertTrue(rtYield.yieldedToHudAo)
        assertNull(rtYield.playingAssetId)
    }

    @Test
    fun `ClientAoController cycles, shuffles, steps Prev and Next, and selects animations across all locomotion slots`() {
        val slotsToTest = listOf(
            AoSlot.STAND to AoLocomotionState(),
            AoSlot.SIT to AoLocomotionState(isSeated = true),
            AoSlot.GROUND_SIT to AoLocomotionState(isSeated = true, isGroundSitting = true),
            AoSlot.WALK to AoLocomotionState(forward = 1),
            AoSlot.RUN to AoLocomotionState(forward = 1, isRunning = true),
            AoSlot.HOVER to AoLocomotionState(isFlying = true),
            AoSlot.FLY to AoLocomotionState(forward = 1, isFlying = true),
        )

        val slotAnims = slotsToTest.associate { (slot, _) ->
            slot to listOf(
                AoAnimEntry(UUID.randomUUID(), UUID.randomUUID(), "${slot.name} 1"),
                AoAnimEntry(UUID.randomUUID(), UUID.randomUUID(), "${slot.name} 2"),
                AoAnimEntry(UUID.randomUUID(), UUID.randomUUID(), "${slot.name} 3"),
            )
        }
        val slotConfigs = slotsToTest.associate { (slot, _) ->
            slot to AoSlotConfig(cycleEnabled = true, randomize = false, cycleSeconds = 10)
        }
        val set = AoSet(
            id = "multi",
            name = "Multi-Slot",
            slots = slotAnims,
            sitOverrideMode = AoSitOverrideMode.ALWAYS,
            slotConfigs = slotConfigs,
        )
        val profile = AoProfile(enabled = true, activeSetId = "multi", sets = listOf(set))
        val controller = ClientAoController(random = Random(123))
        var now = 1_000L

        for ((slot, loco) in slotsToTest) {
            val anims = slotAnims.getValue(slot)

            // 1. Initial entry plays index 0
            val (_, rt0) = controller.evaluate(profile, loco, nowMs = now)
            assertEquals("Expected $slot to start at anim 0", anims[0].assetId, rt0.playingAssetId)

            // 2. Within interval: stays on anim 0 with zero updates
            now += 5_000L
            val (uStay, rtStay) = controller.evaluate(profile, loco, nowMs = now)
            assertTrue("Expected no packet before cycle interval for $slot", uStay.isEmpty())
            assertEquals(anims[0].assetId, rtStay.playingAssetId)

            // 3. After interval: cycles to anim 1
            now += 6_000L
            val (uCycle, rt1) = controller.evaluate(profile, loco, nowMs = now)
            assertEquals(listOf(anims[0].assetId to false, anims[1].assetId to true), uCycle)
            assertEquals(anims[1].assetId, rt1.playingAssetId)

            // 4. Manual Next steps to anim 2
            now += 1_000L
            val (uNext, rt2) = controller.evaluate(
                profile = profile,
                locomotion = loco,
                nowMs = now,
                forceStepDirection = AoStepDirection.NEXT,
            )
            assertEquals(listOf(anims[1].assetId to false, anims[2].assetId to true), uNext)
            assertEquals(anims[2].assetId, rt2.playingAssetId)

            // 5. Manual Prev steps back to anim 1
            now += 1_000L
            val (uPrev, rtBack) = controller.evaluate(
                profile = profile,
                locomotion = loco,
                nowMs = now,
                forceStepDirection = AoStepDirection.PREVIOUS,
            )
            assertEquals(listOf(anims[2].assetId to false, anims[1].assetId to true), uPrev)
            assertEquals(anims[1].assetId, rtBack.playingAssetId)

            // 6. Direct tap-to-play selection jumps immediately to anim 0
            now += 1_000L
            val (uDirect, rtDirect) = controller.evaluate(
                profile = profile,
                locomotion = loco,
                nowMs = now,
                selectSlot = slot,
                selectAssetId = anims[0].assetId,
            )
            assertEquals(listOf(anims[1].assetId to false, anims[0].assetId to true), uDirect)
            assertEquals(anims[0].assetId, rtDirect.playingAssetId)

            // 7. Shuffle picks a different animation deterministically
            val shuffledSet = set.withSlotConfig(slot, AoSlotConfig(cycleEnabled = true, randomize = true, cycleSeconds = 10))
            val shuffledProfile = profile.copy(sets = listOf(shuffledSet))
            now += 11_000L
            val (uShuf, rtShuf) = controller.evaluate(shuffledProfile, loco, nowMs = now)
            assertEquals(2, uShuf.size)
            assertNotEquals("Shuffle for $slot must pick a different animation", anims[0].assetId, rtShuf.playingAssetId)
            assertTrue(anims.any { it.assetId == rtShuf.playingAssetId })

            // 8. When cycleEnabled is false, stays on current animation even past interval
            val pausedCycleSet = set.withSlotConfig(slot, AoSlotConfig(cycleEnabled = false, randomize = false, cycleSeconds = 5))
            val pausedProfile = profile.copy(sets = listOf(pausedCycleSet))
            val beforeAsset = rtShuf.playingAssetId
            now += 60_000L
            val (uPaused, rtPaused) = controller.evaluate(pausedProfile, loco, nowMs = now)
            assertTrue("Expected no auto-cycle when cycleEnabled=false for $slot", uPaused.isEmpty())
            assertEquals(beforeAsset, rtPaused.playingAssetId)

            now += 1_000L
        }
    }

    @Test
    fun `ClientAoController mouselookStandDisable stops Stand on Mouselook entry and resumes on exit without affecting non-Stand slots`() {
        val stand = AoAnimEntry(UUID.randomUUID(), UUID.randomUUID(), "Stand 1")
        val walk = AoAnimEntry(UUID.randomUUID(), UUID.randomUUID(), "Walk 1")
        val sit = AoAnimEntry(UUID.randomUUID(), UUID.randomUUID(), "Sit 1")
        val set = AoSet(
            id = "ml",
            name = "Mouselook Test",
            slots = mapOf(
                AoSlot.STAND to listOf(stand),
                AoSlot.WALK to listOf(walk),
                AoSlot.SIT to listOf(sit),
            ),
            mouselookStandDisable = true,
            sitOverrideMode = AoSitOverrideMode.ALWAYS,
        )
        val profile = AoProfile(enabled = true, activeSetId = "ml", sets = listOf(set))
        val controller = ClientAoController(random = Random(5))

        // 1. Standing normally plays Stand 1
        val (u1, r1) = controller.evaluate(profile, AoLocomotionState(isMouselook = false), nowMs = 1_000L)
        assertEquals(listOf(stand.assetId to true), u1)
        assertEquals(stand.assetId, r1.playingAssetId)
        assertFalse(r1.mouselookSuppressed)

        // 2. Entering Mouselook stops Stand 1 cleanly
        val (u2, r2) = controller.evaluate(profile, AoLocomotionState(isMouselook = true), nowMs = 2_000L)
        assertEquals(listOf(stand.assetId to false), u2)
        assertNull(r2.playingAssetId)
        assertTrue(r2.mouselookSuppressed)

        // 3. Walking in Mouselook still plays Walk 1
        val (u3, r3) = controller.evaluate(profile, AoLocomotionState(forward = 1, isMouselook = true), nowMs = 3_000L)
        assertEquals(listOf(walk.assetId to true), u3)
        assertEquals(walk.assetId, r3.playingAssetId)
        assertFalse(r3.mouselookSuppressed)

        // 4. Sitting in Mouselook still plays Sit 1
        val (u4, r4) = controller.evaluate(profile, AoLocomotionState(isSeated = true, isMouselook = true), nowMs = 4_000L)
        assertEquals(listOf(walk.assetId to false, sit.assetId to true), u4)
        assertEquals(sit.assetId, r4.playingAssetId)

        // 5. Standing back up while still in Mouselook stops Sit 1 and stays suppressed
        val (u5, r5) = controller.evaluate(profile, AoLocomotionState(isMouselook = true), nowMs = 5_000L)
        assertEquals(listOf(sit.assetId to false), u5)
        assertNull(r5.playingAssetId)
        assertTrue(r5.mouselookSuppressed)

        // 6. Exiting Mouselook resumes Stand 1 immediately
        val (u6, r6) = controller.evaluate(profile, AoLocomotionState(isMouselook = false), nowMs = 6_000L)
        assertEquals(listOf(stand.assetId to true), u6)
        assertEquals(stand.assetId, r6.playingAssetId)
        assertFalse(r6.mouselookSuppressed)
    }

    @Test
    fun `SceneStore hasForeignSeatAnimationSource and ClientAoController SMART sit mode yield to scripted furniture and override unscripted seats`() {
        val store = app.linkpoint.core.scene.SceneStore()
        val selfId = UUID.randomUUID()
        val bodyAttachId = UUID.randomUUID()
        val hudAttachId = UUID.randomUUID()
        val furnitureId = UUID.randomUUID()

        store.putForTest(
            app.linkpoint.core.scene.SimObject(
                localId = 10L,
                fullId = selfId,
                pcode = app.linkpoint.core.scene.PCode.AVATAR,
            ),
        )
        store.putForTest(
            app.linkpoint.core.scene.SimObject(
                localId = 11L,
                fullId = bodyAttachId,
                parentId = 10L,
                attachmentPoint = 2,
            ),
        )
        store.putForTest(
            app.linkpoint.core.scene.SimObject(
                localId = 12L,
                fullId = hudAttachId,
                parentId = 10L,
                attachmentPoint = 31,
            ),
        )
        store.putForTest(
            app.linkpoint.core.scene.SimObject(
                localId = 20L,
                fullId = furnitureId,
                parentId = 0L,
                attachmentPoint = 0,
            ),
        )

        val sit = AoAnimEntry(UUID.randomUUID(), UUID.randomUUID(), "Lounge Sit")
        val set = AoSet(
            id = "smart",
            name = "Smart",
            slots = mapOf(AoSlot.SIT to listOf(sit)),
            sitOverrideMode = AoSitOverrideMode.SMART,
        )
        val profile = AoProfile(enabled = true, activeSetId = "smart", sets = listOf(set))
        val controller = ClientAoController(random = Random(9))

        // 1. Unscripted seat (only self / worn attachments in animationSources) -> no foreign source -> plays AO sit
        store.applyAvatarAnimation(selfId, listOf(UUID.randomUUID()), listOf(selfId, bodyAttachId, hudAttachId))
        assertFalse(store.hasForeignSeatAnimationSource(selfId))
        val (uUnscripted, rUnscripted) = controller.evaluate(
            profile = profile,
            locomotion = AoLocomotionState(isSeated = true),
            nowMs = 1_000L,
            foreignSeatAnimationActive = store.hasForeignSeatAnimationSource(selfId),
        )
        assertEquals(listOf(sit.assetId to true), uUnscripted)
        assertEquals(sit.assetId, rUnscripted.playingAssetId)
        assertFalse(rUnscripted.smartSitYielded)

        // 2. Scripted furniture (in-world prim in animationSources) -> foreign source detected -> yields AO sit
        store.applyAvatarAnimation(selfId, listOf(UUID.randomUUID()), listOf(furnitureId))
        assertTrue(store.hasForeignSeatAnimationSource(selfId))
        val (uScripted, rScripted) = controller.evaluate(
            profile = profile,
            locomotion = AoLocomotionState(isSeated = true),
            nowMs = 2_000L,
            foreignSeatAnimationActive = store.hasForeignSeatAnimationSource(selfId),
        )
        assertEquals(listOf(sit.assetId to false), uScripted)
        assertNull(rScripted.playingAssetId)
        assertTrue(rScripted.smartSitYielded)
    }

    @Test
    fun `AoCodec round-trips per-slot configs, mouselookStandDisable, and sitOverrideMode while decoding legacy v=1 payloads`() {
        val stand1 = AoAnimEntry(UUID.randomUUID(), UUID.randomUUID(), "Stand 1")
        val sit1 = AoAnimEntry(UUID.randomUUID(), UUID.randomUUID(), "Sit 1")
        val sit2 = AoAnimEntry(UUID.randomUUID(), UUID.randomUUID(), "Sit 2")
        val fly1 = AoAnimEntry(UUID.randomUUID(), UUID.randomUUID(), "Fly 1")

        val modernSet = AoSet(
            id = "casual",
            name = "Casual",
            slots = mapOf(
                AoSlot.STAND to listOf(stand1),
                AoSlot.SIT to listOf(sit1, sit2),
                AoSlot.FLY to listOf(fly1),
            ),
            yieldToHudAo = true,
            mouselookStandDisable = true,
            sitOverrideMode = AoSitOverrideMode.SMART,
        )
            .withSlotConfig(AoSlot.STAND, AoSlotConfig(cycleEnabled = false, randomize = true, cycleSeconds = 25))
            .withSlotConfig(AoSlot.SIT, AoSlotConfig(cycleEnabled = true, randomize = true, cycleSeconds = 45))
            .withSlotConfig(AoSlot.FLY, AoSlotConfig(cycleEnabled = true, randomize = false, cycleSeconds = 60))

        val encoded = AoCodec.encode(AoProfile(enabled = true, activeSetId = "casual", sets = listOf(modernSet)))
        assertTrue(encoded.startsWith("v=1"))
        val decoded = AoCodec.decode(encoded).activeSet()

        assertTrue(decoded.mouselookStandDisable)
        assertEquals(AoSitOverrideMode.SMART, decoded.resolvedSitOverrideMode())
        assertEquals(AoSlotConfig(cycleEnabled = false, randomize = true, cycleSeconds = 25), decoded.slotConfigFor(AoSlot.STAND))
        assertEquals(AoSlotConfig(cycleEnabled = true, randomize = true, cycleSeconds = 45), decoded.slotConfigFor(AoSlot.SIT))
        assertEquals(AoSlotConfig(cycleEnabled = true, randomize = false, cycleSeconds = 60), decoded.slotConfigFor(AoSlot.FLY))
        assertEquals(listOf(sit1, sit2), decoded.animationsFor(AoSlot.SIT))

        // Legacy v=1 with 7 fields (no mouselook/sitMode/slotcfg lines) must map overrideSits=true -> ALWAYS and preserve stand settings
        val legacyTrueRaw =
            """
            v=1
            enabled=true
            active=old1
            set|old1|Old Override|40|true|true|false
            anim|old1|STAND|${stand1.itemId}|${stand1.assetId}|${stand1.name}
            """.trimIndent()
        val legacyTrue = AoCodec.decode(legacyTrueRaw).activeSet()
        assertFalse(legacyTrue.mouselookStandDisable)
        assertEquals(AoSitOverrideMode.ALWAYS, legacyTrue.resolvedSitOverrideMode())
        assertEquals(AoSlotConfig(cycleEnabled = true, randomize = true, cycleSeconds = 40), legacyTrue.slotConfigFor(AoSlot.STAND))
        assertEquals(listOf(stand1), legacyTrue.animationsFor(AoSlot.STAND))

        // Legacy v=1 with overrideSits=false must map to OFF
        val legacyFalseRaw =
            """
            v=1
            enabled=true
            active=old2
            set|old2|Old Yield|20|false|false
            anim|old2|SIT|${sit1.itemId}|${sit1.assetId}|${sit1.name}
            """.trimIndent()
        val legacyFalse = AoCodec.decode(legacyFalseRaw).activeSet()
        assertEquals(AoSitOverrideMode.OFF, legacyFalse.resolvedSitOverrideMode())
        assertEquals(AoSlotConfig(cycleEnabled = true, randomize = false, cycleSeconds = 20), legacyFalse.slotConfigFor(AoSlot.STAND))
        assertEquals(AoSlotConfig(cycleEnabled = false, randomize = false, cycleSeconds = 30), legacyFalse.slotConfigFor(AoSlot.SIT))
    }

    @Test
    fun `ClientAoController evaluates OFF, SMART, and ALWAYS sit override modes with world animation sources`() {
        val stand = AoAnimEntry(UUID.randomUUID(), UUID.randomUUID(), "Stand 1")
        val sit = AoAnimEntry(UUID.randomUUID(), UUID.randomUUID(), "Chair Sit 1")
        val groundSit = AoAnimEntry(UUID.randomUUID(), UUID.randomUUID(), "Ground Sit 1")
        val baseSet = AoSet(
            id = "s1",
            name = "Daily",
            slots = mapOf(
                AoSlot.STAND to listOf(stand),
                AoSlot.SIT to listOf(sit),
                AoSlot.GROUND_SIT to listOf(groundSit),
            ),
        )
        assertEquals(AoSitOverrideMode.SMART, baseSet.sitOverrideMode)
        val controller = ClientAoController(random = Random(9))

        // Start standing.
        val smartProfile = AoProfile(enabled = true, activeSetId = "s1", sets = listOf(baseSet))
        val (uStand, _) = controller.evaluate(smartProfile, AoLocomotionState(), nowMs = 1_000L)
        assertEquals(listOf(stand.assetId to true), uStand)

        // SMART + unscripted seat (no world animation source): plays AO SIT animation.
        val (uSmartUnscripted, rtSmartUnscripted) = controller.evaluate(
            profile = smartProfile,
            locomotion = AoLocomotionState(isSeated = true),
            nowMs = 2_000L,
            worldAnimationSourceActive = false,
            worldAnimationSourceName = null,
        )
        assertEquals(listOf(stand.assetId to false, sit.assetId to true), uSmartUnscripted)
        assertEquals(sit.assetId, rtSmartUnscripted.playingAssetId)
        assertFalse(rtSmartUnscripted.yieldedToFurnitureSit)
        assertNull(rtSmartUnscripted.furnitureSitSourceName)

        // SMART + scripted furniture (world animation source active): stops AO SIT and flags furniture yield.
        val (uSmartScripted, rtSmartScripted) = controller.evaluate(
            profile = smartProfile,
            locomotion = AoLocomotionState(isSeated = true),
            nowMs = 3_000L,
            worldAnimationSourceActive = true,
            worldAnimationSourceName = "AVsitter Sofa",
        )
        assertEquals(listOf(sit.assetId to false), uSmartScripted)
        assertNull(rtSmartScripted.playingAssetId)
        assertTrue(rtSmartScripted.yieldedToFurnitureSit)
        assertEquals("AVsitter Sofa", rtSmartScripted.furnitureSitSourceName)

        // ALWAYS + scripted furniture: plays AO SIT unconditionally without furniture yield.
        val alwaysProfile = smartProfile.copy(sets = listOf(baseSet.copy(sitOverrideMode = AoSitOverrideMode.ALWAYS)))
        val (uAlways, rtAlways) = controller.evaluate(
            profile = alwaysProfile,
            locomotion = AoLocomotionState(isSeated = true),
            nowMs = 4_000L,
            worldAnimationSourceActive = true,
            worldAnimationSourceName = "AVsitter Sofa",
        )
        assertEquals(listOf(sit.assetId to true), uAlways)
        assertEquals(sit.assetId, rtAlways.playingAssetId)
        assertFalse(rtAlways.yieldedToFurnitureSit)
        assertNull(rtAlways.furnitureSitSourceName)

        // OFF + unscripted seat: stops AO SIT without furniture yield flag.
        val offProfile = smartProfile.copy(sets = listOf(baseSet.copy(sitOverrideMode = AoSitOverrideMode.OFF)))
        val (uOff, rtOff) = controller.evaluate(
            profile = offProfile,
            locomotion = AoLocomotionState(isSeated = true),
            nowMs = 5_000L,
            worldAnimationSourceActive = false,
        )
        assertEquals(listOf(sit.assetId to false), uOff)
        assertNull(rtOff.playingAssetId)
        assertFalse(rtOff.yieldedToFurnitureSit)

        // HUD AO yield retains higher precedence than sit override mode (ALWAYS).
        val hudYieldAlwaysProfile = smartProfile.copy(
            sets = listOf(baseSet.copy(sitOverrideMode = AoSitOverrideMode.ALWAYS, yieldToHudAo = true)),
        )
        val (uHudYield, rtHudYield) = controller.evaluate(
            profile = hudYieldAlwaysProfile,
            locomotion = AoLocomotionState(isSeated = true),
            nowMs = 6_000L,
            hudAoConflictDetected = true,
            hudAoConflictSourceName = "HUD AO",
            worldAnimationSourceActive = true,
            worldAnimationSourceName = "AVsitter Sofa",
        )
        assertTrue(uHudYield.isEmpty())
        assertTrue(rtHudYield.yieldedToHudAo)
        assertFalse(rtHudYield.yieldedToFurnitureSit)
        assertNull(rtHudYield.playingAssetId)

        // GROUND_SIT is never gated by SMART/OFF sit override mode or world animation sources.
        val (uGroundSit, rtGroundSit) = controller.evaluate(
            profile = smartProfile,
            locomotion = AoLocomotionState(isSeated = true, isGroundSitting = true),
            nowMs = 7_000L,
            worldAnimationSourceActive = true,
            worldAnimationSourceName = "Poseball",
        )
        assertEquals(listOf(groundSit.assetId to true), uGroundSit)
        assertEquals(AoSlot.GROUND_SIT, rtGroundSit.detectedSlot)
        assertEquals(groundSit.assetId, rtGroundSit.playingAssetId)
        assertFalse(rtGroundSit.yieldedToFurnitureSit)
    }

    @Test
    fun `AoCodec round-trips all three sit override modes and decodes legacy 6-field and 7-field set records`() {
        val setOff = AoSet(id = "off", name = "Off Set", sitOverrideMode = AoSitOverrideMode.OFF)
        val setSmart = AoSet(id = "smart", name = "Smart Set", sitOverrideMode = AoSitOverrideMode.SMART, yieldToHudAo = true)
        val setAlways = AoSet(id = "always", name = "Always Set", sitOverrideMode = AoSitOverrideMode.ALWAYS)
        val profile = AoProfile(enabled = true, activeSetId = "smart", sets = listOf(setOff, setSmart, setAlways))

        val encoded = AoCodec.encode(profile)
        assertTrue(encoded.startsWith("v=1"))
        val decoded = AoCodec.decode(encoded)
        assertEquals(AoSitOverrideMode.OFF, decoded.sets.first { it.id == "off" }.sitOverrideMode)
        assertEquals(AoSitOverrideMode.SMART, decoded.sets.first { it.id == "smart" }.sitOverrideMode)
        assertTrue(decoded.sets.first { it.id == "smart" }.yieldToHudAo)
        assertEquals(AoSitOverrideMode.ALWAYS, decoded.sets.first { it.id == "always" }.sitOverrideMode)

        // Backward-compatible decoding of legacy 6-field and 7-field set| records.
        val legacyEncoded =
            """
            v=1
            enabled=true
            active=legacy6_false
            set|legacy6_true|Legacy 6 True|30|false|true
            set|legacy6_false|Legacy 6 False|30|false|false
            set|legacy7_true|Legacy 7 True|30|false|true|true
            set|legacy7_false|Legacy 7 False|30|false|false|true
            """.trimIndent()
        val decodedLegacy = AoCodec.decode(legacyEncoded)
        assertEquals(AoSitOverrideMode.ALWAYS, decodedLegacy.sets.first { it.id == "legacy6_true" }.sitOverrideMode)
        assertEquals(AoSitOverrideMode.OFF, decodedLegacy.sets.first { it.id == "legacy6_false" }.sitOverrideMode)
        val legacy7True = decodedLegacy.sets.first { it.id == "legacy7_true" }
        assertEquals(AoSitOverrideMode.ALWAYS, legacy7True.sitOverrideMode)
        assertTrue(legacy7True.yieldToHudAo)
        val legacy7False = decodedLegacy.sets.first { it.id == "legacy7_false" }
        assertEquals(AoSitOverrideMode.OFF, legacy7False.sitOverrideMode)
        assertTrue(legacy7False.yieldToHudAo)
    }

    @Test
    fun `SceneStore activeWorldAnimationSources returns furniture and unknown UUIDs while excluding self, HUDs, and body attachments`() {
        val store = app.linkpoint.core.scene.SceneStore()
        val selfId = UUID.randomUUID()
        val hudRootId = UUID.randomUUID()
        val hudChildId = UUID.randomUUID()
        val bodyAttachRootId = UUID.randomUUID()
        val bodyAttachChildId = UUID.randomUUID()
        val furnitureRootId = UUID.randomUUID()
        val furnitureChildId = UUID.randomUUID()
        val unknownPoseballId = UUID.randomUUID()

        // Self avatar (localId 10)
        store.putForTest(
            app.linkpoint.core.scene.SimObject(
                localId = 10L,
                fullId = selfId,
                pcode = app.linkpoint.core.scene.PCode.AVATAR,
            ),
        )
        // Worn HUD root + linked child prim
        store.putForTest(
            app.linkpoint.core.scene.SimObject(
                localId = 20L,
                fullId = hudRootId,
                parentId = 10L,
                attachmentPoint = 31,
            ),
        )
        store.putForTest(
            app.linkpoint.core.scene.SimObject(
                localId = 21L,
                fullId = hudChildId,
                parentId = 20L,
                attachmentPoint = 0,
            ),
        )
        // Worn body attachment root (e.g., Bento hand/head attachment) + linked child prim
        store.putForTest(
            app.linkpoint.core.scene.SimObject(
                localId = 30L,
                fullId = bodyAttachRootId,
                parentId = 10L,
                attachmentPoint = 5,
            ),
        )
        store.putForTest(
            app.linkpoint.core.scene.SimObject(
                localId = 31L,
                fullId = bodyAttachChildId,
                parentId = 30L,
                attachmentPoint = 0,
            ),
        )
        // Rezzed furniture linkset root + linked child prim
        store.putForTest(
            app.linkpoint.core.scene.SimObject(
                localId = 40L,
                fullId = furnitureRootId,
                parentId = 0L,
                attachmentPoint = 0,
            ),
        )
        store.putForTest(
            app.linkpoint.core.scene.SimObject(
                localId = 41L,
                fullId = furnitureChildId,
                parentId = 40L,
                attachmentPoint = 0,
            ),
        )

        // Only self, NULL_UUID, HUD, and body attachments active -> no world animation sources.
        store.applyAvatarAnimation(
            selfId,
            List(6) { UUID.randomUUID() },
            listOf(Messages.NULL_UUID, selfId, hudRootId, hudChildId, bodyAttachRootId, bodyAttachChildId),
        )
        assertTrue(
            "Self, HUD, and body attachment sources must not be treated as world animation sources",
            store.activeWorldAnimationSources(selfId).isEmpty(),
        )

        // Rezzed furniture root, furniture child prim, and unknown non-self poseball UUID -> all returned.
        store.applyAvatarAnimation(
            selfId,
            List(6) { UUID.randomUUID() },
            listOf(selfId, hudRootId, bodyAttachRootId, furnitureRootId, furnitureChildId, unknownPoseballId),
        )
        val worldSources = store.activeWorldAnimationSources(selfId)
        assertEquals(listOf(furnitureRootId, furnitureChildId, unknownPoseballId), worldSources.map { it.sourceId })
        assertEquals(40L, worldSources[0].simObject?.localId)
        assertEquals(41L, worldSources[1].simObject?.localId)
        assertNull(worldSources[2].simObject)
    }
}
