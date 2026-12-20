package app.linkpoint.viewer.ui.components

import android.view.KeyEvent
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsConfiguration
import androidx.compose.ui.semantics.SemanticsModifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.dp
import app.linkpoint.core.model.AutoPilotState
import app.linkpoint.core.model.ChatEntry
import app.linkpoint.core.model.ChatKind
import app.linkpoint.core.model.ConferenceChatEntry
import app.linkpoint.core.model.GroupChatEntry
import app.linkpoint.core.model.NearbyAvatar
import app.linkpoint.core.net.UrlConnectionHttp
import app.linkpoint.core.scene.WaypointTarget
import app.linkpoint.core.voice.VoiceController
import app.linkpoint.core.voice.VoiceSessionState
import app.linkpoint.viewer.R
import app.linkpoint.viewer.data.JoystickHorizontalMode
import app.linkpoint.viewer.input.InputConfig
import app.linkpoint.viewer.input.WorldInputController
import app.linkpoint.viewer.theme.ColorContrast
import app.linkpoint.viewer.theme.LayoutPacks
import app.linkpoint.viewer.theme.LookResolver
import app.linkpoint.viewer.theme.Palettes
import app.linkpoint.viewer.theme.buildLinkpointColorScheme
import app.linkpoint.viewer.theme.buildLinkpointExtraColors
import app.linkpoint.viewer.ui.JoystickDirection
import app.linkpoint.viewer.ui.RadarAccessibility
import app.linkpoint.viewer.ui.RadarMarkerKind
import app.linkpoint.viewer.ui.SplitCockpitPane
import app.linkpoint.viewer.ui.TexturePreviewAccessibility
import app.linkpoint.viewer.ui.TouchJoystickState
import app.linkpoint.viewer.ui.VirtualJoystickAccessibility
import app.linkpoint.viewer.ui.VirtualJoystickActionLabels
import app.linkpoint.viewer.ui.shouldUseDirectHoldToTalkPill
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.UUID

class AccessibleControlsTest {
    private fun resolveAppFile(relativePath: String): File {
        val direct = File(relativePath)
        if (direct.exists()) return direct
        return File("app/$relativePath")
    }

    @Test
    fun sliderValueFormattingAndSemanticsExposeDomainUnits() {
        val previousLocale = java.util.Locale.getDefault()
        try {
            java.util.Locale.setDefault(java.util.Locale.US)
            assertEquals("75%", AccessibleControlsDefaults.formatSliderValue(0.75f, SliderValueUnit.PERCENT))
            assertEquals("0%", AccessibleControlsDefaults.formatSliderValue(0f, SliderValueUnit.PERCENT))
            assertEquals("100%", AccessibleControlsDefaults.formatSliderValue(1f, SliderValueUnit.PERCENT))
            assertEquals("15°", AccessibleControlsDefaults.formatSliderValue(15.2f, SliderValueUnit.DEGREES))
            assertEquals("-28°", AccessibleControlsDefaults.formatSliderValue(-28.1f, SliderValueUnit.DEGREES))
            assertEquals("256 MB", AccessibleControlsDefaults.formatSliderValue(256f, SliderValueUnit.MEGABYTES))
            assertEquals("64.0 mm", AccessibleControlsDefaults.formatSliderValue(64f, SliderValueUnit.MILLIMETERS))
            assertEquals("4.5 m", AccessibleControlsDefaults.formatSliderValue(4.5f, SliderValueUnit.METERS))
            assertEquals("+0.25 m", AccessibleControlsDefaults.formatSignedMeters(0.25f))
            assertEquals("-0.10 m", AccessibleControlsDefaults.formatSignedMeters(-0.10f))
            assertEquals("+0.00 m", AccessibleControlsDefaults.formatSignedMeters(0f))
            assertEquals("1.25x", AccessibleControlsDefaults.formatSliderValue(1.25f, SliderValueUnit.MULTIPLIER))
            assertEquals("120000", AccessibleControlsDefaults.formatSliderValue(120_000f, SliderValueUnit.INTEGER))

            val config =
                SemanticsConfiguration().apply(
                    AccessibleControlsDefaults.buildSliderSemantics(
                        label = "Master volume",
                        formattedState = AccessibleControlsDefaults.formatSliderValue(0.75f, SliderValueUnit.PERCENT),
                    ),
                )
            assertEquals(listOf("Master volume"), config[SemanticsProperties.ContentDescription])
            assertEquals("75%", config[SemanticsProperties.StateDescription])
        } finally {
            java.util.Locale.setDefault(previousLocale)
        }
    }

    @Test
    fun minimumControlTouchTargetMeets48DpGuardrail() {
        assertTrue(AccessibleControlsDefaults.MIN_CONTROL_ROW_HEIGHT >= 48.dp)
        assertEquals(48.dp, AccessibleControlsDefaults.MIN_CONTROL_ROW_HEIGHT)
    }

    @Test
    fun expandableStateSemanticsAndModifierExposeExpandedAndCollapsedLabels() {
        val expandedCfg = SemanticsConfiguration().apply(
            AccessibleControlsDefaults.buildExpandableStateSemantics(expanded = true),
        )
        assertEquals("Expanded", expandedCfg[SemanticsProperties.StateDescription])

        val collapsedCfg = SemanticsConfiguration().apply(
            AccessibleControlsDefaults.buildExpandableStateSemantics(expanded = false),
        )
        assertEquals("Collapsed", collapsedCfg[SemanticsProperties.StateDescription])

        val localizedExpandedMod = Modifier.linkpointExpandableState(
            expanded = true,
            expandedStateLabel = "Déplié",
            collapsedStateLabel = "Replié",
            mergeDescendants = true,
        ) as SemanticsModifier
        assertEquals("Déplié", localizedExpandedMod.semanticsConfiguration[SemanticsProperties.StateDescription])
        assertTrue(localizedExpandedMod.semanticsConfiguration.isMergingSemanticsOfDescendants)

        val localizedCollapsedMod = Modifier.linkpointExpandableState(
            expanded = false,
            expandedStateLabel = "Déplié",
            collapsedStateLabel = "Replié",
        ) as SemanticsModifier
        assertEquals("Replié", localizedCollapsedMod.semanticsConfiguration[SemanticsProperties.StateDescription])
        assertFalse(localizedCollapsedMod.semanticsConfiguration.isMergingSemanticsOfDescendants)

        // Production triggers must not fall back to English state labels: the composable
        // dropdown selector defaults to the localized a11y resources, and the non-composable
        // modifier requires callers to pass localized labels explicitly.
        val controlsSrc = resolveAppFile(
            "src/main/kotlin/app/linkpoint/viewer/ui/components/AccessibleControls.kt",
        ).readText()
        val selectorFn = controlsSrc
            .substringAfter("fun ThemedDropdownSelector(")
            .substringBefore("menuContent:")
        assertTrue(selectorFn.contains("stringResource(R.string.a11y_state_expanded)"))
        assertTrue(selectorFn.contains("stringResource(R.string.a11y_state_collapsed)"))
        val expandableStateFn = controlsSrc
            .substringAfter("fun Modifier.linkpointExpandableState(")
            .substringBefore("): Modifier")
        assertTrue(expandableStateFn.contains("expandedStateLabel: String,"))
        assertFalse(expandableStateFn.contains("\"Expanded\""))
        assertFalse(expandableStateFn.contains("\"Collapsed\""))
        val recentsSrc = resolveAppFile(
            "src/main/kotlin/app/linkpoint/viewer/ui/InventoryGridAndRecents.kt",
        ).readText()
        assertTrue(recentsSrc.contains("expandedStateLabel = stringResource(R.string.a11y_state_expanded)"))
        assertTrue(recentsSrc.contains("collapsedStateLabel = stringResource(R.string.a11y_state_collapsed)"))
    }

    @Test
    fun expandableSemanticsBuilderExposesRoleStateDescriptionAndOnClickLabel() {
        val collapsedCfg = SemanticsConfiguration().apply(
            AccessibleControlsDefaults.buildExpandableSemantics(
                expanded = false,
                expandedStateLabel = "Expanded",
                collapsedStateLabel = "Collapsed",
                role = Role.Button,
                onClickLabel = "Expand Clubs",
            ),
        )
        assertEquals("Collapsed", collapsedCfg[SemanticsProperties.StateDescription])
        assertEquals(Role.Button, collapsedCfg[SemanticsProperties.Role])
        assertEquals("Expand Clubs", collapsedCfg[SemanticsActions.OnClick].label)

        val expandedCfg = SemanticsConfiguration().apply(
            AccessibleControlsDefaults.buildExpandableSemantics(
                expanded = true,
                expandedStateLabel = "Expanded",
                collapsedStateLabel = "Collapsed",
                role = Role.DropdownList,
                onClickLabel = "Collapse options",
            ),
        )
        assertEquals("Expanded", expandedCfg[SemanticsProperties.StateDescription])
        assertEquals(Role.DropdownList, expandedCfg[SemanticsProperties.Role])
        assertEquals("Collapse options", expandedCfg[SemanticsActions.OnClick].label)

        val noRoleOrClickCfg = SemanticsConfiguration().apply(
            AccessibleControlsDefaults.buildExpandableSemantics(
                expanded = false,
                role = null,
                onClickLabel = null,
            ),
        )
        assertEquals("Collapsed", noRoleOrClickCfg[SemanticsProperties.StateDescription])
        assertNull(noRoleOrClickCfg.getOrNull(SemanticsProperties.Role))
        assertNull(noRoleOrClickCfg.getOrNull(SemanticsActions.OnClick))
    }

    @Test
    fun politeAndAssertiveLiveRegionModifiersConfigureExpectedSemantics() {
        val politeMod = Modifier.linkpointPoliteStatus("3 results found") as SemanticsModifier
        val politeCfg = politeMod.semanticsConfiguration
        assertEquals(LiveRegionMode.Polite, politeCfg[SemanticsProperties.LiveRegion])
        assertEquals(listOf("3 results found"), politeCfg[SemanticsProperties.ContentDescription])

        val politeTextOnlyMod = Modifier.linkpointPoliteStatus() as SemanticsModifier
        val politeTextOnlyCfg = politeTextOnlyMod.semanticsConfiguration
        assertEquals(LiveRegionMode.Polite, politeTextOnlyCfg[SemanticsProperties.LiveRegion])
        assertFalse(politeTextOnlyCfg.contains(SemanticsProperties.ContentDescription))

        val assertiveMod = Modifier.linkpointAssertiveAlert("Script permission request") as SemanticsModifier
        val assertiveCfg = assertiveMod.semanticsConfiguration
        assertEquals(LiveRegionMode.Assertive, assertiveCfg[SemanticsProperties.LiveRegion])
        assertEquals(listOf("Script permission request"), assertiveCfg[SemanticsProperties.ContentDescription])
    }

    @Test
    fun loadingStateExposesIndeterminateProgressAndPoliteLiveRegion() {
        val cfg =
            SemanticsConfiguration().apply(
                LinkpointLoadingStateDefaults.buildStatusSemantics("Loading folder contents"),
            )
        assertEquals(LiveRegionMode.Polite, cfg[SemanticsProperties.LiveRegion])
        assertEquals(listOf("Loading folder contents"), cfg[SemanticsProperties.ContentDescription])
        assertEquals(ProgressBarRangeInfo.Indeterminate, cfg[SemanticsProperties.ProgressBarRangeInfo])
    }

    @Test
    fun teleportDeterminateProgressAndMilestoneSemanticsCoverAllStages() {
        val progressCfg =
            SemanticsConfiguration().apply(
                AccessibleControlsDefaults.buildDeterminateProgressSemantics(percent = 50),
            )
        val rangeInfo = progressCfg[SemanticsProperties.ProgressBarRangeInfo]
        assertEquals(listOf("Teleport progress"), progressCfg[SemanticsProperties.ContentDescription])
        assertEquals(0.5f, rangeInfo.current, 0.0001f)
        assertEquals(0f..1f, rangeInfo.range)

        val thresholds = listOf(10, 45, 75, 100)

        // At 0% (initiating)
        assertEquals(
            "In progress",
            AccessibleControlsDefaults.resolveTeleportMilestoneState(0, thresholds, 0, isFailed = false),
        )
        assertEquals(
            "Pending",
            AccessibleControlsDefaults.resolveTeleportMilestoneState(1, thresholds, 0, isFailed = false),
        )

        // At 50% (Connecting completed, Transferring in progress, Arriving & Complete pending)
        assertEquals(
            "Completed",
            AccessibleControlsDefaults.resolveTeleportMilestoneState(0, thresholds, 50, isFailed = false),
        )
        assertEquals(
            "In progress",
            AccessibleControlsDefaults.resolveTeleportMilestoneState(1, thresholds, 50, isFailed = false),
        )
        assertEquals(
            "Pending",
            AccessibleControlsDefaults.resolveTeleportMilestoneState(2, thresholds, 50, isFailed = false),
        )
        assertEquals(
            "Pending",
            AccessibleControlsDefaults.resolveTeleportMilestoneState(3, thresholds, 50, isFailed = false),
        )

        // At 50% when teleport fails: active stage reports Failed, earlier stages stay Completed, later stages stay Pending
        assertEquals(
            "Completed",
            AccessibleControlsDefaults.resolveTeleportMilestoneState(0, thresholds, 50, isFailed = true),
        )
        assertEquals(
            "Failed",
            AccessibleControlsDefaults.resolveTeleportMilestoneState(1, thresholds, 50, isFailed = true),
        )
        assertEquals(
            "Pending",
            AccessibleControlsDefaults.resolveTeleportMilestoneState(2, thresholds, 50, isFailed = true),
        )

        // At 100% success: every stage reports Completed
        for (idx in thresholds.indices) {
            assertEquals(
                "Completed",
                AccessibleControlsDefaults.resolveTeleportMilestoneState(idx, thresholds, 100, isFailed = false),
            )
        }

        val milestoneCfg =
            SemanticsConfiguration().apply(
                AccessibleControlsDefaults.buildMilestoneSemantics("Transferring", "In progress"),
            )
        assertEquals(listOf("Milestone Transferring"), milestoneCfg[SemanticsProperties.ContentDescription])
        assertEquals("In progress", milestoneCfg[SemanticsProperties.StateDescription])
    }

    @Test
    fun teleportMilestoneColorsMeetWcagContrastAcrossAll1344PaletteByLayoutCombinations() {
        assertEquals(64, Palettes.ALL.size)
        assertEquals(21, LayoutPacks.ALL.size)
        for (palette in Palettes.ALL) {
            for (layout in LayoutPacks.ALL) {
                val scheme = buildLinkpointColorScheme(palette, layout)
                for ((reached, failed) in listOf(false to false, true to false, true to true)) {
                    val tag = "${palette.key}×${layout.key} (reached=$reached, failed=$failed)"
                    val colors =
                        AccessibleControlsDefaults.resolveTeleportMilestoneColors(
                            reached = reached,
                            isFailed = failed,
                            surface = scheme.surface,
                            surfaceVariant = scheme.surfaceVariant,
                            onSurface = scheme.onSurface,
                            onSurfaceVariant = scheme.onSurfaceVariant,
                            primary = scheme.primary,
                            error = scheme.error,
                            outlineVariant = scheme.outlineVariant,
                        )
                    val textRatio = ColorContrast.contrastRatio(colors.textTint, colors.effectiveBackground)
                    val iconRatio = ColorContrast.contrastRatio(colors.iconTint, colors.effectiveBackground)
                    val borderSurfaceRatio = ColorContrast.contrastRatio(colors.borderColor, scheme.surface)
                    val borderInnerRatio = ColorContrast.contrastRatio(colors.borderColor, colors.effectiveBackground)

                    assertTrue("$tag text contrast was $textRatio (< 4.45)", textRatio >= 4.45)
                    assertTrue("$tag icon contrast was $iconRatio (< 2.95)", iconRatio >= 2.95)
                    assertTrue(
                        "$tag border vs surface contrast was $borderSurfaceRatio (< 2.95)",
                        borderSurfaceRatio >= 2.95,
                    )
                    assertTrue(
                        "$tag border vs inner contrast was $borderInnerRatio (< 2.95)",
                        borderInnerRatio >= 2.95,
                    )
                }
            }
        }
    }

