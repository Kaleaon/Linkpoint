package app.linkpoint.core

import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.ScriptControlState
import app.linkpoint.core.model.ScriptControlTracker
import app.linkpoint.core.net.AgentControl
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.Incoming
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Outgoing
import app.linkpoint.core.net.PacketCodec
import app.linkpoint.core.net.WireReader
import app.linkpoint.core.net.WireWriter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID

/**
 * Script control capture wire protocol (`ScriptControlChange` Low 189, `ForceScriptControlRelease`
 * Low 192, `ScriptAnswerYes` Low 132, `AgentControl` bits 28-31) and `ViewerSession` state,
 * locomotion suppression, primary fire edge transitions, release, and lifecycle cleanup.
 */
class ScriptControlTest {

    private fun controlChangeBody(vararg entries: Triple<Boolean, Long, Boolean>): ByteArray {
        val w = WireWriter().u8(entries.size)
        for ((take, mask, passOn) in entries) {
            w.bool(take).u32(mask).bool(passOn)
        }
        return w.toByteArray()
    }

    private fun agentUpdateFlags(body: ByteArray): Long = ByteBuffer.wrap(body).order(ByteOrder.LITTLE_ENDIAN).getInt(109).toLong() and 0xFFFFFFFFL

    // ---- wire protocol & template vectors -------------------------------------------------------

    @Test
    fun scriptControlWireIdsAndAgentControlBitsMatchMessageTemplate() {
        // message_template.msg:
        //   ScriptAnswerYes           Low 132 NotTrusted Unencoded (0xFFFF0084)
        //   ScriptControlChange       Low 189 Trusted    Unencoded (0xFFFF00BD)
        //   ForceScriptControlRelease Low 192 NotTrusted Unencoded (0xFFFF00C0)
        val wire132 = 0xFFFF0084L.toInt()
        val wire189 = 0xFFFF00BDL.toInt()
        val wire192 = 0xFFFF00C0L.toInt()
        assertEquals(wire132, Msg.ScriptAnswerYes)
        assertEquals(wire189, Msg.ScriptControlChange)
        assertEquals(wire192, Msg.ForceScriptControlRelease)

        // AgentControl bits 28..31 (llagentconstants.h)
        assertEquals(1L shl 28, AgentControl.LBUTTON_DOWN)
        assertEquals(1L shl 29, AgentControl.LBUTTON_UP)
        assertEquals(1L shl 30, AgentControl.ML_LBUTTON_DOWN)
        assertEquals(1L shl 31, AgentControl.ML_LBUTTON_UP)
        assertEquals(0x10000000L, AgentControl.LBUTTON_DOWN)
        assertEquals(0x20000000L, AgentControl.LBUTTON_UP)
        assertEquals(0x40000000L, AgentControl.ML_LBUTTON_DOWN)
        assertEquals(0x80000000L, AgentControl.ML_LBUTTON_UP)

        // Packet framing check on literal wire IDs
        val changePacket = PacketCodec.encode(
            1,
            0,
            wire189,
            controlChangeBody(Triple(true, AgentControl.AT_POS or AgentControl.ML_LBUTTON_DOWN, false)),
        )
        assertArrayEquals(
            byteArrayOf(0xFF.toByte(), 0xFF.toByte(), 0x00, 0xBD.toByte()),
            changePacket.copyOfRange(6, 10),
        )
        val decodedChange = PacketCodec.decode(changePacket)
        val parsed = Messages.parse(decodedChange.messageId, decodedChange.body) as Incoming.ScriptControlChange
        assertEquals(1, parsed.entries.size)
        assertTrue(parsed.entries[0].takeControls)
        assertEquals(AgentControl.AT_POS or AgentControl.ML_LBUTTON_DOWN, parsed.entries[0].controls)
        assertFalse(parsed.entries[0].passToAgent)

        val agentId = UUID.randomUUID()
        val sessionId = UUID.randomUUID()
        val release = Messages.forceScriptControlRelease(agentId, sessionId)
        assertEquals(wire192, release.id)
        assertTrue(release.reliable)
        val releasePacket = PacketCodec.encode(2, 0, release.id, release.body)
        assertArrayEquals(
            byteArrayOf(0xFF.toByte(), 0xFF.toByte(), 0x00, 0xC0.toByte()),
            releasePacket.copyOfRange(6, 10),
        )
        val r = WireReader(release.body)
        assertEquals(agentId, r.uuid())
        assertEquals(sessionId, r.uuid())
        assertEquals(0, r.remaining)

        val taskId = UUID.randomUUID()
        val itemId = UUID.randomUUID()
        val questions = 0x10 or 0x04
        val answer = Messages.scriptAnswerYes(agentId, sessionId, taskId, itemId, questions)
        assertEquals(wire132, answer.id)
        assertTrue(answer.reliable)
        val answerPacket = PacketCodec.encode(3, 0, answer.id, answer.body)
        assertArrayEquals(
            byteArrayOf(0xFF.toByte(), 0xFF.toByte(), 0x00, 0x84.toByte()),
            answerPacket.copyOfRange(6, 10),
        )
        val decodedAnswer = PacketCodec.decode(answerPacket)
        assertEquals(wire132, decodedAnswer.messageId)
        val rAnswer = WireReader(decodedAnswer.body)
        assertEquals(agentId, rAnswer.uuid())
        assertEquals(sessionId, rAnswer.uuid())
        assertEquals(taskId, rAnswer.uuid())
        assertEquals(itemId, rAnswer.uuid())
        assertEquals(questions, rAnswer.s32())
        assertEquals(0, rAnswer.remaining)
    }

