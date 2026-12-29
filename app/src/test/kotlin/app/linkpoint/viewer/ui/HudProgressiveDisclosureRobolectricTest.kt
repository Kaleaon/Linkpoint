package app.linkpoint.viewer.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.ObjectPropertiesInfo
import app.linkpoint.core.model.OutfitActionResult
import app.linkpoint.core.model.TeleportHistoryEntry
import app.linkpoint.core.model.WearableType
import app.linkpoint.core.net.Circuit
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.scene.PickHit
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.Vec3
import app.linkpoint.viewer.R
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import app.linkpoint.viewer.world.HudOption
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.InetSocketAddress
import java.util.UUID

/**
 * Behavioral Robolectric Compose & unit tests for PR #225 HUD progressive disclosure:
 * - [WorldActionSheet] 6-action primary cap & collapsed-by-default accordions
 * - [WorldToolsTeleportHistoryPanel] inline teleport history sub-panel
 * - [WornHudPanel] structured HUD management bottom sheet & detached session re-attach
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class HudProgressiveDisclosureRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val testScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var activeCircuit: Circuit? = null

    @After
    fun tearDown() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        app.host.session.scene.clear()
        activeCircuit?.close()
        activeCircuit = null
        testScope.cancel()
    }

    @Suppress("UNCHECKED_CAST")
    private fun configureConnectedSession(
        session: ViewerSession,
        selfId: UUID,
        objectProps: Map<UUID, ObjectPropertiesInfo> = emptyMap(),
    ) {
        val stateField = ViewerSession::class.java.getDeclaredField("_state")
        stateField.isAccessible = true
        val stateFlow = stateField.get(session) as MutableStateFlow<ConnectionState>
        stateFlow.value = ConnectionState.CONNECTED

        val agentField = ViewerSession::class.java.getDeclaredField("agentIdBacking")
        agentField.isAccessible = true
        agentField.set(session, selfId)

        val sessionField = ViewerSession::class.java.getDeclaredField("sessionIdBacking")
        sessionField.isAccessible = true
        sessionField.set(session, UUID.randomUUID())

        val propsField = ViewerSession::class.java.getDeclaredField("_objectProperties")
        propsField.isAccessible = true
        val propsFlow = propsField.get(session) as MutableStateFlow<Map<UUID, ObjectPropertiesInfo>>
        propsFlow.value = objectProps

        val circuitField = ViewerSession::class.java.getDeclaredField("circuit")
        circuitField.isAccessible = true
        activeCircuit?.close()
        activeCircuit = Circuit(
            scope = testScope,
            remote = InetSocketAddress("127.0.0.1", 9000),
            endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
        )
        circuitField.set(session, activeCircuit)
    }

    @Test
    fun avatarActionSheetFoldsModerationAndRenderingOverrideIntoCollapsedAccordions() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val selfId = UUID.fromString("11111111-1111-4111-8111-111111111111")
        val targetAvatarId = UUID.fromString("22222222-2222-4222-8222-222222222222")

        val avatarObj = SimObject(
            localId = 500L,
            fullId = targetAvatarId,
            pcode = 47,
            position = Vec3(128f, 128f, 25f),
        )
        app.host.session.scene.clear()
        app.host.session.scene.putForTest(avatarObj)
        configureConnectedSession(session = app.host.session, selfId = selfId)

        val hit = PickHit(
            obj = avatarObj,
            distance = 4.0f,
            worldPoint = Vec3(128f, 128f, 25f),
            localPoint = Vec3.ZERO,
            faceIndex = 0,
            uv = Vec3.ZERO,
            isAvatar = true,
            fullId = targetAvatarId,
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                WorldActionSheet(
                    host = app.host,
                    hit = hit,
                    avatarComplexity = null,
                    onFocusCamera = {},
                    onDismiss = {},
                )
            }
        }

        // Primary actions are visible; secondary/moderation/override actions start collapsed.
        val _ = composeRule.onNodeWithTag("world_action_profile").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("world_action_focus").assertIsDisplayed()
        composeRule.onNodeWithTag("world_action_mute").assertDoesNotExist()
        composeRule.onNodeWithTag("world_action_derender_temp").assertDoesNotExist()
        composeRule.onNodeWithTag("avatar_override_auto").assertDoesNotExist()

        // Expand Moderation accordion.
        val moderationHeader = composeRule.onNodeWithTag("world_action_accordion_moderation")
        val _ = moderationHeader.performScrollTo().assertIsDisplayed()
        val _ = moderationHeader.performClick()
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("world_action_mute").performScrollTo().assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("world_action_derender_temp").performScrollTo().assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("world_action_derender_perm").performScrollTo().assertIsDisplayed()

        // Expand Avatar Rendering Override accordion.
        val renderingHeader = composeRule.onNodeWithTag("world_action_accordion_render_override")
        val _ = renderingHeader.performScrollTo().assertIsDisplayed()
        val _ = renderingHeader.performClick()
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("avatar_override_auto").performScrollTo().assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("avatar_override_always_render").performScrollTo().assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("avatar_override_always_jellydoll").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun objectActionSheetFoldsSecondaryGroupsIntoCollapsedAccordions() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val selfId = UUID.fromString("11111111-1111-4111-8111-111111111111")
        val primFullId = UUID.fromString("33333333-3333-4333-8333-333333333333")

        val prim = SimObject(
            localId = 600L,
            fullId = primFullId,
            parentId = 0L,
            ownerId = selfId,
            position = Vec3(128f, 128f, 25f),
        )
        app.host.session.scene.clear()
        app.host.session.scene.putForTest(prim)
        configureConnectedSession(
            session = app.host.session,
            selfId = selfId,
            objectProps = mapOf(
                primFullId to ObjectPropertiesInfo(
                    objectId = primFullId,
                    name = "Test Crate",
                    ownerId = selfId,
                ),
            ),
        )

        val hit = PickHit(
            obj = prim,
            distance = 3.0f,
            worldPoint = Vec3(128f, 128f, 25f),
            localPoint = Vec3.ZERO,
            faceIndex = 0,
            uv = Vec3.ZERO,
            isAvatar = false,
            fullId = primFullId,
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                WorldActionSheet(
                    host = app.host,
                    hit = hit,
                    avatarComplexity = null,
                    onFocusCamera = {},
                    onUnpackRezzedObject = { _, _ -> },
                    onDismiss = {},
                )
            }
        }

        // Primary actions visible; Build & Inventory and Danger & Moderation collapsed by default.
        val _ = composeRule.onNodeWithTag("world_action_touch").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("world_action_sit").assertIsDisplayed()
        composeRule.onNodeWithTag("world_action_build").assertDoesNotExist()
        composeRule.onNodeWithTag("world_action_unpack").assertDoesNotExist()
        composeRule.onNodeWithTag("world_action_delete").assertDoesNotExist()
        composeRule.onNodeWithTag("world_action_derender_temp").assertDoesNotExist()

        // Expand Build & Inventory.
        val buildAccordion = composeRule.onNodeWithTag("world_action_accordion_build_inventory")
        val _ = buildAccordion.performScrollTo().assertIsDisplayed()
        val _ = buildAccordion.performClick()
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("world_action_build").performScrollTo().assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("world_action_unpack").performScrollTo().assertIsDisplayed()

        // Expand Danger & Moderation.
        val dangerAccordion = composeRule.onNodeWithTag("world_action_accordion_danger_moderation")
        val _ = dangerAccordion.performScrollTo().assertIsDisplayed()
        val _ = dangerAccordion.performClick()
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("world_action_delete").performScrollTo().assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("world_action_derender_temp").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun inlineTeleportHistoryPanelSupportsBackTeleportAndFullHistoryShortcut() {
        val entries = listOf(
            TeleportHistoryEntry(
                regionName = "Ahern",
                regionHandle = 1099511628032000L,
                x = 128f,
                y = 128f,
                z = 25f,
                timestampMs = 1_700_000_000_000L,
            ),
            TeleportHistoryEntry(
                regionName = "Morris",
                regionHandle = 1099511628032256L,
                x = 64f,
                y = 192f,
                z = 30f,
                timestampMs = 1_699_999_000_000L,
            ),
        )
        var backClicks = 0
        var fullHistoryClicks = 0
        val teleported = mutableListOf<TeleportHistoryEntry>()

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                WorldToolsTeleportHistoryPanel(
                    entries = entries,
                    canTeleport = true,
                    rlvaBlocked = false,
                    isOffline = false,
                    onBack = { backClicks++ },
                    onClose = {},
                    onTeleport = { teleported += it },
                    onOpenFullHistory = { fullHistoryClicks++ },
                )
            }
        }

        val _ = composeRule.onNodeWithTag("world_tools_teleport_history_panel").assertIsDisplayed()
        val _ = composeRule.onNodeWithText("Ahern").performScrollTo().assertIsDisplayed()
        val _ = composeRule.onNodeWithText(entries[0].coordinatesLabel).performScrollTo().assertIsDisplayed()

        val _ = composeRule.onNodeWithTag("world_tools_teleport_history_go_0").performScrollTo().performClick()
        val _ = composeRule.onNodeWithTag("world_tools_teleport_history_back").performScrollTo().performClick()
        val _ = composeRule.onNodeWithTag("world_tools_open_full_places_history").performScrollTo().performClick()
        composeRule.waitForIdle()

        assertEquals(1, teleported.size)
        assertEquals("Ahern", teleported.single().regionName)
        assertEquals(1, backClicks)
        assertEquals(1, fullHistoryClicks)
    }

    @Test
    fun inlineTeleportHistoryPanelDisablesTeleportWhenRlvaBlocked() {
        val entry = TeleportHistoryEntry(
            regionName = "Sandbox Island",
            regionHandle = 123456L,
            x = 100f,
            y = 100f,
            z = 22f,
            timestampMs = 1_700_000_000_000L,
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                WorldToolsTeleportHistoryPanel(
                    entries = listOf(entry),
                    canTeleport = false,
                    rlvaBlocked = true,
                    isOffline = false,
                    onBack = {},
                    onClose = {},
                    onTeleport = {},
                    onOpenFullHistory = {},
                )
            }
        }

        val _ = composeRule.onNodeWithTag("world_tools_teleport_history_rlva_notice").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("world_tools_teleport_history_go_0").assertIsNotEnabled()
    }

    @Test
    fun wornHudPanelRendersMetadataActionsAndDetachedReattachStates() {
        val wornItemId = UUID.fromString("55555555-5555-4555-8555-555555555555")
        val detachedResolvableId = UUID.fromString("66666666-6666-4666-8666-666666666666")
        val wornHud = HudOption(
            localId = 101L,
            fullId = UUID.fromString("77777777-7777-4777-8777-777777777777"),
            pointId = 31,
            pointName = "HUD Center 2",
            label = "Dance HUD",
            attachItemId = wornItemId,
            widthMeters = 0.25f,
            heightMeters = 0.125f,
        )
        val detachedResolvable = HudOption(
            localId = 102L,
            fullId = UUID.fromString("88888888-8888-4888-8888-888888888888"),
            pointId = 32,
            pointName = "HUD Top Right",
            label = "AO HUD",
            attachItemId = detachedResolvableId,
        )
        val detachedUnresolvable = HudOption(
            localId = 103L,
            fullId = UUID.fromString("99999999-9999-4999-8999-999999999999"),
            pointId = 34,
            pointName = "HUD Top Left",
            label = "Temp HUD",
            attachItemId = null,
        )

        var showAllClicks = 0
        var hideAllClicks = 0
        var scaleClicks = 0
        val toggled = mutableListOf<Long>()
        val adjusted = mutableListOf<Long>()
        val detached = mutableListOf<Long>()
        val reattached = mutableListOf<Long>()

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                WornHudPanel(
                    wornHuds = listOf(wornHud),
                    visibleHudIds = listOf(101L),
                    detachedHuds = listOf(detachedResolvable, detachedUnresolvable),
                    viewportHeightPx = 1000,
                    hudScaleFor = { 1f },
                    canReattach = { it.attachItemId == detachedResolvableId },
                    hasSharedMedia = { false },
                    statusMessage = null,
                    statusIsError = false,
                    onShowAll = { showAllClicks++ },
                    onHideAll = { hideAllClicks++ },
                    onOpenScaleAndPadding = { scaleClicks++ },
                    onToggleHudVisibility = { toggled += it.localId },
                    onOpenHudMedia = {},
                    onAdjustHud = { adjusted += it.localId },
                    onDetachHud = { detached += it.localId },
                    onReattachHud = { reattached += it.localId },
                    onClose = {},
                )
            }
        }

        val _ = composeRule.onNodeWithTag("world_worn_hud_panel").assertIsDisplayed()
        val _ = composeRule.onNodeWithText("Dance HUD").performScrollTo().assertIsDisplayed()
        val metaNode = composeRule.onNodeWithTag("world_hud_meta_101").performScrollTo().assertIsDisplayed()
        val _ = metaNode.assertTextContains("HUD Center 2", substring = true)
        val _ = metaNode.assertTextContains("250×125 px", substring = true)

        val _ = composeRule.onNodeWithTag("world_hud_show_all").performScrollTo().performClick()
        val _ = composeRule.onNodeWithTag("world_hud_hide_all").performScrollTo().performClick()
        val _ = composeRule.onNodeWithTag("world_hud_open_layout_settings").performScrollTo().performClick()
        val _ = composeRule.onNodeWithTag("world_hud_toggle_101").performScrollTo().performClick()
        val _ = composeRule.onNodeWithTag("world_hud_adjust_101").performScrollTo().performClick()
        val _ = composeRule.onNodeWithTag("world_hud_detach_101").performScrollTo().performClick()

        val reattachEnabled = composeRule.onNodeWithTag("world_hud_reattach_102")
        val _ = reattachEnabled.performScrollTo().assertIsEnabled()
        val _ = reattachEnabled.performClick()

        val reattachDisabled = composeRule.onNodeWithTag("world_hud_reattach_103")
        val _ = reattachDisabled.performScrollTo().assertIsNotEnabled()
        composeRule.waitForIdle()

        assertEquals(1, showAllClicks)
        assertEquals(1, hideAllClicks)
        assertEquals(1, scaleClicks)
        assertEquals(listOf(101L), toggled)
        assertEquals(listOf(101L), adjusted)
        assertEquals(listOf(101L), detached)
        assertEquals(listOf(102L), reattached)
    }

    @Test
    fun formatHudSizeMetadataHandlesPixelsPercentAndMissingDimensions() {
        val withDims = HudOption(
            localId = 1L,
            pointId = 31,
            pointName = "HUD Center",
            label = "Hud",
            widthMeters = 0.2f,
            heightMeters = 0.1f,
        )
        assertEquals("200×100 px", formatHudSizeMetadata(withDims, viewportHeightPx = 1000, scaleFactor = 1f))
        assertEquals("20% × 10%", formatHudSizeMetadata(withDims, viewportHeightPx = 0, scaleFactor = 1f))

        val withoutDims = HudOption(
            localId = 2L,
            pointId = 31,
            pointName = "HUD Center",
            label = "NoDims",
        )
        assertNull(formatHudSizeMetadata(withoutDims, viewportHeightPx = 1000))
    }

    @Test
    fun detachedSessionHudTrackingDeduplicatesAndReconcilesOnReattach() {
        val itemId = UUID.fromString("aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa")
        val hudA = HudOption(localId = 10L, pointId = 31, pointName = "HUD Center", label = "HUD A", attachItemId = itemId)
        val hudB = HudOption(localId = 20L, pointId = 32, pointName = "HUD Top", label = "HUD B", attachItemId = null)

        val afterFirst = recordDetachedHud(emptyList(), hudA)
        val afterSecond = recordDetachedHud(afterFirst, hudB)
        val afterDup = recordDetachedHud(afterSecond, hudA)
        assertEquals(listOf(hudA, hudB), afterDup)

        // When hudA returns in wornHuds (even with a new localId after re-attach), it is removed from detached list.
        val reattachedA = hudA.copy(localId = 999L)
        val reconciled = reconcileDetachedSessionHuds(afterDup, listOf(reattachedA))
        assertEquals(listOf(hudB), reconciled)
        assertTrue(reconcileDetachedSessionHuds(emptyList(), listOf(reattachedA)).isEmpty())
    }

    @Test
    fun wornHudPanelDisablesRestrictedControlsAndShowsRlvaNotice() {
        val hudAlpha = HudOption(
            localId = 201L,
            fullId = UUID.fromString("11111111-1111-4111-8111-111111111111"),
            pointId = 31,
            pointName = "HUD Center 2",
            label = "Locked HUD",
        )
        var showAllClicks = 0
        var hideAllClicks = 0
        var toggleClicks = 0
        var mediaClicks = 0
        var adjustClicks = 0

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                WornHudPanel(
                    wornHuds = listOf(hudAlpha),
                    visibleHudIds = listOf(201L),
                    detachedHuds = emptyList(),
                    viewportHeightPx = 1000,
                    hudScaleFor = { 1f },
                    canReattach = { false },
                    hasSharedMedia = { true },
                    statusMessage = null,
                    statusIsError = false,
                    canShowHuds = false,
                    canTouchHud = { false },
                    rlvaRestrictionNotice = "RLVa restriction active: worn HUDs are hidden (@showhud=n).",
                    onShowAll = { showAllClicks++ },
                    onHideAll = { hideAllClicks++ },
                    onOpenScaleAndPadding = {},
                    onToggleHudVisibility = { toggleClicks++ },
                    onOpenHudMedia = { mediaClicks++ },
                    onAdjustHud = { adjustClicks++ },
                    onDetachHud = {},
                    onReattachHud = {},
                    onClose = {},
                )
            }
        }

        val _ = composeRule.onNodeWithTag("world_hud_rlva_notice").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("world_hud_show_all").assertIsNotEnabled()
        val _ = composeRule.onNodeWithTag("world_hud_hide_all").assertIsNotEnabled()
        val _ = composeRule.onNodeWithTag("world_hud_toggle_201").performScrollTo().assertIsNotEnabled()
        val _ = composeRule.onNodeWithTag("world_hud_media_201").performScrollTo().assertIsNotEnabled()
        val _ = composeRule.onNodeWithTag("world_hud_adjust_201").performScrollTo().assertIsNotEnabled()
        assertEquals(0, showAllClicks)
        assertEquals(0, hideAllClicks)
        assertEquals(0, toggleClicks)
        assertEquals(0, mediaClicks)
        assertEquals(0, adjustClicks)
    }

    @Test
    fun rlvaAuditSheetSurfacesHudHiddenAndTouchLockedFlags() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val controller = UUID.randomUUID()
        try {
            host.setRlvaEnabled(true)
            val _ = host.session.rlva.processCommand(controller, "HUD Controller", "@showhud=n,touchhud=n")
            host.session.setRlvaEnabled(true)

            composeRule.setContent {
                LinkpointTheme(palette = Palettes.ALL.first()) {
                    RlvaAuditSheet(
                        host = host,
                        onClose = {},
                    )
                }
            }

            val summary = composeRule.onNodeWithTag("rlva_active_guards_summary").assertIsDisplayed()
            val _ = summary.assertTextContains("HUDs hidden", substring = true)
            val _ = summary.assertTextContains("HUD touch locked", substring = true)
        } finally {
            host.session.rlva.clearAll()
            host.setRlvaEnabled(false)
        }
    }

    @Test
    fun wornHudPanelDisablesMutationsWhenOfflineOrBusyWithoutFalseMissingInventoryLabel() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val offlineNotice = app.getString(R.string.outfits_action_not_connected)
        val wornHud = HudOption(
            localId = 301L,
            pointId = 31,
            pointName = "HUD Center",
            label = "Worn HUD",
        )
        val detachedValid = HudOption(
            localId = 302L,
            pointId = 32,
            pointName = "HUD Top",
            label = "Valid Detached HUD",
            attachItemId = UUID.fromString("aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa"),
        )
        var detachClicks = 0
        var reattachClicks = 0

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                WornHudPanel(
                    wornHuds = listOf(wornHud),
                    visibleHudIds = listOf(301L),
                    detachedHuds = listOf(detachedValid),
                    viewportHeightPx = 1000,
                    hudScaleFor = { 1f },
                    canReattach = { true },
                    reattachAvailability = { HudReattachAvailability.Available },
                    hasSharedMedia = { false },
                    statusMessage = null,
                    statusIsError = false,
                    canMutateAttachments = false,
                    mutationBlockedNotice = offlineNotice,
                    onShowAll = {},
                    onHideAll = {},
                    onOpenScaleAndPadding = {},
                    onToggleHudVisibility = {},
                    onOpenHudMedia = {},
                    onAdjustHud = {},
                    onDetachHud = { detachClicks++ },
                    onReattachHud = { reattachClicks++ },
                    onClose = {},
                )
            }
        }

        val noticeNode = composeRule.onNodeWithTag("world_hud_mutation_blocked_notice").assertIsDisplayed()
        val _ = noticeNode.assertTextContains(offlineNotice, substring = false)
        val _ = composeRule.onNodeWithTag("world_hud_detach_301").performScrollTo().assertIsNotEnabled()
        val _ = composeRule.onNodeWithTag("world_hud_reattach_302").performScrollTo().assertIsNotEnabled()
        composeRule.onNodeWithTag("world_hud_reattach_unavailable_302").assertDoesNotExist()
        assertEquals(0, detachClicks)
        assertEquals(0, reattachClicks)
    }

    @Test
    fun wornHudPanelShowsTrashReasonSeparatelyFromMissingInventory() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val availableHud = HudOption(
            localId = 401L,
            pointId = 31,
            pointName = "HUD Center",
            label = "Available HUD",
            attachItemId = UUID.fromString("11111111-1111-4111-8111-111111111111"),
        )
        val trashedHud = HudOption(
            localId = 402L,
            pointId = 32,
            pointName = "HUD Top",
            label = "Trashed HUD",
            attachItemId = UUID.fromString("22222222-2222-4222-8222-222222222222"),
        )
        val missingHud = HudOption(
            localId = 403L,
            pointId = 33,
            pointName = "HUD Bottom",
            label = "Missing HUD",
            attachItemId = null,
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                WornHudPanel(
                    wornHuds = emptyList(),
                    visibleHudIds = emptyList(),
                    detachedHuds = listOf(availableHud, trashedHud, missingHud),
                    viewportHeightPx = 1000,
                    hudScaleFor = { 1f },
                    canReattach = { it.localId == 401L },
                    reattachAvailability = { option ->
                        when (option.localId) {
                            401L -> HudReattachAvailability.Available
                            402L -> HudReattachAvailability.InTrash
                            else -> HudReattachAvailability.NotInInventory
                        }
                    },
                    hasSharedMedia = { false },
                    statusMessage = null,
                    statusIsError = false,
                    canMutateAttachments = true,
                    onShowAll = {},
                    onHideAll = {},
                    onOpenScaleAndPadding = {},
                    onToggleHudVisibility = {},
                    onOpenHudMedia = {},
                    onAdjustHud = {},
                    onDetachHud = {},
                    onReattachHud = {},
                    onClose = {},
                )
            }
        }

        val _ = composeRule.onNodeWithTag("world_hud_reattach_401").performScrollTo().assertIsEnabled()
        composeRule.onNodeWithTag("world_hud_reattach_unavailable_401").assertDoesNotExist()

        val _ = composeRule.onNodeWithTag("world_hud_reattach_402").performScrollTo().assertIsNotEnabled()
        val trashedLabel = composeRule.onNodeWithTag("world_hud_reattach_unavailable_402")
            .performScrollTo()
            .assertIsDisplayed()
        val _ = trashedLabel.assertTextContains(
            app.getString(R.string.core_notice_item_in_trash_attach, trashedHud.label),
            substring = false,
        )

        val _ = composeRule.onNodeWithTag("world_hud_reattach_403").performScrollTo().assertIsNotEnabled()
        val missingLabel = composeRule.onNodeWithTag("world_hud_reattach_unavailable_403")
            .performScrollTo()
            .assertIsDisplayed()
        val _ = missingLabel.assertTextContains(
            app.getString(R.string.world_hud_reattach_unavailable),
            substring = false,
        )
    }

    @Test
    fun formatHudOutfitActionErrorFormatsAllVariantsAndDisplaysInStatusBanner() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val unavailableFallback = app.getString(R.string.world_hud_reattach_unavailable)

        assertNull(formatHudOutfitActionError(app, OutfitActionResult.Success()))

        val expectedByResult = listOf(
            OutfitActionResult.NotConnected to app.getString(R.string.outfits_action_not_connected),
            OutfitActionResult.BlockedByRlva(null) to app.getString(R.string.outfits_action_blocked_by_rlva),
            OutfitActionResult.BlockedByRlva("   ") to app.getString(R.string.outfits_action_blocked_by_rlva),
            OutfitActionResult.BlockedByRlva("Locked by collar") to "Locked by collar",
            OutfitActionResult.NotWorn() to app.getString(R.string.outfits_action_not_worn),
            OutfitActionResult.UnsupportedItem() to app.getString(R.string.outfits_action_unsupported_item),
            OutfitActionResult.MandatoryBodyPart(WearableType.SHAPE) to app.getString(
                R.string.outfits_action_mandatory_body_part,
                WearableType.SHAPE.label,
            ),
            OutfitActionResult.MandatoryBodyPart(null) to app.getString(R.string.outfits_action_mandatory_body_part_generic),
            OutfitActionResult.Failed("") to app.getString(R.string.outfits_action_failed),
            OutfitActionResult.Failed("Another outfit change is already in progress.") to
                "Another outfit change is already in progress.",
        )

        for ((result, expected) in expectedByResult) {
            val formatted = formatHudOutfitActionError(app, result)
            assertEquals(expected, formatted)
            assertNotEquals(unavailableFallback, formatted)
        }

        val notConnectedStatus = formatHudOutfitActionError(app, OutfitActionResult.NotConnected)
        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                WornHudPanel(
                    wornHuds = emptyList(),
                    visibleHudIds = emptyList(),
                    detachedHuds = emptyList(),
                    viewportHeightPx = 1000,
                    hudScaleFor = { 1f },
                    canReattach = { false },
                    hasSharedMedia = { false },
                    statusMessage = notConnectedStatus,
                    statusIsError = true,
                    onShowAll = {},
                    onHideAll = {},
                    onOpenScaleAndPadding = {},
                    onToggleHudVisibility = {},
                    onOpenHudMedia = {},
                    onAdjustHud = {},
                    onDetachHud = {},
                    onReattachHud = {},
                    onClose = {},
                )
            }
        }

        val statusNode = composeRule.onNodeWithTag("world_hud_panel_status").assertIsDisplayed()
        val _ = statusNode.assertTextContains(
            app.getString(R.string.outfits_action_not_connected),
            substring = false,
        )
    }
}