    @Test
    fun chatAuthorshipPrefixAndTranscriptMergingAvoidColorOnlyIdentity() {
        val outgoing =
            ChatEntry(
                id = 1L,
                kind = ChatKind.LOCAL,
                fromName = "Alex Resident",
                fromId = UUID.randomUUID(),
                text = "Hello world",
                outgoing = true,
                timestampMs = 1_700_000_000_000L,
            )
        val incoming =
            ChatEntry(
                id = 2L,
                kind = ChatKind.LOCAL,
                fromName = "Sam Builder",
                fromId = UUID.randomUUID(),
                text = "Welcome!",
                chatType = 2,
                outgoing = false,
                timestampMs = 1_700_000_001_000L,
            )

        assertEquals("You · Alex Resident", AccessibleControlsDefaults.formatChatSenderHeader(outgoing))
        assertEquals("Incoming · Sam Builder", AccessibleControlsDefaults.formatChatSenderHeader(incoming))
        assertEquals(
            "You · Alex Resident",
            AccessibleControlsDefaults.formatChatSenderHeader(fromName = "Alex Resident", outgoing = true),
        )
        assertEquals(
            "Incoming · Sam Builder",
            AccessibleControlsDefaults.formatChatSenderHeader(fromName = "Sam Builder", outgoing = false),
        )
        assertEquals("You", AccessibleControlsDefaults.formatChatSenderHeader(fromName = "   ", outgoing = true))
        assertEquals("Incoming", AccessibleControlsDefaults.formatChatSenderHeader(fromName = "", outgoing = false))
        assertEquals("You", AccessibleControlsDefaults.formatChatSenderHeader(fromName = " you ", outgoing = true))
        assertEquals(
            "Incoming",
            AccessibleControlsDefaults.formatChatSenderHeader(fromName = "INCOMING", outgoing = false),
        )
        assertEquals("(shouts) Welcome!", AccessibleControlsDefaults.formatChatBodyText(incoming))
        assertEquals(
            "Incoming · Sam Builder, 12:30 PM: (shouts) Welcome!",
            AccessibleControlsDefaults.formatChatRowAnnouncement(incoming, "12:30 PM"),
        )
    }

    @Test
    fun chatAnnouncementCoalescerSuppressesScrollbackFiltersMutedAndCoalescesBursts() {
        val mutedSender = UUID.randomUUID()
        val alice = UUID.randomUUID()
        val bob = UUID.randomUUID()

        val initialScrollback =
            listOf(
                ChatEntry(
                    id = 10L,
                    kind = ChatKind.LOCAL,
                    fromName = "History",
                    fromId = alice,
                    text = "Old chat",
                    timestampMs = 1_000L,
                ),
            )
        val coalescer = ChatAnnouncementCoalescer(throttleMs = 1_500L)

        // Initial mount snapshot must never be announced
        assertFalse(coalescer.ingest(initialScrollback))
        assertNull(coalescer.flush(nowMs = 1_000L))

        // Outgoing and muted messages must be ignored
        val withIgnored =
            initialScrollback +
                listOf(
                    ChatEntry(
                        id = 11L,
                        kind = ChatKind.LOCAL,
                        fromName = "Me",
                        fromId = UUID.randomUUID(),
                        text = "My own message",
                        outgoing = true,
                        timestampMs = 1_100L,
                    ),
                    ChatEntry(
                        id = 12L,
                        kind = ChatKind.LOCAL,
                        fromName = "Spammer",
                        fromId = mutedSender,
                        text = "Blocked spam",
                        outgoing = false,
                        timestampMs = 1_150L,
                    ),
                )
        assertFalse(coalescer.ingest(withIgnored, mutedIds = setOf(mutedSender)))
        assertNull(coalescer.flush(nowMs = 1_200L))

        // First real incoming message emits immediately
        val firstIncoming =
            withIgnored +
                ChatEntry(
                    id = 13L,
                    kind = ChatKind.IM,
                    fromName = "Alice",
                    fromId = alice,
                    text = "Want to TP?",
                    outgoing = false,
                    timestampMs = 2_000L,
                )
        assertTrue(coalescer.ingest(firstIncoming, mutedIds = setOf(mutedSender)))
        assertEquals("Incoming message from Alice: Want to TP?", coalescer.flush(nowMs = 2_000L))

        // Rapid burst within 1.5s throttle window coalesces until 3_500ms
        val burst =
            firstIncoming +
                listOf(
                    ChatEntry(
                        id = 14L,
                        kind = ChatKind.LOCAL,
                        fromName = "Bob",
                        fromId = bob,
                        text = "First line",
                        outgoing = false,
                        timestampMs = 2_400L,
                    ),
                    ChatEntry(
                        id = 15L,
                        kind = ChatKind.LOCAL,
                        fromName = "Bob",
                        fromId = bob,
                        text = "Second line",
                        outgoing = false,
                        timestampMs = 2_550L,
                    ),
                )
        assertTrue(coalescer.ingest(burst, mutedIds = setOf(mutedSender)))
        assertNull(coalescer.flush(nowMs = 2_600L))
        assertEquals(900L, coalescer.remainingDelayMs(nowMs = 2_600L))

        val coalesced = coalescer.flush(nowMs = 3_500L)
        assertNotNull(coalesced)
        assertEquals("2 new messages. Latest from Bob: Second line", coalesced)
    }

    @Test
    fun chatAnnouncementCoalescerHandlesGroupChatAndSuppressionWithoutReplay() {
        val groupId = UUID.randomUUID()
        val mutedSender = UUID.randomUUID()
        val alice = UUID.randomUUID()
        val bob = UUID.randomUUID()
        val groupNames = mapOf(groupId to "Builders")

        val initialScrollback =
            listOf(
                GroupChatEntry(
                    id = 100L,
                    groupId = groupId,
                    fromName = "History",
                    fromId = alice,
                    text = "Earlier group chat",
                    outgoing = false,
                    timestampMs = 1_000L,
                ),
            )
        val coalescer = ChatAnnouncementCoalescer(throttleMs = 1_500L)

        // Initial scrollback must be suppressed on mount
        assertFalse(coalescer.ingestGroupChat(initialScrollback, groupNames = groupNames))
        assertNull(coalescer.flush(nowMs = 1_000L))

        // Outgoing and muted group messages must be ignored
        val withIgnored =
            initialScrollback +
                listOf(
                    GroupChatEntry(
                        id = 101L,
                        groupId = groupId,
                        fromName = "Me",
                        fromId = UUID.randomUUID(),
                        text = "My reply",
                        outgoing = true,
                        timestampMs = 1_100L,
                    ),
                    GroupChatEntry(
                        id = 102L,
                        groupId = groupId,
                        fromName = "Spammer",
                        fromId = mutedSender,
                        text = "Blocked group spam",
                        outgoing = false,
                        timestampMs = 1_150L,
                    ),
                )
        assertFalse(coalescer.ingestGroupChat(withIgnored, groupNames = groupNames, mutedIds = setOf(mutedSender)))
        assertNull(coalescer.flush(nowMs = 1_200L))

        // First real incoming group message emits immediately
        val firstIncoming =
            withIgnored +
                GroupChatEntry(
                    id = 103L,
                    groupId = groupId,
                    fromName = "Alice",
                    fromId = alice,
                    text = "Welcome to the build!",
                    outgoing = false,
                    timestampMs = 2_000L,
                )
        assertTrue(coalescer.ingestGroupChat(firstIncoming, groupNames = groupNames, mutedIds = setOf(mutedSender)))
        assertEquals(
            "Incoming in Builders from Alice: Welcome to the build!",
            coalescer.flush(nowMs = 2_000L),
        )

        // Rapid burst within 1.5s throttle window coalesces until 3_500ms
        val burst =
            firstIncoming +
                listOf(
                    GroupChatEntry(
                        id = 104L,
                        groupId = groupId,
                        fromName = "Bob",
                        fromId = bob,
                        text = "Line 1",
                        outgoing = false,
                        timestampMs = 2_300L,
                    ),
                    GroupChatEntry(
                        id = 105L,
                        groupId = groupId,
                        fromName = "Bob",
                        fromId = bob,
                        text = "Line 2",
                        outgoing = false,
                        timestampMs = 2_500L,
                    ),
                )
        assertTrue(coalescer.ingestGroupChat(burst, groupNames = groupNames, mutedIds = setOf(mutedSender)))
        assertNull(coalescer.flush(nowMs = 2_600L))
        assertEquals(
            "2 new group messages. Latest in Builders from Bob: Line 2",
            coalescer.flush(nowMs = 3_500L),
        )

        // When suppressed (e.g. input focused or ChatScreen visible), incoming messages are dropped without later replay
        val whileSuppressed =
            burst +
                GroupChatEntry(
                    id = 106L,
                    groupId = groupId,
                    fromName = "Alice",
                    fromId = alice,
                    text = "Should not replay",
                    outgoing = false,
                    timestampMs = 4_000L,
                )
        assertFalse(
            coalescer.ingestGroupChat(
                whileSuppressed,
                groupNames = groupNames,
                mutedIds = setOf(mutedSender),
                suppress = true,
            ),
        )
        assertNull(coalescer.flush(nowMs = 6_000L))
        // Unsuppressing later with no new messages must not replay the suppressed entry
        assertFalse(
            coalescer.ingestGroupChat(
                whileSuppressed,
                groupNames = groupNames,
                mutedIds = setOf(mutedSender),
                suppress = false,
            ),
        )
        assertNull(coalescer.flush(nowMs = 7_000L))
    }

    @Test
    fun chatAnnouncementCoalescerHandlesConferenceChatAndSuppressionWithoutReplay() {
        val sessionId = UUID.randomUUID()
        val mutedSender = UUID.randomUUID()
        val alice = UUID.randomUUID()
        val bob = UUID.randomUUID()
        val titles = mapOf(sessionId to "Weekend Plans")

        val initialScrollback =
            listOf(
                ConferenceChatEntry(
                    id = 100L,
                    sessionId = sessionId,
                    fromName = "History",
                    fromId = alice,
                    text = "Earlier conference chat",
                    outgoing = false,
                    timestampMs = 1_000L,
                ),
            )
        val coalescer = ChatAnnouncementCoalescer(throttleMs = 1_500L)

        // Initial scrollback must be suppressed on mount
        assertFalse(coalescer.ingestConferenceChat(initialScrollback, conferenceTitles = titles))
        assertNull(coalescer.flush(nowMs = 1_000L))

        // Outgoing and muted conference messages must be ignored
        val withIgnored =
            initialScrollback +
                listOf(
                    ConferenceChatEntry(
                        id = 101L,
                        sessionId = sessionId,
                        fromName = "Me",
                        fromId = UUID.randomUUID(),
                        text = "My reply",
                        outgoing = true,
                        timestampMs = 1_100L,
                    ),
                    ConferenceChatEntry(
                        id = 102L,
                        sessionId = sessionId,
                        fromName = "Spammer",
                        fromId = mutedSender,
                        text = "Blocked conference spam",
                        outgoing = false,
                        timestampMs = 1_150L,
                    ),
                )
        assertFalse(coalescer.ingestConferenceChat(withIgnored, conferenceTitles = titles, mutedIds = setOf(mutedSender)))
        assertNull(coalescer.flush(nowMs = 1_200L))

        // First real incoming conference message emits immediately
        val firstIncoming =
            withIgnored +
                ConferenceChatEntry(
                    id = 103L,
                    sessionId = sessionId,
                    fromName = "Alice",
                    fromId = alice,
                    text = "Welcome to the conference!",
                    outgoing = false,
                    timestampMs = 2_000L,
                )
        assertTrue(coalescer.ingestConferenceChat(firstIncoming, conferenceTitles = titles, mutedIds = setOf(mutedSender)))
        assertEquals(
            "Incoming in Weekend Plans from Alice: Welcome to the conference!",
            coalescer.flush(nowMs = 2_000L),
        )

        // Rapid burst within 1.5s throttle window coalesces until 3_500ms
        val burst =
            firstIncoming +
                listOf(
                    ConferenceChatEntry(
                        id = 104L,
                        sessionId = sessionId,
                        fromName = "Bob",
                        fromId = bob,
                        text = "Line 1",
                        outgoing = false,
                        timestampMs = 2_300L,
                    ),
                    ConferenceChatEntry(
                        id = 105L,
                        sessionId = sessionId,
                        fromName = "Bob",
                        fromId = bob,
                        text = "Line 2",
                        outgoing = false,
                        timestampMs = 2_500L,
                    ),
                )
        assertTrue(coalescer.ingestConferenceChat(burst, conferenceTitles = titles, mutedIds = setOf(mutedSender)))
        assertNull(coalescer.flush(nowMs = 2_600L))
        assertEquals(
            "2 new conference messages. Latest in Weekend Plans from Bob: Line 2",
            coalescer.flush(nowMs = 3_500L),
        )

        // Suppressed incoming messages are dropped without later replay
        val whileSuppressed =
            burst +
                ConferenceChatEntry(
                    id = 106L,
                    sessionId = sessionId,
                    fromName = "Alice",
                    fromId = alice,
                    text = "Should not replay",
                    outgoing = false,
                    timestampMs = 4_000L,
                )
        assertFalse(
            coalescer.ingestConferenceChat(
                whileSuppressed,
                conferenceTitles = titles,
                mutedIds = setOf(mutedSender),
                suppress = true,
            ),
        )
        assertNull(coalescer.flush(nowMs = 6_000L))
        assertFalse(
            coalescer.ingestConferenceChat(
                whileSuppressed,
                conferenceTitles = titles,
                mutedIds = setOf(mutedSender),
                suppress = false,
            ),
        )
        assertNull(coalescer.flush(nowMs = 7_000L))
    }

    @Test
    fun autoPilotAnnouncementTrackerEmitsOnlyOnDiscreteTransitionsAndIgnoresDistanceTicks() {
        val tracker = AutoPilotAnnouncementTracker()
        val targetId = UUID.randomUUID()

        // Initial idle produces no speech
        assertNull(tracker.onTransition(AutoPilotAnnouncementHelper.snapshotForAutoPilot(AutoPilotState.Idle)))

        // Start following emits once
        assertEquals(
            "Following Alice",
            tracker.onTransition(
                AutoPilotAnnouncementHelper.snapshotForAutoPilot(
                    AutoPilotState.Following(targetId = targetId, targetName = "Alice", distanceMeters = 18.0f),
                ),
            ),
        )

        // 10 Hz distance ticks must never re-trigger speech
        for (d in listOf(17.4f, 16.8f, 15.9f, 14.2f, 12.0f, 8.5f)) {
            assertNull(
                "Distance tick $d m must not emit announcement",
                tracker.onTransition(
                    AutoPilotAnnouncementHelper.snapshotForAutoPilot(
                        AutoPilotState.Following(targetId = targetId, targetName = "Alice", distanceMeters = d),
                    ),
                ),
            )
        }

        // Switching target emits a single new transition
        assertEquals(
            "Walking to Harbor Dock",
            tracker.onTransition(
                AutoPilotAnnouncementHelper.snapshotForAutoPilot(
                    AutoPilotState.WalkingTo(
                        label = "Harbor Dock",
                        targetX = 128f,
                        targetY = 64f,
                        targetZ = 25f,
                        distanceMeters = 42.0f,
                    ),
                ),
            ),
        )

        // Distance ticks while walking produce zero announcements
        assertNull(
            tracker.onTransition(
                AutoPilotAnnouncementHelper.snapshotForAutoPilot(
                    AutoPilotState.WalkingTo(
                        label = "Harbor Dock",
                        targetX = 128f,
                        targetY = 64f,
                        targetZ = 25f,
                        distanceMeters = 12.0f,
                    ),
                ),
            ),
        )

        // Transitioning back to Idle emits arrival/stop once
        assertEquals(
            "Arrived at Harbor Dock",
            tracker.onTransition(AutoPilotAnnouncementHelper.snapshotForAutoPilot(AutoPilotState.Idle)),
        )
        assertNull(tracker.onTransition(AutoPilotAnnouncementHelper.snapshotForAutoPilot(AutoPilotState.Idle)))

        // Waypoint strip transitions
        val waypointTracker = AutoPilotAnnouncementTracker()
        val wp = WaypointTarget(x = 90f, y = 110f, z = 25f, label = "Plaza")
        assertEquals(
            "Walking to waypoint Plaza",
            waypointTracker.onTransition(AutoPilotAnnouncementHelper.snapshotForWaypoint(wp, AutoPilotState.Idle)),
        )
        // Same waypoint on next tick emits nothing
        assertNull(
            waypointTracker.onTransition(AutoPilotAnnouncementHelper.snapshotForWaypoint(wp, AutoPilotState.Idle)),
        )
        // Clearing waypoint emits ended once
        assertEquals(
            "Waypoint navigation ended",
            waypointTracker.onTransition(AutoPilotAnnouncementHelper.snapshotForWaypoint(null, AutoPilotState.Idle)),
        )
    }