    @Test
    fun scriptControlChangeDecodesMultipleEntriesAndRejectsTruncatedBody() {
        val body = controlChangeBody(
            Triple(true, AgentControl.AT_POS or AgentControl.AT_NEG, false),
            Triple(true, AgentControl.ML_LBUTTON_DOWN, true),
            Triple(false, AgentControl.AT_NEG, false),
        )
        val parsed = Messages.parse(Msg.ScriptControlChange, body) as Incoming.ScriptControlChange
        assertEquals(3, parsed.entries.size)
        assertEquals(Incoming.ScriptControlChangeEntry(true, AgentControl.AT_POS or AgentControl.AT_NEG, false), parsed.entries[0])
        assertEquals(Incoming.ScriptControlChangeEntry(true, AgentControl.ML_LBUTTON_DOWN, true), parsed.entries[1])
        assertEquals(Incoming.ScriptControlChangeEntry(false, AgentControl.AT_NEG, false), parsed.entries[2])

        // Truncated packet returns Incoming.Unhandled instead of crashing.
        assertTrue(Messages.parse(Msg.ScriptControlChange, byteArrayOf(1, 1, 0, 0)) is Incoming.Unhandled)
    }

    // ---- session integration --------------------------------------------------------------------

    private val noHttp = FakeHttp { _, _ -> HttpResponse(404, ByteArray(0)) }
    private fun scope() = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private fun login(sim: FakeSim) = LoginResult(
        agentId = sim.agent.toString(),
        sessionId = UUID.randomUUID().toString(),
        secureSessionId = "",
        circuitCode = 99,
        simIp = "127.0.0.1",
        simPort = sim.socket.localPort,
        seedCapability = "",
        firstName = "Test",
        lastName = "Resident",
        regionX = 256000,
        regionY = 256256,
        message = "",
        buddies = emptyList(),
        inventoryRootId = null,
        mfaHash = null,
        raw = emptyMap(),
    )

