package app.linkpoint.viewer.ui

import android.graphics.Bitmap
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.core.graphics.createBitmap
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.NearbyAvatar
import app.linkpoint.core.model.ParcelFlags
import app.linkpoint.core.model.ParcelInfo
import app.linkpoint.core.model.RegionInfo
import app.linkpoint.core.scene.Vec3
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ScreenSubViewRegistry
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import app.linkpoint.viewer.world.SnapshotFormat
import app.linkpoint.viewer.world.SnapshotMetadata
import app.linkpoint.viewer.world.SnapshotResolution
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xhdpi", application = TestLinkpointApp::class)
class AgentPositionOnDemandRecompositionTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val ownerId = UUID.fromString("11111111-1111-1111-1111-111111111111")
    private val nearbyId = UUID.fromString("22222222-2222-2222-2222-222222222222")

    @Suppress("UNCHECKED_CAST")
    private fun <T> setSessionFlow(
        session: ViewerSession,
        fieldName: String,
        value: T,
    ) {
        val field = ViewerSession::class.java.getDeclaredField(fieldName)
        field.isAccessible = true
        (field.get(session) as MutableStateFlow<T>).value = value
    }

    private fun setAgentId(
        session: ViewerSession,
        id: UUID,
    ) {
        val field = ViewerSession::class.java.getDeclaredField("agentIdBacking")
        field.isAccessible = true
        field.set(session, id)
    }

    private fun sampleRegion(name: String = "Ahern") = RegionInfo(
        name = name,
        access = 13,
        handle = 1099511628032000L,
    )

    private fun sampleParcel(
        name: String = "Harbor Lot",
        owner: UUID? = ownerId,
    ) = ParcelInfo(
        localId = 14,
        name = name,
        description = "Waterfront parcel",
        areaSqm = 1024,
        ownerId = owner,
        maxPrims = 351,
        totalPrims = 12,
        musicUrl = "",
        mediaUrl = "",
        parcelFlags = ParcelFlags.ALLOW_FLY,
    )

    @Test
    fun placesDrawerIgnoresAgentPositionEmissionsAndReadsLatestPositionOnClick() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        setSessionFlow(host.session, "_state", ConnectionState.CONNECTED)
        setSessionFlow(host.session, "_region", sampleRegion("Ahern"))
        setSessionFlow(host.session, "_parcel", sampleParcel(name = "Harbor Lot"))
        setSessionFlow<Vec3?>(host.session, "_agentPosition", Vec3(10.0f, 20.0f, 30.0f))
        host.openPlacesDrawer(PlacesTab.FAVORITES)

        val placesRecompositions = AtomicInteger(0)
        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                CompositionLocalProvider(
                    LocalRecompositionObserver provides { tag ->
                        if (tag == "PlacesDrawer") placesRecompositions.incrementAndGet()
                    },
                ) {
                    Box(Modifier.fillMaxSize()) {
                        PlacesDrawer(host = host, onDismiss = host::closePlacesDrawer)
                    }
                }
            }
        }
        composeRule.waitForIdle()
        val baselineRecompositions = placesRecompositions.get()
        assertTrue("Expected initial composition of PlacesDrawer", baselineRecompositions >= 1)

        // Emit 25 distinct >= 0.01 m position updates; top-level PlacesDrawer must not recompose.
        for (i in 1..25) {
            setSessionFlow<Vec3?>(
                host.session,
                "_agentPosition",
                Vec3(40.0f + i * 0.25f, 55.0f + i * 0.20f, 22.0f + i * 0.10f),
            )
            composeRule.waitForIdle()
        }
        assertEquals(
            "PlacesDrawer must not recompose on agentPosition emissions",
            baselineRecompositions,
            placesRecompositions.get(),
        )

        // Set a distinct final position and verify Create Landmark reads it on click.
        setSessionFlow<Vec3?>(host.session, "_agentPosition", Vec3(73.9f, 84.4f, 41.7f))
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("places_create_landmark_here")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("places_create_landmark_name_input")
            .assertTextContains("Harbor Lot", substring = true)

        // Verify Share QR reads the latest integer coordinates on click.
        val _ = composeRule.onNodeWithTag("places_share_current_qr")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        val _ = composeRule.onAllNodesWithText("Ahern (73, 84, 41)", substring = true)
            .onFirst()
            .assertIsDisplayed()

        // Null agentPosition falls back to (128, 128, 30) identically to before.
        setSessionFlow<Vec3?>(host.session, "_agentPosition", null)
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("places_share_current_qr")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        val _ = composeRule.onAllNodesWithText("Ahern (128, 128, 30)", substring = true)
            .onFirst()
            .assertIsDisplayed()
    }

    @Test
    fun parcelAdminScreenIgnoresAgentPositionAndNonAccessNearbyAndReadsPositionOnClick() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        setAgentId(host.session, ownerId)
        setSessionFlow(host.session, "_state", ConnectionState.CONNECTED)
        setSessionFlow(host.session, "_region", sampleRegion("Ahern"))
        setSessionFlow(host.session, "_parcel", sampleParcel(owner = ownerId))
        setSessionFlow<Vec3?>(host.session, "_agentPosition", Vec3(100.0f, 110.0f, 25.0f))
        setSessionFlow(host.session, "_nearby", emptyList<NearbyAvatar>())
        host.subViews.select(ScreenSubViewRegistry.SCREEN_PARCEL, "permissions")

        val parcelRecompositions = AtomicInteger(0)
        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                CompositionLocalProvider(
                    LocalRecompositionObserver provides { tag ->
                        if (tag == "ParcelAdminScreen") parcelRecompositions.incrementAndGet()
                    },
                ) {
                    Box(Modifier.fillMaxSize()) {
                        ParcelAdminScreen(host = host)
                    }
                }
            }
        }
        composeRule.waitForIdle()
        val baselineRecompositions = parcelRecompositions.get()
        assertTrue("Expected initial composition of ParcelAdminScreen", baselineRecompositions >= 1)

        // Emit 25 distinct >= 0.01 m position updates while on Options tab.
        for (i in 1..25) {
            setSessionFlow<Vec3?>(
                host.session,
                "_agentPosition",
                Vec3(120.0f + i * 0.5f, 130.0f + i * 0.5f, 28.0f + i * 0.1f),
            )
            composeRule.waitForIdle()
        }
        assertEquals(
            "ParcelAdminScreen must not recompose on agentPosition emissions",
            baselineRecompositions,
            parcelRecompositions.get(),
        )

        // Emit nearby avatar updates while on non-Access tab -> zero recompositions.
        setSessionFlow(
            host.session,
            "_nearby",
            listOf(
                NearbyAvatar(
                    id = nearbyId,
                    name = "Nora Resident",
                    x = 128,
                    y = 128,
                    z = 25,
                    distance = 4.0,
                ),
            ),
        )
        composeRule.waitForIdle()
        assertEquals(
            "ParcelAdminScreen must not recompose on nearbyAvatars outside Access tab",
            baselineRecompositions,
            parcelRecompositions.get(),
        )

        // Tap Set to current position -> reads latest agentPosition.value on click.
        setSessionFlow<Vec3?>(host.session, "_agentPosition", Vec3(142.5f, 156.2f, 31.4f))
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("parcel_landing_set_here").performScrollTo()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("parcel_landing_coords")
            .assertTextContains("142.5", substring = true)

        // Null agentPosition -> shows unavailable-position status message.
        setSessionFlow<Vec3?>(host.session, "_agentPosition", null)
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("parcel_landing_set_here").performScrollTo()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        val unavailableMsg = app.getString(R.string.settings_parcel_admin_landing_position_unavailable)
        val _ = composeRule.onNodeWithText(unavailableMsg, substring = true).assertIsDisplayed()

        // Switch to Access tab -> nearby resident suggestions are collected and rendered in Access scope.
        host.subViews.select(ScreenSubViewRegistry.SCREEN_PARCEL, "access")
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("parcel_resident_suggestion_$nearbyId")
            .performScrollTo()
            .assertIsDisplayed()
    }

    @Test
    fun snapshotPreviewSheetFreezesMetadataPerBitmapAndAvoidsReframingOnMotionOrDescriptionEdits() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        setSessionFlow(host.session, "_state", ConnectionState.CONNECTED)
        setSessionFlow(host.session, "_region", sampleRegion("RegionOne"))
        setSessionFlow(host.session, "_parcel", sampleParcel(name = "ParcelOne"))
        setSessionFlow<Vec3?>(host.session, "_agentPosition", Vec3(10.4f, 20.6f, 30.2f))

        val bmp1: Bitmap = createBitmap(64, 64)
        val bmp2: Bitmap = createBitmap(64, 64)
        var currentBitmap by mutableStateOf<Bitmap?>(bmp1)

        val sheetRecompositions = AtomicInteger(0)
        val frameCalls = AtomicInteger(0)
        val badgeCalls = AtomicInteger(0)
        val recordedBadgeMetadata = CopyOnWriteArrayList<SnapshotMetadata>()
        var frameLatch = CountDownLatch(1)
        var badgeLatch = CountDownLatch(1)

        val renderObserver = object : SnapshotPreviewRenderObserver {
            override fun onFrameBitmap() {
                frameCalls.incrementAndGet()
                frameLatch.countDown()
            }

            override fun onApplyPostcardBadge(metadata: SnapshotMetadata) {
                badgeCalls.incrementAndGet()
                recordedBadgeMetadata.add(metadata)
                badgeLatch.countDown()
            }
        }

        try {
            composeRule.setContent {
                LinkpointTheme(palette = Palettes.ALL.first()) {
                    CompositionLocalProvider(
                        LocalRecompositionObserver provides { tag ->
                            if (tag == "SnapshotPreviewSheet") sheetRecompositions.incrementAndGet()
                        },
                        LocalSnapshotPreviewRenderObserver provides renderObserver,
                    ) {
                        Box(Modifier.fillMaxSize()) {
                            SnapshotPreviewSheet(
                                host = host,
                                rawBitmap = currentBitmap,
                                selectedFormat = SnapshotFormat.JPEG,
                                selectedResolution = SnapshotResolution.NATIVE,
                                hideHudBeforeCapture = false,
                                retaking = false,
                                onSelectFormat = {},
                                onSelectResolution = {},
                                onHideHudBeforeCaptureChange = {},
                                onRetake = {},
                                onDismiss = {},
                            )
                        }
                    }
                }
            }

            assertTrue("Initial frameBitmap should execute", frameLatch.await(5, TimeUnit.SECONDS))
            composeRule.waitForIdle()
            val baselineRecompositions = sheetRecompositions.get()
            val baselineFrames = frameCalls.get()
            assertEquals("Postcard badge is off by default", 0, badgeCalls.get())

            // Emit 25 distinct >= 0.01 m position updates -> zero recompositions and zero extra frameBitmap calls.
            for (i in 1..25) {
                setSessionFlow<Vec3?>(
                    host.session,
                    "_agentPosition",
                    Vec3(100.0f + i * 0.5f, 150.0f + i * 0.5f, 40.0f + i * 0.25f),
                )
                composeRule.waitForIdle()
            }
            assertEquals(
                "SnapshotPreviewSheet must not recompose on agentPosition updates",
                baselineRecompositions,
                sheetRecompositions.get(),
            )
            assertEquals(
                "agentPosition updates must not re-trigger frameBitmap",
                baselineFrames,
                frameCalls.get(),
            )
            assertEquals("agentPosition updates must not trigger applyPostcardBadge", 0, badgeCalls.get())

            // Edit snapshot description -> must not re-trigger frameBitmap or applyPostcardBadge.
            composeRule.onNodeWithTag("snapshot_preview_description")
                .performScrollTo()
                .performTextInput("Golden hour over the harbor")
            composeRule.waitForIdle()
            assertEquals("Description edit must not re-trigger frameBitmap", baselineFrames, frameCalls.get())
            assertEquals("Description edit must not trigger applyPostcardBadge", 0, badgeCalls.get())

            // Toggle postcard badge on -> renders once with the FROZEN capture-time metadata (not moved coords).
            badgeLatch = CountDownLatch(1)
            val _ = composeRule.onNodeWithTag("snapshot_preview_postcard_toggle")
                .performScrollTo()
                .assertIsOff()
                .performSemanticsAction(SemanticsActions.OnClick)
            composeRule.waitForIdle()
            val _ = composeRule.onNodeWithTag("snapshot_preview_postcard_toggle").assertIsOn()
            assertTrue(
                "Toggling postcard badge should invoke applyPostcardBadge (frameCalls=${frameCalls.get()}, badgeCalls=${badgeCalls.get()})",
                badgeLatch.await(5, TimeUnit.SECONDS),
            )
            composeRule.waitForIdle()
            assertEquals("Postcard badge should run once on toggle", 1, badgeCalls.get())
            val firstBadgeMeta = recordedBadgeMetadata.first()
            assertEquals("RegionOne", firstBadgeMeta.regionName)
            assertEquals("ParcelOne", firstBadgeMeta.parcelName)
            assertEquals(10, firstBadgeMeta.x)
            assertEquals(21, firstBadgeMeta.y)
            assertEquals(30, firstBadgeMeta.z)

            // Edit description while postcard badge is ON -> still must not re-trigger frameBitmap or applyPostcardBadge.
            val framesAfterBadge = frameCalls.get()
            composeRule.onNodeWithTag("snapshot_preview_description")
                .performScrollTo()
                .performTextInput("!")
            composeRule.waitForIdle()
            assertEquals(
                "Description edit with postcard badge ON must not re-trigger frameBitmap",
                framesAfterBadge,
                frameCalls.get(),
            )
            assertEquals(
                "Description edit with postcard badge ON must not re-trigger applyPostcardBadge",
                1,
                badgeCalls.get(),
            )

            // Simulate Retake: move avatar/region/parcel and replace rawBitmap -> anchor and preview refresh.
            setSessionFlow(host.session, "_region", sampleRegion("RegionTwo"))
            setSessionFlow(host.session, "_parcel", sampleParcel(name = "ParcelTwo"))
            setSessionFlow<Vec3?>(host.session, "_agentPosition", Vec3(200.2f, 210.8f, 55.4f))
            badgeLatch = CountDownLatch(1)
            currentBitmap = bmp2
            composeRule.waitForIdle()
            assertTrue("Retake should re-render postcard badge with fresh metadata", badgeLatch.await(5, TimeUnit.SECONDS))
            composeRule.waitForIdle()
            assertEquals("Postcard badge should run again on Retake", 2, badgeCalls.get())
            val retakeBadgeMeta = recordedBadgeMetadata.last()
            assertEquals("RegionTwo", retakeBadgeMeta.regionName)
            assertEquals("ParcelTwo", retakeBadgeMeta.parcelName)
            assertEquals(200, retakeBadgeMeta.x)
            assertEquals(211, retakeBadgeMeta.y)
            assertEquals(55, retakeBadgeMeta.z)
        } finally {
            if (!bmp1.isRecycled) bmp1.recycle()
            if (!bmp2.isRecycled) bmp2.recycle()
        }
    }

    @Test
    fun snapshotPreviewBadgeKeyIgnoresDescriptionAndNullsOutWhenBadgeDisabledOrPanorama() {
        val base = SnapshotMetadata(
            regionName = "Ahern",
            parcelName = "Welcome Area",
            x = 128,
            y = 128,
            z = 25,
            photographerName = "Alice",
            description = "First caption",
            includeLocation = true,
            includePhotographer = false,
            capturedAt = Instant.ofEpochSecond(1_700_000_000L),
        )
        assertNull(snapshotPreviewBadgeKey(showPostcardBadge = false, is360Panorama = false, metadata = base))
        assertNull(snapshotPreviewBadgeKey(showPostcardBadge = true, is360Panorama = true, metadata = base))

        val keyA = snapshotPreviewBadgeKey(showPostcardBadge = true, is360Panorama = false, metadata = base)
        val keyB = snapshotPreviewBadgeKey(
            showPostcardBadge = true,
            is360Panorama = false,
            metadata = base.copy(description = "Edited caption"),
        )
        val keyC = snapshotPreviewBadgeKey(
            showPostcardBadge = true,
            is360Panorama = false,
            metadata = base.copy(includePhotographer = true),
        )
        assertNotNull(keyA)
        assertEquals("Description edits must not change preview badge key", keyA, keyB)
        assertNotEquals("Photographer toggle must change preview badge key", keyA, keyC)
    }
}