    @Test
    fun migratedScreensContainZeroRawControlCallsAndPreserveSiblingBoundary() {
        val migratedScreens =
            listOf(
                "src/main/kotlin/app/linkpoint/viewer/ui/LoginScreen.kt",
                "src/main/kotlin/app/linkpoint/viewer/ui/ChatScreen.kt",
                "src/main/kotlin/app/linkpoint/viewer/ui/MoreScreens.kt",
                "src/main/kotlin/app/linkpoint/viewer/ui/SoundScreen.kt",
                "src/main/kotlin/app/linkpoint/viewer/ui/VoiceUi.kt",
                "src/main/kotlin/app/linkpoint/viewer/ui/BugReportUi.kt",
                "src/main/kotlin/app/linkpoint/viewer/ui/ParcelAdminScreen.kt",
                "src/main/kotlin/app/linkpoint/viewer/ui/OutfitsAppearanceScreen.kt",
                "src/main/kotlin/app/linkpoint/viewer/ui/PhototoolsDrawer.kt",
                "src/main/kotlin/app/linkpoint/viewer/ui/EepEditorDialog.kt",
                "src/main/kotlin/app/linkpoint/viewer/ui/AppearancePicker.kt",
                "src/main/kotlin/app/linkpoint/viewer/ui/WorldScreen.kt",
                "src/main/kotlin/app/linkpoint/viewer/ui/BuildStudioSheet.kt",
                "src/main/kotlin/app/linkpoint/viewer/ui/CacheSettingsSection.kt",
                "src/main/kotlin/app/linkpoint/viewer/ui/EepEditorDialog.kt",
            )
        val rawWidgetPattern = Regex("""(?<![A-Za-z0-9_])(Switch|Checkbox|RadioButton|Slider)\s*\(""")

        for (relPath in migratedScreens) {
            val file = resolveAppFile(relPath)
            assertTrue("Expected migrated UI file to exist: $relPath", file.exists())
            val source = file.readText()
            val match = rawWidgetPattern.find(source)
            assertNull(
                "Found raw Material control '${match?.value}' in $relPath — migrate to AccessibleControls.kt",
                match,
            )
        }

        // Verify CacheSettingsSection keeps external switch enabled gate and Clear button outside ThemedSwitchRow
        val cacheSource = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/CacheSettingsSection.kt").readText()
        assertTrue(cacheSource.contains("enabled = host.hasExternalCacheDir"))
        assertTrue(cacheSource.contains("onValueChangeFinished = { host.setCacheTotalLimitMb(sliderMb) }"))
        assertTrue(cacheSource.contains("settings_cache_clear_\${bucket.dirName}"))

        // Verify GroupsScreen clickable Surface rows in InfoScreens.kt carry Role.Button and 48.dp minimum height
        val infoSource = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/InfoScreens.kt").readText()
        // Group notice rows expand/collapse in place and fetch the body on expand.
        assertTrue(infoSource.contains("host.session.requestGroupNoticeBody(noticeId)"))
        assertTrue(infoSource.contains("onExpandedNoticeIdChange(n.noticeId)"))
        // Group rows were extracted into GroupListCard: the list passes
        // onSelectGroup = { onSelectGroup(g) } and the card surface carries
        // Role.Button + 48.dp minimum height.
        assertTrue(infoSource.contains("onSelectGroup = { onSelectGroup(g) }"))
        assertTrue(infoSource.contains(".audioClickable(role = Role.Button) { onSelectGroup() }"))
    }

    @Test
    fun texturePreviewAccessibilityZoomPanSemanticsAndKeyboardControls() {
        // Zoom & pan clamping
        assertEquals(1f, TexturePreviewAccessibility.clampZoom(0.25f), 0.0001f)
        assertEquals(4f, TexturePreviewAccessibility.clampZoom(8f), 0.0001f)
        assertEquals(Offset.Zero, TexturePreviewAccessibility.clampPan(Offset(100f, -50f), zoom = 1f))
        assertEquals(
            Offset(360f, -360f),
            TexturePreviewAccessibility.clampPan(Offset(999f, -999f), zoom = 2f),
        )
        assertEquals(
            app.linkpoint.viewer.ui.UiText.StringResource(
                app.linkpoint.viewer.R.string.commerce_inv_texture_zoom_state,
                "1.00x",
            ),
            TexturePreviewAccessibility.formatZoomState(1f, Offset.Zero),
        )
        assertEquals(
            app.linkpoint.viewer.ui.UiText.StringResource(
                app.linkpoint.viewer.R.string.commerce_inv_texture_zoom_panned_state,
                "2.00x",
            ),
            TexturePreviewAccessibility.formatZoomState(2f, Offset(48f, 0f)),
        )

        val testLabels = TexturePreviewAccessibility.PreviewSemanticsLabels(
            zoomIn = "Zoom in",
            zoomOut = "Zoom out",
            panLeft = "Pan left",
            panRight = "Pan right",
            panUp = "Pan up",
            panDown = "Pan down",
            resetView = "Reset view",
        )

        // At 1x zoom: Zoom in is available, pan/reset actions are omitted
        val actionsAt1x =
            SemanticsConfiguration().apply(
                TexturePreviewAccessibility.buildPreviewSemantics(
                    itemName = "Brick Wall",
                    zoom = 1f,
                    pan = Offset.Zero,
                    onZoomIn = {},
                    onZoomOut = {},
                    onPan = { _, _ -> },
                    onReset = {},
                    previewDescription = "Texture preview of Brick Wall",
                    zoomStateDescription = "Zoom 1.00x",
                    labels = testLabels,
                ),
            )
        assertEquals(listOf("Texture preview of Brick Wall"), actionsAt1x[SemanticsProperties.ContentDescription])
        assertEquals("Zoom 1.00x", actionsAt1x[SemanticsProperties.StateDescription])
        val labelsAt1x = actionsAt1x[SemanticsActions.CustomActions].map { it.label }
        assertEquals(listOf("Zoom in"), labelsAt1x)

        // At 2x zoom: Zoom in, Zoom out, 4 pan actions, and Reset view are registered
        var zoomedIn = 0
        var zoomedOut = 0
        var lastPan = Offset.Zero
        var resets = 0
        val actionsAt2x =
            SemanticsConfiguration().apply(
                TexturePreviewAccessibility.buildPreviewSemantics(
                    itemName = "Brick Wall",
                    zoom = 2f,
                    pan = Offset(48f, 0f),
                    onZoomIn = { zoomedIn++ },
                    onZoomOut = { zoomedOut++ },
                    onPan = { dx, dy -> lastPan = Offset(dx, dy) },
                    onReset = { resets++ },
                    previewDescription = "Texture preview of Brick Wall",
                    zoomStateDescription = "Zoom 2.00x, panned",
                    labels = testLabels,
                ),
            )
        val custom2x = actionsAt2x[SemanticsActions.CustomActions]
        assertEquals(
            listOf("Zoom in", "Zoom out", "Pan left", "Pan right", "Pan up", "Pan down", "Reset view"),
            custom2x.map { it.label },
        )
        val _ = custom2x.first { it.label == "Zoom in" }.action()
        val _ = custom2x.first { it.label == "Pan left" }.action()
        val _ = custom2x.first { it.label == "Reset view" }.action()
        assertEquals(1, zoomedIn)
        assertEquals(Offset(TexturePreviewAccessibility.PAN_STEP, 0f), lastPan)
        assertEquals(1, resets)

        // Keyboard shortcuts: pan ignored at 1x, handled at 2x; +/-/R handled
        assertFalse(
            TexturePreviewAccessibility.handlePreviewKeyEvent(
                key = Key.DirectionLeft,
                type = KeyEventType.KeyDown,
                zoom = 1f,
                onZoomIn = {},
                onZoomOut = {},
                onPan = { _, _ -> },
                onReset = {},
            ),
        )
        assertTrue(
            TexturePreviewAccessibility.handlePreviewKeyEvent(
                key = Key.DirectionRight,
                type = KeyEventType.KeyDown,
                zoom = 2f,
                onZoomIn = {},
                onZoomOut = {},
                onPan = { dx, dy -> lastPan = Offset(dx, dy) },
                onReset = {},
            ),
        )
        assertEquals(Offset(-TexturePreviewAccessibility.PAN_STEP, 0f), lastPan)
        assertTrue(
            TexturePreviewAccessibility.handlePreviewKeyEvent(
                key = Key.Minus,
                type = KeyEventType.KeyDown,
                zoom = 2f,
                onZoomIn = {},
                onZoomOut = { zoomedOut++ },
                onPan = { _, _ -> },
                onReset = {},
            ),
        )
        assertEquals(1, zoomedOut)
    }

    @Test
    fun formatEntityActionLabelPreservesVisibleLabelPrefixAndHandlesFallbacks() {
        // Exact visible label prefix (WCAG 2.5.3 Label in Name)
        assertEquals(
            "Teleport, Maya Vance",
            AccessibleControlsDefaults.formatEntityActionLabel("Teleport", "Maya Vance"),
        )
        assertEquals(
            "Offer TP, Alex Resident",
            AccessibleControlsDefaults.formatEntityActionLabel("  Offer TP ", "  Alex Resident "),
        )
        // Blank or em-dash entity falls back cleanly
        assertEquals(
            "Pay L$, resident",
            AccessibleControlsDefaults.formatEntityActionLabel("Pay L$", "—", fallbackEntity = "resident"),
        )
        assertEquals(
            "Copy UUID",
            AccessibleControlsDefaults.formatEntityActionLabel("Copy UUID", "   "),
        )
        // Deduplication when action already ends with entity name
        assertEquals(
            "Remove Alice",
            AccessibleControlsDefaults.formatEntityActionLabel("Remove Alice", "Alice"),
        )
    }

    @Test
    fun buildStatusSemanticsExposesNameAndStateDescription() {
        val cfg =
            SemanticsConfiguration().apply(
                AccessibleControlsDefaults.buildStatusSemantics(label = "Mesh health", state = "Flagged"),
            )
        assertEquals(listOf("Mesh health"), cfg[SemanticsProperties.ContentDescription])
        assertEquals("Flagged", cfg[SemanticsProperties.StateDescription])
    }

    @Test
    fun statusBadgeColorsMeetWcagContrastAcrossAllPaletteByLayoutCombinations() {
        assertEquals(64, Palettes.ALL.size)
        assertEquals(21, LayoutPacks.ALL.size)
        for (palette in Palettes.ALL) {
            for (layout in LayoutPacks.ALL) {
                val scheme = buildLinkpointColorScheme(palette, layout)
                for (tone in StatusBadgeTone.entries) {
                    val tag = "${palette.key}×${layout.key} (tone=$tone)"
                    val colors =
                        AccessibleControlsDefaults.resolveStatusBadgeColors(
                            tone = tone,
                            surface = scheme.surface,
                            surfaceVariant = scheme.surfaceVariant,
                            onSurface = scheme.onSurface,
                            onSurfaceVariant = scheme.onSurfaceVariant,
                            primary = scheme.primary,
                            error = scheme.error,
                            ok = Color(palette.c.getValue("ok")),
                            warn = Color(palette.c.getValue("warn")),
                            outlineVariant = scheme.outlineVariant,
                        )
                    val textRatio = ColorContrast.contrastRatio(colors.textTint, colors.effectiveBackground)
                    val iconRatio = ColorContrast.contrastRatio(colors.iconTint, colors.effectiveBackground)
                    val borderSurfaceRatio = ColorContrast.contrastRatio(colors.borderColor, scheme.surface)
                    val borderInnerRatio = ColorContrast.contrastRatio(colors.borderColor, colors.effectiveBackground)

                    assertTrue("$tag text contrast was $textRatio (< 4.45)", textRatio >= 4.45)
                    assertTrue("$tag icon contrast was $iconRatio (< 2.95)", iconRatio >= 2.95)
                    assertTrue(
                        "$tag border vs surface contrast was $borderSurfaceRatio (< 2.95)",
                        borderSurfaceRatio >= 2.95,
                    )
                    assertTrue(
                        "$tag border vs inner contrast was $borderInnerRatio (< 2.95)",
                        borderInnerRatio >= 2.95,
                    )
                }
            }
        }
    }

    @Test
    fun statusBadgeAndTintedSurfaceColorsPassAll128ModesAcrossAllParentSurfaces() {
        assertEquals(64, Palettes.ALL.size)
        val auditedModes = listOf(
            "std" to LayoutPacks.DEFAULT,
            "void" to LayoutPacks.LCARS,
        )
        val blendFractions = listOf(0.14f, 0.16f, 0.22f)
        val failures = mutableListOf<String>()

        for (palette in Palettes.ALL) {
            val ok = Color(palette.c.getValue("ok"))
            val warn = Color(palette.c.getValue("warn"))
            for ((modeName, layout) in auditedModes) {
                val scheme = buildLinkpointColorScheme(palette, layout)
                val parentSurfaces = listOf(
                    "surface" to scheme.surface,
                    "surfaceContainerLow" to scheme.surfaceContainerLow,
                    "surfaceContainer" to scheme.surfaceContainer,
                    "surfaceContainerHigh" to scheme.surfaceContainerHigh,
                )

                for ((surfaceName, parentSurface) in parentSurfaces) {
                    // 1. resolveStatusBadgeColors across all tones & custom blend fractions
                    for (tone in StatusBadgeTone.entries) {
                        for (blend in blendFractions) {
                            val colors = AccessibleControlsDefaults.resolveStatusBadgeColors(
                                tone = tone,
                                surface = parentSurface,
                                surfaceVariant = scheme.surfaceVariant,
                                onSurface = scheme.onSurface,
                                onSurfaceVariant = scheme.onSurfaceVariant,
                                primary = scheme.primary,
                                error = scheme.error,
                                ok = ok,
                                warn = warn,
                                outlineVariant = scheme.outlineVariant,
                                blendFraction = blend,
                            )
                            val tag = "${palette.key}+$modeName/$surfaceName/badge($tone,$blend)"
                            val textRatio = ColorContrast.contrastRatio(colors.textTint, colors.effectiveBackground)
                            val iconRatio = ColorContrast.contrastRatio(colors.iconTint, colors.effectiveBackground)
                            val borderParentRatio = ColorContrast.contrastRatio(colors.borderColor, parentSurface)
                            val borderInnerRatio = ColorContrast.contrastRatio(colors.borderColor, colors.effectiveBackground)
                            if (textRatio < ColorContrast.WCAG_AA_TEXT - 0.05) {
                                failures += "$tag text=${"%.2f".format(textRatio)}:1"
                            }
                            if (iconRatio < ColorContrast.WCAG_AA_CHROME - 0.05) {
                                failures += "$tag icon=${"%.2f".format(iconRatio)}:1"
                            }
                            if (borderParentRatio < ColorContrast.WCAG_AA_CHROME - 0.05) {
                                failures += "$tag borderVsParent=${"%.2f".format(borderParentRatio)}:1"
                            }
                            if (borderInnerRatio < ColorContrast.WCAG_AA_CHROME - 0.05) {
                                failures += "$tag borderVsInner=${"%.2f".format(borderInnerRatio)}:1"
                            }
                        }
                    }

                    // 2. resolveTintedSurfaceColors for multi-line / key-value telemetry tiles
                    val semanticTints = listOf(
                        "ok" to ok,
                        "warn" to warn,
                        "error" to scheme.error,
                    )
                    for ((tintName, tintColor) in semanticTints) {
                        for (blend in blendFractions) {
                            val colors = AccessibleControlsDefaults.resolveTintedSurfaceColors(
                                parentSurface = parentSurface,
                                tintSource = tintColor,
                                blendFraction = blend,
                            )
                            val expectedBg = ColorContrast.blend(parentSurface, tintColor, blend)
                            assertEquals(expectedBg, colors.effectiveBackground)
                            val tag = "${palette.key}+$modeName/$surfaceName/tile($tintName,$blend)"
                            val textRatio = ColorContrast.contrastRatio(colors.textTint, colors.effectiveBackground)
                            val iconRatio = ColorContrast.contrastRatio(colors.iconTint, colors.effectiveBackground)
                            val borderParentRatio = ColorContrast.contrastRatio(colors.borderColor, parentSurface)
                            val borderInnerRatio = ColorContrast.contrastRatio(colors.borderColor, colors.effectiveBackground)
                            if (textRatio < ColorContrast.WCAG_AA_TEXT - 0.05) {
                                failures += "$tag text=${"%.2f".format(textRatio)}:1"
                            }
                            if (iconRatio < ColorContrast.WCAG_AA_CHROME - 0.05) {
                                failures += "$tag icon=${"%.2f".format(iconRatio)}:1"
                            }
                            if (borderParentRatio < ColorContrast.WCAG_AA_CHROME - 0.05) {
                                failures += "$tag borderVsParent=${"%.2f".format(borderParentRatio)}:1"
                            }
                            if (borderInnerRatio < ColorContrast.WCAG_AA_CHROME - 0.05) {
                                failures += "$tag borderVsInner=${"%.2f".format(borderInnerRatio)}:1"
                            }
                        }
                    }
                }
            }
        }

        assertTrue(
            "Expected 0 contrast failures across 128 palette modes × 4 parent surfaces, got ${failures.size}:\n" +
                failures.take(20).joinToString("\n"),
            failures.isEmpty(),
        )
    }