    @Test
    fun scriptControlChangeUpdatesStateSuppressesLocalMovementWhenPassOnFalseAndReleases() = runBlocking {
        FakeSim().use { sim ->
            val sc = scope()
            val s = ViewerSession(noHttp, sc, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
            s.connect(login(sim))
            assertEquals(ScriptControlState.NONE, s.scriptControls.value)

            // Capture forward + turn left with passOn = false (vehicle steering).
            val mask = AgentControl.AT_POS or AgentControl.YAW_POS
            sim.inject(Outgoing(Msg.ScriptControlChange, controlChangeBody(Triple(true, mask, false)), true))
            val state = s.scriptControls.awaitStateValue(what = "scriptControls captured") { it.takeIf { st -> st.hasCapturedControls } }
            assertEquals(mask, state.capturedMask)
            assertFalse(state.passOn)
            assertTrue(state.isBlocked(AgentControl.AT_POS))
            assertTrue(state.isBlocked(AgentControl.YAW_POS))
            assertFalse(state.hasButtonCapture)

            // Moving forward + turning left with fast=true sends AT_POS/YAW_POS to simulator for script control(),
            // while suppressing FAST_AT, TURN_LEFT, and local locomotion AO axes.
            s.setMovement(forward = 1, strafe = 0, turn = 1, fast = true)
            val capturedUpdate = sim.awaitState(what = "captured AgentUpdate") { f ->
                f.agentUpdates.lastOrNull()?.takeIf {
                    (agentUpdateFlags(it) and AgentControl.AT_POS != 0L) &&
                        (agentUpdateFlags(it) and AgentControl.YAW_POS != 0L)
                }
            }
            val flags = agentUpdateFlags(capturedUpdate)
            assertTrue("Captured forward must not emit FAST_AT when passOn=false", flags and AgentControl.FAST_AT == 0L)
            assertTrue("Captured yaw must not emit TURN_LEFT when passOn=false", flags and AgentControl.TURN_LEFT == 0L)
            assertEquals(0, s.locomotion.value.forward)
            assertEquals(0, s.locomotion.value.turn)
            assertFalse(s.locomotion.value.isRunning)

            // Releasing controls sends ForceScriptControlRelease, clears state, and logs nearby-chat audit.
            s.releaseScriptControls()
            assertEquals(ScriptControlState.NONE, s.scriptControls.value)
            val _ = sim.awaitPacket(Msg.ForceScriptControlRelease)
            assertTrue(
                "Expected script release audit entry in chat",
                s.chat.value.any { it.text.contains("Released all script-captured controls") },
            )

            // After release, normal movement & fast/turn flags resume immediately.
            s.setMovement(forward = 1, strafe = 0, turn = 1, fast = true)
            val restoredUpdate = sim.awaitState(what = "restored AgentUpdate") { f ->
                f.agentUpdates.lastOrNull()?.takeIf {
                    (agentUpdateFlags(it) and AgentControl.FAST_AT != 0L) &&
                        (agentUpdateFlags(it) and AgentControl.TURN_LEFT != 0L)
                }
            }
            assertTrue(agentUpdateFlags(restoredUpdate) and AgentControl.AT_POS != 0L)
            assertEquals(1, s.locomotion.value.forward)
            assertEquals(1, s.locomotion.value.turn)
            assertTrue(s.locomotion.value.isRunning)

            s.logout()
            sc.cancel()
        }
    }

    @Test
    fun primaryFireEmitsEdgeTriggeredLButtonAndMlLButtonDownAndUpTransitions() = runBlocking {
        FakeSim().use { sim ->
            val sc = scope()
            val s = ViewerSession(noHttp, sc, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
            s.connect(login(sim))

            // Non-mouselook primary fire: LBUTTON_DOWN -> LBUTTON_UP -> cleared.
            s.setMovement(forward = 0, strafe = 0, mouselook = false, primaryFire = true)
            val downNormal = sim.awaitState(what = "LBUTTON_DOWN AgentUpdate") { f ->
                f.agentUpdates.lastOrNull()?.takeIf { agentUpdateFlags(it) and AgentControl.LBUTTON_DOWN != 0L }
            }
            assertTrue(agentUpdateFlags(downNormal) and AgentControl.LBUTTON_UP == 0L)
            assertTrue(agentUpdateFlags(downNormal) and AgentControl.ML_LBUTTON_DOWN == 0L)

            s.setMovement(forward = 0, strafe = 0, mouselook = false, primaryFire = false)
            val upNormal = sim.awaitState(what = "LBUTTON_UP AgentUpdate") { f ->
                f.agentUpdates.lastOrNull()?.takeIf { agentUpdateFlags(it) and AgentControl.LBUTTON_UP != 0L }
            }
            assertTrue(agentUpdateFlags(upNormal) and AgentControl.LBUTTON_DOWN == 0L)

            // Next update after release must not repeat LBUTTON_UP.
            val beforeIdleCount = sim.agentUpdates.size
            s.setMovement(forward = 0, strafe = 0, mouselook = false, primaryFire = false)
            val idleNormal = sim.awaitState(what = "idle normal AgentUpdate") { f ->
                f.agentUpdates.getOrNull(beforeIdleCount)
            }
            assertTrue(agentUpdateFlags(idleNormal) and (AgentControl.LBUTTON_DOWN or AgentControl.LBUTTON_UP) == 0L)

            // Mouselook primary fire: ML_LBUTTON_DOWN -> ML_LBUTTON_UP -> cleared.
            s.setMovement(forward = 0, strafe = 0, mouselook = true, primaryFire = true)
            val downMl = sim.awaitState(what = "ML_LBUTTON_DOWN AgentUpdate") { f ->
                f.agentUpdates.lastOrNull()?.takeIf { agentUpdateFlags(it) and AgentControl.ML_LBUTTON_DOWN != 0L }
            }
            assertTrue(agentUpdateFlags(downMl) and AgentControl.MOUSELOOK != 0L)
            assertTrue(agentUpdateFlags(downMl) and AgentControl.ML_LBUTTON_UP == 0L)

            s.setMovement(forward = 0, strafe = 0, mouselook = true, primaryFire = false)
            val upMl = sim.awaitState(what = "ML_LBUTTON_UP AgentUpdate") { f ->
                f.agentUpdates.lastOrNull()?.takeIf { agentUpdateFlags(it) and AgentControl.ML_LBUTTON_UP != 0L }
            }
            assertTrue(agentUpdateFlags(upMl) and AgentControl.ML_LBUTTON_DOWN == 0L)

            val beforeMlIdleCount = sim.agentUpdates.size
            s.setMovement(forward = 0, strafe = 0, mouselook = true, primaryFire = false)
            val idleMl = sim.awaitState(what = "idle mouselook AgentUpdate") { f ->
                f.agentUpdates.getOrNull(beforeMlIdleCount)
            }
            assertTrue(agentUpdateFlags(idleMl) and (AgentControl.ML_LBUTTON_DOWN or AgentControl.ML_LBUTTON_UP) == 0L)

            s.logout()
            sc.cancel()
        }
    }

    @Test
    fun scriptControlsClearAutomaticallyOnLogoutDisconnect() = runBlocking {
        FakeSim().use { sim ->
            val sc = scope()
            val s = ViewerSession(noHttp, sc, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
            s.connect(login(sim))

            sim.inject(
                Outgoing(
                    Msg.ScriptControlChange,
                    controlChangeBody(Triple(true, AgentControl.ML_LBUTTON_DOWN, true)),
                    true,
                ),
            )
            val captured = s.scriptControls.awaitStateValue(what = "scriptControls button capture") { it.takeIf { st -> st.hasButtonCapture } }
            assertTrue(captured.hasCapturedControls)
            assertTrue(captured.passOn)

            s.logout()
            assertEquals(ScriptControlState.NONE, s.scriptControls.value)
            assertFalse(s.scriptControls.value.hasCapturedControls)
            sc.cancel()
        }
    }

    @Test
    fun setMovementPreservesBodyYawWhenTurnIsBlockedAndRestoresAfterPassOnOrRelease() = runBlocking {
        FakeSim().use { sim ->
            val sc = scope()
            val s = ViewerSession(noHttp, sc, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
            s.connect(login(sim))

            // Establish an initial bodyYaw heading.
            s.setMovement(forward = 0, strafe = 0, yaw = 0.5f, turn = 0)
            assertEquals(0.5f, s.bodyYawRadians, 1e-4f)

            // Block YAW_POS only (PassToAgent = false): left turn must preserve bodyYaw while still sending YAW_POS.
            sim.inject(Outgoing(Msg.ScriptControlChange, controlChangeBody(Triple(true, AgentControl.YAW_POS, false)), true))
            val _ = s.scriptControls.awaitStateValue(what = "YAW_POS blocked") { it.takeIf { st -> st.isBlocked(AgentControl.YAW_POS) } }

            s.setMovement(forward = 0, strafe = 0, yaw = 1.25f, turn = 1)
            val blockedLeftUpdate = sim.awaitState(what = "blocked YAW_POS AgentUpdate") { f ->
                f.agentUpdates.lastOrNull()?.takeIf { agentUpdateFlags(it) and AgentControl.YAW_POS != 0L }
            }
            assertEquals(0.5f, s.bodyYawRadians, 1e-4f)
            assertTrue(agentUpdateFlags(blockedLeftUpdate) and AgentControl.TURN_LEFT == 0L)
            assertEquals(0, s.locomotion.value.turn)

            // Unblocked direction (YAW_NEG / right turn) still updates bodyYaw and emits TURN_RIGHT.
            s.setMovement(forward = 0, strafe = 0, yaw = 0.2f, turn = -1)
            val unblockedRightUpdate = sim.awaitState(what = "unblocked YAW_NEG AgentUpdate") { f ->
                f.agentUpdates.lastOrNull()?.takeIf {
                    (agentUpdateFlags(it) and AgentControl.YAW_NEG != 0L) &&
                        (agentUpdateFlags(it) and AgentControl.TURN_RIGHT != 0L)
                }
            }
            assertEquals(0.2f, s.bodyYawRadians, 1e-4f)
            assertTrue(agentUpdateFlags(unblockedRightUpdate) and AgentControl.TURN_RIGHT != 0L)
            assertEquals(-1, s.locomotion.value.turn)

            // Block YAW_NEG (PassToAgent = false): right turn must preserve bodyYaw while still sending YAW_NEG.
            sim.inject(Outgoing(Msg.ScriptControlChange, controlChangeBody(Triple(true, AgentControl.YAW_NEG, false)), true))
            val _ = s.scriptControls.awaitStateValue(what = "YAW_NEG blocked") { it.takeIf { st -> st.isBlocked(AgentControl.YAW_NEG) } }

            s.setMovement(forward = 0, strafe = 0, yaw = -0.9f, turn = -1)
            val blockedRightUpdate = sim.awaitState(what = "blocked YAW_NEG AgentUpdate") { f ->
                f.agentUpdates.lastOrNull()?.takeIf {
                    (agentUpdateFlags(it) and AgentControl.YAW_NEG != 0L) &&
                        (agentUpdateFlags(it) and AgentControl.TURN_RIGHT == 0L)
                }
            }
            assertEquals(0.2f, s.bodyYawRadians, 1e-4f)
            assertTrue(agentUpdateFlags(blockedRightUpdate) and AgentControl.TURN_RIGHT == 0L)
            assertEquals(0, s.locomotion.value.turn)

            // Release the blocking YAW_POS hold and take with PassToAgent = true so bodyYaw updates again on left turns.
            sim.inject(
                Outgoing(
                    Msg.ScriptControlChange,
                    controlChangeBody(
                        Triple(false, AgentControl.YAW_POS, false),
                        Triple(true, AgentControl.YAW_POS, true),
                    ),
                    true,
                ),
            )
            val _ = s.scriptControls.awaitStateValue(what = "YAW_POS pass-on") {
                it.takeIf { st -> (st.passOnMask and AgentControl.YAW_POS) != 0L && !st.isBlocked(AgentControl.YAW_POS) }
            }

            s.setMovement(forward = 0, strafe = 0, yaw = 1.1f, turn = 1)
            val passOnLeftUpdate = sim.awaitState(what = "pass-on YAW_POS AgentUpdate") { f ->
                f.agentUpdates.lastOrNull()?.takeIf {
                    (agentUpdateFlags(it) and AgentControl.YAW_POS != 0L) &&
                        (agentUpdateFlags(it) and AgentControl.TURN_LEFT != 0L)
                }
            }
            assertEquals(1.1f, s.bodyYawRadians, 1e-4f)
            assertTrue(agentUpdateFlags(passOnLeftUpdate) and AgentControl.TURN_LEFT != 0L)
            assertEquals(1, s.locomotion.value.turn)

            // Release all controls: right turn updates bodyYaw normally again.
            s.releaseScriptControls()
            assertEquals(ScriptControlState.NONE, s.scriptControls.value)
            val _ = sim.awaitPacket(Msg.ForceScriptControlRelease)

            s.setMovement(forward = 0, strafe = 0, yaw = -0.4f, turn = -1)
            val restoredRightUpdate = sim.awaitState(what = "restored YAW_NEG AgentUpdate") { f ->
                f.agentUpdates.lastOrNull()?.takeIf {
                    (agentUpdateFlags(it) and AgentControl.YAW_NEG != 0L) &&
                        (agentUpdateFlags(it) and AgentControl.TURN_RIGHT != 0L)
                }
            }
            assertEquals(-0.4f, s.bodyYawRadians, 1e-4f)
            assertTrue(agentUpdateFlags(restoredRightUpdate) and AgentControl.TURN_RIGHT != 0L)
            assertEquals(-1, s.locomotion.value.turn)

            s.logout()
            sc.cancel()
        }
    }

    // ---- per-bit reference counting unit & session tests ----------------------------------------

    @Test
    fun trackerCountsOverlappingTwoScriptBlockingAndPassOnReleasesAcrossAll32Bits() {
        val tracker = ScriptControlTracker()
        assertEquals(ScriptControlState.NONE, tracker.toState())

        // Script A takes AT_POS + bit 31 (ML_LBUTTON_UP) blocking; Script B takes AT_POS + bit 31 blocking.
        val sharedMask = AgentControl.AT_POS or AgentControl.ML_LBUTTON_UP
        tracker.apply(takeControls = true, controls = sharedMask, passToAgent = false)
        tracker.apply(takeControls = true, controls = sharedMask, passToAgent = false)
        assertEquals(2, tracker.takenCountForBit(0))
        assertEquals(0, tracker.passedOnCountForBit(0))
        assertEquals(2, tracker.takenCountForBit(31))
        assertEquals(0, tracker.passedOnCountForBit(31))

        val bothHeld = tracker.toState()
        assertEquals(sharedMask, bothHeld.capturedMask)
        assertEquals(0L, bothHeld.passOnMask)
        assertTrue(bothHeld.isBlocked(AgentControl.AT_POS))
        assertTrue(bothHeld.isBlocked(AgentControl.ML_LBUTTON_UP))
        assertTrue(bothHeld.hasButtonCapture)

        // Script A releases: both bits must remain captured and blocked until Script B releases.
        tracker.apply(takeControls = false, controls = sharedMask, passToAgent = false)
        assertEquals(1, tracker.takenCountForBit(0))
        assertEquals(1, tracker.takenCountForBit(31))
        val oneRemaining = tracker.toState()
        assertEquals(sharedMask, oneRemaining.capturedMask)
        assertEquals(0L, oneRemaining.passOnMask)
        assertTrue(oneRemaining.isBlocked(AgentControl.AT_POS))
        assertTrue(oneRemaining.isBlocked(AgentControl.ML_LBUTTON_UP))

        // Script B releases: counts return to 0 and state returns to NONE.
        tracker.apply(takeControls = false, controls = sharedMask, passToAgent = false)
        assertEquals(0, tracker.takenCountForBit(0))
        assertEquals(0, tracker.takenCountForBit(31))
        assertEquals(ScriptControlState.NONE, tracker.toState())
    }

    @Test
    fun trackerMixedBlockingAndPassOnHoldsRespectReleaseOrder() {
        val tracker = ScriptControlTracker()

        // Case 1: blocking first, pass-on second -> still blocked; release blocking first -> transitions to pass-on.
        tracker.apply(takeControls = true, controls = AgentControl.YAW_POS, passToAgent = false)
        tracker.apply(takeControls = true, controls = AgentControl.YAW_POS, passToAgent = true)
        val mixed1 = tracker.toState()
        assertEquals(AgentControl.YAW_POS, mixed1.capturedMask)
        assertEquals(0L, mixed1.passOnMask)
        assertTrue(mixed1.isBlocked(AgentControl.YAW_POS))

        tracker.apply(takeControls = false, controls = AgentControl.YAW_POS, passToAgent = false)
        val afterBlockingReleased = tracker.toState()
        assertEquals(AgentControl.YAW_POS, afterBlockingReleased.capturedMask)
        assertEquals(AgentControl.YAW_POS, afterBlockingReleased.passOnMask)
        assertFalse(afterBlockingReleased.isBlocked(AgentControl.YAW_POS))

        tracker.apply(takeControls = false, controls = AgentControl.YAW_POS, passToAgent = true)
        assertEquals(ScriptControlState.NONE, tracker.toState())

        // Case 2: pass-on first, blocking second -> becomes blocked; release pass-on first -> stays blocked.
        tracker.apply(takeControls = true, controls = AgentControl.AT_NEG, passToAgent = true)
        assertEquals(AgentControl.AT_NEG, tracker.toState().passOnMask)
        tracker.apply(takeControls = true, controls = AgentControl.AT_NEG, passToAgent = false)
        val mixed2 = tracker.toState()
        assertEquals(AgentControl.AT_NEG, mixed2.capturedMask)
        assertEquals(0L, mixed2.passOnMask)
        assertTrue(mixed2.isBlocked(AgentControl.AT_NEG))

        tracker.apply(takeControls = false, controls = AgentControl.AT_NEG, passToAgent = true)
        val afterPassOnReleased = tracker.toState()
        assertEquals(AgentControl.AT_NEG, afterPassOnReleased.capturedMask)
        assertEquals(0L, afterPassOnReleased.passOnMask)
        assertTrue(afterPassOnReleased.isBlocked(AgentControl.AT_NEG))

        tracker.apply(takeControls = false, controls = AgentControl.AT_NEG, passToAgent = false)
        assertEquals(ScriptControlState.NONE, tracker.toState())
    }

    @Test
    fun trackerClampsUnderflowAndMismatchedReleasesAndResetsCleanly() {
        val tracker = ScriptControlTracker()

        // Releasing unheld controls clamps at 0.
        tracker.apply(takeControls = false, controls = AgentControl.AT_POS or AgentControl.ML_LBUTTON_UP, passToAgent = false)
        tracker.apply(takeControls = false, controls = AgentControl.AT_POS or AgentControl.ML_LBUTTON_UP, passToAgent = true)
        assertEquals(0, tracker.takenCountForBit(0))
        assertEquals(0, tracker.passedOnCountForBit(0))
        assertEquals(0, tracker.takenCountForBit(31))
        assertEquals(0, tracker.passedOnCountForBit(31))
        assertEquals(ScriptControlState.NONE, tracker.toState())

        // Mismatched release (passToAgent = false releasing a passToAgent = true hold) clamps passedOnCount <= takenCount.
        tracker.apply(takeControls = true, controls = AgentControl.AT_POS, passToAgent = true)
        tracker.apply(takeControls = false, controls = AgentControl.AT_POS, passToAgent = false)
        assertEquals(0, tracker.takenCountForBit(0))
        assertEquals(0, tracker.passedOnCountForBit(0))
        assertEquals(ScriptControlState.NONE, tracker.toState())

        // Subsequent blocking take after mismatched release is not poisoned by stale passedOnCount.
        tracker.apply(takeControls = true, controls = AgentControl.AT_POS, passToAgent = false)
        assertEquals(1, tracker.takenCountForBit(0))
        assertEquals(0, tracker.passedOnCountForBit(0))
        assertTrue(tracker.toState().isBlocked(AgentControl.AT_POS))

        // Mismatched release (passToAgent = true releasing a passToAgent = false hold) clamps passedOnCount at 0.
        tracker.apply(takeControls = false, controls = AgentControl.AT_POS, passToAgent = true)
        assertEquals(0, tracker.takenCountForBit(0))
        assertEquals(0, tracker.passedOnCountForBit(0))
        assertEquals(ScriptControlState.NONE, tracker.toState())

        // Reset clears multi-holder counts across all bits.
        tracker.apply(takeControls = true, controls = AgentControl.AT_POS or AgentControl.YAW_POS, passToAgent = false)
        tracker.apply(takeControls = true, controls = AgentControl.AT_POS or AgentControl.ML_LBUTTON_UP, passToAgent = true)
        tracker.reset()
        assertEquals(0, tracker.takenCountForBit(0))
        assertEquals(0, tracker.passedOnCountForBit(0))
        assertEquals(0, tracker.takenCountForBit(31))
        assertEquals(0, tracker.passedOnCountForBit(31))
        assertEquals(ScriptControlState.NONE, tracker.toState())
    }

    @Test
    fun overlappingScriptsPreserveCaptureAndBlockingUntilLastHolderReleasesAndResetClearsCounters() = runBlocking {
        FakeSim().use { sim ->
            val sc = scope()
            val s = ViewerSession(noHttp, sc, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
            s.connect(login(sim))

            // Script A takes AT_POS blocking; Script B takes AT_POS + YAW_POS with passToAgent = true.
            sim.inject(
                Outgoing(
                    Msg.ScriptControlChange,
                    controlChangeBody(
                        Triple(true, AgentControl.AT_POS, false),
                        Triple(true, AgentControl.AT_POS or AgentControl.YAW_POS, true),
                    ),
                    true,
                ),
            )
            val mixed = s.scriptControls.awaitStateValue(what = "mixed overlapping controls") {
                it.takeIf { st ->
                    st.capturedMask == (AgentControl.AT_POS or AgentControl.YAW_POS) &&
                        st.passOnMask == AgentControl.YAW_POS
                }
            }
            assertTrue("AT_POS must remain blocked while Script A holds blocking capture", mixed.isBlocked(AgentControl.AT_POS))
            assertFalse("YAW_POS is only held with passToAgent=true", mixed.isBlocked(AgentControl.YAW_POS))

            // Forward movement is still locally suppressed while Script A blocks AT_POS.
            s.setMovement(forward = 1, strafe = 0, turn = 0, fast = true)
            val blockedUpdate = sim.awaitState(what = "blocked AT_POS AgentUpdate") { f ->
                f.agentUpdates.lastOrNull()?.takeIf { agentUpdateFlags(it) and AgentControl.AT_POS != 0L }
            }
            assertTrue(agentUpdateFlags(blockedUpdate) and AgentControl.FAST_AT == 0L)
            assertEquals(0, s.locomotion.value.forward)

            // Script A releases its blocking AT_POS hold -> AT_POS stays captured (Script B) and becomes pass-on.
            sim.inject(
                Outgoing(
                    Msg.ScriptControlChange,
                    controlChangeBody(Triple(false, AgentControl.AT_POS, false)),
                    true,
                ),
            )
            val transitioned = s.scriptControls.awaitStateValue(what = "AT_POS transitioned to pass-on") {
                it.takeIf { st ->
                    st.capturedMask == (AgentControl.AT_POS or AgentControl.YAW_POS) &&
                        st.passOnMask == (AgentControl.AT_POS or AgentControl.YAW_POS)
                }
            }
            assertFalse(transitioned.isBlocked(AgentControl.AT_POS))
            assertTrue(transitioned.passOn)

            // Forward movement now passes through locally (FAST_AT emitted).
            s.setMovement(forward = 1, strafe = 0, turn = 0, fast = true)
            val passOnUpdate = sim.awaitState(what = "pass-on AT_POS AgentUpdate") { f ->
                f.agentUpdates.lastOrNull()?.takeIf {
                    (agentUpdateFlags(it) and AgentControl.AT_POS != 0L) &&
                        (agentUpdateFlags(it) and AgentControl.FAST_AT != 0L)
                }
            }
            assertTrue(agentUpdateFlags(passOnUpdate) and AgentControl.FAST_AT != 0L)
            assertEquals(1, s.locomotion.value.forward)

            // Add a second overlapping hold on AT_POS, then force-release all controls and verify counters reset to 0.
            sim.inject(
                Outgoing(
                    Msg.ScriptControlChange,
                    controlChangeBody(Triple(true, AgentControl.AT_POS, false)),
                    true,
                ),
            )
            val _ = s.scriptControls.awaitStateValue(what = "AT_POS re-blocked") {
                it.takeIf { st -> st.isBlocked(AgentControl.AT_POS) }
            }

            s.releaseScriptControls()
            assertEquals(ScriptControlState.NONE, s.scriptControls.value)
            val _ = sim.awaitPacket(Msg.ForceScriptControlRelease)

            // A single take + single release after force-release must fully clear AT_POS (no leftover count).
            sim.inject(
                Outgoing(
                    Msg.ScriptControlChange,
                    controlChangeBody(Triple(true, AgentControl.AT_POS, false)),
                    true,
                ),
            )
            val _ = s.scriptControls.awaitStateValue(what = "AT_POS single take after reset") {
                it.takeIf { st -> st.capturedMask == AgentControl.AT_POS && st.isBlocked(AgentControl.AT_POS) }
            }
            sim.inject(
                Outgoing(
                    Msg.ScriptControlChange,
                    controlChangeBody(Triple(false, AgentControl.AT_POS, false)),
                    true,
                ),
            )
            val cleared = s.scriptControls.awaitStateValue(what = "AT_POS cleared after single release") {
                it.takeIf { st -> st == ScriptControlState.NONE }
            }
            assertEquals(ScriptControlState.NONE, cleared)

            s.logout()
            sc.cancel()
        }
    }

    @Test
    fun preservedScriptControlsAfterRegionCrossingCanStillBeReleasedManually() = runBlocking {
        FakeSim("West", 1000, 1001).use { west ->
            FakeSim("East", 1001, 1001).use { east ->
                val sc = scope()
                val s = ViewerSession(noHttp, sc, endpointPolicy = EndpointPolicy.ALLOW_LOCAL, arrivalGraceMs = 0L)
                try {
                    s.connect(login(west))
                    val mask = AgentControl.AT_POS or AgentControl.AT_NEG
                    west.inject(
                        Outgoing(
                            Msg.ScriptControlChange,
                            controlChangeBody(Triple(true, mask, false)),
                            true,
                        ),
                    )
                    val _ = s.scriptControls.awaitStateValue(what = "scriptControls captured") {
                        it.takeIf { st -> st.capturedMask == mask }
                    }

                    // Seamless crossing keeps script controls active.
                    s.enterSimulator(
                        ip = "127.0.0.1",
                        port = east.socket.localPort,
                        seedCapability = "",
                        clearFlight = false,
                        isRegionCrossing = true,
                        startCapabilities = false,
                    )
                    assertEquals(mask, s.scriptControls.value.capturedMask)

                    // Manual escape hatch releases controls on the destination simulator.
                    s.releaseScriptControls()
                    assertEquals(ScriptControlState.NONE, s.scriptControls.value)
                    val _ = east.awaitPacket(Msg.ForceScriptControlRelease)
                } finally {
                    s.logout()
                    sc.cancel()
                }
            }
        }
    }
}
