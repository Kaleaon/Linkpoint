package app.linkpoint.viewer.ui

import android.app.Application
import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.model.AvatarName
import app.linkpoint.core.model.ObjectPropertiesInfo
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.Vec3
import app.linkpoint.viewer.R
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.data.Prefs
import app.linkpoint.viewer.theme.LayoutPacks
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.NavChrome
import app.linkpoint.viewer.theme.Palettes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.UUID

/**
 * Behavioral Robolectric Compose UI and logic tests for the docked Animation Explorer panel,
 * verifying presentation mode, source/owner/priority resolution, Hide owned filtering,
 * Unknown source graceful degradation, offline safety, >= 48dp touch targets, and AO preservation.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class AnimationExplorerComposeRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun createHost(prefsName: String): ViewerHost {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val sp = app.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
        val _ = sp.edit().clear().commit()
        return ViewerHost(app, Prefs(sp))
    }

    @Test
    fun animationExplorerToolUsesDockedViewportPresentationMode() {
        assertEquals(
            WorldToolPresentationMode.DOCKED_VIEWPORT,
            ActiveWorldTool.ANIMATION_EXPLORER.presentationMode,
        )
    }

    @Test
    fun logicResolvesSourceNamesOwnersPriorityOwnershipAndUnknownSourceGracefully() {
        val scene = SceneStore()
        val selfId = UUID.randomUUID()
        val otherOwnerId = UUID.randomUUID()
        val danceBallId = UUID.randomUUID()
        val aoHudId = UUID.randomUUID()
        val danceAnimId = UUID.randomUUID()
        val aoAnimId = UUID.randomUUID()
        val unknownAnimId = UUID.randomUUID()

        scene.putForTest(
            SimObject(
                localId = 10L,
                fullId = selfId,
                parentId = 0L,
                pcode = PCode.AVATAR,
                position = Vec3.ZERO,
                rotation = Quat.IDENTITY,
                scale = Vec3(0.45f, 0.6f, 1.8f),
            ),
        )
        scene.putForTest(
            SimObject(
                localId = 11L,
                fullId = aoHudId,
                parentId = 10L, // Worn by self avatar
                pcode = 9,
                position = Vec3.ZERO,
                rotation = Quat.IDENTITY,
                scale = Vec3(0.1f, 0.1f, 0.1f),
            ),
        )

        val entries = listOf(
            SceneStore.RecentAnimationEntry(danceAnimId, 1, danceBallId, 10_000L, active = true),
            SceneStore.RecentAnimationEntry(aoAnimId, 2, aoHudId, 9_000L, active = true),
            SceneStore.RecentAnimationEntry(unknownAnimId, 3, null, 8_000L, active = false),
        )
        val props = mapOf(
            danceBallId to ObjectPropertiesInfo(
                objectId = danceBallId,
                name = "Club Pulse Dance Ball",
                ownerId = otherOwnerId,
            ),
            aoHudId to ObjectPropertiesInfo(
                objectId = aoHudId,
                name = "Vista Bento AO HUD",
                ownerId = selfId,
            ),
        )
        val avatarNames = mapOf(
            otherOwnerId to AvatarName(
                agentId = otherOwnerId,
                username = "dj.nova",
                displayName = "DJ Nova",
                legacyFirstName = "DJ",
                legacyLastName = "Nova",
            ),
        )
        val priorities = mapOf(danceAnimId to 4, aoAnimId to 4, unknownAnimId to 2)

        val rows = AnimationExplorerLogic.buildRows(
            entries = entries,
            selfId = selfId,
            scene = scene,
            objectProperties = props,
            objectOwners = emptyMap(),
            avatarNames = avatarNames,
            activePreviewAnimId = null,
            blacklistedIds = emptySet(),
            priorityLookup = { priorities[it] },
            unknownSourceLabel = "Unknown source",
        )

        assertEquals(3, rows.size)
        val danceRow = rows[0]
        assertEquals("Club Pulse Dance Ball", danceRow.sourceName)
        assertEquals("DJ Nova", danceRow.ownerName)
        assertEquals(4, danceRow.priority)
        assertFalse(danceRow.isOwnedBySelf)
        assertTrue(danceRow.canRevokeOrBlacklist)

        val aoRow = rows[1]
        assertEquals("Vista Bento AO HUD", aoRow.sourceName)
        assertTrue(aoRow.isOwnedBySelf)

        val unknownRow = rows[2]
        assertEquals("Unknown source", unknownRow.sourceName)
        assertFalse(unknownRow.hasKnownSource)
        assertFalse(unknownRow.canRevokeOrBlacklist)
        assertEquals(2, unknownRow.priority)

        // Filtering: ACTIVE + hideOwned leaves only Club Pulse Dance Ball
        val activeNonOwned = AnimationExplorerLogic.filterRows(rows, AnimationExplorerTab.ACTIVE, hideOwned = true)
        assertEquals(listOf(danceAnimId), activeNonOwned.map { it.animationId })

        // Filtering: RECENT + showOwned returns all 3
        val allRecent = AnimationExplorerLogic.filterRows(rows, AnimationExplorerTab.RECENT, hideOwned = false)
        assertEquals(3, allRecent.size)
    }

    @Test
    fun dockedPanelFiltersOwnedRowsEnforces48dpTargetsAndHandlesActionsAndUnknownSource() {
        val danceAnimId = UUID.randomUUID()
        val aoAnimId = UUID.randomUUID()
        val unknownAnimId = UUID.randomUUID()
        val danceObjId = UUID.randomUUID()
        val aoObjId = UUID.randomUUID()

        val sampleRows = listOf(
            AnimationExplorerRow(
                key = "dance",
                animationId = danceAnimId,
                sequenceId = 1,
                sourceObjectId = danceObjId,
                sourceName = "Club Pulse Dance Ball",
                hasKnownSource = true,
                ownerName = null,
                isOwnedBySelf = false,
                isSourceAvatar = false,
                priority = 4,
                active = true,
                startedAtMs = 1_000L,
                isPreviewing = false,
                isBlacklisted = false,
                canRevokeOrBlacklist = true,
            ),
            AnimationExplorerRow(
                key = "ao",
                animationId = aoAnimId,
                sequenceId = 2,
                sourceObjectId = aoObjId,
                sourceName = "Vista Bento AO HUD",
                hasKnownSource = true,
                ownerName = null,
                isOwnedBySelf = true,
                isSourceAvatar = false,
                priority = 4,
                active = true,
                startedAtMs = 2_000L,
                isPreviewing = false,
                isBlacklisted = false,
                canRevokeOrBlacklist = true,
            ),
            AnimationExplorerRow(
                key = "unknown",
                animationId = unknownAnimId,
                sequenceId = 3,
                sourceObjectId = null,
                sourceName = "Unknown source",
                hasKnownSource = false,
                ownerName = null,
                isOwnedBySelf = false,
                isSourceAvatar = false,
                priority = 2,
                active = false,
                startedAtMs = 500L,
                isPreviewing = false,
                isBlacklisted = false,
                canRevokeOrBlacklist = false,
            ),
        )

        var tab by mutableStateOf(AnimationExplorerTab.ACTIVE)
        var hideOwned by mutableStateOf(false)
        var expandedKey by mutableStateOf<String?>(null)
        var status by mutableStateOf<String?>(null)
        var stoppedIds = mutableListOf<UUID>()
        var revokedPairs = mutableListOf<Pair<UUID, UUID?>>()
        var blacklistedIds = mutableListOf<UUID>()
        var previewedIds = mutableListOf<UUID>()

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                AnimationExplorerPanelContent(
                    rows = sampleRows,
                    isConnected = true,
                    selectedTab = tab,
                    onSelectTab = { tab = it },
                    hideOwned = hideOwned,
                    onToggleHideOwned = { hideOwned = it },
                    expandedRowKey = expandedKey,
                    onToggleExpandRow = { key -> expandedKey = if (expandedKey == key) null else key },
                    statusMessage = status,
                    nowMs = 121_000L,
                    collapsed = false,
                    onToggleCollapsed = {},
                    embeddedInSheet = true,
                    onClose = {},
                    onPreview = {
                        previewedIds += it.animationId
                        status = "Previewing ${it.sourceName}"
                    },
                    onStop = {
                        stoppedIds += it.animationId
                        status = "Stopped 1 animation from ${it.sourceName}"
                    },
                    onStopAndRevoke = {
                        revokedPairs += it.animationId to it.sourceObjectId
                        status = "Stopped & revoked ${it.sourceName}"
                    },
                    onBlacklist = {
                        it.sourceObjectId?.let { id -> blacklistedIds += id }
                        status = "Blacklisted ${it.sourceName}"
                    },
                )
            }
        }

        val _ = composeRule.onNodeWithTag("animation_explorer_panel").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("animation_explorer_tab_active").assertHeightIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithTag("animation_explorer_tab_recent").assertHeightIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithTag("animation_explorer_hide_owned_toggle").assertHeightIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithText("Vista Bento AO HUD").assertIsDisplayed()

        // Toggle Hide owned -> hides Vista Bento AO HUD
        val _ = composeRule.onNodeWithTag("animation_explorer_hide_owned_toggle").performClick()
        composeRule.onNodeWithText("Vista Bento AO HUD").assertDoesNotExist()
        val _ = composeRule.onNodeWithText("Club Pulse Dance Ball").assertIsDisplayed()

        // Expand Club Pulse Dance Ball -> verify 48dp inline action pills and invoke actions
        val _ = composeRule.onNodeWithTag("animation_explorer_row_$danceAnimId").performClick()
        val _ = composeRule.onNodeWithTag("animation_explorer_action_preview_$danceAnimId")
            .assertHeightIsAtLeast(48.dp)
            .assertIsEnabled()
            .performClick()
        val _ = composeRule.onNodeWithTag("animation_explorer_action_stop_$danceAnimId")
            .assertHeightIsAtLeast(48.dp)
            .assertIsEnabled()
            .performClick()
        val _ = composeRule.onNodeWithTag("animation_explorer_action_stop_revoke_$danceAnimId")
            .assertHeightIsAtLeast(48.dp)
            .assertIsEnabled()
            .performClick()
        val _ = composeRule.onNodeWithTag("animation_explorer_action_blacklist_$danceAnimId")
            .assertHeightIsAtLeast(48.dp)
            .assertIsEnabled()
            .performClick()

        assertEquals(listOf(danceAnimId), previewedIds)
        assertEquals(listOf(danceAnimId), stoppedIds)
        assertEquals(listOf(danceAnimId to danceObjId), revokedPairs)
        assertEquals(listOf(danceObjId), blacklistedIds)
        val _ = composeRule.onNodeWithTag("animation_explorer_status")
            .assertIsDisplayed()
            .assertTextContains("Blacklisted Club Pulse Dance Ball")

        // Switch to Recent tab and expand Unknown source -> Stop & Revoke and Blacklist disabled, Preview enabled
        val _ = composeRule.onNodeWithTag("animation_explorer_tab_recent").performClick()
        val _ = composeRule.onNodeWithTag("animation_explorer_row_$unknownAnimId").performClick()
        val _ = composeRule.onNodeWithTag("animation_explorer_action_preview_$unknownAnimId").assertIsEnabled()
        val _ = composeRule.onNodeWithTag("animation_explorer_action_stop_revoke_$unknownAnimId").assertIsNotEnabled()
        val _ = composeRule.onNodeWithTag("animation_explorer_action_blacklist_$unknownAnimId").assertIsNotEnabled()
    }

    @Test
    fun offlinePanelDisablesPacketActionsAndSingleStopPreservesClientAo() {
        val host = createHost("animation_explorer_offline_ao_test")
        host.setAoEnabled(true)
        assertTrue(host.aoProfile.value.enabled)

        // Single-item explorer stop/revoke must NOT pause client-side AO
        val animId = UUID.randomUUID()
        val objId = UUID.randomUUID()
        val stopRes = host.stopSingleAnimationForExplorer(animId)
        assertTrue(stopRes.offline)
        assertTrue("Single animation stop must not pause client AO", host.aoProfile.value.enabled)

        val revokeRes = host.stopAndRevokeAnimationSourceForExplorer(animId, objId)
        assertTrue(revokeRes.offline)
        assertTrue("Single animation revoke must not pause client AO", host.aoProfile.value.enabled)

        // Blacklisting via ViewerHost persists into AssetBlacklistStore
        val added = host.blacklistAnimationSource(objId, "Griefing Orb")
        assertTrue(added)
        assertTrue(objId in host.assetBlacklist.value)

        // Offline UI renders offline status and disables Stop / Stop & Revoke
        val row = AnimationExplorerRow(
            key = "offline_row",
            animationId = animId,
            sequenceId = 1,
            sourceObjectId = objId,
            sourceName = "Griefing Orb",
            hasKnownSource = true,
            ownerName = null,
            isOwnedBySelf = false,
            isSourceAvatar = false,
            priority = 4,
            active = true,
            startedAtMs = 1_000L,
            isPreviewing = false,
            isBlacklisted = false,
            canRevokeOrBlacklist = true,
        )
        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                AnimationExplorerPanelContent(
                    rows = listOf(row),
                    isConnected = false,
                    selectedTab = AnimationExplorerTab.ACTIVE,
                    onSelectTab = {},
                    hideOwned = false,
                    onToggleHideOwned = {},
                    expandedRowKey = "offline_row",
                    onToggleExpandRow = {},
                    statusMessage = null,
                    nowMs = 2_000L,
                    collapsed = false,
                    onToggleCollapsed = {},
                    embeddedInSheet = true,
                    onClose = {},
                    onPreview = {},
                    onStop = {},
                    onStopAndRevoke = {},
                    onBlacklist = {},
                )
            }
        }
        val _ = composeRule.onNodeWithTag("animation_explorer_status")
            .assertIsDisplayed()
            .assertTextContains("Offline", substring = true)
        val _ = composeRule.onNodeWithTag("animation_explorer_action_stop_$animId").assertIsNotEnabled()
        val _ = composeRule.onNodeWithTag("animation_explorer_action_stop_revoke_$animId").assertIsNotEnabled()
        val _ = composeRule.onNodeWithTag("animation_explorer_action_preview_$animId").assertIsEnabled()
    }

    @Test
    fun avatarHealthSheetExposesAnimationExplorerLaunchRow() {
        val host = createHost("avatar_health_launch_explorer_test")
        var openedExplorer = 0

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                AvatarHealthSheet(
                    host = host,
                    onResetSkeleton = {},
                    onClose = {},
                    embeddedInSheet = true,
                    onOpenAnimationExplorer = { openedExplorer++ },
                )
            }
        }

        val _ = composeRule.onNodeWithTag("avatar_health_open_animation_explorer")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        assertEquals(1, openedExplorer)
    }

    @Test
    fun emptyActiveAndRecentStatesRenderSharedStateBlock() {
        var tab by mutableStateOf(AnimationExplorerTab.ACTIVE)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                AnimationExplorerPanelContent(
                    rows = emptyList(),
                    isConnected = true,
                    selectedTab = tab,
                    onSelectTab = { tab = it },
                    hideOwned = false,
                    onToggleHideOwned = {},
                    expandedRowKey = null,
                    onToggleExpandRow = {},
                    statusMessage = null,
                    nowMs = 10_000L,
                    collapsed = false,
                    onToggleCollapsed = {},
                    embeddedInSheet = true,
                    onClose = {},
                    onPreview = {},
                    onStop = {},
                    onStopAndRevoke = {},
                    onBlacklist = {},
                )
            }
        }

        val _ = composeRule.onNodeWithTag("animation_explorer_empty").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("linkpoint_state_block_empty").assertIsDisplayed()
        val _ = composeRule.onNodeWithText("No active animations").assertIsDisplayed()

        val _ = composeRule.onNodeWithTag("animation_explorer_tab_recent").performClick()
        val _ = composeRule.onNodeWithTag("animation_explorer_empty").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("linkpoint_state_block_empty").assertIsDisplayed()
        val _ = composeRule.onNodeWithText("No recent animations recorded").assertIsDisplayed()
    }

    @Test
    fun tabsRemainVisibleOnLcarsSplitFrameLayoutPack() {
        var tab by mutableStateOf(AnimationExplorerTab.ACTIVE)
        val lcarsLayout = LayoutPacks.ALL.first { it.navChrome == NavChrome.LCARS_SPLIT_FRAME }

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = lcarsLayout) {
                AnimationExplorerPanelContent(
                    rows = emptyList(),
                    isConnected = true,
                    selectedTab = tab,
                    onSelectTab = { tab = it },
                    hideOwned = false,
                    onToggleHideOwned = {},
                    expandedRowKey = null,
                    onToggleExpandRow = {},
                    statusMessage = null,
                    nowMs = 10_000L,
                    collapsed = false,
                    onToggleCollapsed = {},
                    embeddedInSheet = true,
                    onClose = {},
                    onPreview = {},
                    onStop = {},
                    onStopAndRevoke = {},
                    onBlacklist = {},
                )
            }
        }

        val _ = composeRule.onNodeWithTag("themed_segmented_subview_bar").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("animation_explorer_tab_active")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithTag("animation_explorer_tab_recent")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        assertEquals(AnimationExplorerTab.RECENT, tab)
    }

    @Test
    fun compactWidthWrapsExpandedRowActionsAndPreserves48dpTargets() {
        val animId = UUID.randomUUID()
        val objId = UUID.randomUUID()
        val row = AnimationExplorerRow(
            key = "compact_row",
            animationId = animId,
            sequenceId = 1,
            sourceObjectId = objId,
            sourceName = "Club Pulse Dance Ball",
            hasKnownSource = true,
            ownerName = "DJ Nova",
            isOwnedBySelf = false,
            isSourceAvatar = false,
            priority = 4,
            active = true,
            startedAtMs = 1_000L,
            isPreviewing = false,
            isBlacklisted = false,
            canRevokeOrBlacklist = true,
        )

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density = baseDensity.density, fontScale = 1.5f),
            ) {
                LinkpointTheme(palette = Palettes.ALL.first()) {
                    Box(modifier = Modifier.width(220.dp)) {
                        AnimationExplorerPanelContent(
                            rows = listOf(row),
                            isConnected = true,
                            selectedTab = AnimationExplorerTab.ACTIVE,
                            onSelectTab = {},
                            hideOwned = false,
                            onToggleHideOwned = {},
                            expandedRowKey = "compact_row",
                            onToggleExpandRow = {},
                            statusMessage = null,
                            nowMs = 5_000L,
                            collapsed = false,
                            onToggleCollapsed = {},
                            embeddedInSheet = true,
                            onClose = {},
                            onPreview = {},
                            onStop = {},
                            onStopAndRevoke = {},
                            onBlacklist = {},
                        )
                    }
                }
            }
        }

        val _ = composeRule.onNodeWithTag("animation_explorer_tab_active")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithTag("animation_explorer_tab_recent")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithTag("animation_explorer_hide_owned_toggle")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)

        val actionTags = listOf(
            "animation_explorer_action_preview_$animId",
            "animation_explorer_action_stop_$animId",
            "animation_explorer_action_stop_revoke_$animId",
            "animation_explorer_action_blacklist_$animId",
        )
        val bounds = actionTags.map { tag ->
            val node = composeRule.onNodeWithTag(tag)
            val _ = node.assertIsDisplayed().assertHeightIsAtLeast(48.dp)
            node.getBoundsInRoot()
        }
        val distinctRows = bounds.map { it.top.value.toInt() }.distinct()
        assertTrue(
            "Expected expanded action buttons to wrap onto multiple lines at compact width, got tops=$distinctRows",
            distinctRows.size >= 2,
        )
        bounds.forEach { rect ->
            assertTrue(
                "Expected action button right edge (${rect.right}) to fit within 220dp panel",
                rect.right <= 220.dp,
            )
        }
    }

    @Test
    fun tabsExposeSelectableGroupAndRowDisclosureExposesStateWithoutNestingQuickStop() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val animId = UUID.randomUUID()
        val objId = UUID.randomUUID()
        val sampleRow = AnimationExplorerRow(
            key = "dance",
            animationId = animId,
            sequenceId = 1,
            sourceObjectId = objId,
            sourceName = "Club Pulse Dance Ball",
            hasKnownSource = true,
            ownerName = "DJ Nova",
            isOwnedBySelf = false,
            isSourceAvatar = false,
            priority = 4,
            active = true,
            startedAtMs = 1_000L,
            isPreviewing = false,
            isBlacklisted = false,
            canRevokeOrBlacklist = true,
        )

        var selectedTab by mutableStateOf(AnimationExplorerTab.ACTIVE)
        var expandedKey by mutableStateOf<String?>(null)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                AnimationExplorerPanelContent(
                    rows = listOf(sampleRow),
                    isConnected = true,
                    selectedTab = selectedTab,
                    onSelectTab = { selectedTab = it },
                    hideOwned = false,
                    onToggleHideOwned = {},
                    expandedRowKey = expandedKey,
                    onToggleExpandRow = { key -> expandedKey = if (expandedKey == key) null else key },
                    statusMessage = null,
                    nowMs = 121_000L,
                    collapsed = false,
                    onToggleCollapsed = {},
                    embeddedInSheet = true,
                    onClose = {},
                    onPreview = {},
                    onStop = {},
                    onStopAndRevoke = {},
                    onBlacklist = {},
                )
            }
        }

        val tabsContainer = composeRule.onNodeWithTag("animation_explorer_tabs").fetchSemanticsNode()
        assertTrue(
            "Tabs wrapper should contain a SelectableGroup container",
            hasDescendantMatching(tabsContainer) { node ->
                node.config.contains(SemanticsProperties.SelectableGroup)
            },
        )

        val activeTabBefore = composeRule.onNodeWithTag("animation_explorer_tab_active").fetchSemanticsNode()
        val recentTabBefore = composeRule.onNodeWithTag("animation_explorer_tab_recent").fetchSemanticsNode()
        assertEquals(Role.Tab, activeTabBefore.config.getOrNull(SemanticsProperties.Role))
        assertEquals(Role.Tab, recentTabBefore.config.getOrNull(SemanticsProperties.Role))
        assertEquals(true, activeTabBefore.config.getOrNull(SemanticsProperties.Selected))
        assertEquals(false, recentTabBefore.config.getOrNull(SemanticsProperties.Selected))

        val _ = composeRule.onNodeWithTag("animation_explorer_tab_recent").performClick()
        val activeTabAfter = composeRule.onNodeWithTag("animation_explorer_tab_active").fetchSemanticsNode()
        val recentTabAfter = composeRule.onNodeWithTag("animation_explorer_tab_recent").fetchSemanticsNode()
        assertEquals(false, activeTabAfter.config.getOrNull(SemanticsProperties.Selected))
        assertEquals(true, recentTabAfter.config.getOrNull(SemanticsProperties.Selected))

        val _ = composeRule.onNodeWithTag("animation_explorer_tab_active").performClick()

        val rowCollapsed = composeRule.onNodeWithTag("animation_explorer_row_$animId").fetchSemanticsNode()
        assertEquals(Role.Button, rowCollapsed.config.getOrNull(SemanticsProperties.Role))
        assertEquals(
            app.getString(R.string.world_action_accordion_collapsed),
            rowCollapsed.config.getOrNull(SemanticsProperties.StateDescription),
        )
        assertEquals(
            app.getString(R.string.world_sound_explorer_expand_details),
            rowCollapsed.config.getOrNull(SemanticsActions.OnClick)?.label,
        )

        val quickStopNode = composeRule.onNodeWithTag("animation_explorer_quick_stop_$animId")
            .assertIsDisplayed()
            .assertIsEnabled()
            .assertHeightIsAtLeast(48.dp)
            .fetchSemanticsNode()
        assertEquals(Role.Button, quickStopNode.config.getOrNull(SemanticsProperties.Role))
        assertFalse(
            "Quick-stop button must not be nested inside clickable row disclosure node",
            hasAncestorWithId(quickStopNode, rowCollapsed.id),
        )

        val _ = composeRule.onNodeWithTag("animation_explorer_row_$animId").performClick()
        val rowExpanded = composeRule.onNodeWithTag("animation_explorer_row_$animId").fetchSemanticsNode()
        assertEquals(Role.Button, rowExpanded.config.getOrNull(SemanticsProperties.Role))
        assertEquals(
            app.getString(R.string.world_action_accordion_expanded),
            rowExpanded.config.getOrNull(SemanticsProperties.StateDescription),
        )
        assertEquals(
            app.getString(R.string.world_sound_explorer_collapse_details),
            rowExpanded.config.getOrNull(SemanticsActions.OnClick)?.label,
        )
    }

    @Test
    @Config(sdk = [35], application = TestLinkpointApp::class, qualifiers = "w320dp-h900dp")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun narrow320dpViewportAt200PercentFontScaleReflowsControlsAndPreservesTouchTargets() {
        val animId = UUID.randomUUID()
        val objId = UUID.randomUUID()
        val sampleRow = AnimationExplorerRow(
            key = "dance",
            animationId = animId,
            sequenceId = 1,
            sourceObjectId = objId,
            sourceName = "Club Pulse Dance Ball",
            hasKnownSource = true,
            ownerName = "DJ Nova",
            isOwnedBySelf = false,
            isSourceAvatar = false,
            priority = 4,
            active = true,
            startedAtMs = 1_000L,
            isPreviewing = false,
            isBlacklisted = false,
            canRevokeOrBlacklist = true,
        )

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density = baseDensity.density, fontScale = 2.0f),
            ) {
                LinkpointTheme(palette = Palettes.ALL.first()) {
                    Box(modifier = Modifier.width(320.dp)) {
                        AnimationExplorerPanelContent(
                            rows = listOf(sampleRow),
                            isConnected = false,
                            selectedTab = AnimationExplorerTab.ACTIVE,
                            onSelectTab = {},
                            hideOwned = false,
                            onToggleHideOwned = {},
                            expandedRowKey = "dance",
                            onToggleExpandRow = {},
                            statusMessage = null,
                            nowMs = 121_000L,
                            collapsed = false,
                            onToggleCollapsed = {},
                            embeddedInSheet = true,
                            onClose = {},
                            onPreview = {},
                            onStop = {},
                            onStopAndRevoke = {},
                            onBlacklist = {},
                        )
                    }
                }
            }
        }

        val _ = composeRule.onNodeWithTag("animation_explorer_tabs").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("animation_explorer_tab_active")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithTag("animation_explorer_tab_recent")
            .assertHeightIsAtLeast(48.dp)
        val hideOwnedBounds = composeRule.onNodeWithTag("animation_explorer_hide_owned_toggle")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .getUnclippedBoundsInRoot()
        assertTrue(
            "Hide owned toggle right (${hideOwnedBounds.right}) must fit within 320.dp",
            hideOwnedBounds.right <= 320.dp,
        )

        val _ = composeRule.onNodeWithTag("animation_explorer_row_$animId")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)

        val actionTags = listOf(
            "animation_explorer_action_preview_$animId",
            "animation_explorer_action_stop_$animId",
            "animation_explorer_action_stop_revoke_$animId",
            "animation_explorer_action_blacklist_$animId",
        )
        val actionBounds = actionTags.map { tag ->
            composeRule.onNodeWithTag(tag)
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .getUnclippedBoundsInRoot()
        }
        actionBounds.forEachIndexed { index, bounds ->
            assertTrue(
                "${actionTags[index]} right (${bounds.right}) must fit within 320.dp",
                bounds.right <= 320.dp,
            )
        }
        val distinctRowTops = actionBounds.map { it.top.value.toInt() }.distinct()
        assertTrue(
            "Expanded action buttons should wrap onto multiple rows at 320dp and 200% font scale " +
                "(tops=$distinctRowTops, bounds=$actionBounds)",
            distinctRowTops.size >= 2,
        )

        val statusNode = composeRule.onNodeWithTag("animation_explorer_status")
            .assertIsDisplayed()
            .assertTextContains("Offline", substring = true)
        val statusBounds = statusNode.getUnclippedBoundsInRoot()
        assertTrue(
            "Status text right (${statusBounds.right}) must fit within 320.dp",
            statusBounds.right <= 320.dp,
        )
        val statusLayouts = ArrayList<TextLayoutResult>()
        val getStatusLayout = statusNode.fetchSemanticsNode().config.getOrNull(SemanticsActions.GetTextLayoutResult)
        assertTrue("Status text should expose TextLayoutResult", getStatusLayout != null)
        val _ = getStatusLayout!!.action?.invoke(statusLayouts)
        assertTrue("Status text should produce at least one TextLayoutResult", statusLayouts.isNotEmpty())
        assertEquals(
            "Status text should not truncate to maxLines = 1 at 200% font scale",
            Int.MAX_VALUE,
            statusLayouts.first().layoutInput.maxLines,
        )
    }

    private fun hasDescendantMatching(node: SemanticsNode, predicate: (SemanticsNode) -> Boolean): Boolean {
        if (predicate(node)) return true
        return node.children.any { child -> hasDescendantMatching(child, predicate) }
    }

    private fun hasAncestorWithId(node: SemanticsNode, targetId: Int): Boolean {
        var current = node.parent
        while (current != null) {
            if (current.id == targetId) return true
            current = current.parent
        }
        return false
    }
}