    @Test
    fun themedHudChipSourceGuardrailBlocksDynamicActiveWithoutSemantics() {
        val uiDir = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui")
        assertTrue("Expected UI directory to exist: ${uiDir.path}", uiDir.isDirectory)
        val ktFiles =
            uiDir
                .walkTopDown()
                .filter { it.isFile && it.extension == "kt" }
                .sortedBy { it.path }
                .toList()
        val callPattern = Regex("""\bThemedHudChip\s*\(""")
        val activePattern = Regex("""\bactive\s*=\s*([^,\n)]+)""")
        val stateParamPattern = Regex("""\b(selected|checked|stateDescription)\s*=""")
        val violations = mutableListOf<String>()

        for (file in ktFiles) {
            val source = file.readText()
            for (match in callPattern.findAll(source)) {
                val prefixStart = (match.range.first - 12).coerceAtLeast(0)
                if (source.substring(prefixStart, match.range.first).contains("fun ")) continue
                // Balance parentheses to extract the full call expression.
                var depth = 0
                var i = match.range.last
                var inStr = false
                var escaped = false
                while (i < source.length) {
                    val ch = source[i]
                    if (inStr) {
                        if (escaped) {
                            escaped = false
                        } else if (ch == '\\') {
                            escaped = true
                        } else if (ch == '"') {
                            inStr = false
                        }
                    } else {
                        when (ch) {
                            '"' -> inStr = true

                            '(' -> depth++

                            ')' -> {
                                depth--
                                if (depth == 0) break
                            }
                        }
                    }
                    i++
                }
                val callSource = source.substring(match.range.first, (i + 1).coerceAtMost(source.length))
                val activeMatch = activePattern.find(callSource) ?: continue
                val activeExpr = activeMatch.groupValues[1].trim()
                if (activeExpr == "true" || activeExpr == "false") continue
                if (!stateParamPattern.containsMatchIn(callSource)) {
                    val line = source.substring(0, match.range.first).count { it == '\n' } + 1
                    violations +=
                        "${file.name}:$line passes dynamic active=$activeExpr without selected/checked/stateDescription"
                }
            }
        }

        assertTrue(
            "Found stateful ThemedHudChip call sites missing selected/checked/stateDescription:\n" +
                violations.joinToString("\n"),
            violations.isEmpty(),
        )
    }

    @Test
    fun themedHudChipExposesNonColorCuesLabelInNameAndSelectableGroups() {
        val chromeSrc =
            resolveAppFile(
                "src/main/kotlin/app/linkpoint/viewer/ui/components/ThemedToolChrome.kt",
            ).readText()
        assertTrue("ThemedHudChip must bind checked to Modifier.audioToggleable", chromeSrc.contains("Modifier.audioToggleable("))
        assertTrue(
            "ThemedHudChip must bind selected to Modifier.audioSelectable",
            chromeSrc.contains("Modifier.audioSelectable("),
        )
        assertTrue(
            "ThemedHudChip must render 14.dp Icons.Filled.Check active cue",
            chromeSrc.contains("Icons.Filled.Check") && chromeSrc.contains("14.dp"),
        )
        assertTrue(
            "ThemedHudChip must draw 3.dp TOP_PIVOT bottom bar",
            chromeSrc.contains("NavChrome.TOP_PIVOT") && chromeSrc.contains("3.dp"),
        )
        assertTrue("ThemedHudChip must draw 2.dp active border on framed packs", chromeSrc.contains("2.dp"))

        // WCAG 2.2 SC 2.5.3 Label in Name on world_stats_toggle_chip
        val worldSrc = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/WorldScreen.kt").readText()
        assertFalse(
            "world_stats_toggle_chip must not override its visible label with Hide/Show contentDescription",
            worldSrc.contains("Hide Filament and OpenGL ES render stats"),
        )

        val controlsSrc = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/ControlsSettingsScreen.kt").readText()
        assertTrue(
            "ControlsSettingsScreen rebind chips must start accessible names with visible text",
            controlsSrc.contains("stringResource(R.string.settings_controls_primary_key_cd, primaryVisibleLabel,") &&
                controlsSrc.contains("stringResource(R.string.settings_controls_alternate_key_cd, secondaryVisibleLabel,") &&
                controlsSrc.contains("stringResource(R.string.settings_controls_gamepad_button_cd, gamepadVisibleLabel,"),
        )
        assertTrue(
            "ControlsSettingsScreen rebind chips must expose Bound/Unbound stateDescription",
            controlsSrc.contains("""if (primaryKey != null) boundLabel else unboundLabel"""),
        )

        val diagramSrc =
            resolveAppFile(
                "src/main/kotlin/app/linkpoint/viewer/ui/ControllerMappingDiagram.kt",
            ).readText()
        assertTrue(
            "ControllerMappingDiagram picker chips must use ControllerMappingAccessibility.pickerChipContentDescription",
            diagramSrc.contains("ControllerMappingAccessibility.pickerChipContentDescription(spec, owner)"),
        )

        // Sub-tab and single-choice strips must wrap items in selectableGroup()
        // (GridSearchScreen's category tabs now live in Root.kt's unified shell bar.)
        val groupFiles =
            listOf(
                "src/main/kotlin/app/linkpoint/viewer/ui/LoginScreen.kt",
                "src/main/kotlin/app/linkpoint/viewer/ui/InventoryShoppingToolsUi.kt",
                "src/main/kotlin/app/linkpoint/viewer/ui/PresenceAndLogsUi.kt",
                "src/main/kotlin/app/linkpoint/viewer/ui/MeshUploadDialog.kt",
                "src/main/kotlin/app/linkpoint/viewer/ui/ParcelAdminScreen.kt",
                "src/main/kotlin/app/linkpoint/viewer/ui/ProfileExtrasDialog.kt",
                "src/main/kotlin/app/linkpoint/viewer/ui/BugReportUi.kt",
                "src/main/kotlin/app/linkpoint/viewer/ui/CacheSettingsSection.kt",
                "src/main/kotlin/app/linkpoint/viewer/ui/LindenPaymentModal.kt",
                "src/main/kotlin/app/linkpoint/viewer/ui/ControllerMappingDiagram.kt",
                "src/main/kotlin/app/linkpoint/viewer/ui/GraphicsSettingsSection.kt",
                "src/main/kotlin/app/linkpoint/viewer/ui/Root.kt",
            )
        for (relPath in groupFiles) {
            val content = resolveAppFile(relPath).readText()
            assertTrue(
                "Expected $relPath to wrap tab/radio chip strips in selectableGroup()",
                content.contains(".selectableGroup()"),
            )
        }
    }

    @Test
    fun worldTextInputFocusSingleFieldUnmountRestoresKeyboardRouting() {
        val worldInput =
            WorldInputController(InputConfig.DEFAULT).apply {
                worldActive = true
            }
        val field = WorldTextInputFocusHandle(worldInput)

        // Initial unfocused callback is a no-op.
        field.onFocusChanged(false)
        assertFalse(worldInput.textInputFocused)
        assertEquals(0, WorldTextInputFocusHandle.activeFocusCount(worldInput))

        // Focusing the field suppresses 3D movement keys.
        field.onFocusChanged(true)
        assertTrue(worldInput.textInputFocused)
        assertEquals(1, WorldTextInputFocusHandle.activeFocusCount(worldInput))
        assertFalse(worldInput.dispatchKeyDirect(KeyEvent.KEYCODE_W, down = true))

        // Unmounting the dialog/sheet while focused must clear suppression immediately.
        field.onDispose()
        assertFalse(worldInput.textInputFocused)
        assertEquals(0, WorldTextInputFocusHandle.activeFocusCount(worldInput))
        assertTrue(worldInput.dispatchKeyDirect(KeyEvent.KEYCODE_W, down = true))
        assertTrue(worldInput.axes.value.moveForward > 0.5f)
    }

    @Test
    fun worldTextInputFocusTwoFieldTransferKeepsSuppressionActive() {
        val worldInput =
            WorldInputController(InputConfig.DEFAULT).apply {
                worldActive = true
            }
        val fieldA = WorldTextInputFocusHandle(worldInput)
        val fieldB = WorldTextInputFocusHandle(worldInput)

        // Field A acquires focus.
        fieldA.onFocusChanged(true)
        assertTrue(worldInput.textInputFocused)
        assertEquals(1, WorldTextInputFocusHandle.activeFocusCount(worldInput))

        // Field B acquires focus before Field A blurs or disposes.
        fieldB.onFocusChanged(true)
        assertTrue(worldInput.textInputFocused)
        assertEquals(2, WorldTextInputFocusHandle.activeFocusCount(worldInput))

        // Field A blurring must not clear suppression while Field B is still focused.
        fieldA.onFocusChanged(false)
        assertTrue(worldInput.textInputFocused)
        assertEquals(1, WorldTextInputFocusHandle.activeFocusCount(worldInput))
        assertFalse(worldInput.dispatchKeyDirect(KeyEvent.KEYCODE_W, down = true))

        // Repeating the overlapping transfer where the previous field disposes directly while focused.
        val fieldC = WorldTextInputFocusHandle(worldInput)
        fieldC.onFocusChanged(true)
        assertEquals(2, WorldTextInputFocusHandle.activeFocusCount(worldInput))
        fieldB.onDispose()
        assertTrue(worldInput.textInputFocused)
        assertEquals(1, WorldTextInputFocusHandle.activeFocusCount(worldInput))
        assertFalse(worldInput.dispatchKeyDirect(KeyEvent.KEYCODE_W, down = true))

        // Disposing the final focused field restores 3D keyboard routing.
        fieldC.onDispose()
        assertFalse(worldInput.textInputFocused)
        assertEquals(0, WorldTextInputFocusHandle.activeFocusCount(worldInput))
        assertTrue(worldInput.dispatchKeyDirect(KeyEvent.KEYCODE_W, down = true))
    }

    @Test
    fun worldTextInputFocusIgnoresDuplicateAndStaleTransitions() {
        val worldInput = WorldInputController(InputConfig.DEFAULT)
        val fieldA = WorldTextInputFocusHandle(worldInput)
        val fieldB = WorldTextInputFocusHandle(worldInput)

        // Duplicate focus-true notifications must not double-count.
        fieldA.onFocusChanged(true)
        fieldA.onFocusChanged(true)
        assertEquals(1, WorldTextInputFocusHandle.activeFocusCount(worldInput))

        // Dispose releases once; subsequent stale blur or second dispose must not underflow or
        // disrupt another field that later acquires focus.
        fieldA.onDispose()
        assertFalse(worldInput.textInputFocused)
        assertEquals(0, WorldTextInputFocusHandle.activeFocusCount(worldInput))

        fieldB.onFocusChanged(true)
        assertEquals(1, WorldTextInputFocusHandle.activeFocusCount(worldInput))
        fieldA.onFocusChanged(false)
        fieldA.onDispose()
        assertTrue(worldInput.textInputFocused)
        assertEquals(1, WorldTextInputFocusHandle.activeFocusCount(worldInput))

        fieldB.onFocusChanged(false)
        assertFalse(worldInput.textInputFocused)
        assertEquals(0, WorldTextInputFocusHandle.activeFocusCount(worldInput))
    }

    @Test
    fun modalEditorTextFieldsUseWorldTextInputFocusWithoutRawFocusMutations() {
        val migratedModals =
            mapOf(
                "src/main/kotlin/app/linkpoint/viewer/ui/BuildStudioSheet.kt" to 15,
                "src/main/kotlin/app/linkpoint/viewer/ui/EepEditorDialog.kt" to 1,
                "src/main/kotlin/app/linkpoint/viewer/ui/EstateToolsSection.kt" to 1,
                // Find, replace, go-to-line, and the source editor itself.
                "src/main/kotlin/app/linkpoint/viewer/ui/LslScriptEditorDialog.kt" to 4,
                "src/main/kotlin/app/linkpoint/viewer/ui/OutfitBomDialogs.kt" to 3,
            )
        val rawFocusMutation = Regex("""onFocusChanged\s*\{[^}]*textInputFocused""")
        val helperUsage = Regex("""\.worldTextInputFocus\(\s*host\.worldInput\s*\)""")

        for ((relPath, expectedCount) in migratedModals) {
            val file = resolveAppFile(relPath)
            assertTrue("Expected modal UI file to exist: $relPath", file.exists())
            val source = file.readText()
            assertNull(
                "Found raw textInputFocused mutation in $relPath — use Modifier.worldTextInputFocus",
                rawFocusMutation.find(source),
            )
            val actualCount = helperUsage.findAll(source).count()
            assertEquals(
                "Expected $expectedCount worldTextInputFocus sites in $relPath",
                expectedCount,
                actualCount,
            )
        }
    }

    @Test
    fun masterAudioMuteSemanticsExposeSwitchRoleLabelAndMutedState() {
        val unmutedCfg =
            SemanticsConfiguration().apply(
                AccessibleControlsDefaults.buildMasterAudioMuteSemantics(muted = false),
            )
        assertEquals(listOf("Mute world audio"), unmutedCfg[SemanticsProperties.ContentDescription])
        assertEquals("Unmuted", unmutedCfg[SemanticsProperties.StateDescription])
        assertEquals(androidx.compose.ui.semantics.Role.Switch, unmutedCfg[SemanticsProperties.Role])

        val mutedCfg =
            SemanticsConfiguration().apply(
                AccessibleControlsDefaults.buildMasterAudioMuteSemantics(muted = true),
            )
        assertEquals(listOf("Mute world audio"), mutedCfg[SemanticsProperties.ContentDescription])
        assertEquals("Muted", mutedCfg[SemanticsProperties.StateDescription])
        assertEquals(androidx.compose.ui.semantics.Role.Switch, mutedCfg[SemanticsProperties.Role])
    }

    @Test
    fun masterAudioMuteColorsMeetWcagContrastAcrossAllPaletteByLayoutCombinations() {
        for (palette in Palettes.ALL) {
            for (layout in LayoutPacks.ALL) {
                val scheme = buildLinkpointColorScheme(palette, layout)
                for (muted in listOf(false, true)) {
                    for (floating in listOf(false, true)) {
                        val tag = "${palette.key}×${layout.key} (muted=$muted, floating=$floating)"
                        val colors =
                            AccessibleControlsDefaults.resolveMasterAudioMuteColors(
                                muted = muted,
                                surface = scheme.surface,
                                surfaceContainer = scheme.surfaceContainerHigh,
                                primary = scheme.primary,
                                primaryContainer = scheme.primaryContainer,
                                onPrimaryContainer = scheme.onPrimaryContainer,
                                onSurfaceVariant = scheme.onSurfaceVariant,
                                error = scheme.error,
                                outlineVariant = scheme.outlineVariant,
                                tonalFloating = floating,
                            )
                        val iconRatio = ColorContrast.contrastRatio(colors.iconTint, colors.effectiveBackground)
                        val borderSurfaceRatio = ColorContrast.contrastRatio(colors.borderColor, scheme.surface)
                        val borderInnerRatio =
                            ColorContrast.contrastRatio(
                                colors.borderColor,
                                colors.effectiveBackground,
                            )

                        assertTrue("$tag icon contrast was $iconRatio (< 4.45)", iconRatio >= 4.45)
                        assertTrue(
                            "$tag border vs surface contrast was $borderSurfaceRatio (< 2.95)",
                            borderSurfaceRatio >= 2.95,
                        )
                        assertTrue(
                            "$tag border vs inner contrast was $borderInnerRatio (< 2.95)",
                            borderInnerRatio >= 2.95,
                        )
                    }
                }
            }
        }
    }

    @Test
    fun radarMarkerClassificationAndSummaryExposeFriendAndBlockedStatus() {
        val friendId = UUID.randomUUID()
        val blockedId = UUID.randomUUID()
        val residentId = UUID.randomUUID()
        val bothId = UUID.randomUUID()

        val friends = setOf(friendId, bothId)
        val muted = setOf(blockedId, bothId)

        assertEquals(RadarMarkerKind.FRIEND, RadarAccessibility.resolveMarkerKind(friendId, friends, muted))
        assertEquals(RadarMarkerKind.BLOCKED, RadarAccessibility.resolveMarkerKind(blockedId, friends, muted))
        assertEquals(RadarMarkerKind.RESIDENT, RadarAccessibility.resolveMarkerKind(residentId, friends, muted))
        // Blocked status takes precedence over friend marker
        assertEquals(RadarMarkerKind.BLOCKED, RadarAccessibility.resolveMarkerKind(bothId, friends, muted))

        val selfPos = floatArrayOf(128f, 128f, 25f)
        val avatars =
            listOf(
                NearbyAvatar(id = friendId, name = "Maya Vance", x = 128, y = 140, z = 25, distance = null),
                NearbyAvatar(id = blockedId, name = "Spam Bot", x = 148, y = 128, z = 25, distance = null),
                NearbyAvatar(id = residentId, name = "Alex Resident", x = 128, y = 98, z = 25, distance = null),
            )
        val summary =
            RadarAccessibility.summarizeRadar(
                nearby = avatars,
                selfPosition = selfPos,
                friendIds = friends,
                mutedIds = muted,
            )
        val expectedCount = app.linkpoint.viewer.ui.UiText.PluralResource(
            app.linkpoint.viewer.R.plurals.social_radar_avatars_nearby,
            3,
            3,
        )
        val expectedRoles = app.linkpoint.viewer.ui.UiText.StringResource(
            app.linkpoint.viewer.R.string.social_radar_list_join,
            app.linkpoint.viewer.ui.UiText.PluralResource(app.linkpoint.viewer.R.plurals.social_radar_friends_count, 1, 1),
            app.linkpoint.viewer.ui.UiText.PluralResource(app.linkpoint.viewer.R.plurals.social_radar_blocked_count, 1, 1),
        )
        val expectedMeters = app.linkpoint.viewer.ui.UiText.PluralResource(
            app.linkpoint.viewer.R.plurals.social_radar_meters,
            12,
            12,
        )
        assertEquals(
            app.linkpoint.viewer.ui.UiText.StringResource(
                app.linkpoint.viewer.R.string.social_radar_summary_nearest_bearing_roles,
                expectedCount,
                expectedMeters,
                app.linkpoint.viewer.ui.UiText.StringResource(
                    app.linkpoint.viewer.R.string.social_radar_compass_north,
                ),
                expectedRoles,
            ),
            summary,
        )
    }

