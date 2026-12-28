package app.linkpoint.viewer.ui

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.model.BuyObjectResult
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.InventoryPermissions
import app.linkpoint.core.model.InventorySaleType
import app.linkpoint.core.model.ObjectInspectInfo
import app.linkpoint.core.model.ObjectPermissionsLogic
import app.linkpoint.core.scene.AreaSearchItem
import app.linkpoint.core.scene.ClickAction
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.Vec3
import app.linkpoint.viewer.ScreenSubViewRegistry
import app.linkpoint.viewer.TestLinkpointApp
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class AreaSearchPanelBehaviorTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun formatAreaSearchCoordinatesRoundsAndHandlesNonFiniteValues() {
        assertEquals("(128, 65, 2500)", formatAreaSearchCoordinates(Vec3(128.4f, 64.6f, 2500.2f)))
        assertEquals("(0, 256, 4096)", formatAreaSearchCoordinates(Vec3(0.0f, 255.8f, 4096.0f)))
        assertEquals("(0, 0, 0)", formatAreaSearchCoordinates(Vec3(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)))
    }

    @Test
    fun resolveAreaSearchTeleportFailureReasonDistinguishesDisconnectedRlvaAndUnavailable() {
        assertEquals(
            AreaSearchTeleportFailure.DISCONNECTED,
            resolveAreaSearchTeleportFailureReason(isConnected = false, canTeleportLocation = true),
        )
        assertEquals(
            AreaSearchTeleportFailure.DISCONNECTED,
            resolveAreaSearchTeleportFailureReason(isConnected = false, canTeleportLocation = false),
        )
        assertEquals(
            AreaSearchTeleportFailure.RLVA_RESTRICTED,
            resolveAreaSearchTeleportFailureReason(isConnected = true, canTeleportLocation = false),
        )
        assertEquals(
            AreaSearchTeleportFailure.UNAVAILABLE,
            resolveAreaSearchTeleportFailureReason(isConnected = true, canTeleportLocation = true),
        )
    }

    @Test
    fun areaSearchPanelShowsSkyboxCoordinatesRangeFiltersAndTeleportActions() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val session = app.host.session
        val selfId = session.selfId
        val otherAvatarId = UUID(9L, 99L)

        session.scene.putForTest(
            SimObject(
                localId = 101L,
                fullId = UUID(9L, 101L),
                pcode = PCode.PRIM,
                position = Vec3(130.4f, 128.6f, 30.2f),
                text = "Ground Bench",
            ),
        )
        session.scene.putForTest(
            SimObject(
                localId = 102L,
                fullId = UUID(9L, 102L),
                pcode = PCode.PRIM,
                position = Vec3(128.0f, 128.0f, 400.0f),
                text = "Midair Platform",
            ),
        )
        session.scene.putForTest(
            SimObject(
                localId = 103L,
                fullId = UUID(9L, 103L),
                pcode = PCode.PRIM,
                position = Vec3(64.2f, 192.7f, 2500.4f),
                text = "High Skybox",
            ),
        )
        session.scene.putForTest(
            SimObject(
                localId = 104L,
                fullId = otherAvatarId,
                pcode = PCode.AVATAR,
                position = Vec3(135.0f, 130.0f, 30.0f),
                text = "Other Resident",
            ),
        )
        if (selfId != null) {
            session.scene.putForTest(
                SimObject(
                    localId = 105L,
                    fullId = selfId,
                    pcode = PCode.AVATAR,
                    position = Vec3(128.0f, 128.0f, 30.0f),
                    text = "Local Resident",
                ),
            )
        }

        composeRule.setContent {
            AreaSearchPanel(host = app.host)
        }
        val expectedTotal = if (selfId != null) 5 else 4
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runCatching {
                val _ = composeRule.onNodeWithText("$expectedTotal matches in region", substring = true).assertExists()
                true
            }.getOrDefault(false)
        }

        // Ground bench shows rounded (x, y, z) coordinates and Teleport chip >= 48.dp
        val _ = composeRule.onNodeWithTag("area_search_results_list")
            .performScrollToNode(hasTestTag("area_search_row_101"))
        val _ = composeRule.onNodeWithText("(130, 129, 30)", substring = true).assertExists()
        val _ = composeRule.onNodeWithTag("area_search_teleport_101").assertExists().assertHeightIsAtLeast(48.dp)

        // Other avatar has Teleport chip
        val _ = composeRule.onNodeWithTag("area_search_results_list")
            .performScrollToNode(hasTestTag("area_search_row_104"))
        val _ = composeRule.onNodeWithTag("area_search_teleport_104").assertExists()

        // Local avatar omits Teleport chip
        if (selfId != null) {
            val _ = composeRule.onNodeWithTag("area_search_results_list")
                .performScrollToNode(hasTestTag("area_search_row_105"))
            composeRule.onNodeWithTag("area_search_teleport_105").assertDoesNotExist()
        }

        // High Skybox at 2500 m is present in default Region range with rounded coordinates
        val _ = composeRule.onNodeWithTag("area_search_results_list")
            .performScrollToNode(hasTestTag("area_search_row_103"))
        val _ = composeRule.onNodeWithText("(64, 193, 2500)", substring = true).assertExists()

        // Filter to 256 m: excludes Midair Platform (370 m) and High Skybox (2471 m)
        val expectedWithin256 = if (selfId != null) 3 else 2
        val _ = composeRule.onNodeWithTag("area_search_results_list")
            .performScrollToNode(hasTestTag(AreaSearchRange.RANGE_256M.testTag))
        val chip256 = composeRule.onNodeWithTag(AreaSearchRange.RANGE_256M.testTag)
        val _ = chip256.assertIsDisplayed().assertHeightIsAtLeast(48.dp).performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runCatching {
                val _ = composeRule.onNodeWithText("$expectedWithin256 matches within 256 m", substring = true).assertExists()
                true
            }.getOrDefault(false)
        }
        composeRule.onNodeWithTag("area_search_row_102").assertDoesNotExist()
        composeRule.onNodeWithTag("area_search_row_103").assertDoesNotExist()
        val _ = composeRule.onNodeWithTag("area_search_results_list")
            .performScrollToNode(hasTestTag("area_search_row_101"))
        val _ = composeRule.onNodeWithTag("area_search_row_101").assertExists()

        // Filter to 512 m: includes Midair Platform, excludes High Skybox
        val expectedWithin512 = if (selfId != null) 4 else 3
        val _ = composeRule.onNodeWithTag("area_search_results_list")
            .performScrollToNode(hasTestTag(AreaSearchRange.RANGE_512M.testTag))
        val chip512 = composeRule.onNodeWithTag(AreaSearchRange.RANGE_512M.testTag)
        val _ = chip512.assertIsDisplayed().assertHeightIsAtLeast(48.dp).performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runCatching {
                val _ = composeRule.onNodeWithText("$expectedWithin512 matches within 512 m", substring = true).assertExists()
                true
            }.getOrDefault(false)
        }
        val _ = composeRule.onNodeWithTag("area_search_results_list")
            .performScrollToNode(hasTestTag("area_search_row_102"))
        composeRule.onNodeWithTag("area_search_row_103").assertDoesNotExist()

        // Restore Region range: skybox returns
        val _ = composeRule.onNodeWithTag("area_search_results_list")
            .performScrollToNode(hasTestTag(AreaSearchRange.REGION.testTag))
        val chipRegion = composeRule.onNodeWithTag(AreaSearchRange.REGION.testTag)
        val _ = chipRegion.assertIsDisplayed().assertHeightIsAtLeast(48.dp).performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runCatching {
                val _ = composeRule.onNodeWithText("$expectedTotal matches in region", substring = true).assertExists()
                true
            }.getOrDefault(false)
        }
        val _ = composeRule.onNodeWithTag("area_search_results_list")
            .performScrollToNode(hasTestTag("area_search_row_103"))

        // Tapping Teleport while disconnected shows polite status feedback
        val _ = composeRule.onNodeWithTag("area_search_results_list")
            .performScrollToNode(hasTestTag("area_search_row_101"))
        val _ = composeRule.onNodeWithTag("area_search_teleport_101").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("area_search_results_list")
            .performScrollToNode(hasTestTag("area_search_teleport_status"))
        val _ = composeRule.onNodeWithTag("area_search_teleport_status").assertIsDisplayed()
        val _ = composeRule.onNodeWithText("Connect to a region before teleporting").assertIsDisplayed()
    }

    @Test
    fun inlineObjectInspectorExposesTeleportButtonWithMinimumTouchTargetAndStatusFeedback() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val session = app.host.session
        session.scene.putForTest(
            SimObject(
                localId = 201L,
                fullId = UUID(10L, 201L),
                pcode = PCode.PRIM,
                position = Vec3(80f, 160f, 1200f),
                text = "Sky Observatory",
            ),
        )
        app.host.subViews.select(ScreenSubViewRegistry.SCREEN_OBJECTS, "inspect")

        composeRule.setContent {
            AreaSearchPanel(host = app.host)
        }
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runCatching {
                val _ = composeRule.onNodeWithText("Inspect Nearest").assertExists()
                true
            }.getOrDefault(false)
        }

        val _ = composeRule.onNodeWithText("Inspect Nearest").performClick()
        composeRule.waitForIdle()

        val teleportBtn = composeRule.onNodeWithTag("area_search_inspect_teleport")
        val _ = teleportBtn.performScrollTo().assertHeightIsAtLeast(48.dp).performClick()
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("area_search_teleport_status").performScrollTo().assertIsDisplayed()
        val _ = composeRule.onNodeWithText("Connect to a region before teleporting").assertIsDisplayed()
    }

    @Test
    fun helperFunctionsEnforceSafetyGuardrailsPruningAndCreatorHydrationCap() {
        assertNull(parseOptionalSalePrice(""))
        assertNull(parseOptionalSalePrice("-5"))
        assertNull(parseOptionalSalePrice("abc"))
        assertEquals(0, parseOptionalSalePrice("0"))
        assertEquals(50, parseOptionalSalePrice(" 50 "))

        assertNull(parseOptionalDistanceMeters(""))
        assertNull(parseOptionalDistanceMeters("-10"))
        assertNull(parseOptionalDistanceMeters("abc"))
        assertNull(parseOptionalDistanceMeters("NaN"))
        assertNull(parseOptionalDistanceMeters("Infinity"))
        assertEquals(0f, parseOptionalDistanceMeters("0")!!, 0.001f)
        assertEquals(12.5f, parseOptionalDistanceMeters(" 12.5 ")!!, 0.001f)

        val selfId = UUID(50L, 1L)
        val objA = AreaSearchItem(
            localId = 1L,
            fullId = UUID(50L, 10L),
            name = "Chair",
            hoverText = null,
            ownerName = null,
            isAvatar = false,
            isAttachment = false,
            isScripted = false,
            isLight = false,
            worldPos = Vec3(128f, 128f, 30f),
            distanceMeters = 1f,
        )
        val otherAvatar = objA.copy(localId = 2L, fullId = UUID(50L, 20L), name = "Other", isAvatar = true)
        val selfAvatar = objA.copy(localId = 3L, fullId = selfId, name = "Self", isAvatar = true)

        val actionable = filterActionableAreaSearchTargets(listOf(objA, otherAvatar, selfAvatar), selfId)
        assertEquals(listOf(1L), actionable.map { it.localId })

        val scene = SceneStore()
        scene.putForTest(SimObject(localId = 1L, fullId = objA.fullId, pcode = PCode.PRIM, position = Vec3(128f, 128f, 30f)))
        scene.putForTest(SimObject(localId = 2L, fullId = otherAvatar.fullId, pcode = PCode.AVATAR, position = Vec3(129f, 128f, 30f)))

        // Selection pruning removes avatars, missing scene objects, and filtered-out items
        assertEquals(
            setOf(1L),
            pruneSelectedAreaSearchIds(
                selectedLocalIds = setOf(1L, 2L, 999L),
                displayedResults = listOf(objA, otherAvatar),
                scene = scene,
                selfId = selfId,
            ),
        )
        // Clearing scene prunes removed objects immediately
        scene.clear()
        assertEquals(
            emptySet<Long>(),
            pruneSelectedAreaSearchIds(
                selectedLocalIds = setOf(1L),
                displayedResults = listOf(objA),
                scene = scene,
                selfId = selfId,
            ),
        )

        // Creator hydration caps candidate count and skips objects that already have creatorId
        val bulkScene = SceneStore()
        val withCreatorId = UUID(60L, 1L)
        bulkScene.putForTest(SimObject(localId = 1L, fullId = withCreatorId, pcode = PCode.PRIM, position = Vec3(128f, 128f, 30f)))
        for (i in 2L..20L) {
            bulkScene.putForTest(
                SimObject(localId = i, fullId = UUID(60L, i), pcode = PCode.PRIM, position = Vec3(128f + i, 128f, 30f)),
            )
        }
        val candidates = collectCreatorHydrationCandidates(
            scene = bulkScene,
            referencePos = Vec3(128f, 128f, 30f),
            onlyAttachments = false,
            inspectLookup = { _, fid ->
                if (fid == withCreatorId) ObjectInspectInfo(objectId = withCreatorId, creatorId = UUID(70L, 1L)) else null
            },
            alreadyRequested = setOf(2L),
            maxCount = 5,
        )
        assertEquals(listOf(3L, 4L, 5L, 6L, 7L), candidates.map { it.first })
    }

    @Test
    fun filterSheetUpdatesBadgeFiltersForSaleCopyItemsAndResetsCleanly() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val session = app.host.session
        val cheapCopyId = UUID(20L, 1L)
        val expensiveNoCopyId = UUID(20L, 2L)

        session.scene.putForTest(
            SimObject(localId = 301L, fullId = cheapCopyId, pcode = PCode.PRIM, position = Vec3(130f, 128f, 30f)),
        )
        session.scene.putForTest(
            SimObject(localId = 302L, fullId = expensiveNoCopyId, pcode = PCode.PRIM, position = Vec3(135f, 128f, 30f)),
        )
        val inspectMap = mapOf(
            cheapCopyId to ObjectInspectInfo(
                objectId = cheapCopyId,
                ownerId = UUID(21L, 1L),
                nextOwnerMask = InventoryPermissions.PERM_COPY,
                saleType = InventorySaleType.COPY,
                salePrice = 40,
                name = "Copy Sofa",
                description = "Cozy blue sofa",
            ),
            expensiveNoCopyId to ObjectInspectInfo(
                objectId = expensiveNoCopyId,
                ownerId = UUID(21L, 2L),
                nextOwnerMask = InventoryPermissions.PERM_TRANSFER,
                saleType = InventorySaleType.ORIGINAL,
                salePrice = 150,
                name = "Luxury Table",
                description = "Oak dining table",
            ),
        )
        val hooks = AreaSearchActionCallbacks.forHost(app.host).copy(
            isConnected = { true },
            inspectLookupOverride = { _, fid -> fid?.let(inspectMap::get) },
        )

        composeRule.setContent {
            AreaSearchPanel(host = app.host, actionCallbacks = hooks)
        }
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runCatching {
                val _ = composeRule.onNodeWithText("2 matches in region", substring = true).assertExists()
                true
            }.getOrDefault(false)
        }
        val _ = composeRule.onNodeWithTag("area_search_results_list")
            .performScrollToNode(hasTestTag("area_search_row_301"))
        // Badge does not exist before any structured filter is set
        composeRule.onNodeWithTag("area_search_filter_badge", useUnmergedTree = true).assertDoesNotExist()
        val _ = composeRule.onNodeWithTag("area_search_sale_badge_301").assertExists()

        // Open filter sheet, enable For Sale, Copy, and Max Price 50, then Apply
        val _ = composeRule.onNodeWithTag("area_search_results_list")
            .performScrollToNode(hasTestTag("area_search_filter_button"))
        val _ = composeRule.onNodeWithTag("area_search_filter_button").assertHeightIsAtLeast(48.dp).performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("area_search_filter_sheet").assertExists()
        val _ = composeRule.onNodeWithTag("area_filter_perm_copy").performScrollTo().assertHeightIsAtLeast(48.dp)
            .performSemanticsAction(SemanticsActions.OnClick)
        val _ = composeRule.onNodeWithTag("area_filter_for_sale").performScrollTo().assertHeightIsAtLeast(48.dp)
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.onNodeWithTag("area_filter_max_price").performScrollTo().performTextInput("50")
        val _ = composeRule.onNodeWithTag("area_filter_apply").assertHeightIsAtLeast(48.dp)
            .performSemanticsAction(SemanticsActions.OnClick)

        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runCatching {
                val _ = composeRule.onNodeWithTag("area_search_filter_badge", useUnmergedTree = true).assertExists()
                val _ = composeRule.onNodeWithText("1 matches in region", substring = true).assertExists()
                true
            }.getOrDefault(false)
        }
        val _ = composeRule.onNodeWithTag("area_search_row_301").assertExists()
        composeRule.onNodeWithTag("area_search_row_302").assertDoesNotExist()
        // Badge shows 3 active filters (Copy, For Sale, Max Price)
        val _ = composeRule.onNodeWithText("3", useUnmergedTree = true).assertExists()

        // Reopen filter sheet and Reset Filters
        val _ = composeRule.onNodeWithTag("area_search_results_list")
            .performScrollToNode(hasTestTag("area_search_filter_button"))
        val _ = composeRule.onNodeWithTag("area_search_filter_button").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("area_filter_reset").performSemanticsAction(SemanticsActions.OnClick)
        val _ = composeRule.onNodeWithTag("area_filter_apply").performSemanticsAction(SemanticsActions.OnClick)

        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runCatching {
                composeRule.onNodeWithTag("area_search_filter_badge", useUnmergedTree = true).assertDoesNotExist()
                val _ = composeRule.onNodeWithText("2 matches in region", substring = true).assertExists()
                true
            }.getOrDefault(false)
        }
    }

    @Test
    fun multiSelectBulkActionsConfirmAndWireToCallbacksAndDisableWhenDisconnected() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val session = app.host.session
        val obj1Id = UUID(30L, 1L)
        val obj2Id = UUID(30L, 2L)
        val avatarId = UUID(30L, 3L)

        session.scene.putForTest(
            SimObject(localId = 401L, fullId = obj1Id, pcode = PCode.PRIM, position = Vec3(130f, 128f, 30f), text = "Sale Lamp"),
        )
        session.scene.putForTest(
            SimObject(localId = 402L, fullId = obj2Id, pcode = PCode.PRIM, position = Vec3(132f, 128f, 30f), text = "Stray Box"),
        )
        session.scene.putForTest(
            SimObject(localId = 403L, fullId = avatarId, pcode = PCode.AVATAR, position = Vec3(134f, 128f, 30f), text = "Bystander"),
        )

        val returnedIds = mutableListOf<Long>()
        val deletedIds = mutableListOf<Long>()
        val takenIds = mutableListOf<Long>()
        val boughtItems = mutableListOf<AreaSearchItem>()
        val mutedIds = mutableListOf<UUID>()
        val editedBatches = mutableListOf<List<Long>>()
        val inspectMap = mapOf(
            obj1Id to ObjectInspectInfo(
                objectId = obj1Id,
                saleType = InventorySaleType.COPY,
                salePrice = 25,
                name = "Sale Lamp",
            ),
            obj2Id to ObjectInspectInfo(
                objectId = obj2Id,
                name = "Stray Box",
            ),
        )
        val connectedHooks = AreaSearchActionCallbacks(
            isConnected = { true },
            onReturnObject = { returnedIds += it },
            onDeleteObject = { deletedIds += it },
            onTakeObject = { takenIds += it },
            onBuyObject = { item ->
                boughtItems += item
                BuyObjectResult.Sent(destinationFolderId = UUID(0L, 0L), notice = null)
            },
            onBlacklistObject = { id, name -> app.host.derenderPermanent(id, name) },
            onMuteObject = { id, _ -> mutedIds += id },
            onRequestObjectProperties = { _, _, _ -> },
            inspectLookupOverride = { _, fid -> fid?.let(inspectMap::get) },
        )

        composeRule.setContent {
            AreaSearchPanel(
                host = app.host,
                onEditObjects = { editedBatches += it },
                actionCallbacks = connectedHooks,
            )
        }
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runCatching {
                val _ = composeRule.onNodeWithText("3 matches in region", substring = true).assertExists()
                true
            }.getOrDefault(false)
        }

        // Enter Select mode; avatar has no checkbox; Select All selects only the 2 non-avatar objects
        val _ = composeRule.onNodeWithTag("area_search_select_toggle").assertHeightIsAtLeast(48.dp).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("area_search_select_checkbox_403").assertDoesNotExist()
        val _ = composeRule.onNodeWithTag("area_search_select_all").assertHeightIsAtLeast(48.dp).performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithText("2 selected").assertExists()
        val _ = composeRule.onNodeWithTag("area_search_bulk_action_bar").assertExists()

        // Edit passes both selectedLocalIds
        val _ = composeRule.onNodeWithTag("area_search_bulk_actions_row")
            .performScrollToNode(hasTestTag("area_search_bulk_edit"))
        val _ = composeRule.onNodeWithTag("area_search_bulk_edit").assertIsEnabled().performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(listOf(401L, 402L)), editedBatches)

        // Return shows confirmation dialog with count and dispatches both IDs
        val _ = composeRule.onNodeWithTag("area_search_bulk_actions_row")
            .performScrollToNode(hasTestTag("area_search_bulk_return"))
        val _ = composeRule.onNodeWithTag("area_search_bulk_return").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithText("Return 2 objects?").assertExists()
        val _ = composeRule.onNodeWithTag("area_search_confirm_action").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(401L, 402L), returnedIds)

        // Select All again -> Delete -> Confirm
        val _ = composeRule.onNodeWithTag("area_search_select_all").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("area_search_bulk_actions_row")
            .performScrollToNode(hasTestTag("area_search_bulk_delete"))
        val _ = composeRule.onNodeWithTag("area_search_bulk_delete").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithText("Delete 2 objects?").assertExists()
        val _ = composeRule.onNodeWithTag("area_search_confirm_action").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(401L, 402L), deletedIds)

        // Select All -> Take -> Confirm
        val _ = composeRule.onNodeWithTag("area_search_select_all").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("area_search_bulk_actions_row")
            .performScrollToNode(hasTestTag("area_search_bulk_take"))
        val _ = composeRule.onNodeWithTag("area_search_bulk_take").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithText("Take 2 objects?").assertExists()
        val _ = composeRule.onNodeWithTag("area_search_confirm_action").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(401L, 402L), takenIds)

        // Select single for-sale item 401 -> Buy shows L$25 in confirmation and dispatches buyObjectAsync
        val _ = composeRule.onNodeWithTag("area_search_results_list")
            .performScrollToNode(hasTestTag("area_search_row_401"))
        val _ = composeRule.onNodeWithTag("area_search_select_checkbox_401").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("area_search_bulk_actions_row")
            .performScrollToNode(hasTestTag("area_search_bulk_buy"))
        val _ = composeRule.onNodeWithTag("area_search_bulk_buy").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithText("Buy \"Sale Lamp\" (Copy) for L$ 25?").assertExists()
        val _ = composeRule.onNodeWithTag("area_search_confirm_action").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) { boughtItems.size == 1 }
        assertEquals(401L, boughtItems.single().localId)

        // Blacklist via real ViewerHost.derenderPermanent
        val _ = composeRule.onNodeWithTag("area_search_bulk_actions_row")
            .performScrollToNode(hasTestTag("area_search_bulk_blacklist"))
        val _ = composeRule.onNodeWithTag("area_search_bulk_blacklist").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("area_search_confirm_action").performClick()
        composeRule.waitForIdle()
        assertTrue(app.host.assetBlacklistStore.state.value.permanentEntries.any { it.id == obj1Id })

        // Mute via callback
        val _ = composeRule.onNodeWithTag("area_search_results_list")
            .performScrollToNode(hasTestTag("area_search_row_402"))
        val _ = composeRule.onNodeWithTag("area_search_select_checkbox_402").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("area_search_bulk_actions_row")
            .performScrollToNode(hasTestTag("area_search_bulk_mute"))
        val _ = composeRule.onNodeWithTag("area_search_bulk_mute").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("area_search_confirm_action").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(obj2Id), mutedIds)

        // Clear Selection empties selection and hides bulk action bar
        val _ = composeRule.onNodeWithTag("area_search_results_list")
            .performScrollToNode(hasTestTag("area_search_select_all"))
        val _ = composeRule.onNodeWithTag("area_search_select_all").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("area_search_clear_selection").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("area_search_bulk_action_bar").assertDoesNotExist()
    }

    @Test
    fun bulkActionsAreDisabledWhenDisconnected() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val session = app.host.session
        val objId = UUID(40L, 1L)
        session.scene.putForTest(
            SimObject(localId = 501L, fullId = objId, pcode = PCode.PRIM, position = Vec3(130f, 128f, 30f), text = "Statue"),
        )
        val forSaleInfo = ObjectInspectInfo(
            objectId = objId,
            name = "Statue",
            saleType = 2,
            salePrice = 50,
        )

        val hooks = AreaSearchActionCallbacks.forHost(app.host).copy(
            isConnected = { false },
            inspectLookupOverride = { _, fid -> if (fid == objId) forSaleInfo else null },
        )

        composeRule.setContent {
            AreaSearchPanel(host = app.host, actionCallbacks = hooks)
        }
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runCatching {
                val _ = composeRule.onNodeWithTag("area_search_row_501").assertExists()
                true
            }.getOrDefault(false)
        }

        // Disconnected: row Buy chip must be disabled
        val _ = composeRule.onNodeWithTag("area_search_buy_501").assertIsNotEnabled()

        // Disconnected: bulk action buttons must be disabled
        val _ = composeRule.onNodeWithTag("area_search_select_toggle").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("area_search_select_all").performClick()
        composeRule.waitForIdle()
        for (tag in listOf(
            "area_search_bulk_return",
            "area_search_bulk_delete",
            "area_search_bulk_take",
            "area_search_bulk_buy",
            "area_search_bulk_edit",
            "area_search_bulk_blacklist",
            "area_search_bulk_mute",
        )) {
            val _ = composeRule.onNodeWithTag("area_search_bulk_actions_row")
                .performScrollToNode(hasTestTag(tag))
            val _ = composeRule.onNodeWithTag(tag).assertIsNotEnabled()
        }
    }

    @Test
    fun selectAllRespectsVisible150RowCap() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val session = app.host.session
        for (i in 1..155) {
            session.scene.putForTest(
                SimObject(
                    localId = 1_000L + i,
                    fullId = UUID(50L, i.toLong()),
                    pcode = PCode.PRIM,
                    position = Vec3(128f + i * 0.1f, 128f, 30f),
                    text = "Prim $i",
                ),
            )
        }

        val hooks = AreaSearchActionCallbacks.forHost(app.host).copy(isConnected = { true })
        composeRule.setContent {
            AreaSearchPanel(host = app.host, actionCallbacks = hooks)
        }
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runCatching {
                val _ = composeRule.onNodeWithTag("area_search_row_1001").assertExists()
                true
            }.getOrDefault(false)
        }

        val _ = composeRule.onNodeWithTag("area_search_select_toggle").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("area_search_select_all").performClick()
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("area_search_selected_count").assertTextEquals("150 selected")
    }

    @Test
    fun bulkConfirmHandlesDisconnectAndIllegalStateExceptionGracefully() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val session = app.host.session
        val objId = UUID(51L, 1L)
        session.scene.putForTest(
            SimObject(localId = 701L, fullId = objId, pcode = PCode.PRIM, position = Vec3(130f, 128f, 30f), text = "Crate"),
        )

        var connected = true
        val hooks = AreaSearchActionCallbacks.forHost(app.host).copy(
            isConnected = { connected },
            onReturnObject = { throw IllegalStateException("Not connected") },
        )

        composeRule.setContent {
            AreaSearchPanel(host = app.host, actionCallbacks = hooks)
        }
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runCatching {
                val _ = composeRule.onNodeWithTag("area_search_row_701").assertExists()
                true
            }.getOrDefault(false)
        }

        val _ = composeRule.onNodeWithTag("area_search_select_toggle").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("area_search_select_all").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("area_search_bulk_return").performClick()
        composeRule.waitForIdle()

        // Confirm throws IllegalStateException from session: must not crash and must show status
        val _ = composeRule.onNodeWithTag("area_search_confirm_action").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("area_search_results_list")
            .performScrollToNode(hasTestTag("area_search_bulk_status"))
        val _ = composeRule.onNodeWithTag("area_search_bulk_status").assertExists()

        // Re-open confirm dialog, then disconnect before clicking confirm
        val _ = composeRule.onNodeWithTag("area_search_bulk_return").performClick()
        composeRule.waitForIdle()
        connected = false
        val _ = composeRule.onNodeWithTag("area_search_confirm_action").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("area_search_results_list")
            .performScrollToNode(hasTestTag("area_search_bulk_status"))
        val _ = composeRule.onNodeWithTag("area_search_bulk_status").assertExists()
    }

    @Test
    fun creatorQueryHydratesMissingCreatorMetadataInBoundedBatches() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val session = app.host.session
        val objId = UUID(41L, 1L)
        session.scene.putForTest(
            SimObject(localId = 601L, fullId = objId, pcode = PCode.PRIM, position = Vec3(130f, 128f, 30f), text = "Mystery Prim"),
        )

        val requestedProps = mutableListOf<Triple<Long, UUID?, Boolean>>()
        val hooks = AreaSearchActionCallbacks.forHost(app.host).copy(
            isConnected = { true },
            onRequestObjectProperties = { lid, fid, force -> requestedProps += Triple(lid, fid, force) },
        )

        composeRule.setContent {
            AreaSearchPanel(host = app.host, actionCallbacks = hooks)
        }
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runCatching {
                val _ = composeRule.onNodeWithTag("area_search_row_601").assertExists()
                true
            }.getOrDefault(false)
        }

        val _ = composeRule.onNodeWithTag("area_search_filter_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("area_filter_creator").performScrollTo().performTextInput("Alpha")
        val _ = composeRule.onNodeWithTag("area_filter_apply").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("area_search_filter_sheet").assertDoesNotExist()
        val _ = composeRule.onNodeWithTag("area_search_filter_badge", useUnmergedTree = true).assertExists()

        composeRule.waitUntil(timeoutMillis = 5_000L) {
            requestedProps.any { it.first == 601L && it.second == objId && it.third }
        }
    }

    @Test
    fun emptyStateDistinguishesOfflineFilteredResetAndConnectedEmptyRegion() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val session = app.host.session
        val stateField = ViewerSession::class.java.getDeclaredField("_state")
        stateField.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        val stateFlow = stateField.get(session) as MutableStateFlow<ConnectionState>

        // 1. Disconnected with empty scene -> StateBlockKind.OFFLINE
        stateFlow.value = ConnectionState.DISCONNECTED
        composeRule.setContent {
            AreaSearchPanel(host = app.host)
        }
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("area_search_results_list")
            .performScrollToNode(hasTestTag("area_search_empty_state"))
        val _ = composeRule.onNodeWithTag("area_search_empty_state").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("linkpoint_state_block_offline").assertIsDisplayed()
        val _ = composeRule.onNodeWithText("Connect to a region to search nearby objects and residents.").assertIsDisplayed()

        // 2. Connected with empty scene -> connected empty-region copy and Refresh CTA
        stateFlow.value = ConnectionState.CONNECTED
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("linkpoint_state_block_empty").assertIsDisplayed()
        val _ = composeRule.onNodeWithText("No objects or residents detected in this region yet.").assertIsDisplayed()
        val _ = composeRule.onNodeWithText("Refresh").assertIsDisplayed()

        // 3. Connected with an object filtered out by search -> Reset Filters CTA restores results
        session.scene.putForTest(
            SimObject(
                localId = 701L,
                fullId = UUID(71L, 1L),
                pcode = PCode.PRIM,
                position = Vec3(130f, 128f, 30f),
                text = "Crystal Fountain",
            ),
        )
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runCatching {
                val _ = composeRule.onNodeWithTag("area_search_row_701").assertExists()
                true
            }.getOrDefault(false)
        }

        val _ = composeRule.onNodeWithTag("area_search_results_list")
            .performScrollToNode(hasTestTag("area_search_input"))
        composeRule.onNodeWithTag("area_search_input").performTextInput("NoMatchingTerm")
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runCatching {
                val _ = composeRule.onNodeWithTag("area_search_empty_state").assertExists()
                true
            }.getOrDefault(false)
        }
        val _ = composeRule.onNodeWithTag("area_search_input_clear")
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithTag("area_search_results_list")
            .performScrollToNode(hasTestTag("area_search_empty_state"))
        val _ = composeRule.onNodeWithText("No matching objects or residents nearby.").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("linkpoint_state_block_primary_cta")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runCatching {
                val _ = composeRule.onNodeWithTag("area_search_row_701").assertExists()
                true
            }.getOrDefault(false)
        }
    }

    @Test
    fun filterSheetAppliesObjectFlagsClickActionDistanceBoundsExclusionsAndResets() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val session = app.host.session
        val physCloseId = UUID(71L, 1L)
        val buyMidId = UUID(71L, 2L)
        val lockedFarId = UUID(71L, 3L)

        // 5 m away, Physical + ClickAction.SIT
        session.scene.putForTest(
            SimObject(
                localId = 801L,
                fullId = physCloseId,
                pcode = PCode.PRIM,
                position = Vec3(133f, 128f, 30f),
                updateFlags = 0x00000001L,
                clickAction = ClickAction.SIT,
                text = "Physics Ball",
            ),
        )
        // 25 m away, Phantom + ClickAction.BUY
        session.scene.putForTest(
            SimObject(
                localId = 802L,
                fullId = buyMidId,
                pcode = PCode.PRIM,
                position = Vec3(153f, 128f, 30f),
                updateFlags = 0x00000400L,
                clickAction = ClickAction.BUY,
                text = "Phantom Vendor",
            ),
        )
        // 150 m away, Locked + ClickAction.BUY
        session.scene.putForTest(
            SimObject(
                localId = 803L,
                fullId = lockedFarId,
                pcode = PCode.PRIM,
                position = Vec3(128f, 128f, 180f),
                clickAction = ClickAction.BUY,
                text = "Locked Skybox Vendor",
            ),
        )
        val inspectMap = mapOf(
            lockedFarId to ObjectInspectInfo(
                objectId = lockedFarId,
                ownerMask = ObjectPermissionsLogic.PERM_COPY,
                name = "Locked Skybox Vendor",
            ),
        )
        val hooks = AreaSearchActionCallbacks.forHost(app.host).copy(
            isConnected = { true },
            inspectLookupOverride = { _, fid -> fid?.let(inspectMap::get) },
        )

        composeRule.setContent {
            AreaSearchPanel(host = app.host, actionCallbacks = hooks)
        }
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runCatching {
                val _ = composeRule.onNodeWithText("3 matches in region", substring = true).assertExists()
                true
            }.getOrDefault(false)
        }

        // Open filter sheet
        val _ = composeRule.onNodeWithTag("area_search_filter_button").performClick()
        composeRule.waitForIdle()

        // Toggling Exclude Physical clears conflicting Include Physical
        val _ = composeRule.onNodeWithTag("area_filter_flag_physical").performScrollTo().assertHeightIsAtLeast(48.dp)
            .performSemanticsAction(SemanticsActions.OnClick)
        val _ = composeRule.onNodeWithTag("area_filter_flag_physical").assertIsSelected()
        val _ = composeRule.onNodeWithTag("area_filter_exclude_physical").performScrollTo().assertHeightIsAtLeast(48.dp)
            .performSemanticsAction(SemanticsActions.OnClick)
        val _ = composeRule.onNodeWithTag("area_filter_exclude_physical").assertIsSelected()
        val _ = composeRule.onNodeWithTag("area_filter_flag_physical").performScrollTo().assertIsNotSelected()

        // Enable Phantom flag, Click Action = Buy, and custom distance band 10..100 m
        val _ = composeRule.onNodeWithTag("area_filter_flag_phantom").performScrollTo().assertHeightIsAtLeast(48.dp)
            .performSemanticsAction(SemanticsActions.OnClick)
        val _ = composeRule.onNodeWithTag("area_filter_click_action").performScrollTo().assertHeightIsAtLeast(48.dp)
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("area_filter_click_action_buy").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("area_filter_min_distance").performScrollTo().performTextInput("10")
        composeRule.onNodeWithTag("area_filter_max_distance").performScrollTo().performTextInput("100")

        val _ = composeRule.onNodeWithTag("area_filter_apply").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runCatching {
                val _ = composeRule.onNodeWithText("1 matches within 100 m", substring = true).assertExists()
                true
            }.getOrDefault(false)
        }
        val _ = composeRule.onNodeWithTag("area_search_row_802").assertExists()
        composeRule.onNodeWithTag("area_search_row_801").assertDoesNotExist()
        composeRule.onNodeWithTag("area_search_row_803").assertDoesNotExist()
        // Badge shows 5 active filters (Phantom, Click Action, Min, Max, Exclude Physical)
        val _ = composeRule.onNodeWithText("5", useUnmergedTree = true).assertExists()

        // Reopen, reset, and apply -> all 3 objects return and badge clears
        val _ = composeRule.onNodeWithTag("area_search_results_list")
            .performScrollToNode(hasTestTag("area_search_filter_button"))
        val _ = composeRule.onNodeWithTag("area_search_filter_button").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("area_filter_reset").performSemanticsAction(SemanticsActions.OnClick)
        val _ = composeRule.onNodeWithTag("area_filter_apply").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runCatching {
                composeRule.onNodeWithTag("area_search_filter_badge", useUnmergedTree = true).assertDoesNotExist()
                val _ = composeRule.onNodeWithText("3 matches in region", substring = true).assertExists()
                true
            }.getOrDefault(false)
        }
    }
}
