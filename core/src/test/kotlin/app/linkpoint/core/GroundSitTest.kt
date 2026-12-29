package app.linkpoint.core

import app.linkpoint.core.login.Grid
import app.linkpoint.core.login.LoginClient
import app.linkpoint.core.login.LoginRequest
import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.mock.MockGrid
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.ViewerNotice
import app.linkpoint.core.net.AgentControl
import app.linkpoint.core.net.BasicNetworkMonitor
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.net.ErrorRecoveryManager
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.Incoming
import app.linkpoint.core.net.UrlConnectionHttp
import app.linkpoint.core.scene.AvatarAnimations
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.tools.AoSlot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

/**
 * End-to-end verification of `ViewerSession.sitOnGround()`, animation-backed ground-sit tracking
 * via `AvatarAnimations.SIT_GROUND_IDS`, `AoSlot.GROUND_SIT` activation, `standUp()` latch
 * persistence until ground-sit animations clear, and RLVa `@sit`/`@unsit` enforcement.
 */
class GroundSitTest {

    @Test
    fun groundSitAnimationTrackingStandUpLatchAndRlvaGates() = runBlocking {
        MockGrid().start().use { grid ->
            val http = UrlConnectionHttp(EndpointPolicy.ALLOW_LOCAL)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val login = LoginClient.login(
                    http,
                    LoginRequest(Grid("mock", "Mock", grid.loginUrl), "Mock Resident", "pw", deviceId = "ground-sit-test"),
                )
                val session = createTestViewerSession(http, scope)
                session.connect(login)
                assertEquals(ConnectionState.CONNECTED, session.state.value)

                val selfAgentId = UUID.fromString(login.agentId)
                val avatarObj = session.scene.awaitObject(40L)
                assertEquals(0L, avatarObj.parentId)

                // 1. RLVa @sit=n blocks sitOnGround() without sending SIT_ON_GROUND.
                session.setRlvaEnabled(true)
                val controllerId = UUID.randomUUID()
                session.rlva.processCommand(controllerId, "Restrictor", "@sit=n")
                assertFalse("RLVa @sit=n must block sitOnGround()", session.sitOnGround())
                assertFalse(session.isSeated.value)
                assertFalse(session.isGroundSitting.value)
                assertEquals(0, grid.sitOnGroundCount.get())

                // Clear @sit=n and sit on ground.
                session.rlva.processCommand(controllerId, "Restrictor", "@sit=y")
                assertTrue(session.sitOnGround())
                assertTrue(session.isSeated.value)
                assertTrue(session.isGroundSitting.value)
                assertTrue(session.locomotion.value.isGroundSitting)
                assertEquals(AoSlot.GROUND_SIT, session.locomotion.value.detectSlot())

                // Simulator receives AgentControl.SIT_ON_GROUND and replies with SIT_GROUND animation on unparented avatar.
                grid.awaitCondition(what = "SIT_ON_GROUND received by grid") {
                    it.sitOnGroundCount.get() >= 1 &&
                        it.controlFlagsReceived.any { flags -> (flags and AgentControl.SIT_ON_GROUND) != 0L }
                }
                val _ = session.scene.awaitSceneValue(what = "ground-sit animation in scene") {
                    val anims = it.avatarAppearance(selfAgentId)?.animations.orEmpty()
                    if (AvatarAnimations.isGroundSitting(anims)) true else null
                }

                // Movement tick with unparented avatar must keep seated + ground-sitting + AoSlot.GROUND_SIT.
                session.setMovement(forward = 0, strafe = 0)
                assertEquals(0L, session.scene.get(40L)?.parentId)
                assertTrue("Ground-seated unparented avatar must stay seated", session.isSeated.value)
                assertTrue("Ground-seated avatar must stay ground-sitting", session.isGroundSitting.value)
                assertTrue(session.locomotion.value.isGroundSitting)
                assertEquals(AoSlot.GROUND_SIT, session.locomotion.value.detectSlot())

                // 2. RLVa @unsit=n blocks standUp() and sitOnGround() while seated.
                val notices = session.notices.recordIn(scope)
                session.rlva.processCommand(controllerId, "Restrictor", "@unsit=n")
                assertFalse("RLVa @unsit=n must block sitOnGround() while seated", session.sitOnGround())
                val _ = notices.awaitStateValue(what = "RLVa unsit error notice on sitOnGround()") { list ->
                    list.filterIsInstance<ViewerNotice.Error>().firstOrNull {
                        it.text == "Standing up is restricted by RLVa"
                    }
                }
                assertTrue(session.isSeated.value)
                assertTrue(session.isGroundSitting.value)

                assertFalse("RLVa @unsit=n must block standUp() from ground sit", session.standUp())
                assertTrue(session.isSeated.value)
                assertTrue(session.isGroundSitting.value)
                session.rlva.processCommand(controllerId, "Restrictor", "@unsit=y")

                // 3. Standing up maintains AgentControl.STAND_UP while simulator still holds SIT_GROUND animation.
                grid.holdGroundSitOnStandUp = true
                val standCountBefore = grid.standUpCount.get()
                assertTrue(session.standUp())
                assertFalse(session.isSeated.value)
                assertFalse(session.isGroundSitting.value)
                grid.awaitCondition(what = "repeated STAND_UP while ground-sit animation still active") {
                    it.standUpCount.get() >= standCountBefore + 2
                }

                // Once simulator clears ground-sit animation, avatar stays standing cleanly.
                grid.holdGroundSitOnStandUp = false
                grid.groundSeated = false
                grid.sendAvatarAnimations(emptyList())
                val _ = session.scene.awaitSceneValue(what = "ground-sit animation cleared") {
                    val anims = it.avatarAppearance(selfAgentId)?.animations.orEmpty()
                    if (!AvatarAnimations.isGroundSitting(anims)) true else null
                }
                assertFalse(session.isSeated.value)
                assertFalse(session.isGroundSitting.value)
                assertFalse(session.locomotion.value.isGroundSitting)
                assertEquals(AoSlot.STAND, session.locomotion.value.detectSlot())

                session.logout()
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun unconfirmedSitOnGroundLatchUsesMonotonicClockAndReturnsToIdleInForegroundAndBackground() = runBlocking {
        MockGrid().start().use { grid ->
            val http = UrlConnectionHttp(EndpointPolicy.ALLOW_LOCAL)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val wallClock = java.util.concurrent.atomic.AtomicLong(1_700_000_000_000L)
            val monoClock = java.util.concurrent.atomic.AtomicLong(10_000L)
            try {
                val login = LoginClient.login(
                    http,
                    LoginRequest(Grid("mock", "Mock", grid.loginUrl), "Ground Mono", "pw", deviceId = "ground-mono"),
                )
                val session = createTestViewerSession(
                    http = http,
                    scope = scope,
                    clock = wallClock::get,
                    monotonicClock = monoClock::get,
                    backgroundPauseDelayMs = 100L,
                    foregroundIdleUpdateIntervalMs = 1_000L,
                    backgroundIdleUpdateIntervalMs = 2_000L,
                )
                session.connect(login)
                assertEquals(ConnectionState.CONNECTED, session.state.value)
                val _ = session.scene.awaitObject(40L)
                assertEquals(1_000L, session.agentUpdateDelayMs())

                // Suppress ground-sit confirmation so sitOnGround() remains unconfirmed.
                grid.ignoreSitOnGround = true
                assertTrue(session.sitOnGround())
                assertEquals("Ground-sit latch must keep active 100ms cadence", 100L, session.agentUpdateDelayMs())

                // Wall-clock jump backward must not affect the 600ms monotonic latch window.
                wallClock.addAndGet(-60_000L)
                monoClock.addAndGet(599L)
                assertEquals(100L, session.agentUpdateDelayMs())

                // Advancing monotonic clock to 600ms returns to 1000ms foreground idle cadence.
                monoClock.addAndGet(1L)
                assertEquals(
                    "Foreground idle 1000ms must resume after 600ms monotonic latch expires",
                    1_000L,
                    session.agentUpdateDelayMs(),
                )

                // Enter background paused state (2000ms idle cadence) and verify unconfirmed sitOnGround()
                // returns to 2000ms both on monotonic latch expiry and on pendingSitUntilMs timeout.
                session.setForeground(false)
                monoClock.addAndGet(100L)
                val _ = session.agentPaused.awaitState(what = "session enters background paused state") {
                    it && session.agentUpdateDelayMs() == 2_000L
                }

                assertTrue(session.sitOnGround())
                assertEquals(100L, session.agentUpdateDelayMs())

                // Wall-clock jumps alone must not expire pendingSitUntilMs; advance monotonic clock past
                // SIT_TRANSITION_GRACE_MS so followOwnAvatar() timeout branch clears sitOnGroundLatchUntilMs.
                wallClock.addAndGet(3_500L)
                monoClock.addAndGet(50L)
                assertEquals(100L, session.agentUpdateDelayMs())

                monoClock.addAndGet(3_000L)
                val _ = session.isSeated.awaitState(what = "background idle 2000ms restored after ground-sit timeout") {
                    !it &&
                        !session.isGroundSitting.value &&
                        session.sitOnGroundLatchUntilMs == 0L &&
                        session.agentUpdateDelayMs() == 2_000L
                }
                assertFalse("Avatar reverts to standing after unconfirmed ground-sit timeout", session.isSeated.value)
                assertFalse(session.isGroundSitting.value)
                assertEquals(0L, session.sitOnGroundLatchUntilMs)

                // Also verify monotonic 600ms expiry alone restores 2000ms in background paused mode.
                assertTrue(session.sitOnGround())
                assertEquals(100L, session.agentUpdateDelayMs())
                monoClock.addAndGet(600L)
                assertEquals(2_000L, session.agentUpdateDelayMs())

                session.logout()
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun sitOnGroundReturnsFalseWhenDisconnectedOrReconnecting() = runBlocking {
        val noHttp = FakeHttp { _, _ -> HttpResponse(404, ByteArray(0)) }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val sim = FakeSim("GroundSitReconnectSim")
        val monitor = BasicNetworkMonitor(initialOnline = true)
        val recovery = ErrorRecoveryManager(monitor, scope)
        val session = createTestViewerSession(
            http = noHttp,
            scope = scope,
            silenceTimeoutMs = 250L,
            watchdogIntervalMs = 50L,
            networkMonitor = monitor,
            errorRecoveryManager = recovery,
            reconnectProbeMs = 2_000L,
        )
        try {
            // 1. Disconnected before login: must return false without throwing.
            assertEquals(ConnectionState.DISCONNECTED, session.state.value)
            assertFalse("sitOnGround() must return false when disconnected", session.sitOnGround())
            assertFalse(session.isSeated.value)
            assertFalse(session.isGroundSitting.value)

            // 2. Connect, then drop simulator so session enters RECONNECTING.
            session.connect(
                LoginResult(
                    agentId = sim.agent.toString(),
                    sessionId = UUID.randomUUID().toString(),
                    secureSessionId = "",
                    circuitCode = 101,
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
                ),
            )
            assertEquals(ConnectionState.CONNECTED, session.state.value)
            sim.close()

            val _ = session.state.awaitState(timeoutMs = 5_000L, what = "RECONNECTING state") {
                it == ConnectionState.RECONNECTING
            }
            assertFalse("sitOnGround() must return false when reconnecting", session.sitOnGround())
            assertFalse(session.isSeated.value)
            assertFalse(session.isGroundSitting.value)

            session.logout()
            assertEquals(ConnectionState.DISCONNECTED, session.state.value)
        } finally {
            try {
                sim.close()
            } catch (_: Exception) {
            }
            if (session.state.value != ConnectionState.DISCONNECTED) {
                session.logout()
            }
            scope.cancel()
        }
    }

    @Test
    fun sitOnGroundWhileSeatedOnObjectStandsUpFirstThenGroundSits() = runBlocking {
        MockGrid().start().use { grid ->
            val http = UrlConnectionHttp(EndpointPolicy.ALLOW_LOCAL)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val login = LoginClient.login(
                    http,
                    LoginRequest(Grid("mock", "Mock", grid.loginUrl), "Seated Ground", "pw", deviceId = "seated-ground"),
                )
                val session = createTestViewerSession(http, scope)
                val notices = session.notices.recordIn(scope)
                session.connect(login)
                assertEquals(ConnectionState.CONNECTED, session.state.value)
                val selfAgentId = UUID.fromString(login.agentId)
                val _ = session.scene.awaitObject(40L)

                // Sit on an in-world object first.
                val benchId = UUID(0x1234, 1L)
                assertTrue(session.sitOn(benchId))
                val _ = session.isSeated.awaitState(what = "avatar seated") { it }
                val _ = session.scene.awaitSceneValue(what = "avatar parented to object") { scene ->
                    scene.get(40L)?.takeIf { it.parentId != 0L }
                }
                assertFalse(session.isGroundSitting.value)

                // RLVa @unsit=n must block sitOnGround() while seated on an object without sending STAND_UP or SIT_ON_GROUND.
                session.setRlvaEnabled(true)
                val controllerId = UUID.randomUUID()
                session.rlva.processCommand(controllerId, "Restrictor", "@unsit=n")
                assertFalse("RLVa @unsit=n must block sitOnGround() while seated on object", session.sitOnGround())
                val _ = notices.awaitStateValue(what = "RLVa unsit error notice") { list ->
                    list.filterIsInstance<ViewerNotice.Error>().firstOrNull {
                        it.text == "Standing up is restricted by RLVa"
                    }
                }
                assertEquals(0, grid.standUpCount.get())
                assertEquals(0, grid.sitOnGroundCount.get())
                assertTrue(session.isSeated.value)
                assertFalse(session.isGroundSitting.value)

                // Lift @unsit=n and request ground sit: must send STAND_UP first, unparent, then send SIT_ON_GROUND.
                session.rlva.processCommand(controllerId, "Restrictor", "@unsit=y")
                val flagsBefore = grid.controlFlagsReceived.size
                assertTrue(session.sitOnGround())

                grid.awaitCondition(what = "stand-up and ground-sit sent") {
                    grid.standUpCount.get() >= 1 && grid.sitOnGroundCount.get() >= 1
                }
                val _ = session.isGroundSitting.awaitState(what = "ground sitting confirmed") { it }
                val _ = session.scene.awaitSceneValue(what = "unparented ground-sit animation") { scene ->
                    val me = scene.get(40L)
                    val anims = scene.avatarAppearance(selfAgentId)?.animations.orEmpty()
                    if (me != null && me.parentId == 0L && AvatarAnimations.isGroundSitting(anims)) true else null
                }
                assertTrue(session.isSeated.value)

                val flagsAfter = grid.controlFlagsReceived.drop(flagsBefore)
                val firstStandIdx = flagsAfter.indexOfFirst { (it and AgentControl.STAND_UP) != 0L }
                val firstGroundSitIdx = flagsAfter.indexOfFirst { (it and AgentControl.SIT_ON_GROUND) != 0L }
                assertTrue("Expected STAND_UP flag to be transmitted", firstStandIdx >= 0)
                assertTrue("Expected SIT_ON_GROUND flag to be transmitted", firstGroundSitIdx >= 0)
                assertTrue(
                    "STAND_UP must be transmitted before SIT_ON_GROUND (stand=$firstStandIdx, sit=$firstGroundSitIdx)",
                    firstStandIdx < firstGroundSitIdx,
                )
                assertEquals(AoSlot.GROUND_SIT, session.locomotion.value.detectSlot())

                session.logout()
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun queuedGroundSitAfterStandCancelsOnTimeoutAndManualMovement() = runBlocking {
        MockGrid().start().use { grid ->
            val http = UrlConnectionHttp(EndpointPolicy.ALLOW_LOCAL)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val monoClock = java.util.concurrent.atomic.AtomicLong(20_000L)
            try {
                val login = LoginClient.login(
                    http,
                    LoginRequest(Grid("mock", "Mock", grid.loginUrl), "Ground Cancel", "pw", deviceId = "ground-cancel"),
                )
                val session = createTestViewerSession(
                    http = http,
                    scope = scope,
                    monotonicClock = monoClock::get,
                )
                session.connect(login)
                val _ = session.scene.awaitObject(40L)

                val benchId = UUID(0x1234, 1L)
                assertTrue(session.sitOn(benchId))
                val _ = session.isSeated.awaitState(what = "avatar seated on object") { it }
                val _ = session.scene.awaitSceneValue(what = "avatar parented to bench") { scene ->
                    scene.get(40L)?.takeIf { it.parentId != 0L }
                }

                // 1. If simulator drops STAND_UP past SIT_TRANSITION_GRACE_MS, queued ground-sit is cleared
                // and avatar reverts to seated on the object without later sending a stale SIT_ON_GROUND.
                grid.dropInitialStandUpPackets = Int.MAX_VALUE
                assertTrue(session.sitOnGround())
                assertEquals(0, grid.sitOnGroundCount.get())

                monoClock.addAndGet(3_500L)
                val _ = session.isSeated.awaitState(what = "stand-up timeout restores object-seated state") { it }
                assertFalse(session.isGroundSitting.value)
                assertEquals(1_000L, session.agentUpdateDelayMs())

                grid.dropInitialStandUpPackets = 0
                assertTrue(session.standUp())
                val _ = session.isSeated.awaitState(what = "unseated after explicit standUp") { !it }
                val _ = session.scene.awaitSceneValue(what = "avatar unparented after explicit standUp") { scene ->
                    scene.get(40L)?.takeIf { it.parentId == 0L }
                }
                delay(150)
                assertEquals("Timed-out queued ground-sit must not fire after later stand-up", 0, grid.sitOnGroundCount.get())
                assertFalse(session.isGroundSitting.value)

                // 2. Manual movement while waiting for stand-up cancels queued ground-sit.
                assertTrue(session.sitOn(benchId))
                val _ = session.isSeated.awaitState(what = "avatar re-seated on object") { it }
                val _ = session.scene.awaitSceneValue(what = "avatar re-parented to bench") { scene ->
                    scene.get(40L)?.takeIf { it.parentId != 0L }
                }
                grid.dropInitialStandUpPackets = Int.MAX_VALUE
                assertTrue(session.sitOnGround())
                session.setMovement(forward = 1, strafe = 0)
                session.setMovement(forward = 0, strafe = 0)

                grid.dropInitialStandUpPackets = 0
                assertTrue(session.standUp())
                val _ = session.isSeated.awaitState(what = "unseated after manual-movement cancel") { !it }
                val _ = session.scene.awaitSceneValue(what = "avatar unparented after manual-movement cancel") { scene ->
                    scene.get(40L)?.takeIf { it.parentId == 0L }
                }
                delay(150)
                assertEquals("Manual movement must cancel queued ground-sit", 0, grid.sitOnGroundCount.get())
                assertFalse(session.isGroundSitting.value)

                session.logout()
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun rlvaSitGroundSittpAndForceSitBypassWorkEndToEnd() = runBlocking {
        MockGrid().start().use { grid ->
            val http = UrlConnectionHttp(EndpointPolicy.ALLOW_LOCAL)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val login = LoginClient.login(
                    http,
                    LoginRequest(Grid("mock", "Mock", grid.loginUrl), "RLVa Sit", "pw", deviceId = "rlva-sit"),
                )
                val session = createTestViewerSession(http, scope)
                val notices = session.notices.recordIn(scope)
                session.connect(login)
                assertEquals(ConnectionState.CONNECTED, session.state.value)
                val _ = session.scene.awaitObject(40L)

                session.setRlvaEnabled(true)
                val controllerId = UUID.randomUUID()

                // 1. @sitground=n blocks sitOnGround() and emits an RLVa error notice.
                grid.sendOwnerSay(controllerId, "Restrictor", "@sitground=n")
                val _ = session.rlvaRestrictions.awaitState(what = "sitground active") { !session.rlva.canSitGround() }
                assertFalse("RLVa @sitground=n must block sitOnGround()", session.sitOnGround())
                val _ = notices.awaitStateValue(what = "RLVa sitground error notice") { list ->
                    list.filterIsInstance<ViewerNotice.Error>().firstOrNull {
                        it.text == "Ground sitting is restricted by RLVa"
                    }
                }
                assertEquals(0, grid.sitOnGroundCount.get())
                assertFalse(session.isGroundSitting.value)

                // 2. @sittp=n (1.5 m default) blocks sitting on a distant object (> 1.5 m) and allows within range.
                val farSeatId = UUID(0x5555, 1L)
                val nearSeatId = UUID(0x5555, 2L)
                val avatarPos = session.scene.get(40L)?.position ?: Vec3(128f, 128f, 25f)
                session.scene.putForTest(
                    app.linkpoint.core.scene.SimObject(
                        localId = 9001L,
                        fullId = farSeatId,
                        position = Vec3(avatarPos.x + 5.0f, avatarPos.y, avatarPos.z),
                    ),
                )
                session.scene.putForTest(
                    app.linkpoint.core.scene.SimObject(
                        localId = 9002L,
                        fullId = nearSeatId,
                        position = Vec3(avatarPos.x + 1.0f, avatarPos.y, avatarPos.z),
                    ),
                )
                grid.sendOwnerSay(controllerId, "Restrictor", "@sittp=n")
                val _ = session.rlvaRestrictions.awaitState(what = "sittp active") {
                    session.rlva.maxSitDistanceMeters() != null
                }
                assertFalse("RLVa @sittp must block distant sitOn()", session.sitOn(farSeatId))
                val _ = notices.awaitStateValue(what = "RLVa sittp error notice") { list ->
                    list.filterIsInstance<ViewerNotice.Error>().firstOrNull {
                        it.text == "Object is too far to sit (RLVa limit: 1.5 m)"
                    }
                }
                assertFalse(session.isSeated.value)

                // Within 1.5 m is allowed.
                assertTrue("RLVa @sittp must allow sitOn() within limit", session.sitOn(nearSeatId))
                val _ = session.isSeated.awaitState(what = "seated on near object") { it }
                assertTrue(session.standUp())
                val _ = session.isSeated.awaitState(what = "stood up from near object") { !it }

                // 3. @sit:<uuid>=force bypasses both @sit=n and @sittp even for the distant object.
                grid.sendOwnerSay(controllerId, "Restrictor", "@sit=n,sit:$farSeatId=force")
                val _ = session.isSeated.awaitState(what = "force-seated on distant object") { it }
                assertFalse(session.rlva.canSit())

                session.logout()
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun groundSitToObjectSitPreservesSitCameraAcrossDelayedParentingAndCleansUpOnTimeout() = runBlocking {
        MockGrid().start().use { grid ->
            val http = UrlConnectionHttp(EndpointPolicy.ALLOW_LOCAL)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val monoClock = java.util.concurrent.atomic.AtomicLong(50_000L)
            try {
                val login = LoginClient.login(
                    http,
                    LoginRequest(Grid("mock", "Mock", grid.loginUrl), "Ground To Obj", "pw", deviceId = "ground-to-obj"),
                )
                val session = createTestViewerSession(
                    http = http,
                    scope = scope,
                    monotonicClock = monoClock::get,
                )
                session.connect(login)
                val selfAgentId = UUID.fromString(login.agentId)
                val _ = session.scene.awaitObject(40L)

                // 1. Sit on ground first and wait for simulator ground-sit animation.
                assertTrue(session.sitOnGround())
                val _ = session.scene.awaitSceneValue(what = "ground-sit animation active") { scene ->
                    val anims = scene.avatarAppearance(selfAgentId)?.animations.orEmpty()
                    if (AvatarAnimations.isGroundSitting(anims)) true else null
                }
                assertTrue(session.isSeated.value)
                assertTrue(session.isGroundSitting.value)

                // 2. Sit on an object while simulator delays parenting after AgentSit.
                val benchId = UUID(0x1234, 1L)
                val eyeOffset = Vec3(-2.5f, 0.2f, 1.4f)
                val atOffset = Vec3(0.0f, 0.0f, 0.7f)
                grid.deferAgentSitParenting = true
                grid.sitResponseProvider = { id, _ ->
                    Incoming.AvatarSitResponse(
                        targetId = id,
                        autoPilot = false,
                        sitPosition = Vec3(0f, 0f, 0.55f),
                        sitRotation = Quat.IDENTITY,
                        cameraEyeOffset = eyeOffset,
                        cameraAtOffset = atOffset,
                        forceMouselook = true,
                    )
                }

                assertTrue(session.sitOn(benchId))
                grid.awaitCondition(what = "AgentSit sent for ground-to-object sit") { it.agentSitCount.get() == 1 }
                val _ = session.sitCamera.awaitState(what = "sitCamera populated by confirmSit") { it != null }

                // Even while the avatar is still unparented with an active ground-sit animation,
                // followOwnAvatar() must not match PendingSitTarget.OBJECT or wipe _sitCamera.
                assertEquals(0L, session.scene.get(40L)?.parentId)
                session.followOwnAvatar()
                val retainedCam = session.sitCamera.value
                assertNotNull("sitCamera must survive ground-sit animation while awaiting parenting", retainedCam)
                assertEquals(eyeOffset, retainedCam!!.cameraEyeOffset)
                assertEquals(atOffset, retainedCam.cameraAtOffset)
                assertTrue(retainedCam.forceMouselook)
                assertTrue(session.isSeated.value)
                assertFalse("isGroundSitting must not revert to true while awaiting object parenting", session.isGroundSitting.value)

                // Once the simulator parents the avatar, PendingSitTarget.OBJECT completes cleanly.
                grid.sendAvatarParentUpdate(1L)
                grid.groundSeated = false
                grid.sendAvatarAnimations(emptyList())
                val _ = session.scene.awaitSceneValue(what = "avatar parented to bench") { scene ->
                    scene.get(40L)?.takeIf { it.parentId == 1L }
                }
                session.followOwnAvatar()
                assertTrue(session.isSeated.value)
                assertFalse(session.isGroundSitting.value)
                val finalCam = session.sitCamera.value
                assertNotNull("sitCamera must remain intact after parenting arrives", finalCam)
                assertEquals(eyeOffset, finalCam!!.cameraEyeOffset)
                assertEquals(atOffset, finalCam.cameraAtOffset)
                assertTrue(finalCam.forceMouselook)

                // 3. Stand up, ground-sit again, then request object sit whose parenting NEVER arrives.
                assertTrue(session.standUp())
                val _ = session.isSeated.awaitState(what = "standing before timeout test") { !it }
                val _ = session.scene.awaitSceneValue(what = "unparented before timeout test") { scene ->
                    scene.get(40L)?.takeIf { it.parentId == 0L }
                }

                assertTrue(session.sitOnGround())
                val _ = session.scene.awaitSceneValue(what = "second ground-sit animation active") { scene ->
                    val anims = scene.avatarAppearance(selfAgentId)?.animations.orEmpty()
                    if (AvatarAnimations.isGroundSitting(anims)) true else null
                }
                assertTrue(session.isGroundSitting.value)

                assertTrue(session.sitOn(benchId))
                grid.awaitCondition(what = "second AgentSit sent") { it.agentSitCount.get() == 2 }
                val _ = session.sitCamera.awaitState(what = "sitCamera set for second sit") { it != null }
                assertFalse(session.isGroundSitting.value)

                // Before pendingSitUntilMs expires, sitCamera stays intact.
                monoClock.addAndGet(1_000L)
                session.followOwnAvatar()
                assertNotNull(session.sitCamera.value)
                assertFalse(session.isGroundSitting.value)

                // After pendingSitUntilMs expires without parenting, timeout wipes sitCamera and
                // reconciles isGroundSitting back to simulator's ground-sit state.
                monoClock.addAndGet(3_500L)
                session.followOwnAvatar()
                assertNull("Timeout without parenting must clear sitCamera", session.sitCamera.value)
                assertTrue("Avatar remains seated on ground per simulator state", session.isSeated.value)
                assertTrue("Timeout without parenting must reconcile isGroundSitting back to true", session.isGroundSitting.value)

                session.logout()
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun passiveCameraHeadingUpdatesPreserveQueuedGroundSitAfterStandWhileExplicitTurnCancelsIt() = runBlocking {
        MockGrid().start().use { grid ->
            val http = UrlConnectionHttp(EndpointPolicy.ALLOW_LOCAL)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val login = LoginClient.login(
                    http,
                    LoginRequest(Grid("mock", "Mock", grid.loginUrl), "Ground Cam Drag", "pw", deviceId = "ground-cam-drag"),
                )
                val session = createTestViewerSession(http, scope)
                session.connect(login)
                val _ = session.scene.awaitObject(40L)

                val benchId = UUID(0x1234, 1L)
                assertTrue(session.sitOn(benchId))
                val _ = session.isSeated.awaitState(what = "avatar seated on bench") { it }
                val _ = session.scene.awaitSceneValue(what = "avatar parented to bench") { scene ->
                    scene.get(40L)?.takeIf { it.parentId != 0L }
                }

                // Queue ground sit after standing up while STAND_UP is delayed.
                grid.dropInitialStandUpPackets = Int.MAX_VALUE
                assertTrue(session.sitOnGround())
                assertEquals(0, grid.sitOnGroundCount.get())

                // Passive camera heading updates in Follow and Mouselook must keep pendingGroundSitAfterStand intact.
                session.setMovement(
                    forward = 0,
                    strafe = 0,
                    yaw = 0.7f,
                    turn = 0,
                    mouselook = false,
                    cameraHeadingOnly = true,
                )
                session.setMovement(
                    forward = 0,
                    strafe = 0,
                    yaw = -0.5f,
                    turn = 0,
                    mouselook = true,
                    cameraHeadingOnly = true,
                )

                // Allow stand-up to complete; queued ground sit must fire.
                grid.dropInitialStandUpPackets = 0
                grid.awaitCondition(what = "queued SIT_ON_GROUND sent after passive camera drags") {
                    it.sitOnGroundCount.get() >= 1
                }
                val _ = session.isGroundSitting.awaitState(what = "avatar ground-sitting after passive camera drags") { it }

                // Repeat with explicit turn != 0: must cancel pendingGroundSitAfterStand.
                assertTrue(session.sitOn(benchId))
                val _ = session.scene.awaitSceneValue(what = "avatar re-parented to bench") { scene ->
                    scene.get(40L)?.takeIf { it.parentId != 0L }
                }
                val groundSitCountBefore = grid.sitOnGroundCount.get()
                grid.dropInitialStandUpPackets = Int.MAX_VALUE
                assertTrue(session.sitOnGround())
                session.setMovement(forward = 0, strafe = 0, yaw = 0.4f, turn = 1, cameraHeadingOnly = false)
                session.setMovement(forward = 0, strafe = 0, yaw = 0.4f, turn = 0, cameraHeadingOnly = false)

                grid.dropInitialStandUpPackets = 0
                assertTrue(session.standUp())
                val _ = session.scene.awaitSceneValue(what = "avatar unparented after explicit turn cancel") { scene ->
                    scene.get(40L)?.takeIf { it.parentId == 0L }
                }
                delay(150)
                assertEquals("Explicit turn must cancel queued ground-sit", groundSitCountBefore, grid.sitOnGroundCount.get())
                assertFalse(session.isGroundSitting.value)

                session.logout()
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun deferredGroundSitAfterStandHonorsSitGroundRestrictionAppliedMidTransition() = runBlocking {
        MockGrid().start().use { grid ->
            val http = UrlConnectionHttp(EndpointPolicy.ALLOW_LOCAL)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val login = LoginClient.login(
                    http,
                    LoginRequest(Grid("mock", "Mock", grid.loginUrl), "Deferred SitGround", "pw", deviceId = "deferred-sitground"),
                )
                val session = createTestViewerSession(http, scope)
                session.connect(login)
                val _ = session.scene.awaitObject(40L)

                val benchId = UUID(0x1234, 1L)
                assertTrue(session.sitOn(benchId))
                val _ = session.isSeated.awaitState(what = "avatar seated on bench") { it }
                val _ = session.scene.awaitSceneValue(what = "avatar parented to bench") { scene ->
                    scene.get(40L)?.takeIf { it.parentId != 0L }
                }

                // Queue deferred ground-sit while STAND_UP is delayed.
                grid.dropInitialStandUpPackets = Int.MAX_VALUE
                assertTrue(session.sitOnGround())
                assertEquals(0, grid.sitOnGroundCount.get())

                // Apply @sitground=n before the simulator finishes unparenting the avatar.
                session.setRlvaEnabled(true)
                val controllerId = UUID.randomUUID()
                grid.sendOwnerSay(controllerId, "Restrictor", "@sitground=n")
                val _ = session.rlvaRestrictions.awaitState(what = "sitground restriction active") {
                    !session.rlva.canSitGround()
                }

                // Allow stand-up to complete; deferred ground-sit must be skipped.
                grid.dropInitialStandUpPackets = 0
                val _ = session.scene.awaitSceneValue(what = "avatar unparented after stand") { scene ->
                    scene.get(40L)?.takeIf { it.parentId == 0L }
                }
                session.followOwnAvatar()
                delay(150)
                assertEquals("Deferred ground-sit must honor @sitground=n", 0, grid.sitOnGroundCount.get())
                assertFalse(session.isGroundSitting.value)
                assertFalse(session.isSeated.value)
                assertEquals(0L, session.sitOnGroundLatchUntilMs)

                session.logout()
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun sitOnBlockedByRlvaUnsitWhenParentedBeforeIsSeatedReconciles() = runBlocking {
        MockGrid().start().use { grid ->
            val http = UrlConnectionHttp(EndpointPolicy.ALLOW_LOCAL)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val login = LoginClient.login(
                    http,
                    LoginRequest(Grid("mock", "Mock", grid.loginUrl), "Parented Unsit", "pw", deviceId = "parented-unsit"),
                )
                val session = createTestViewerSession(http, scope)
                val notices = session.notices.recordIn(scope)
                session.connect(login)
                val selfAgentId = UUID.fromString(login.agentId)
                val avatarObj = session.scene.awaitObject(40L)

                session.setRlvaEnabled(true)
                val controllerId = UUID.randomUUID()
                grid.sendOwnerSay(controllerId, "Restrictor", "@unsit=n")
                val _ = session.rlvaRestrictions.awaitState(what = "unsit restriction active") {
                    !session.rlva.canUnsit()
                }

                // Parent the self avatar in the scene directly without calling followOwnAvatar(),
                // simulating the window before _isSeated reconciles.
                val currentSeatId = UUID(0x9001, 1L)
                val otherSeatId = UUID(0x9002, 2L)
                session.scene.putForTest(
                    app.linkpoint.core.scene.SimObject(
                        localId = 9101L,
                        fullId = currentSeatId,
                        position = Vec3(128f, 128f, 25f),
                    ),
                )
                session.scene.putForTest(
                    avatarObj.copy(parentId = 9101L),
                )
                assertFalse("Precondition: _isSeated has not reconciled yet", session.isSeated.value)
                assertEquals(9101L, session.scene.findByFullId(selfAgentId)?.parentId)

                assertFalse("RLVa @unsit=n must block sitOn() while avatar is parented", session.sitOn(otherSeatId))
                val _ = notices.awaitStateValue(what = "RLVa unsit error notice on sitOn()") { list ->
                    list.filterIsInstance<ViewerNotice.Error>().firstOrNull {
                        it.text == "Standing up is restricted by RLVa"
                    }
                }
                assertEquals(0, grid.agentSitCount.get())

                session.logout()
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun sitOnGroundClearsDirectionalMovementAndSprintFlagsWhilePreservingMouselook() = runBlocking {
        MockGrid().start().use { grid ->
            val http = UrlConnectionHttp(EndpointPolicy.ALLOW_LOCAL)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val login = LoginClient.login(
                    http,
                    LoginRequest(Grid("mock", "Mock", grid.loginUrl), "Ground Move Clear", "pw", deviceId = "ground-move-clear"),
                )
                val session = createTestViewerSession(http, scope)
                session.connect(login)
                assertEquals(ConnectionState.CONNECTED, session.state.value)
                val _ = session.scene.awaitObject(40L)

                val directionalAndSprintMask =
                    AgentControl.AT_POS or
                        AgentControl.AT_NEG or
                        AgentControl.LEFT_POS or
                        AgentControl.LEFT_NEG or
                        AgentControl.UP_POS or
                        AgentControl.UP_NEG or
                        AgentControl.TURN_LEFT or
                        AgentControl.TURN_RIGHT or
                        AgentControl.YAW_POS or
                        AgentControl.YAW_NEG or
                        AgentControl.FAST_AT or
                        AgentControl.FAST_LEFT or
                        AgentControl.FAST_UP

                // Engage directional movement, turning, transient sprint, and mouselook before ground sitting.
                session.setMovement(
                    forward = 1,
                    strafe = 1,
                    up = 0,
                    turn = 1,
                    fly = false,
                    fast = true,
                    mouselook = true,
                )
                assertEquals(1, session.locomotion.value.forward)
                assertEquals(1, session.locomotion.value.strafe)
                assertEquals(1, session.locomotion.value.turn)
                assertTrue(session.locomotion.value.isRunning)

                grid.controlFlagsReceived.clear()
                assertTrue(session.sitOnGround())

                val loco = session.locomotion.value
                assertTrue(session.isSeated.value)
                assertTrue(session.isGroundSitting.value)
                assertEquals(0, loco.forward)
                assertEquals(0, loco.strafe)
                assertEquals(0, loco.up)
                assertEquals(0, loco.turn)
                assertFalse("Ground sit must clear locomotion isRunning", loco.isRunning)

                grid.awaitCondition(what = "SIT_ON_GROUND AgentUpdate with cleared directional/sprint bits and preserved MOUSELOOK") {
                    it.controlFlagsReceived.any { flags ->
                        (flags and AgentControl.SIT_ON_GROUND) != 0L &&
                            (flags and AgentControl.MOUSELOOK) != 0L &&
                            (flags and directionalAndSprintMask) == 0L
                    }
                }

                session.logout()
            } finally {
                scope.cancel()
            }
        }
    }
}