    @Test
    fun savedOutfitCardsUseTwoTierLayoutAnd48DpActionTargets() {
        val outfitsFile = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/OutfitsAppearanceScreen.kt")
        val actionBarFile = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/OutfitFolderActionBar.kt")
        assertTrue(outfitsFile.exists())
        assertTrue(actionBarFile.exists())
        val source = outfitsFile.readText()
        val actionBarSource = actionBarFile.readText()

        assertTrue(
            "Saved outfit cards should delegate to shared OutfitFolderActionBar",
            source.contains("OutfitFolderActionBar("),
        )
        assertTrue(
            "OutfitFolderActionBar should enforce 48dp minHeight on Wear and Add chips",
            actionBarSource.contains(".defaultMinSize(minHeight = 48.dp)") &&
                actionBarSource.contains(".testTag(wearTestTag)") &&
                actionBarSource.contains(".testTag(addTestTag)"),
        )
        assertTrue(
            "OutfitFolderActionBar overflow button should enforce 48dp minWidth and minHeight",
            actionBarSource.contains(".defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)"),
        )
        assertFalse(
            "OutfitsAppearanceScreen must not retain 40dp outfit action buttons",
            source.contains("minWidth = 40.dp, minHeight = 40.dp"),
        )
    }

    @Test
    fun buildStudioSheetUsesScrollableTabsResponsiveNumericLayoutAndWorldFocusGuards() {
        val buildStudioFile = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/BuildStudioSheet.kt")
        assertTrue(buildStudioFile.exists())
        val source = buildStudioFile.readText()

        assertTrue(
            "BuildStudioSheet should use a ScrollableTabRow variant or scrollable ThemedSegmentedSubViewBar",
            source.contains("ScrollableTabRow(") ||
                (source.contains("ThemedSegmentedSubViewBar(") && source.contains("scrollable = true")),
        )
        assertFalse(
            "BuildStudioSheet must not use fixed TabRow",
            Regex("""(?<![A-Za-z0-9_])TabRow\s*\(""").containsMatchIn(source),
        )
        assertTrue(
            "BuildStudioSheet should use BoxWithConstraints for responsive X/Y/Z fields",
            source.contains("BoxWithConstraints(") && source.contains("maxWidth >= 360.dp"),
        )
        assertFalse(
            "BuildStudioSheet must not use raw onFocusChanged handlers for world input",
            source.contains(".onFocusChanged"),
        )
        assertTrue(
            "BuildStudioSheet must guard text fields with worldTextInputFocus(host.worldInput)",
            source.contains(".worldTextInputFocus(host.worldInput)"),
        )
    }

    @Test
    fun formAndDialogPanelsEnforce48DpMinimumButtonTargets() {
        val loginSource = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/LoginScreen.kt").readText()
        assertTrue(
            "LoginScreen custom grid delete IconButton should be 48dp",
            loginSource.contains("""Modifier.size(48.dp).testTag("login_delete_grid_${'$'}{g.key}")"""),
        )
        assertFalse(
            "LoginScreen custom grid delete IconButton must not be 36dp",
            loginSource.contains("""Modifier.size(36.dp).testTag("login_delete_grid_"""),
        )

        val poserSource = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/PoserDrawer.kt").readText()
        assertTrue(
            "PoserDrawer custom preset delete IconButton should be 48dp",
            poserSource.contains("Modifier.size(48.dp)"),
        )
        assertFalse(
            "PoserDrawer must not retain 36dp delete IconButton",
            poserSource.contains("Modifier.size(36.dp)"),
        )

        val profileSource = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/ProfileExtrasDialog.kt").readText()
        assertTrue(
            "ProfileExtrasDialog partner button should enforce 48dp minHeight",
            Regex(
                """\.defaultMinSize\(minHeight = 48\.dp\)\s*\.testTag\("profile_partner_btn"\)""",
            ).containsMatchIn(profileSource),
        )
        assertTrue(
            "ProfileExtrasDialog copy UUID button should enforce 48dp minHeight",
            Regex(
                """\.defaultMinSize\(minHeight = 48\.dp\)\s*\.testTag\("profile_copy_uuid_btn"\)""",
            ).containsMatchIn(profileSource),
        )

        val gridSearchSource = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/GridSearchScreen.kt").readText()
        assertTrue(
            "GridSearchScreen result action button should enforce 48dp minHeight",
            gridSearchSource.contains(
                "ThemedButton(onClick = onAction, modifier = Modifier.defaultMinSize(minHeight = 48.dp)",
            ) ||
                gridSearchSource.contains("ThemedEntityActionButton("),
        )
        assertFalse(
            "GridSearchScreen must not retain 40dp result action OutlinedButton",
            gridSearchSource.contains("defaultMinSize(minHeight = 40.dp)"),
        )
    }

    @Test
    fun panelTextFieldsAttachWorldTextInputFocusGuard() {
        val guardedScreens =
            listOf(
                "src/main/kotlin/app/linkpoint/viewer/ui/MapScreen.kt" to "map_destination_input",
                "src/main/kotlin/app/linkpoint/viewer/ui/GridSearchScreen.kt" to "grid_search_input",
                "src/main/kotlin/app/linkpoint/viewer/ui/PoserDrawer.kt" to "poser_save_name_input",
                "src/main/kotlin/app/linkpoint/viewer/ui/BuildStudioSheet.kt" to "build_studio_sheet",
            )

        for ((relPath, markerTag) in guardedScreens) {
            val file = resolveAppFile(relPath)
            assertTrue("Expected UI file to exist: $relPath", file.exists())
            val source = file.readText()
            assertTrue("Expected testTag '$markerTag' in $relPath", source.contains(markerTag))
            assertTrue(
                "Expected .worldTextInputFocus(host.worldInput) in $relPath",
                source.contains(".worldTextInputFocus(host.worldInput)"),
            )
        }
    }

    @Test
    fun globalAudioMuteControlsAndMediaUsageContractsAreWiredAcrossScreens() {
        val root = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/Root.kt").readText()
        val headerFn = root.substringAfter("fun HeaderActionIcons(").substringBefore("Surface(")
        assertTrue(
            "MasterAudioMuteButton must appear first in HeaderActionIcons",
            headerFn.contains("MasterAudioMuteButton("),
        )
        assertTrue("Top bar mute button must expose testTag", headerFn.contains("topbar_master_mute_button"))

        val login = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/LoginScreen.kt").readText()
        assertTrue("LoginScreen must define StartupOverlay.SOUND", login.contains("SOUND"))
        assertTrue(
            "LoginScreen must render MasterAudioMuteButton in startup bar",
            login.contains("login_master_mute_button"),
        )
        assertTrue(
            "LoginScreen must open SoundScreen in StartupOverlay.SOUND",
            login.contains("StartupOverlay.SOUND -> SoundScreen(host)"),
        )

        val split = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/AdaptiveSplitCockpit.kt").readText()
        assertEquals(
            "SplitCockpitPane must expose SOUND tab",
            R.string.shell_split_cockpit_pane_sound,
            SplitCockpitPane.SOUND.labelRes,
        )
        assertTrue(
            "AdaptiveSplitCockpitPane must render SoundScreen for SOUND",
            split.contains("SplitCockpitPane.SOUND -> SoundScreen(host)"),
        )

        val world = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/WorldScreen.kt").readText()
        assertTrue(
            "WorldScreen HUD toolbar must include AudioMuteHudChip",
            world.contains("AudioMuteHudChip(") && world.contains("world_audio_mute_chip"),
        )
        assertTrue(
            "WorldScreen Zen mode must include MasterAudioMuteButton",
            world.contains("world_zen_master_mute_button"),
        )
        assertTrue(
            "WorldScreen must handle WorldAction.TOGGLE_MASTER_MUTE",
            world.contains("WorldAction.TOGGLE_MASTER_MUTE"),
        )

        val sound = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/SoundScreen.kt").readText()
        assertTrue(
            "SoundScreen must bind sound_media_toggle_play to live media playback state",
            sound.contains("audio.isMediaPlaying") && sound.contains("toggleMediaPlayback()"),
        )

        val service = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ViewerService.kt").readText()
        assertTrue("ViewerService must expose ACTION_TOGGLE_MASTER_MUTE", service.contains("ACTION_TOGGLE_MASTER_MUTE"))
        assertTrue("ViewerService must attach mute PendingIntent action", service.contains(".addAction("))

        val backend = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/audio/AndroidSoundBackend.kt").readText()
        assertTrue(
            "AndroidSoundBackend must use AudioAttributes.USAGE_MEDIA",
            backend.contains("AudioAttributes.USAGE_MEDIA"),
        )
        assertFalse(
            "AndroidSoundBackend must not use AudioAttributes.USAGE_GAME",
            backend.contains("AudioAttributes.USAGE_GAME"),
        )
    }

    @Test
    fun sliderMigratedFilesContainZeroRawSliderCallsAndTracksMeetWcagAcross952Pairs() {
        val sliderMigratedFiles =
            listOf(
                "src/main/kotlin/app/linkpoint/viewer/ui/EepEditorDialog.kt",
                "src/main/kotlin/app/linkpoint/viewer/ui/BuildStudioSheet.kt",
                "src/main/kotlin/app/linkpoint/viewer/ui/CacheSettingsSection.kt",
                "src/main/kotlin/app/linkpoint/viewer/ui/ControlsSettingsScreen.kt",
            )
        val rawSliderPattern = Regex("""(?<![A-Za-z0-9_])Slider\s*\(""")

        for (relPath in sliderMigratedFiles) {
            val file = resolveAppFile(relPath)
            assertTrue("Expected slider-migrated UI file to exist: $relPath", file.exists())
            val source = file.readText()
            val match = rawSliderPattern.find(source)
            assertNull(
                "Found raw Material Slider call '${match?.value}' in $relPath — migrate to ThemedLabeledSlider",
                match,
            )
        }

        assertEquals(64, Palettes.ALL.size)
        assertEquals(21, LayoutPacks.ALL.size)
        for (palette in Palettes.ALL) {
            for (layout in LayoutPacks.ALL) {
                val tag = "${palette.key}×${layout.key}"
                val scheme = buildLinkpointColorScheme(palette, layout)
                val extra = buildLinkpointExtraColors(palette, layout)
                val outlineOnFill = ColorContrast.contrastRatio(extra.trackOutline, extra.trackFill)
                val outlineOnPanel = ColorContrast.contrastRatio(extra.trackOutline, scheme.surfaceContainerHigh)
                val primaryOnFill = ColorContrast.contrastRatio(scheme.primary, extra.trackFill)
                assertTrue(
                    "$tag trackOutline vs trackFill was $outlineOnFill (< 3.0)",
                    outlineOnFill >= ColorContrast.WCAG_AA_CHROME,
                )
                assertTrue(
                    "$tag trackOutline vs surfaceContainerHigh was $outlineOnPanel (< 3.0)",
                    outlineOnPanel >= ColorContrast.WCAG_AA_CHROME,
                )
                assertTrue(
                    "$tag primary vs trackFill was $primaryOnFill (< 3.0)",
                    primaryOnFill >= ColorContrast.WCAG_AA_CHROME,
                )
            }
        }
    }

    @Test
    fun fieldErrorSemanticsBuilderAndModifierExposeSemanticsErrorOnlyWhenNonBlank() {
        val validCfg =
            SemanticsConfiguration().apply(
                AccessibleControlsDefaults.buildFieldErrorSemantics("Enter a valid UUID."),
            )
        assertEquals("Enter a valid UUID.", validCfg[SemanticsProperties.Error])

        val nullCfg =
            SemanticsConfiguration().apply(
                AccessibleControlsDefaults.buildFieldErrorSemantics(null),
            )
        assertFalse(nullCfg.contains(SemanticsProperties.Error))

        val blankCfg =
            SemanticsConfiguration().apply(
                AccessibleControlsDefaults.buildFieldErrorSemantics("   "),
            )
        assertFalse(blankCfg.contains(SemanticsProperties.Error))

        val errorMod = Modifier.linkpointFieldError("Invalid endpoint URL.") as SemanticsModifier
        assertEquals("Invalid endpoint URL.", errorMod.semanticsConfiguration[SemanticsProperties.Error])

        assertTrue(Modifier.linkpointFieldError(null) === Modifier)
        assertTrue(Modifier.linkpointFieldError("   ") === Modifier)
    }

    @Test
    fun fieldLabelSemanticsBuilderAndModifierExposeContentDescriptionOnlyWhenNonBlank() {
        val validCfg =
            SemanticsConfiguration().apply(
                AccessibleControlsDefaults.buildFieldLabelSemantics("Message Local Chat"),
            )
        assertEquals(listOf("Message Local Chat"), validCfg[SemanticsProperties.ContentDescription])

        val nullCfg =
            SemanticsConfiguration().apply(
                AccessibleControlsDefaults.buildFieldLabelSemantics(null),
            )
        assertNull(nullCfg.getOrNull(SemanticsProperties.ContentDescription))

        val blankCfg =
            SemanticsConfiguration().apply(
                AccessibleControlsDefaults.buildFieldLabelSemantics("   "),
            )
        assertNull(blankCfg.getOrNull(SemanticsProperties.ContentDescription))

        val labelMod = Modifier.linkpointFieldLabel("Theme name") as SemanticsModifier
        assertEquals(listOf("Theme name"), labelMod.semanticsConfiguration[SemanticsProperties.ContentDescription])

        assertTrue(Modifier.linkpointFieldLabel(null) === Modifier)
        assertTrue(Modifier.linkpointFieldLabel("   ") === Modifier)
    }

    private fun scanThemedTextFieldErrorViolations(
        fileName: String,
        source: String,
    ): Pair<Int, List<String>> = ThemedTextFieldSourceScanner.scanErrorViolations(fileName, source)

    private fun readUiKtSourceFiles(): List<Pair<String, String>> {
        val uiDir = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui")
        assertTrue("Expected UI directory to exist: ${uiDir.path}", uiDir.isDirectory)
        return uiDir
            .walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .sortedBy { it.path }
            .map { file -> file.name to file.readText() }
            .toList()
    }

    @Test
    fun themedTextFieldSourceGuardrailBlocksIsErrorWithoutErrorSemantics() {
        val themedControlsSrc =
            resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/components/ThemedControls.kt").readText()
        assertTrue(
            "ThemedTextField must derive effectiveIsError from isError and errorMessage",
            "effectiveIsError" in themedControlsSrc && "errorMessage: String? = null" in themedControlsSrc,
        )
        assertTrue(
            "ThemedTextField must chain Modifier.linkpointFieldError(errorMessage)",
            ".linkpointFieldError(errorMessage)" in themedControlsSrc,
        )
        assertTrue(
            "ThemedTextField must render polite live-region supportingText when supportingText is null",
            "Modifier.linkpointPoliteStatus()" in themedControlsSrc,
        )

        // Verify the scanner itself detects violations and accepts compliant call sites.
        val (_, badDynamic) =
            scanThemedTextFieldErrorViolations(
                "Sample.kt",
                """
                ThemedTextField(
                    value = v,
                    onValueChange = { v = it },
                    isError = hasError,
                )
                """.trimIndent(),
            )
        assertEquals(1, badDynamic.size)

        val (_, badTrue) =
            scanThemedTextFieldErrorViolations(
                "Sample.kt",
                """
                ThemedTextField(
                    value = v,
                    onValueChange = { v = it },
                    isError = true,
                )
                """.trimIndent(),
            )
        assertEquals(1, badTrue.size)

        val (_, okErrorMessage) =
            scanThemedTextFieldErrorViolations(
                "Sample.kt",
                """
                ThemedTextField(
                    value = v,
                    onValueChange = { v = it },
                    isError = err != null,
                    errorMessage = err,
                )
                """.trimIndent(),
            )
        assertTrue(okErrorMessage.isEmpty())

        val (_, okModifier) =
            scanThemedTextFieldErrorViolations(
                "Sample.kt",
                """
                ThemedTextField(
                    value = v,
                    onValueChange = { v = it },
                    isError = err != null,
                    modifier = Modifier.linkpointFieldError(err),
                )
                """.trimIndent(),
            )
        assertTrue(okModifier.isEmpty())

        // Scan every Compose UI file under app/src/main/kotlin/app/linkpoint/viewer/ui/.
        var totalValidatedCalls = 0
        val violations = mutableListOf<String>()
        for ((fileName, source) in readUiKtSourceFiles()) {
            val (count, fileViolations) = scanThemedTextFieldErrorViolations(fileName, source)
            totalValidatedCalls += count
            violations += fileViolations
        }

        assertTrue(
            "Expected at least 27 validated ThemedTextField call sites across UI sources, found $totalValidatedCalls",
            totalValidatedCalls >= 27,
        )
        assertTrue(
            "Found validated ThemedTextField call sites missing errorMessage or linkpointFieldError:\n" +
                violations.joinToString("\n"),
            violations.isEmpty(),
        )
    }

