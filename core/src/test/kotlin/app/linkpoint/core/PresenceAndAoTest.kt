package app.linkpoint.core

import app.linkpoint.core.inventory.NotecardParser
import app.linkpoint.core.net.Caps
import app.linkpoint.core.net.Messages
import app.linkpoint.core.tools.AoAnimEntry
import app.linkpoint.core.tools.AoCodec
import app.linkpoint.core.tools.AoLocomotionState
import app.linkpoint.core.tools.AoProfile
import app.linkpoint.core.tools.AoSet
import app.linkpoint.core.tools.AoSlot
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
            overrideSits = false,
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

        // Smart Sit Override ON: plays our SIT animation
        val overrideProfile = profile.copy(sets = listOf(baseSet.copy(overrideSits = true)))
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
            overrideSits = false,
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
            overrideSits = true,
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
}
