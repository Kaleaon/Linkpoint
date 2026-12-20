package app.linkpoint.viewer.ui

import app.linkpoint.core.ViewerSession
import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.mock.ObjectPackets
import app.linkpoint.core.mock.ObjectSpec
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Outgoing
import app.linkpoint.core.net.PacketCodec
import app.linkpoint.core.net.PacketFlags
import app.linkpoint.core.net.Received
import app.linkpoint.core.net.WireWriter
import app.linkpoint.core.scene.CameraRig
import app.linkpoint.core.scene.ClickAction
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.PickHit
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.Vec3
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class WorldQuickTouchSitTest {

    private fun pickHit(
        obj: SimObject,
        distance: Float = 2.0f,
        worldPoint: Vec3 = obj.position,
        fullId: UUID? = obj.fullId,
        faceIndex: Int = 0,
    ): PickHit = PickHit(
        obj = obj,
        distance = distance,
        worldPoint = worldPoint,
        localPoint = Vec3.ZERO,
        faceIndex = faceIndex,
        uv = Vec3(0.5f, 0.5f, 0f),
        isAvatar = false,
        fullId = fullId,
    )

    private fun sceneWith(vararg specs: ObjectSpec): SceneStore {
        val scene = SceneStore()
        for (spec in specs) {
            assertTrue(scene.process(Received(Msg.ObjectUpdateCompressed, ObjectPackets.compressed(spec))).isEmpty())
        }
        return scene
    }

    @Test
    fun clickActionSitDispatchesSitAndSkipsRlvaTouchDistanceLimit() {
        val chairId = UUID(0x100, 1L)
        val scene = sceneWith(
            ObjectSpec(
                localId = 10L,
                fullId = chairId,
                clickAction = ClickAction.SIT,
                position = Vec3(10f, 20f, 30f),
            ),
        )
        val chair = scene.get(10L)!!
        val hit = pickHit(
            obj = chair,
            distance = 12.0f,
            worldPoint = Vec3(10.25f, 20.5f, 30.1f),
        )

        var satTarget: UUID? = null
        var satOffset: Vec3? = null
        var touchCalled = false

        val outcome = dispatchQuickTouch(
            hit = hit,
            liveObj = chair,
            scene = scene,
            label = "Lounge Chair",
            rlvaEnabled = true,
            evaluateTouchReach = { ViewerSession.RlvaTouchReach(allowed = false, maxDistanceMeters = 1.5f) },
            canSit = true,
            isSeated = false,
            canUnsit = true,
            onSit = { id, offset ->
                satTarget = id
                satOffset = offset
                true
            },
            onTouch = {
                touchCalled = true
                true
            },
        )

        assertEquals(chairId, satTarget)
        val offset = requireNotNull(satOffset)
        assertEquals(0.25f, offset.x, 1e-4f)
        assertEquals(0.5f, offset.y, 1e-4f)
        assertEquals(0.1f, offset.z, 1e-4f)
        assertFalse(touchCalled)
        assertTrue(outcome.performHaptic)
        assertEquals(
            UiText.StringResource(app.linkpoint.viewer.R.string.world_screen_banner_sitting_on, "Lounge Chair"),
            outcome.bannerMessage,
        )
    }

    @Test
    fun childPrimWithTouchInheritsParentClickActionSit() {
        val rootId = UUID(0x200, 1L)
        val cushionId = UUID(0x200, 2L)
        val scene = sceneWith(
            ObjectSpec(
                localId = 20L,
                fullId = rootId,
                clickAction = ClickAction.SIT,
                position = Vec3(5f, 5f, 5f),
            ),
            ObjectSpec(
                localId = 21L,
                fullId = cushionId,
                parent = 20L,
                clickAction = ClickAction.TOUCH,
                position = Vec3(0f, 0f, 0.5f),
            ),
        )
        val cushion = scene.get(21L)!!
        assertEquals(ClickAction.SIT, resolveEffectiveClickAction(cushion, scene))

        val hit = pickHit(obj = cushion, worldPoint = Vec3(5f, 5f, 5.5f))
        var satTarget: UUID? = null
        var touchCalled = false

        val outcome = dispatchQuickTouch(
            hit = hit,
            liveObj = cushion,
            scene = scene,
            label = "Sofa Cushion",
            rlvaEnabled = false,
            canSit = true,
            isSeated = false,
            canUnsit = true,
            onSit = { id, _ ->
                satTarget = id
                true
            },
            onTouch = {
                touchCalled = true
                true
            },
        )

        assertEquals(cushionId, satTarget)
        assertFalse(touchCalled)
        assertEquals(
            UiText.StringResource(app.linkpoint.viewer.R.string.world_screen_banner_sitting_on, "Sofa Cushion"),
            outcome.bannerMessage,
        )
    }

    @Test
    fun childPrimExplicitNonTouchOverridesParentClickAction() {
        val scene = sceneWith(
            ObjectSpec(
                localId = 30L,
                fullId = UUID(0x300, 1L),
                clickAction = ClickAction.SIT,
                position = Vec3.ZERO,
            ),
            ObjectSpec(
                localId = 31L,
                fullId = UUID(0x300, 2L),
                parent = 30L,
                clickAction = ClickAction.PAY,
                position = Vec3(0f, 0f, 1f),
            ),
        )
        val child = scene.get(31L)!!
        assertEquals(ClickAction.PAY, resolveEffectiveClickAction(child, scene))
    }

    @Test
    fun rlvaSitBlockAndSeatedUnsitBlockShowDistinctBannerMessages() {
        val seatId = UUID(0x400, 1L)
        val seat = SimObject(localId = 40L, fullId = seatId, clickAction = ClickAction.SIT)
        val scene = SceneStore()
        val hit = pickHit(obj = seat)

        val sitBlocked = dispatchQuickTouch(
            hit = hit,
            liveObj = seat,
            scene = scene,
            label = "Bench",
            rlvaEnabled = true,
            canSit = false,
            isSeated = false,
            canUnsit = true,
            onSit = { _, _ -> false },
            onTouch = { error("touchObject must not be called when sitTargetId is non-null") },
        )

        val unsitBlocked = dispatchQuickTouch(
            hit = hit,
            liveObj = seat,
            scene = scene,
            label = "Bench",
            rlvaEnabled = true,
            canSit = true,
            isSeated = true,
            canUnsit = false,
            onSit = { _, _ -> false },
            onTouch = { error("touchObject must not be called when sitTargetId is non-null") },
        )

        assertEquals(
            UiText.StringResource(app.linkpoint.viewer.R.string.world_action_sit_blocked_rlva),
            sitBlocked.bannerMessage,
        )
        assertFalse("RLVa sit block must suppress confirmation haptic", sitBlocked.performHaptic)
        assertEquals(
            UiText.StringResource(app.linkpoint.viewer.R.string.world_action_stand_blocked_rlva),
            unsitBlocked.bannerMessage,
        )
        assertFalse("RLVa unsit block must suppress confirmation haptic", unsitBlocked.performHaptic)
        assertNotEquals(sitBlocked.bannerMessage, unsitBlocked.bannerMessage)
    }

    @Test
    fun clickActionSitWhenOfflineReturnsDisconnectedBannerWithoutHaptic() {
        val seatId = UUID(0x401, 1L)
        val seat = SimObject(localId = 41L, fullId = seatId, clickAction = ClickAction.SIT)
        val hit = pickHit(obj = seat)
        val disconnectedMsg = "Reconnecting — action unavailable"
        var disconnectedBanner: String? = null

        val outcome = dispatchQuickTouch(
            hit = hit,
            liveObj = seat,
            scene = SceneStore(),
            label = "Park Bench",
            rlvaEnabled = true,
            canSit = true,
            isSeated = false,
            canUnsit = true,
            onSit = { _, _ ->
                disconnectedBanner = disconnectedMsg
                false
            },
            onTouch = { error("touchObject must not be called when sitTargetId is non-null") },
            disconnectedBannerProvider = { disconnectedBanner },
        )

        assertEquals(UiText.DynamicString(disconnectedMsg), outcome.bannerMessage)
        assertFalse("Offline sit attempt must not trigger confirmation haptic", outcome.performHaptic)
    }

    @Test
    fun clickActionSitFailureSuppressesConfirmationHaptic() {
        val seatId = UUID(0x402, 1L)
        val seat = SimObject(localId = 42L, fullId = seatId, clickAction = ClickAction.SIT)
        val hit = pickHit(obj = seat)

        val outcome = dispatchQuickTouch(
            hit = hit,
            liveObj = seat,
            scene = SceneStore(),
            label = "Stool",
            rlvaEnabled = false,
            canSit = true,
            isSeated = false,
            canUnsit = true,
            onSit = { _, _ -> false },
            onTouch = { error("touchObject must not be called when sitTargetId is non-null") },
        )

        assertEquals(
            UiText.StringResource(app.linkpoint.viewer.R.string.world_screen_banner_unable_to_sit_on, "Stool"),
            outcome.bannerMessage,
        )
        assertFalse("Failed sit attempt must suppress confirmation haptic", outcome.performHaptic)
    }

    @Test
    fun sitWithoutTargetUuidFallsBackToTouchObject() {
        val noUuidSeat = SimObject(localId = 50L, fullId = null, clickAction = ClickAction.SIT)
        val scene = SceneStore()
        val hit = pickHit(obj = noUuidSeat, fullId = null, faceIndex = 2)

        var sitCalled = false
        var touchCalled = false
        val outcome = dispatchQuickTouch(
            hit = hit,
            liveObj = noUuidSeat,
            scene = scene,
            label = "Object #50",
            rlvaEnabled = false,
            canSit = true,
            isSeated = false,
            canUnsit = true,
            onSit = { _, _ ->
                sitCalled = true
                true
            },
            onTouch = {
                touchCalled = true
                true
            },
        )

        assertFalse(sitCalled)
        assertTrue(touchCalled)
        assertEquals(
            UiText.StringResource(app.linkpoint.viewer.R.string.world_screen_banner_touched_face, "Object #50", 2),
            outcome.bannerMessage,
        )
    }

    @Test
    fun rlvaReachBlockedNoticesKeepUnknownDistanceDistinctFromZero() {
        val touchKnown = rlvaTouchBlockedNotice(1.5f)
        assertEquals(app.linkpoint.viewer.R.string.world_action_sheet_touch_blocked_rlva_max, touchKnown.resId)
        assertEquals(1.5f, touchKnown.maxDistanceMeters ?: -1f, 1e-3f)
        // A genuinely known zero limit is still shown as zero.
        assertEquals(0f, rlvaTouchBlockedNotice(0f).maxDistanceMeters ?: -1f, 1e-3f)
        val sitKnown = rlvaSitBlockedNotice(2.5f)
        assertEquals(app.linkpoint.viewer.R.string.world_action_sheet_sit_blocked_rlva_max, sitKnown.resId)
        assertEquals(2.5f, sitKnown.maxDistanceMeters ?: -1f, 1e-3f)
        // Unknown / unusable limits never render as a fabricated 0 m.
        for (unknown in listOf<Float?>(null, Float.NaN, Float.POSITIVE_INFINITY, -1f)) {
            val touch = rlvaTouchBlockedNotice(unknown)
            assertEquals(
                app.linkpoint.viewer.R.string.world_shared_media_error_touch_rlva_unknown_distance,
                touch.resId,
            )
            assertNull(touch.maxDistanceMeters)
            val sit = rlvaSitBlockedNotice(unknown)
            assertEquals(app.linkpoint.viewer.R.string.world_action_sit_blocked_rlva, sit.resId)
            assertNull(sit.maxDistanceMeters)
        }
    }

    @Test
    fun touchActionStillEnforcesRlvaMaxTouchDistance() {
        val button = SimObject(localId = 60L, fullId = UUID(0x600, 1L), clickAction = ClickAction.TOUCH)
        val scene = SceneStore()
        val hit = pickHit(obj = button, distance = 5.0f)

        var touchCalled = false
        val outcome = dispatchQuickTouch(
            hit = hit,
            liveObj = button,
            scene = scene,
            label = "Button",
            rlvaEnabled = true,
            evaluateTouchReach = { ViewerSession.RlvaTouchReach(allowed = false, maxDistanceMeters = 1.5f) },
            canSit = true,
            isSeated = false,
            canUnsit = true,
            onSit = { _, _ -> error("sitOn must not be called for ClickAction.TOUCH") },
            onTouch = {
                touchCalled = true
                true
            },
        )

        assertFalse(touchCalled)
        assertFalse(outcome.performHaptic)
        assertEquals(
            app.linkpoint.viewer.R.string.world_screen_banner_touch_blocked_rlva,
            (outcome.bannerMessage as? UiText.StringResource)?.resId,
        )
    }

    @Test
    fun touchRlvaReachGuardPreservesZeroAndFallsBackForUnknownOrInvalidLimits() {
        val button = SimObject(localId = 61L, fullId = UUID(0x601, 1L), clickAction = ClickAction.TOUCH)
        val scene = SceneStore()
        val hit = pickHit(obj = button, distance = 3.0f)

        var touchCalled = false
        val zeroLimitOutcome = dispatchQuickTouch(
            hit = hit,
            liveObj = button,
            scene = scene,
            label = "Button",
            rlvaEnabled = true,
            evaluateTouchReach = { ViewerSession.RlvaTouchReach(allowed = false, maxDistanceMeters = 0f) },
            canSit = true,
            isSeated = false,
            canUnsit = true,
            onSit = { _, _ -> error("sitOn must not be called for ClickAction.TOUCH") },
            onTouch = {
                touchCalled = true
                true
            },
        )
        assertFalse(touchCalled)
        assertFalse(zeroLimitOutcome.performHaptic)
        assertEquals(
            UiText.StringResource(app.linkpoint.viewer.R.string.world_screen_banner_touch_blocked_rlva, 0f),
            zeroLimitOutcome.bannerMessage,
        )

        for (invalidLimit in listOf<Float?>(null, Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, -1f)) {
            val outcome = dispatchQuickTouch(
                hit = hit,
                liveObj = button,
                scene = scene,
                label = "Button",
                rlvaEnabled = true,
                evaluateTouchReach = { ViewerSession.RlvaTouchReach(allowed = false, maxDistanceMeters = invalidLimit) },
                canSit = true,
                isSeated = false,
                canUnsit = true,
                onSit = { _, _ -> error("sitOn must not be called for ClickAction.TOUCH") },
                onTouch = {
                    touchCalled = true
                    true
                },
            )
            assertFalse("onTouch must not be called for invalidLimit=$invalidLimit", touchCalled)
            assertFalse("performHaptic must be false for invalidLimit=$invalidLimit", outcome.performHaptic)
            assertEquals(
                UiText.StringResource(app.linkpoint.viewer.R.string.world_screen_banner_touch_blocked_rlva_simple),
                outcome.bannerMessage,
            )
        }
    }

    @Test
    fun failedQuickTouchSuppressesHapticAndSeparatesRlvaFromNonRlvaFailure() {
        val door = SimObject(localId = 62L, fullId = UUID(0x602, 1L), clickAction = ClickAction.TOUCH)
        val scene = SceneStore()
        val hit = pickHit(obj = door)

        val nonRlvaOutcome = dispatchQuickTouch(
            hit = hit,
            liveObj = door,
            scene = scene,
            label = "Front Door",
            rlvaEnabled = false,
            canSit = true,
            isSeated = false,
            canUnsit = true,
            onSit = { _, _ -> error("sitOn must not be called") },
            onTouch = { false },
        )
        assertFalse("Failed non-RLVa touch must suppress confirmation haptic", nonRlvaOutcome.performHaptic)
        assertEquals(
            UiText.StringResource(app.linkpoint.viewer.R.string.world_screen_banner_unable_to_touch, "Front Door"),
            nonRlvaOutcome.bannerMessage,
        )

        val rlvaOutcome = dispatchQuickTouch(
            hit = hit,
            liveObj = door,
            scene = scene,
            label = "Front Door",
            rlvaEnabled = true,
            canSit = true,
            isSeated = false,
            canUnsit = true,
            onSit = { _, _ -> error("sitOn must not be called") },
            onTouch = { false },
        )
        assertFalse("Failed RLVa touch must suppress confirmation haptic", rlvaOutcome.performHaptic)
        assertEquals(
            UiText.StringResource(app.linkpoint.viewer.R.string.world_screen_banner_touch_blocked_rlva_simple),
            rlvaOutcome.bannerMessage,
        )
    }

    @Test
    fun clickActionSitReportsRlvaSitDistanceBlocksWithFiniteAndUnknownLimits() {
        val chairId = UUID(0x603, 1L)
        val chair = SimObject(localId = 63L, fullId = chairId, clickAction = ClickAction.SIT)
        val scene = SceneStore()
        val hit = pickHit(obj = chair)

        for (finiteLimit in listOf(1.5f, 0f)) {
            var queriedTarget: UUID? = null
            val outcome = dispatchQuickTouch(
                hit = hit,
                liveObj = chair,
                scene = scene,
                label = "Armchair",
                rlvaEnabled = true,
                evaluateSitReach = { targetId ->
                    queriedTarget = targetId
                    ViewerSession.RlvaSitReach(
                        allowed = false,
                        blockedByDistance = true,
                        maxDistanceMeters = finiteLimit,
                    )
                },
                canSit = true,
                isSeated = false,
                canUnsit = true,
                onSit = { _, _ -> false },
                onTouch = { error("touchObject must not be called when sitTargetId is non-null") },
            )
            assertEquals(chairId, queriedTarget)
            assertFalse(outcome.performHaptic)
            assertEquals(
                UiText.StringResource(app.linkpoint.viewer.R.string.world_action_sit_blocked_rlva_max, finiteLimit),
                outcome.bannerMessage,
            )
        }

        for (unknownLimit in listOf<Float?>(null, Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, -1f)) {
            val outcome = dispatchQuickTouch(
                hit = hit,
                liveObj = chair,
                scene = scene,
                label = "Armchair",
                rlvaEnabled = true,
                evaluateSitReach = {
                    ViewerSession.RlvaSitReach(
                        allowed = false,
                        blockedByDistance = true,
                        maxDistanceMeters = unknownLimit,
                    )
                },
                canSit = true,
                isSeated = false,
                canUnsit = true,
                onSit = { _, _ -> false },
                onTouch = { error("touchObject must not be called when sitTargetId is non-null") },
            )
            assertFalse("performHaptic must be false for unknownLimit=$unknownLimit", outcome.performHaptic)
            assertEquals(
                UiText.StringResource(app.linkpoint.viewer.R.string.world_action_sit_blocked_rlva),
                outcome.bannerMessage,
            )
        }

        val disconnectedMsg = "Reconnecting — action unavailable"
        var sitReachEvaluated = false
        val offlineOutcome = dispatchQuickTouch(
            hit = hit,
            liveObj = chair,
            scene = scene,
            label = "Armchair",
            rlvaEnabled = true,
            evaluateSitReach = {
                sitReachEvaluated = true
                ViewerSession.RlvaSitReach(
                    allowed = false,
                    blockedByDistance = true,
                    maxDistanceMeters = 1.5f,
                )
            },
            canSit = true,
            isSeated = false,
            canUnsit = true,
            onSit = { _, _ -> false },
            onTouch = { error("touchObject must not be called when sitTargetId is non-null") },
            disconnectedBannerProvider = { disconnectedMsg },
        )
        assertFalse("Offline sit failure must not fall through to evaluateSitReach", sitReachEvaluated)
        assertFalse(offlineOutcome.performHaptic)
        assertEquals(UiText.DynamicString(disconnectedMsg), offlineOutcome.bannerMessage)
    }

    @Test
    fun clickActionPayDispatchesPayAndSuppressesBannerAndTouch() {
        val vendorId = UUID(0x700, 1L)
        val vendor = SimObject(localId = 70L, fullId = vendorId, clickAction = ClickAction.PAY)
        val hit = pickHit(obj = vendor, distance = 12.0f)

        var paidTarget: UUID? = null
        var touchCalled = false
        val outcome = dispatchQuickTouch(
            hit = hit,
            liveObj = vendor,
            scene = SceneStore(),
            label = "Tip Jar",
            rlvaEnabled = true,
            evaluateTouchReach = { ViewerSession.RlvaTouchReach(allowed = false, maxDistanceMeters = 1.5f) },
            canSit = true,
            isSeated = false,
            canUnsit = true,
            onSit = { _, _ -> error("sitOn must not be called for ClickAction.PAY") },
            onTouch = {
                touchCalled = true
                true
            },
            onPay = { paidTarget = it },
        )

        assertEquals(vendorId, paidTarget)
        assertFalse(touchCalled)
        assertTrue(outcome.performHaptic)
        assertNull(outcome.bannerMessage)
    }

    @Test
    fun clickActionPayWithMissingFullIdDoesNotFallThroughToTouch() {
        val vendor = SimObject(localId = 71L, fullId = null, clickAction = ClickAction.PAY)
        val hit = pickHit(obj = vendor, fullId = null)

        var payCalled = false
        var touchCalled = false
        val outcome = dispatchQuickTouch(
            hit = hit,
            liveObj = vendor,
            scene = SceneStore(),
            label = "Object #71",
            rlvaEnabled = false,
            canSit = true,
            isSeated = false,
            canUnsit = true,
            onSit = { _, _ -> error("sitOn must not be called") },
            onTouch = {
                touchCalled = true
                true
            },
            onPay = { payCalled = true },
        )

        assertFalse(payCalled)
        assertFalse(touchCalled)
        assertFalse(outcome.performHaptic)
        assertEquals(
            UiText.StringResource(app.linkpoint.viewer.R.string.world_screen_banner_unable_to_pay, "Object #71"),
            outcome.bannerMessage,
        )
    }

    @Test
    fun clickActionBuyDispatchesBuyAndSuppressesBannerAndTouch() {
        val itemId = UUID(0x800, 1L)
        val item = SimObject(localId = 80L, fullId = itemId, clickAction = ClickAction.BUY)
        val hit = pickHit(obj = item)

        var boughtTarget: UUID? = null
        var touchCalled = false
        val outcome = dispatchQuickTouch(
            hit = hit,
            liveObj = item,
            scene = SceneStore(),
            label = "Sample Crate",
            rlvaEnabled = false,
            canSit = true,
            isSeated = false,
            canUnsit = true,
            onSit = { _, _ -> error("sitOn must not be called for ClickAction.BUY") },
            onTouch = {
                touchCalled = true
                true
            },
            onBuy = { boughtTarget = it },
        )

        assertEquals(itemId, boughtTarget)
        assertFalse(touchCalled)
        assertTrue(outcome.performHaptic)
        assertNull(outcome.bannerMessage)
    }

    @Test
    fun clickActionBuyWithMissingFullIdDoesNotFallThroughToTouch() {
        val item = SimObject(localId = 81L, fullId = null, clickAction = ClickAction.BUY)
        val hit = pickHit(obj = item, fullId = null)

        var buyCalled = false
        var touchCalled = false
        val outcome = dispatchQuickTouch(
            hit = hit,
            liveObj = item,
            scene = SceneStore(),
            label = "Object #81",
            rlvaEnabled = false,
            canSit = true,
            isSeated = false,
            canUnsit = true,
            onSit = { _, _ -> error("sitOn must not be called") },
            onTouch = {
                touchCalled = true
                true
            },
            onBuy = { buyCalled = true },
        )

        assertFalse(buyCalled)
        assertFalse(touchCalled)
        assertFalse(outcome.performHaptic)
        assertEquals(
            UiText.StringResource(app.linkpoint.viewer.R.string.world_screen_banner_unable_to_buy, "Object #81"),
            outcome.bannerMessage,
        )
    }

    @Test
    fun clickActionOpenDispatchesOpenContentsAndSuppressesBannerAndTouch() {
        val box = SimObject(localId = 90L, fullId = UUID(0x900, 1L), clickAction = ClickAction.OPEN)
        val hit = pickHit(obj = box)

        var openCalled = false
        var touchCalled = false
        val outcome = dispatchQuickTouch(
            hit = hit,
            liveObj = box,
            scene = SceneStore(),
            label = "Gift Box",
            rlvaEnabled = false,
            canSit = true,
            isSeated = false,
            canUnsit = true,
            onSit = { _, _ -> error("sitOn must not be called for ClickAction.OPEN") },
            onTouch = {
                touchCalled = true
                true
            },
            onOpenContents = { openCalled = true },
        )

        assertTrue(openCalled)
        assertFalse(touchCalled)
        assertTrue(outcome.performHaptic)
        assertNull(outcome.bannerMessage)
    }

    @Test
    fun clickActionPlayDispatchesPlayMediaAndSkipsTouch() {
        val radio = SimObject(localId = 100L, fullId = UUID(0x1000, 1L), clickAction = ClickAction.PLAY)
        val hit = pickHit(obj = radio)

        var playCalled = false
        var touchCalled = false
        val outcome = dispatchQuickTouch(
            hit = hit,
            liveObj = radio,
            scene = SceneStore(),
            label = "Parcel Radio",
            rlvaEnabled = false,
            canSit = true,
            isSeated = false,
            canUnsit = true,
            onSit = { _, _ -> error("sitOn must not be called for ClickAction.PLAY") },
            onTouch = {
                touchCalled = true
                true
            },
            onPlayMedia = {
                playCalled = true
                "Playing parcel media"
            },
        )

        assertTrue(playCalled)
        assertFalse(touchCalled)
        assertTrue(outcome.performHaptic)
        assertEquals(UiText.DynamicString("Playing parcel media"), outcome.bannerMessage)
    }

    @Test
    fun clickActionOpenMediaDispatchesOpenMediaForSheetAndFallbackBanner() {
        val screen = SimObject(localId = 110L, fullId = UUID(0x1100, 1L), clickAction = ClickAction.OPEN_MEDIA)
        val hit = pickHit(obj = screen)

        var openMediaCalls = 0
        var touchCalled = false
        val sheetOutcome = dispatchQuickTouch(
            hit = hit,
            liveObj = screen,
            scene = SceneStore(),
            label = "Media Screen",
            rlvaEnabled = false,
            canSit = true,
            isSeated = false,
            canUnsit = true,
            onSit = { _, _ -> error("sitOn must not be called for ClickAction.OPEN_MEDIA") },
            onTouch = {
                touchCalled = true
                true
            },
            onOpenMedia = {
                openMediaCalls += 1
                null
            },
        )
        assertEquals(1, openMediaCalls)
        assertFalse(touchCalled)
        assertTrue(sheetOutcome.performHaptic)
        assertNull(sheetOutcome.bannerMessage)

        val fallbackOutcome = dispatchQuickTouch(
            hit = hit,
            liveObj = screen,
            scene = SceneStore(),
            label = "Media Screen",
            rlvaEnabled = false,
            canSit = true,
            isSeated = false,
            canUnsit = true,
            onSit = { _, _ -> error("sitOn must not be called for ClickAction.OPEN_MEDIA") },
            onTouch = {
                touchCalled = true
                true
            },
            onOpenMedia = {
                openMediaCalls += 1
                "No media available on Media Screen"
            },
        )
        assertEquals(2, openMediaCalls)
        assertFalse(touchCalled)
        assertTrue(fallbackOutcome.performHaptic)
        assertEquals(UiText.DynamicString("No media available on Media Screen"), fallbackOutcome.bannerMessage)
    }

    @Test
    fun clickActionZoomDispatchesZoomAndReturnsFocusBanner() {
        val painting = SimObject(localId = 120L, fullId = UUID(0x1200, 1L), clickAction = ClickAction.ZOOM)
        val hit = pickHit(obj = painting)

        var zoomCalled = false
        var touchCalled = false
        val outcome = dispatchQuickTouch(
            hit = hit,
            liveObj = painting,
            scene = SceneStore(),
            label = "Gallery Painting",
            rlvaEnabled = false,
            canSit = true,
            isSeated = false,
            canUnsit = true,
            onSit = { _, _ -> error("sitOn must not be called for ClickAction.ZOOM") },
            onTouch = {
                touchCalled = true
                true
            },
            onZoom = { zoomCalled = true },
        )

        assertTrue(zoomCalled)
        assertFalse(touchCalled)
        assertTrue(outcome.performHaptic)
        assertEquals(
            UiText.StringResource(app.linkpoint.viewer.R.string.world_screen_banner_focused_on, "Gallery Painting"),
            outcome.bannerMessage,
        )
    }

    @Test
    fun clickActionDisabledAndIgnoreSuppressTouchBannerAndHaptic() {
        for (action in listOf(ClickAction.DISABLED, ClickAction.IGNORE)) {
            val prim = SimObject(localId = 130L + action, fullId = UUID(0x1300, action.toLong()), clickAction = action)
            val hit = pickHit(obj = prim)

            var touchCalled = false
            val outcome = dispatchQuickTouch(
                hit = hit,
                liveObj = prim,
                scene = SceneStore(),
                label = "Decor Prim",
                rlvaEnabled = false,
                canSit = true,
                isSeated = false,
                canUnsit = true,
                onSit = { _, _ -> error("sitOn must not be called") },
                onTouch = {
                    touchCalled = true
                    true
                },
            )

            assertFalse("onTouch must not be called for clickAction=$action", touchCalled)
            assertFalse("performHaptic must be false for clickAction=$action", outcome.performHaptic)
            assertNull("bannerMessage must be null for clickAction=$action", outcome.bannerMessage)
        }
    }

    @Test
    fun childPrimWithTouchInheritsParentNonSitClickActions() {
        val buyRootId = UUID(0x1400, 1L)
        val buyChildId = UUID(0x1400, 2L)
        val ignoreRootId = UUID(0x1400, 3L)
        val ignoreChildId = UUID(0x1400, 4L)
        val scene = sceneWith(
            ObjectSpec(localId = 140L, fullId = buyRootId, clickAction = ClickAction.BUY, position = Vec3.ZERO),
            ObjectSpec(localId = 141L, fullId = buyChildId, parent = 140L, clickAction = ClickAction.TOUCH, position = Vec3(0f, 0f, 1f)),
            ObjectSpec(localId = 142L, fullId = ignoreRootId, clickAction = ClickAction.DISABLED, position = Vec3.ZERO),
            ObjectSpec(localId = 143L, fullId = ignoreChildId, parent = 142L, clickAction = ClickAction.TOUCH, position = Vec3(0f, 0f, 1f)),
        )

        val buyChild = scene.get(141L)!!
        var boughtId: UUID? = null
        var touchCalled = false
        val buyOutcome = dispatchQuickTouch(
            hit = pickHit(obj = buyChild),
            liveObj = buyChild,
            scene = scene,
            label = "Vendor Sign",
            rlvaEnabled = false,
            canSit = true,
            isSeated = false,
            canUnsit = true,
            onSit = { _, _ -> error("sitOn must not be called") },
            onTouch = {
                touchCalled = true
                true
            },
            onBuy = { boughtId = it },
        )
        assertEquals(buyChildId, boughtId)
        assertFalse(touchCalled)
        assertNull(buyOutcome.bannerMessage)
        assertTrue(buyOutcome.performHaptic)

        val ignoreChild = scene.get(143L)!!
        val ignoreOutcome = dispatchQuickTouch(
            hit = pickHit(obj = ignoreChild),
            liveObj = ignoreChild,
            scene = scene,
            label = "Static Trim",
            rlvaEnabled = false,
            canSit = true,
            isSeated = false,
            canUnsit = true,
            onSit = { _, _ -> error("sitOn must not be called") },
            onTouch = {
                touchCalled = true
                true
            },
        )
        assertFalse(touchCalled)
        assertFalse(ignoreOutcome.performHaptic)
        assertNull(ignoreOutcome.bannerMessage)
    }

    private class QuickTouchLoopbackSim(
        val agent: UUID = UUID(0x9900_0001L, 1L),
        val startPos: Vec3 = Vec3(128f, 128f, 25f),
    ) : AutoCloseable {
        val socket = DatagramSocket(0, InetAddress.getByName("127.0.0.1")).apply { soTimeout = 100 }
        private val seq = AtomicInteger(0)
        private val running = AtomicBoolean(true)
        private val thread = Thread({
            val buf = ByteArray(4096)
            while (running.get()) {
                val dp = DatagramPacket(buf, buf.size)
                try {
                    socket.receive(dp)
                } catch (_: Exception) {
                    continue
                }
                val from = dp.socketAddress as InetSocketAddress
                val pkt = PacketCodec.decode(dp.data, dp.length)
                when (pkt.messageId) {
                    Msg.CompleteAgentMovement -> {
                        val body = WireWriter()
                            .uuid(agent)
                            .uuid(UUID(0, 0))
                            .u64(0L)
                            .u32(0)
                            .vec3(startPos.x, startPos.y, startPos.z)
                            .vec3(1f, 0f, 0f)
                            .toByteArray()
                        send(from, Outgoing(Msg.AgentMovementComplete, body, reliable = true))
                    }

                    Msg.LogoutRequest -> {
                        val body = WireWriter()
                            .uuid(agent)
                            .uuid(UUID(0, 0))
                            .u8(0)
                            .toByteArray()
                        send(from, Outgoing(Msg.LogoutReply, body, reliable = true))
                    }
                }
            }
        }, "quick-touch-rlva-sim").apply {
            isDaemon = true
            start()
        }

        private fun send(to: InetSocketAddress, msg: Outgoing) {
            val flags = if (msg.reliable) PacketFlags.RELIABLE else 0
            val bytes = PacketCodec.encode(seq.incrementAndGet(), flags, msg.id, msg.body)
            socket.send(DatagramPacket(bytes, bytes.size, to))
        }

        override fun close() {
            running.set(false)
            socket.close()
            thread.join(500)
        }
    }

    @Test
    fun quickTouchAllowsThirdPersonOrbitBlocksAltCamAndExemptsSelfAttachments() = runBlocking {
        QuickTouchLoopbackSim().use { sim ->
            val noHttp = object : Http {
                override suspend fun get(
                    url: String,
                    headers: Map<String, String>,
                    timeoutMs: Int,
                    maxResponseBytes: Int,
                ) = HttpResponse(404, ByteArray(0))

                override suspend fun post(
                    url: String,
                    body: ByteArray,
                    contentType: String,
                    headers: Map<String, String>,
                    timeoutMs: Int,
                    maxResponseBytes: Int,
                ) = HttpResponse(404, ByteArray(0))
            }
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = ViewerSession(noHttp, scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(
                    LoginResult(
                        agentId = sim.agent.toString(),
                        sessionId = UUID.randomUUID().toString(),
                        secureSessionId = "",
                        circuitCode = 23,
                        simIp = "127.0.0.1",
                        simPort = sim.socket.localPort,
                        seedCapability = "",
                        firstName = "Orbit",
                        lastName = "Tester",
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
                session.setRlvaEnabled(true)
                val _ = session.rlva.processCommand(UUID(0x9900_0002L, 1L), "Collar", "@fartouch=n")

                val selfAvatar = SimObject(
                    localId = 500L,
                    fullId = sim.agent,
                    pcode = PCode.AVATAR,
                    position = sim.startPos,
                )
                val nearButton = SimObject(
                    localId = 501L,
                    fullId = UUID(0x9900_0003L, 1L),
                    clickAction = ClickAction.TOUCH,
                    position = Vec3(sim.startPos.x + 1.0f, sim.startPos.y, sim.startPos.z),
                )
                val farButton = SimObject(
                    localId = 502L,
                    fullId = UUID(0x9900_0004L, 1L),
                    clickAction = ClickAction.TOUCH,
                    position = Vec3(sim.startPos.x + 10.0f, sim.startPos.y, sim.startPos.z),
                )
                val selfHud = SimObject(
                    localId = 503L,
                    fullId = UUID(0x9900_0005L, 1L),
                    parentId = selfAvatar.localId,
                    attachmentPoint = 35, // HUD Center
                    clickAction = ClickAction.TOUCH,
                    position = Vec3.ZERO,
                )
                val wornItem = SimObject(
                    localId = 504L,
                    fullId = UUID(0x9900_0006L, 1L),
                    parentId = selfAvatar.localId,
                    attachmentPoint = 1, // Chest
                    clickAction = ClickAction.TOUCH,
                    position = Vec3.ZERO,
                )
                for (o in listOf(selfAvatar, nearButton, farButton, selfHud, wornItem)) {
                    session.scene.putForTest(o)
                }

                // 1. 3rd-person orbit: camera ray distance is 7.5 m, but avatar is 1.0 m away -> ALLOWED.
                var nearTouched = false
                val orbitHit = pickHit(obj = nearButton, distance = CameraRig.DEFAULT_DISTANCE, worldPoint = nearButton.position)
                val orbitOutcome = dispatchQuickTouch(
                    hit = orbitHit,
                    liveObj = nearButton,
                    scene = session.scene,
                    label = "Near Button",
                    rlvaEnabled = true,
                    evaluateTouchReach = { session.queryRlvaTouchReach(orbitHit.obj.localId, orbitHit.worldPoint, true) },
                    canSit = true,
                    isSeated = false,
                    canUnsit = true,
                    onSit = { _, _ -> error("sitOn must not be called") },
                    onTouch = {
                        nearTouched = true
                        true
                    },
                )
                assertTrue("3rd-person orbit touch within 1.5 m avatar reach must succeed", nearTouched)
                assertTrue(orbitOutcome.performHaptic)
                assertEquals(
                    UiText.StringResource(app.linkpoint.viewer.R.string.world_screen_banner_touched_face, "Near Button", 0),
                    orbitOutcome.bannerMessage,
                )

                // 2. Alt-cam: camera ray distance is 1.0 m, but avatar is 10.0 m away -> BLOCKED.
                var farTouched = false
                val altCamHit = pickHit(obj = farButton, distance = 1.0f, worldPoint = farButton.position)
                val altCamOutcome = dispatchQuickTouch(
                    hit = altCamHit,
                    liveObj = farButton,
                    scene = session.scene,
                    label = "Far Button",
                    rlvaEnabled = true,
                    evaluateTouchReach = { session.queryRlvaTouchReach(altCamHit.obj.localId, altCamHit.worldPoint, true) },
                    canSit = true,
                    isSeated = false,
                    canUnsit = true,
                    onSit = { _, _ -> error("sitOn must not be called") },
                    onTouch = {
                        farTouched = true
                        true
                    },
                )
                assertFalse("Alt-cam touch on 10 m distant object must be blocked before onTouch", farTouched)
                assertFalse(altCamOutcome.performHaptic)
                assertEquals(
                    UiText.StringResource(app.linkpoint.viewer.R.string.world_screen_banner_touch_blocked_rlva, 1.5f),
                    altCamOutcome.bannerMessage,
                )

                // 3. Self-attached worn object and HUD remain touchable even with 7.5 m camera distance.
                for (exempt in listOf(selfHud, wornItem)) {
                    var touched = false
                    val exemptHit = pickHit(obj = exempt, distance = CameraRig.DEFAULT_DISTANCE, worldPoint = Vec3(200f, 200f, 25f))
                    val outcome = dispatchQuickTouch(
                        hit = exemptHit,
                        liveObj = exempt,
                        scene = session.scene,
                        label = "Attachment",
                        rlvaEnabled = true,
                        evaluateTouchReach = { session.queryRlvaTouchReach(exemptHit.obj.localId, exemptHit.worldPoint, true) },
                        canSit = true,
                        isSeated = false,
                        canUnsit = true,
                        onSit = { _, _ -> error("sitOn must not be called") },
                        onTouch = {
                            touched = true
                            true
                        },
                    )
                    assertTrue("Self-attachment/HUD ${exempt.localId} must remain touchable under @fartouch=n", touched)
                    assertTrue(outcome.performHaptic)
                }

                session.logout()
            } finally {
                scope.cancel()
            }
        }
    }
}