    @Test
    fun themedTextFieldSourceGuardrailBlocksUnlabeledInputs() {
        val themedControlsSrc =
            resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/components/ThemedControls.kt").readText()
        assertTrue(
            "ThemedTextField must accept optional accessibilityLabel parameter",
            "accessibilityLabel: String? = null" in themedControlsSrc,
        )
        assertTrue(
            "ThemedTextField must chain Modifier.linkpointFieldLabel(accessibilityLabel)",
            ".linkpointFieldLabel(accessibilityLabel)" in themedControlsSrc,
        )

        // Verify the scanner detects unlabeled / placeholder-only call sites.
        val (_, badPlaceholderOnly) =
            ThemedTextFieldSourceScanner.scanLabelViolations(
                "Sample.kt",
                """
                ThemedTextField(
                    value = v,
                    onValueChange = { v = it },
                    placeholder = { Text("Search") },
                )
                """.trimIndent(),
            )
        assertEquals(1, badPlaceholderOnly.size)

        val (_, badNullLabel) =
            ThemedTextFieldSourceScanner.scanLabelViolations(
                "Sample.kt",
                """
                ThemedTextField(
                    value = v,
                    onValueChange = { v = it },
                    label = null,
                    placeholder = { Text("Search") },
                )
                """.trimIndent(),
            )
        assertEquals(1, badNullLabel.size)

        // Verify the scanner accepts label, accessibilityLabel, contentDescription, and linkpointFieldLabel.
        val (_, okLabel) =
            ThemedTextFieldSourceScanner.scanLabelViolations(
                "Sample.kt",
                """
                ThemedTextField(
                    value = v,
                    onValueChange = { v = it },
                    label = { Text("Search") },
                )
                """.trimIndent(),
            )
        assertTrue(okLabel.isEmpty())

        val (_, okAccessibilityLabel) =
            ThemedTextFieldSourceScanner.scanLabelViolations(
                "Sample.kt",
                """
                ThemedTextField(
                    value = v,
                    onValueChange = { v = it },
                    placeholder = { Text("Message") },
                    accessibilityLabel = "Message",
                )
                """.trimIndent(),
            )
        assertTrue(okAccessibilityLabel.isEmpty())

        val (_, okContentDescription) =
            ThemedTextFieldSourceScanner.scanLabelViolations(
                "Sample.kt",
                """
                ThemedTextField(
                    value = v,
                    onValueChange = { v = it },
                    placeholder = { Text("Search") },
                    modifier = Modifier.semantics { contentDescription = "Search" },
                )
                """.trimIndent(),
            )
        assertTrue(okContentDescription.isEmpty())

        val (_, okModifierHelper) =
            ThemedTextFieldSourceScanner.scanLabelViolations(
                "Sample.kt",
                """
                ThemedTextField(
                    value = v,
                    onValueChange = { v = it },
                    modifier = Modifier.linkpointFieldLabel("Search"),
                )
                """.trimIndent(),
            )
        assertTrue(okModifierHelper.isEmpty())

        // Scan every Compose UI file under app/src/main/kotlin/app/linkpoint/viewer/ui/.
        var totalCalls = 0
        val violations = mutableListOf<String>()
        for ((fileName, source) in readUiKtSourceFiles()) {
            val (count, fileViolations) = ThemedTextFieldSourceScanner.scanLabelViolations(fileName, source)
            totalCalls += count
            violations += fileViolations
        }

        assertTrue(
            "Expected at least 180 ThemedTextField call sites across UI sources, found $totalCalls",
            totalCalls >= 180,
        )
        assertTrue(
            "Found ThemedTextField call sites missing label, accessibilityLabel, or contentDescription:\n" +
                violations.joinToString("\n"),
            violations.isEmpty(),
        )
    }

    @Test
    fun holdActionAccessibilityHandlesKeyboardHoldFocusLossAndSemantics() {
        for (activationKey in listOf(Key.Enter, Key.NumPadEnter, Key.Spacebar, Key.DirectionCenter)) {
            assertTrue("Expected $activationKey to be an activation key", HoldActionAccessibility.isActivationKey(activationKey))
        }
        assertFalse(HoldActionAccessibility.isActivationKey(Key.Tab))
        assertFalse(HoldActionAccessibility.isActivationKey(Key.Escape))
        assertFalse(HoldActionAccessibility.isActivationKey(Key.DirectionUp))

        var starts = 0
        var ends = 0
        var active = false

        // Initial KeyDown starts hold and consumes event
        assertTrue(
            HoldActionAccessibility.handleHoldKeyEvent(
                key = Key.Spacebar,
                type = KeyEventType.KeyDown,
                active = active,
                onHoldStart = {
                    active = true
                    starts++
                },
                onHoldEnd = {
                    active = false
                    ends++
                },
            ),
        )
        assertTrue(active)
        assertEquals(1, starts)
        assertEquals(0, ends)

        // Repeat KeyDown while already active consumes event without re-triggering onHoldStart
        assertTrue(
            HoldActionAccessibility.handleHoldKeyEvent(
                key = Key.Spacebar,
                type = KeyEventType.KeyDown,
                active = active,
                onHoldStart = { starts++ },
                onHoldEnd = { ends++ },
            ),
        )
        assertEquals(1, starts)

        // KeyUp releases hold and consumes event
        assertTrue(
            HoldActionAccessibility.handleHoldKeyEvent(
                key = Key.Spacebar,
                type = KeyEventType.KeyUp,
                active = active,
                onHoldStart = { starts++ },
                onHoldEnd = {
                    active = false
                    ends++
                },
            ),
        )
        assertFalse(active)
        assertEquals(1, ends)

        // Non-activation key is not consumed
        assertFalse(
            HoldActionAccessibility.handleHoldKeyEvent(
                key = Key.Tab,
                type = KeyEventType.KeyDown,
                active = false,
                onHoldStart = { starts++ },
                onHoldEnd = { ends++ },
            ),
        )

        // Focus loss releases keyboard-held action; gaining focus or blur when idle is a no-op
        var focusReleases = 0
        HoldActionAccessibility.handleFocusChanged(isFocused = true, keyboardHeld = true) { focusReleases++ }
        assertEquals(0, focusReleases)
        HoldActionAccessibility.handleFocusChanged(isFocused = false, keyboardHeld = false) { focusReleases++ }
        assertEquals(0, focusReleases)
        HoldActionAccessibility.handleFocusChanged(isFocused = false, keyboardHeld = true) { focusReleases++ }
        assertEquals(1, focusReleases)

        // Semantics expose Role.Button, contentDescription, stateDescription, and onClick fallback
        var activated = 0
        val cfg = SemanticsConfiguration().apply(
            HoldActionAccessibility.buildHoldActionSemantics(
                contentDescription = "Hold to fire",
                stateDescription = "Ready",
                onAccessibleActivate = { activated++ },
            ),
        )
        assertEquals(Role.Button, cfg[SemanticsProperties.Role])
        assertEquals(listOf("Hold to fire"), cfg[SemanticsProperties.ContentDescription])
        assertEquals("Ready", cfg[SemanticsProperties.StateDescription])
        val clickAction = cfg[SemanticsActions.OnClick]
        assertEquals("Hold to fire", clickAction.label)
        assertTrue(clickAction.action?.invoke() == true)
        assertEquals(1, activated)
    }

    @Test
    fun holdActionAndJoystickFocusIndicatorsMeetWcagContrastAcrossAllPaletteByLayoutCombinations() {
        assertEquals(64, Palettes.ALL.size)
        assertEquals(21, LayoutPacks.ALL.size)
        for (palette in Palettes.ALL) {
            for (layout in LayoutPacks.ALL) {
                val tag = "${palette.key}×${layout.key}"
                val scheme = buildLinkpointColorScheme(palette, layout)
                val extra = buildLinkpointExtraColors(palette, layout)
                val look = LookResolver.resolve(layout, scheme, extra)

                val focusColor = HoldActionAccessibility.resolveFocusIndicatorColor(
                    preferredFocusColor = look.inputFocusedBorder,
                    surface = scheme.surface,
                )
                val surfaceRatio = ColorContrast.contrastRatio(focusColor, scheme.surface)
                assertTrue("$tag hold focus vs surface was $surfaceRatio (< 2.95)", surfaceRatio >= 2.95)

                val joystickFocus = VirtualJoystickAccessibility.resolveFocusRingColor(
                    preferredFocusColor = look.inputFocusedBorder,
                    surface = scheme.surface,
                )
                val joystickRatio = ColorContrast.contrastRatio(joystickFocus, scheme.surface)
                assertTrue("$tag joystick focus vs surface was $joystickRatio (< 2.95)", joystickRatio >= 2.95)
            }
        }
    }

    @Test
    fun virtualJoystickAccessibilityHandlesDirectionalKeysShiftRunAndCustomActions() {
        val pressed = mutableSetOf<JoystickDirection>()
        var latestState = TouchJoystickState.NEUTRAL
        var latestKnob = 0f to 0f

        // Arrow Up walks forward
        assertTrue(
            VirtualJoystickAccessibility.handleJoystickKeyEvent(
                key = Key.DirectionUp,
                type = KeyEventType.KeyDown,
                isShiftPressed = false,
                pressedDirections = pressed,
                horizontalMode = JoystickHorizontalMode.TURN,
                onStateResolved = { s, k ->
                    latestState = s
                    latestKnob = k
                },
            ),
        )
        assertEquals(1, latestState.forwardDir)
        assertFalse(latestState.runDetent)
        assertTrue(latestState.active)
        assertEquals(VirtualJoystickAccessibility.WALK_KNOB_MAGNITUDE, latestKnob.second, 1e-4f)

        // Pressing Shift while moving activates run detent
        assertTrue(
            VirtualJoystickAccessibility.handleJoystickKeyEvent(
                key = Key.ShiftLeft,
                type = KeyEventType.KeyDown,
                isShiftPressed = true,
                pressedDirections = pressed,
                horizontalMode = JoystickHorizontalMode.TURN,
                onStateResolved = { s, k ->
                    latestState = s
                    latestKnob = k
                },
            ),
        )
        assertTrue(latestState.runDetent)
        assertEquals(VirtualJoystickAccessibility.RUN_KNOB_MAGNITUDE, latestKnob.second, 1e-4f)

        // Releasing Arrow Up resets to NEUTRAL
        assertTrue(
            VirtualJoystickAccessibility.handleJoystickKeyEvent(
                key = Key.DirectionUp,
                type = KeyEventType.KeyUp,
                isShiftPressed = true,
                pressedDirections = pressed,
                horizontalMode = JoystickHorizontalMode.TURN,
                onStateResolved = { s, k ->
                    latestState = s
                    latestKnob = k
                },
            ),
        )
        assertEquals(TouchJoystickState.NEUTRAL, latestState)
        assertEquals(0f to 0f, latestKnob)

        // Horizontal keys turn in TURN mode and strafe in STRAFE mode
        assertTrue(
            VirtualJoystickAccessibility.handleJoystickKeyEvent(
                key = Key.DirectionLeft,
                type = KeyEventType.KeyDown,
                isShiftPressed = false,
                pressedDirections = pressed,
                horizontalMode = JoystickHorizontalMode.TURN,
                onStateResolved = { s, _ -> latestState = s },
            ),
        )
        assertEquals(1f, latestState.turnRate, 1e-4f)
        assertEquals(0, latestState.strafeDir)
        pressed.clear()

        assertTrue(
            VirtualJoystickAccessibility.handleJoystickKeyEvent(
                key = Key.DirectionRight,
                type = KeyEventType.KeyDown,
                isShiftPressed = true,
                pressedDirections = pressed,
                horizontalMode = JoystickHorizontalMode.STRAFE,
                onStateResolved = { s, _ -> latestState = s },
            ),
        )
        assertEquals(-1, latestState.strafeDir)
        assertEquals(0f, latestState.turnRate, 1e-4f)
        assertTrue(latestState.runDetent)

        // Unrelated key is ignored
        assertFalse(
            VirtualJoystickAccessibility.handleJoystickKeyEvent(
                key = Key.Tab,
                type = KeyEventType.KeyDown,
                isShiftPressed = false,
                pressedDirections = pressed,
                horizontalMode = JoystickHorizontalMode.STRAFE,
                onStateResolved = { _, _ -> },
            ),
        )

        // Semantics customActions expose discrete movement steps and Switch to D-Pad
        val labels = VirtualJoystickActionLabels(
            moveForward = "Move forward",
            moveBackward = "Move backward",
            turnLeft = "Turn left",
            turnRight = "Turn right",
            strafeLeft = "Strafe left",
            strafeRight = "Strafe right",
            switchToDpad = "Switch to D-Pad",
        )
        val stepped = mutableListOf<JoystickDirection>()
        var switchedToDpad = 0
        val turnCfg = SemanticsConfiguration().apply(
            VirtualJoystickAccessibility.buildJoystickSemantics(
                contentDescription = "Virtual movement joystick",
                stateDescription = "Neutral",
                horizontalMode = JoystickHorizontalMode.TURN,
                labels = labels,
                onStepDirection = { stepped += it },
                onSwitchToDpad = { switchedToDpad++ },
            ),
        )
        assertEquals(listOf("Virtual movement joystick"), turnCfg[SemanticsProperties.ContentDescription])
        assertEquals("Neutral", turnCfg[SemanticsProperties.StateDescription])
        val turnActions = turnCfg[SemanticsActions.CustomActions]
        assertEquals(
            listOf("Move forward", "Move backward", "Turn left", "Turn right", "Switch to D-Pad"),
            turnActions.map { it.label },
        )
        val _ = turnActions.first { it.label == "Move forward" }.action()
        val _ = turnActions.first { it.label == "Turn left" }.action()
        val _ = turnActions.first { it.label == "Switch to D-Pad" }.action()
        assertEquals(listOf(JoystickDirection.FORWARD, JoystickDirection.LEFT), stepped)
        assertEquals(1, switchedToDpad)

        val strafeCfg = SemanticsConfiguration().apply(
            VirtualJoystickAccessibility.buildJoystickSemantics(
                contentDescription = "Virtual movement joystick",
                stateDescription = "Moving",
                horizontalMode = JoystickHorizontalMode.STRAFE,
                labels = labels,
                onStepDirection = { stepped += it },
                onSwitchToDpad = null,
            ),
        )
        assertEquals(
            listOf("Move forward", "Move backward", "Strafe left", "Strafe right"),
            strafeCfg[SemanticsActions.CustomActions].map { it.label },
        )
    }

    @Test
    fun interactivePointerInputControlsExposeFocusableAndKeyHandlers() {
        // Verify migrated hold controls use ThemedHoldActionButton (no raw pointerInput)
        val worldSrc = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/WorldScreen.kt").readText()
        val fireButtonFn = worldSrc.substringAfter("internal fun ContextualFireButton(").substringBefore("internal fun resolveSitTargetId(")
        assertTrue("ContextualFireButton must delegate to ThemedHoldActionButton", fireButtonFn.contains("ThemedHoldActionButton("))
        assertFalse("ContextualFireButton must not use raw pointerInput", fireButtonFn.contains(".pointerInput("))
        assertTrue("ContextualFireButton must preserve world_fire_button testTag", fireButtonFn.contains("world_fire_button"))

        val voiceSrc = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/VoiceUi.kt").readText()
        val cockpitPillFn = voiceSrc.substringAfter("fun VoiceCockpitPill(").substringBefore("fun IncomingVoiceCallBanner(")
        assertTrue("VoiceCockpitPill must delegate hold-to-talk to ThemedHoldActionButton", cockpitPillFn.contains("ThemedHoldActionButton("))
        assertTrue("VoiceCockpitPill must preserve voice_cockpit_pill testTag", cockpitPillFn.contains("voice_cockpit_pill"))
        assertTrue("voice_ptt_hold_button must delegate to ThemedHoldActionButton", voiceSrc.contains("ThemedHoldActionButton("))
        assertFalse("VoiceUi must not use raw pointerInput", voiceSrc.contains(".pointerInput("))
        assertTrue("VoiceUi must preserve voice_ptt_hold_button testTag", voiceSrc.contains("voice_ptt_hold_button"))

        val joystickSrc = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/VirtualTouchJoystick.kt").readText()
        assertTrue("VirtualTouchJoystick must be focusable", joystickSrc.contains(".linkpointFocusable(shape = CircleShape)"))
        assertTrue("VirtualTouchJoystick must handle key events", joystickSrc.contains(".onKeyEvent"))
        assertTrue("VirtualTouchJoystick must reset on focus loss", joystickSrc.contains(".onFocusChanged"))
        assertTrue("VirtualTouchJoystick must load localized strings via stringResource", joystickSrc.contains("stringResource("))
        assertFalse(
            "VirtualTouchJoystick must not hardcode English drag contentDescription",
            joystickSrc.contains("Virtual movement joystick: drag to walk"),
        )

        // Source guardrail: interactive pointerInput containers in viewer/ui/ (outside components/ and MapScreen baseline)
        // must pair with focusable()/linkpointFocusable() and onKeyEvent (passive PointerEventPass.Final observers are exempt).
        val uiDir = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui")
        val legacyExemptFiles = setOf("MapScreen.kt")
        val violations = mutableListOf<String>()
        uiDir.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .filterNot { it.path.contains("${File.separator}components${File.separator}") }
            .filterNot { it.name in legacyExemptFiles }
            .forEach { file ->
                val src = file.readText()
                val pointerMatches = Regex("""\.pointerInput\s*\(""").findAll(src).toList()
                if (pointerMatches.isEmpty()) return@forEach
                val hasFocusable = src.contains(".focusable(") || src.contains(".linkpointFocusable(")
                val hasOnKeyEvent = src.contains(".onKeyEvent")
                for (match in pointerMatches) {
                    val window = src.substring(match.range.first, (match.range.first + 280).coerceAtMost(src.length))
                    if (window.contains("PointerEventPass.Final")) continue
                    if (!hasFocusable || !hasOnKeyEvent) {
                        val line = src.substring(0, match.range.first).count { it == '\n' } + 1
                        violations += "${file.name}:$line uses raw pointerInput without focusable() and onKeyEvent"
                    }
                }
            }
        assertTrue(
            "Interactive pointerInput controls must support keyboard focus and key events:\n${violations.joinToString("\n")}",
            violations.isEmpty(),
        )
    }

