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
import app.linkpoint.core.tools.PresenceAutoReplyPolicy
import app.linkpoint.core.tools.PresenceConfig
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
            "Grabbing coffee!",
            policy.evaluateReply(away, alice, selfId, fromGroup = false, isStandardAgentIm = true, nowMs = 1_000L),
        )
        // Within cooldown: suppressed
        assertNull(policy.evaluateReply(away, alice, selfId, fromGroup = false, isStandardAgentIm = true, nowMs = 5_000L))
        // Different sender Bob: replied immediately
        assertEquals(
            "Grabbing coffee!",
            policy.evaluateReply(away, bob, selfId, fromGroup = false, isStandardAgentIm = true, nowMs = 5_000L),
        )
        // After cooldown expires for Alice: replies again
        assertEquals(
            "Grabbing coffee!",
            policy.evaluateReply(away, alice, selfId, fromGroup = false, isStandardAgentIm = true, nowMs = 12_000L),
        )

        val busy = PresenceConfig(status = PresenceStatus.BUSY, busyMessage = "In a build session")
        // Self, group, or non-standard IM dialogs (like BUSY_AUTO_RESPONSE) must never trigger a reply
        assertNull(policy.evaluateReply(busy, selfId, selfId, fromGroup = false, isStandardAgentIm = true, nowMs = 20_000L))
        assertNull(policy.evaluateReply(busy, UUID.randomUUID(), selfId, fromGroup = true, isStandardAgentIm = true, nowMs = 20_000L))
        assertNull(policy.evaluateReply(busy, UUID.randomUUID(), selfId, fromGroup = false, isStandardAgentIm = false, nowMs = 20_000L))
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
}