    @Test
    fun voiceCockpitPillHoldToTalkDelegatesToThemedHoldActionButtonAndUpdatesPttState() {
        assertTrue(
            shouldUseDirectHoldToTalkPill(
                voiceState = VoiceSessionState.CONNECTED,
                pttEnabled = true,
                pttToggleMode = false,
                listenOnly = false,
                moderatorMuted = false,
            ),
        )
        assertFalse(
            shouldUseDirectHoldToTalkPill(
                voiceState = VoiceSessionState.IDLE,
                pttEnabled = true,
                pttToggleMode = false,
                listenOnly = false,
                moderatorMuted = false,
            ),
        )
        assertFalse(
            shouldUseDirectHoldToTalkPill(
                voiceState = VoiceSessionState.CONNECTING,
                pttEnabled = true,
                pttToggleMode = false,
                listenOnly = false,
                moderatorMuted = false,
            ),
        )
        assertFalse(
            shouldUseDirectHoldToTalkPill(
                voiceState = VoiceSessionState.FAILED,
                pttEnabled = true,
                pttToggleMode = false,
                listenOnly = false,
                moderatorMuted = false,
            ),
        )
        assertFalse(
            shouldUseDirectHoldToTalkPill(
                voiceState = VoiceSessionState.CONNECTED,
                pttEnabled = false,
                pttToggleMode = false,
                listenOnly = false,
                moderatorMuted = false,
            ),
        )
        assertFalse(
            shouldUseDirectHoldToTalkPill(
                voiceState = VoiceSessionState.CONNECTED,
                pttEnabled = true,
                pttToggleMode = true,
                listenOnly = false,
                moderatorMuted = false,
            ),
        )
        assertFalse(
            shouldUseDirectHoldToTalkPill(
                voiceState = VoiceSessionState.CONNECTED,
                pttEnabled = true,
                pttToggleMode = false,
                listenOnly = true,
                moderatorMuted = false,
            ),
        )
        assertFalse(
            shouldUseDirectHoldToTalkPill(
                voiceState = VoiceSessionState.CONNECTED,
                pttEnabled = true,
                pttToggleMode = false,
                listenOnly = false,
                moderatorMuted = true,
            ),
        )

        val voiceSrc = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/VoiceUi.kt").readText()
        val cockpitPillFn = voiceSrc.substringAfter("fun VoiceCockpitPill(").substringBefore("fun IncomingVoiceCallBanner(")
        val requiredCockpitPillMarkers =
            listOf(
                "ThemedHoldActionButton(",
                "onHoldStart = { voice.setUserPttState(true) }",
                "onHoldEnd = { voice.setUserPttState(false) }",
                "onAccessibleActivate = { voice.toggleUserPttState() }",
                "R.string.social_voice_pill_ptt",
                "R.string.social_voice_ptt_transmitting",
                "Icons.Filled.Mic",
                "voice_cockpit_pill",
                "voice_mixer_open",
            )
        assertTrue(
            "VoiceCockpitPill must contain all expected hold-to-talk markers: $requiredCockpitPillMarkers",
            requiredCockpitPillMarkers.all { cockpitPillFn.contains(it) },
        )
        assertFalse(cockpitPillFn.contains(".pointerInput("))

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val controller = VoiceController(UrlConnectionHttp(), scope) { emptyMap() }
            controller.setPttEnabled(true)
            assertFalse("VoiceController defaults PTT to hold mode", controller.pttToggleMode.value)
            assertFalse(controller.pttActive.value)
            assertTrue(controller.microphoneMuted.value)

            var keyboardHeld = false
            assertTrue(
                HoldActionAccessibility.handleHoldKeyEvent(
                    key = Key.Spacebar,
                    type = KeyEventType.KeyDown,
                    active = keyboardHeld,
                    onHoldStart = {
                        keyboardHeld = true
                        controller.setUserPttState(true)
                    },
                    onHoldEnd = {
                        keyboardHeld = false
                        controller.setUserPttState(false)
                    },
                ),
            )
            assertTrue(controller.pttActive.value)
            assertFalse(controller.microphoneMuted.value)

            assertTrue(
                HoldActionAccessibility.handleHoldKeyEvent(
                    key = Key.Spacebar,
                    type = KeyEventType.KeyUp,
                    active = keyboardHeld,
                    onHoldStart = {
                        keyboardHeld = true
                        controller.setUserPttState(true)
                    },
                    onHoldEnd = {
                        keyboardHeld = false
                        controller.setUserPttState(false)
                    },
                ),
            )
            assertFalse(controller.pttActive.value)
            assertTrue(controller.microphoneMuted.value)

            // Focus loss releases held transmission automatically.
            controller.setUserPttState(true)
            assertTrue(controller.pttActive.value)
            HoldActionAccessibility.handleFocusChanged(
                isFocused = false,
                keyboardHeld = true,
                onRelease = { controller.setUserPttState(false) },
            )
            assertFalse(controller.pttActive.value)
            assertTrue(controller.microphoneMuted.value)

            // Accessible activation toggles PTT for TalkBack / single-switch users.
            val cfg = SemanticsConfiguration().apply(
                HoldActionAccessibility.buildHoldActionSemantics(
                    contentDescription = "PTT, Hold to Talk",
                    stateDescription = "Idle",
                    onAccessibleActivate = { controller.toggleUserPttState() },
                ),
            )
            val clickAction = cfg[SemanticsActions.OnClick]
            assertTrue(clickAction.action?.invoke() == true)
            assertTrue(controller.pttActive.value)
            assertFalse(controller.microphoneMuted.value)
            assertTrue(clickAction.action?.invoke() == true)
            assertFalse(controller.pttActive.value)
            assertTrue(controller.microphoneMuted.value)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun uiDirectoryHasZeroBareFocusableCallsAndWiresSharedFocusIndicators() {
        val uiDir = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui")
        assertTrue("Expected viewer/ui directory to exist", uiDir.isDirectory)

        val bareFocusablePattern = Regex("""\.focusable\(\s*\)""")
        val violations = mutableListOf<String>()

        uiDir.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .sortedBy { it.path }
            .forEach { file ->
                val rel = uiDir.toPath().relativize(file.toPath()).toString().replace('\\', '/')
                file.readLines().forEachIndexed { idx, line ->
                    val trimmed = line.trim()
                    if (trimmed.startsWith("//") || trimmed.startsWith("*")) return@forEachIndexed
                    val codeOnly = line.substringBefore("//")
                    if (bareFocusablePattern.containsMatchIn(codeOnly)) {
                        violations += "$rel:${idx + 1}: $trimmed"
                    }
                }
            }

        assertTrue(
            "Found bare .focusable() calls under viewer/ui/ " +
                "(use Modifier.linkpointFocusable or Modifier.linkpointFocusableHeader instead):\n" +
                violations.joinToString("\n"),
            violations.isEmpty(),
        )

        val skinNative = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/components/SkinNativeControls.kt").readText()
        val skinSliderBody = skinNative.substringAfter("fun SkinSlider(").substringBefore("track = {")
        assertTrue(
            "SkinSlider must accept MutableInteractionSource and forward it to Slider",
            skinSliderBody.contains("interactionSource: MutableInteractionSource") &&
                skinSliderBody.contains("interactionSource = interactionSource"),
        )
        assertTrue(
            "SkinSlider must apply linkpointFocusRing across all NavChrome thumb branches",
            Regex("""\.linkpointFocusRing\(""").findAll(skinSliderBody).count() >= 16,
        )

        val texturePreview = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/InventoryShoppingToolsUi.kt").readText()
        assertTrue(
            "texture_preview_surface must use linkpointFocusable",
            texturePreview.contains(".linkpointFocusable(shape = MaterialTheme.shapes.medium)"),
        )

        val people = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/PeopleScreens.kt").readText()
        assertTrue(
            "radar_canvas must use linkpointFocusable",
            people.contains(".linkpointFocusable(shape = radarShape)"),
        )

        val minimap = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/WorldMinimapOverlay.kt").readText()
        assertTrue(
            "WorldMinimapOverlay header must use linkpointFocusableHeader",
            minimap.contains(".linkpointFocusableHeader(headerFocusRequester)"),
        )
        assertTrue(
            "minimap_canvas must use linkpointFocusable",
            minimap.contains(".linkpointFocusable(shape = look.tileShape)"),
        )

        val mcpHud = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/McpHudOverlays.kt").readText()
        assertTrue(
            "McpApprovalOverlayCard header must use linkpointFocusableHeader",
            mcpHud.contains(".linkpointFocusableHeader(headerFocusRequester)"),
        )

        val toolChrome = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/components/ThemedToolChrome.kt").readText()
        assertTrue(
            "ThemedToolPanel header must use linkpointFocusableHeader",
            toolChrome.contains(".linkpointFocusableHeader(headerFocusRequester)"),
        )
    }

    @Test
    fun shouldRunDecorativeAnimationRespectsRequestAndReducedMotion() {
        assertTrue(
            AccessibleControlsDefaults.shouldRunDecorativeAnimation(
                requested = true,
                reducedMotion = false,
            ),
        )
        assertFalse(
            AccessibleControlsDefaults.shouldRunDecorativeAnimation(
                requested = true,
                reducedMotion = true,
            ),
        )
        assertFalse(
            AccessibleControlsDefaults.shouldRunDecorativeAnimation(
                requested = false,
                reducedMotion = false,
            ),
        )
        assertFalse(
            AccessibleControlsDefaults.shouldRunDecorativeAnimation(
                requested = false,
                reducedMotion = true,
            ),
        )
        assertFalse(
            AccessibleControlsDefaults.shouldRunDecorativeAnimation(
                requested = true,
                reducedMotion = false,
                decorativeMotionAllowed = false,
            ),
        )
        assertTrue(
            AccessibleControlsDefaults.shouldRunDecorativeAnimation(
                requested = true,
                reducedMotion = false,
                decorativeMotionAllowed = true,
            ),
        )
    }

    @Test
    fun infiniteTransitionSourceGuardrailRequiresReducedMotionGate() {
        val uiDir = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui")
        assertTrue("Expected UI directory to exist: ${uiDir.path}", uiDir.isDirectory)
        val ktFiles =
            uiDir
                .walkTopDown()
                .filter { it.isFile && it.extension == "kt" }
                .sortedBy { it.path }
                .toList()
        val transitionCallPattern = Regex("""\brememberInfiniteTransition\s*\(""")
        val funDeclPattern = Regex("""\bfun\s+(?:<[^>]+>\s+)?([A-Za-z_][A-Za-z0-9_]*)\s*\(""")
        val violations = mutableListOf<String>()
        var checkedCallSites = 0

        for (file in ktFiles) {
            val source = file.readText()
            if (!transitionCallPattern.containsMatchIn(source)) continue

            // Extract every block-bodied function declaration and its brace range in this file.
            val functions = mutableListOf<Triple<String, Int, Int>>()
            for (funMatch in funDeclPattern.findAll(source)) {
                // First balance the parameter list parentheses so default lambda args `{}` are skipped.
                var parenDepth = 0
                var idx = funMatch.range.last
                var inStr = false
                var escaped = false
                while (idx < source.length) {
                    val ch = source[idx]
                    if (inStr) {
                        if (escaped) {
                            escaped = false
                        } else if (ch == '\\') {
                            escaped = true
                        } else if (ch == '"') {
                            inStr = false
                        }
                    } else {
                        when (ch) {
                            '"' -> inStr = true

                            '(' -> parenDepth++

                            ')' -> {
                                parenDepth--
                                if (parenDepth == 0) break
                            }
                        }
                    }
                    idx++
                }
                val openBrace = source.indexOf('{', startIndex = (idx + 1).coerceAtMost(source.length))
                if (openBrace < 0) continue
                var braceDepth = 0
                var i = openBrace
                inStr = false
                escaped = false
                while (i < source.length) {
                    val ch = source[i]
                    if (inStr) {
                        if (escaped) {
                            escaped = false
                        } else if (ch == '\\') {
                            escaped = true
                        } else if (ch == '"') {
                            inStr = false
                        }
                    } else {
                        when (ch) {
                            '"' -> inStr = true

                            '{' -> braceDepth++

                            '}' -> {
                                braceDepth--
                                if (braceDepth == 0) break
                            }
                        }
                    }
                    i++
                }
                functions += Triple(funMatch.groupValues[1], openBrace, (i + 1).coerceAtMost(source.length))
            }

            for (match in transitionCallPattern.findAll(source)) {
                val lineStart =
                    source.lastIndexOf('\n', startIndex = match.range.first).let { if (it < 0) 0 else it + 1 }
                val linePrefix = source.substring(lineStart, match.range.first).trimStart()
                if (linePrefix.startsWith("//") || linePrefix.startsWith("*") || linePrefix.startsWith("import ")) {
                    continue
                }
                checkedCallSites++
                val line = source.substring(0, match.range.first).count { it == '\n' } + 1
                val enclosing =
                    functions
                        .filter { (_, start, end) -> match.range.first in start until end }
                        .minByOrNull { (_, start, end) -> end - start }
                if (enclosing == null) {
                    violations +=
                        "${file.name}:$line calls rememberInfiniteTransition without an enclosing composable body"
                } else {
                    val (fnName, start, end) = enclosing
                    val body = source.substring(start, end)
                    if (!body.contains("rememberReducedMotionEnabled()")) {
                        violations +=
                            "${file.name}:$line ($fnName) calls rememberInfiniteTransition without " +
                            "rememberReducedMotionEnabled()"
                    }
                }
            }
        }

        assertTrue(
            "Expected at least 2 rememberInfiniteTransition call sites to be audited, found $checkedCallSites",
            checkedCallSites >= 2,
        )
        assertTrue(
            "Found rememberInfiniteTransition call sites missing a rememberReducedMotionEnabled() gate:\n" +
                violations.joinToString("\n"),
            violations.isEmpty(),
        )
    }

    @Test
    fun accessibleModalOverlayHostDismissesOnEscapeAndMigratesGlobalOverlaysWithoutNullIndicationScrims() {
        // Pure Escape-key dismissal predicate
        assertTrue(
            shouldDismissOverlayOnKeyEvent(
                key = Key.Escape,
                type = KeyEventType.KeyDown,
                canDismiss = true,
            ),
        )
        assertFalse(
            shouldDismissOverlayOnKeyEvent(
                key = Key.Escape,
                type = KeyEventType.KeyDown,
                canDismiss = false,
            ),
        )
        assertFalse(
            shouldDismissOverlayOnKeyEvent(
                key = Key.Escape,
                type = KeyEventType.KeyUp,
                canDismiss = true,
            ),
        )
        assertFalse(
            shouldDismissOverlayOnKeyEvent(
                key = Key.Enter,
                type = KeyEventType.KeyDown,
                canDismiss = true,
            ),
        )

        // Escape routing: locked dismissal routes to the handler for blocked feedback,
        // while a no-Back-dismiss dialog that may dismiss keeps Escape unrouted.
        assertTrue(
            shouldRouteOverlayEscapeToDismissHandler(
                key = Key.Escape,
                type = KeyEventType.KeyDown,
                dismissOnBackPress = true,
                canDismiss = true,
            ),
        )
        assertTrue(
            shouldRouteOverlayEscapeToDismissHandler(
                key = Key.Escape,
                type = KeyEventType.KeyDown,
                dismissOnBackPress = false,
                canDismiss = false,
            ),
        )
        assertFalse(
            shouldRouteOverlayEscapeToDismissHandler(
                key = Key.Escape,
                type = KeyEventType.KeyDown,
                dismissOnBackPress = false,
                canDismiss = true,
            ),
        )
        assertFalse(
            shouldRouteOverlayEscapeToDismissHandler(
                key = Key.Escape,
                type = KeyEventType.KeyUp,
                dismissOnBackPress = false,
                canDismiss = false,
            ),
        )

        // Verify AccessibleModalOverlayHost wiring in AccessibleControls.kt
        val controlsSrc = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/components/AccessibleControls.kt").readText()
        val hostFn = controlsSrc
            .substringAfter("fun AccessibleModalOverlayHost(")
            .substringBefore("internal class WorldTextInputFocusHandle(")
        assertTrue("AccessibleModalOverlayHost must use Dialog", hostFn.contains("Dialog("))
        assertTrue(
            "AccessibleModalOverlayHost must configure DialogProperties with full-bleed non-outside-dismiss modal isolation",
            hostFn.contains("usePlatformDefaultWidth = false") &&
                hostFn.contains("decorFitsSystemWindows = false") &&
                hostFn.contains("dismissOnClickOutside = false") &&
                hostFn.contains("dismissOnBackPress = canDismiss"),
        )
        assertTrue("AccessibleModalOverlayHost must use NonModalPanelFocusEffect", hostFn.contains("NonModalPanelFocusEffect("))
        assertTrue("AccessibleModalOverlayHost must use accessibleOverlayPane", hostFn.contains(".accessibleOverlayPane(paneTitle)"))
        assertTrue("AccessibleModalOverlayHost must handle Escape via onPreviewKeyEvent", hostFn.contains(".onPreviewKeyEvent") && hostFn.contains("shouldDismissOverlayOnKeyEvent("))
        assertTrue("AccessibleModalOverlayHost scrim must use pointer detectTapGestures", hostFn.contains("detectTapGestures"))
        assertFalse("AccessibleModalOverlayHost must not use indication = null", hostFn.contains("indication = null"))

        // Verify NotificationCenterDrawer, PlacesDrawer, and SnapshotPreviewSheet migrate to AccessibleModalOverlayHost
        val notificationFn = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/NotificationCenterUi.kt")
            .readText()
            .substringAfter("fun NotificationCenterDrawer(")
        assertTrue("NotificationCenterDrawer must use AccessibleModalOverlayHost", notificationFn.contains("AccessibleModalOverlayHost("))
        assertTrue("NotificationCenterDrawer heading must use linkpointFocusableHeader", notificationFn.contains(".linkpointFocusableHeader(headerFocusRequester)"))
        assertFalse("NotificationCenterDrawer must not attach indication = null to a focusable scrim", notificationFn.contains("indication = null"))

        val placesFn = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/PlacesDrawer.kt")
            .readText()
            .substringAfter("fun PlacesDrawer(")
        assertTrue("PlacesDrawer must use AccessibleModalOverlayHost", placesFn.contains("AccessibleModalOverlayHost("))
        assertTrue(
            "PlacesDrawer heading must bind headerFocusRequester via linkpointFocusableHeader or LocalPanelHeaderFocusRequester",
            placesFn.contains(".linkpointFocusableHeader(headerFocusRequester)") ||
                placesFn.contains("LocalPanelHeaderFocusRequester provides headerFocusRequester"),
        )
        assertFalse("PlacesDrawer must not attach indication = null to a focusable scrim", placesFn.contains("indication = null"))

        val snapshotFn = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/SnapshotPreviewSheet.kt")
            .readText()
            .substringAfter("fun SnapshotPreviewSheet(")
        assertTrue("SnapshotPreviewSheet must use AccessibleModalOverlayHost", snapshotFn.contains("AccessibleModalOverlayHost("))
        assertTrue("SnapshotPreviewSheet must pass canDismiss into AccessibleModalOverlayHost", snapshotFn.contains("canDismiss = canDismiss"))
        assertTrue("SnapshotPreviewSheet heading must use linkpointFocusableHeader", snapshotFn.contains(".linkpointFocusableHeader(headerFocusRequester)"))
        assertFalse("SnapshotPreviewSheet must not attach indication = null to a focusable scrim", snapshotFn.contains("indication = null"))
    }

    @Test
    fun allUiIconButtonsMeet48DpTouchTargetMinimum() {
        val uiRoot = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui")
        assertTrue("UI root must exist: ${uiRoot.absolutePath}", uiRoot.isDirectory)

        val iconButtonRegex = Regex("""\bIconButton\s*\(""")
        val sub48SizeRegex = Regex("""\.(size|width|height|requiredSize)\(\s*(\d+)\.dp\s*\)""")
        val violations = mutableListOf<String>()

        val ktFiles = uiRoot
            .walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .sortedBy { it.relativeTo(uiRoot).path }
            .toList()

        for (file in ktFiles) {
            val relPath = file.relativeTo(uiRoot).path.replace('\\', '/')
            val lines = file.readLines()
            for (idx in lines.indices) {
                if (!iconButtonRegex.containsMatchIn(lines[idx])) continue

                // Collect the IconButton(...) parameter list up to its matching closing parenthesis.
                var depth = 0
                var started = false
                val headerLines = mutableListOf<String>()
                for (j in idx until minOf(lines.size, idx + 30)) {
                    val current = lines[j]
                    for (ch in current) {
                        if (ch == '(') {
                            depth++
                            started = true
                        } else if (ch == ')') {
                            depth--
                        }
                    }
                    headerLines += current
                    if (started && depth <= 0) break
                }

                val header = headerLines.joinToString("\n")
                for (match in sub48SizeRegex.findAll(header)) {
                    val dpValue = match.groupValues[2].toInt()
                    if (dpValue < 48) {
                        violations += "$relPath:${idx + 1}: IconButton applies ${match.value} (< 48.dp)"
                    }
                }
            }
        }

        assertEquals(
            "Expected 0 IconButton controls with sub-48dp explicit size modifiers, found:\n${violations.joinToString("\n")}",
            emptyList<String>(),
            violations,
        )
    }

    @Test
    fun themedButtonStateSemanticsExposesToggleSelectionRoleAndStateDescription() {
        assertNull(buildThemedButtonStateSemantics())

        val checkedOnCfg = SemanticsConfiguration().apply(
            requireNotNull(buildThemedButtonStateSemantics(checked = true)),
        )
        assertEquals(ToggleableState.On, checkedOnCfg[SemanticsProperties.ToggleableState])
        assertFalse(SemanticsProperties.Selected in checkedOnCfg)

        val checkedOffCfg = SemanticsConfiguration().apply(
            requireNotNull(buildThemedButtonStateSemantics(checked = false)),
        )
        assertEquals(ToggleableState.Off, checkedOffCfg[SemanticsProperties.ToggleableState])

        val selectedRadioCfg = SemanticsConfiguration().apply(
            requireNotNull(
                buildThemedButtonStateSemantics(
                    selected = true,
                    semanticsRole = Role.RadioButton,
                ),
            ),
        )
        assertEquals(true, selectedRadioCfg[SemanticsProperties.Selected])
        assertEquals(Role.RadioButton, selectedRadioCfg[SemanticsProperties.Role])
        assertFalse(SemanticsProperties.ToggleableState in selectedRadioCfg)

        val disclosureCfg = SemanticsConfiguration().apply(
            requireNotNull(
                buildThemedButtonStateSemantics(
                    stateDescription = "Expanded",
                ),
            ),
        )
        assertEquals("Expanded", disclosureCfg[SemanticsProperties.StateDescription])

        var rejectedConflictingState = false
        try {
            val _ = buildThemedButtonStateSemantics(checked = true, selected = true)
        } catch (_: IllegalArgumentException) {
            rejectedConflictingState = true
        }
        assertTrue(
            "Expected buildThemedButtonStateSemantics to reject both checked and selected",
            rejectedConflictingState,
        )
    }

    private fun stripCommentsPreservingLineCount(lines: List<String>): List<String> {
        val result = ArrayList<String>(lines.size)
        var inBlockComment = false
        for (line in lines) {
            val out = mutableListOf<Char>()
            var inString = false
            var escaped = false
            var i = 0
            while (i < line.length) {
                val ch = line[i]
                val next = if (i + 1 < line.length) line[i + 1] else '\u0000'
                if (inBlockComment) {
                    if (ch == '*' && next == '/') {
                        inBlockComment = false
                        i += 2
                    } else {
                        i++
                    }
                    continue
                }
                if (inString) {
                    out += ch
                    if (escaped) {
                        escaped = false
                    } else if (ch == '\\') {
                        escaped = true
                    } else if (ch == '"') {
                        inString = false
                    }
                    i++
                    continue
                }
                if (ch == '/' && next == '/') {
                    break
                }
                if (ch == '/' && next == '*') {
                    inBlockComment = true
                    i += 2
                    continue
                }
                if (ch == '"') {
                    inString = true
                }
                out += ch
                i++
            }
            result += String(out.toCharArray())
        }
        return result
    }

    private fun extractTopLevelCallArgs(codeLines: List<String>, startLine: Int, openParenCol: Int): String {
        val topLevelChars = mutableListOf<Char>()
        var depth = 0
        var started = false
        var inString = false
        var escaped = false
        val endLine = minOf(codeLines.size, startLine + 40)
        for (lineIdx in startLine until endLine) {
            val line = codeLines[lineIdx]
            val startCol = if (lineIdx == startLine) openParenCol else 0
            for (col in startCol until line.length) {
                val ch = line[col]
                if (inString) {
                    if (escaped) {
                        escaped = false
                    } else if (ch == '\\') {
                        escaped = true
                    } else if (ch == '"') {
                        inString = false
                    }
                    continue
                }
                if (ch == '"') {
                    inString = true
                    continue
                }
                if (ch == '(') {
                    depth++
                    started = true
                } else if (ch == ')') {
                    depth--
                    if (started && depth <= 0) {
                        return String(topLevelChars.toCharArray())
                    }
                } else if (depth == 1) {
                    topLevelChars += ch
                }
            }
            if (depth == 1) {
                topLevelChars += '\n'
            }
        }
        return String(topLevelChars.toCharArray())
    }

    private fun findRawMaterial3FocusBypassControls(relPath: String, lines: List<String>): List<String> {
        val codeLines = stripCommentsPreservingLineCount(lines)
        val rawControlRegex = Regex("""(?<![A-Za-z0-9_])(DropdownMenuItem|IconButton|FilledTonalIconButton|Surface)\s*\(""")
        val onClickArgRegex = Regex("""\bonClick\s*=""")
        val requiredWrappers = mapOf(
            "DropdownMenuItem" to "ThemedDropdownMenuItem",
            "IconButton" to "ThemedIconButton",
            "FilledTonalIconButton" to "ThemedFilledTonalIconButton",
            "Surface" to "ThemedClickableSurface",
        )
        val violations = mutableListOf<String>()

        for (idx in codeLines.indices) {
            val codeLine = codeLines[idx]
            var searchFrom = 0
            while (searchFrom < codeLine.length) {
                val match = rawControlRegex.find(codeLine, searchFrom) ?: break
                searchFrom = match.range.last + 1
                val controlName = match.groupValues[1]
                val openParenCol = match.range.last
                if (controlName == "Surface") {
                    val topLevelArgs = extractTopLevelCallArgs(codeLines, idx, openParenCol)
                    if (onClickArgRegex.find(topLevelArgs) == null) {
                        continue
                    }
                }
                val requiredWrapper = requiredWrappers.getValue(controlName)
                val label = if (controlName == "Surface") "clickable Surface(onClick = ...)" else controlName
                violations += "$relPath:${idx + 1}: raw Material 3 $label bypasses LocalIndication; use $requiredWrapper"
            }
        }
        return violations
    }

    @Test
    fun allUiControlsUseThemedFocusRingWrappers() {
        val uiRoot = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui")
        assertTrue("UI root must exist: ${uiRoot.absolutePath}", uiRoot.isDirectory)

        val violations = mutableListOf<String>()
        val ktFiles = uiRoot
            .walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .sortedBy { it.relativeTo(uiRoot).path }
            .toList()

        for (file in ktFiles) {
            val relPath = file.relativeTo(uiRoot).path.replace('\\', '/')
            if (relPath == "components/ThemedControls.kt") continue
            val lines = file.useLines { it.toList() }
            violations += findRawMaterial3FocusBypassControls(relPath, lines)
        }

        assertEquals(
            "Expected 0 raw Material 3 DropdownMenuItem/IconButton/FilledTonalIconButton/clickable Surface(onClick = ...) " +
                "calls outside components/ThemedControls.kt, found:\n${violations.joinToString("\n")}",
            emptyList<String>(),
            violations,
        )
    }

    @Test
    fun rawMaterial3FocusBypassScannerCatchesAllFourControlsAndIgnoresSafeUsages() {
        val safeLines = listOf(
            "// DropdownMenuItem(text = {}, onClick = {})",
            "/* IconButton(onClick = {}) {} */",
            "ThemedDropdownMenuItem(text = {}, onClick = {})",
            "ThemedIconButton(onClick = {}) {}",
            "ThemedFilledTonalIconButton(onClick = {}) {}",
            "ThemedClickableSurface(onClick = {}) {}",
            "Surface(",
            "    color = Color.Transparent,",
            "    modifier = Modifier.clickable(role = Role.Button, onClick = {}),",
            ") {",
            "    Text(\"onClick = inside string\")",
            "}",
        )
        assertEquals(emptyList<String>(), findRawMaterial3FocusBypassControls("SafeScreen.kt", safeLines))

        val violatingLines = listOf(
            "DropdownMenuItem(text = {}, onClick = {})",
            "IconButton(onClick = {}) {}",
            "FilledTonalIconButton(onClick = {}) {}",
            "Surface(",
            "    onClick = {},",
            "    color = Color.Transparent,",
            ") {}",
        )
        val violations = findRawMaterial3FocusBypassControls("ViolationScreen.kt", violatingLines)
        assertEquals(
            listOf(
                "ViolationScreen.kt:1: raw Material 3 DropdownMenuItem bypasses LocalIndication; use ThemedDropdownMenuItem",
                "ViolationScreen.kt:2: raw Material 3 IconButton bypasses LocalIndication; use ThemedIconButton",
                "ViolationScreen.kt:3: raw Material 3 FilledTonalIconButton bypasses LocalIndication; use ThemedFilledTonalIconButton",
                "ViolationScreen.kt:4: raw Material 3 clickable Surface(onClick = ...) bypasses LocalIndication; use ThemedClickableSurface",
            ),
            violations,
        )
    }
}

internal object ThemedTextFieldSourceScanner {
    private val callPattern = Regex("""\bThemedTextField\s*\(""")
    private val isErrorPattern = Regex("""\bisError\s*=\s*([^,\n)]+)""")
    private val errorSemanticsPattern = Regex("""\berrorMessage\s*=|\.linkpointFieldError\s*\(""")
    private val labelSemanticsPattern = Regex(
        """\blabel\s*=(?!\s*null\b)|\baccessibilityLabel\s*=(?!\s*(?:null\b|"\s*"))|\bcontentDescription\s*=(?!\s*(?:null\b|"\s*"))|\.linkpointFieldLabel\s*\(""",
    )

    private fun extractCalls(source: String): List<Pair<Int, String>> {
        val calls = mutableListOf<Pair<Int, String>>()
        for (match in callPattern.findAll(source)) {
            val prefixStart = (match.range.first - 12).coerceAtLeast(0)
            if ("fun " in source.slice(prefixStart until match.range.first)) continue
            var depth = 0
            var i = match.range.last
            var inStr = false
            var escaped = false
            while (i < source.length) {
                val ch = source[i]
                if (inStr) {
                    if (escaped) {
                        escaped = false
                    } else if (ch == '\\') {
                        escaped = true
                    } else if (ch == '"') {
                        inStr = false
                    }
                } else {
                    when (ch) {
                        '"' -> inStr = true

                        '(' -> depth++

                        ')' -> {
                            depth--
                            if (depth == 0) break
                        }
                    }
                }
                i++
            }
            val callSource = source.slice(match.range.first..i.coerceAtMost(source.length - 1))
            val line = source.slice(0 until match.range.first).count { it == '\n' } + 1
            calls += line to callSource
        }
        return calls
    }

    fun scanErrorViolations(
        fileName: String,
        source: String,
    ): Pair<Int, List<String>> {
        val violations = mutableListOf<String>()
        var validatedCallCount = 0
        for ((line, callSource) in extractCalls(source)) {
            val isErrorMatch = isErrorPattern.find(callSource) ?: continue
            val isErrorExpr = isErrorMatch.groupValues[1].trim()
            if (isErrorExpr == "false") continue
            validatedCallCount++
            if (errorSemanticsPattern.find(callSource) == null) {
                violations +=
                    "$fileName:$line sets isError=$isErrorExpr without errorMessage or linkpointFieldError"
            }
        }
        return validatedCallCount to violations
    }

    fun scanLabelViolations(
        fileName: String,
        source: String,
    ): Pair<Int, List<String>> {
        val violations = mutableListOf<String>()
        val calls = extractCalls(source)
        for ((line, callSource) in calls) {
            if (labelSemanticsPattern.find(callSource) == null) {
                violations +=
                    "$fileName:$line omits label, accessibilityLabel, and contentDescription"
            }
        }
        return calls.size to violations
    }
}
