package app.linkpoint.viewer.ui

import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.model.ParcelAccessEntry
import app.linkpoint.core.model.ParcelFlags
import app.linkpoint.core.model.ParcelInfo
import app.linkpoint.core.net.Messages
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ScreenSubViewRegistry
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class ParcelAdminAccessAndPassComposeRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Suppress("UNCHECKED_CAST")
    private fun setSessionParcelAndOwner(session: Any, parcel: ParcelInfo?, selfId: UUID) {
        val parcelField = session.javaClass.getDeclaredField("_parcel")
        parcelField.isAccessible = true
        (parcelField.get(session) as MutableStateFlow<ParcelInfo?>).value = parcel

        val agentField = session.javaClass.getDeclaredField("agentIdBacking")
        agentField.isAccessible = true
        agentField.set(session, selfId)
    }

    @Suppress("UNCHECKED_CAST")
    private fun setSessionParcelBannedList(session: Any, entries: List<ParcelAccessEntry>) {
        val bannedField = session.javaClass.getDeclaredField("_parcelBannedList")
        bannedField.isAccessible = true
        (bannedField.get(session) as MutableStateFlow<List<ParcelAccessEntry>>).value = entries
    }

    @Test
    fun optionsTabExposesTerrainGroupObjectEntryAndShowDirectorySwitches() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val ownerId = UUID.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa")
        val parcel = ParcelInfo(
            localId = 11,
            name = "Creator Sandbox",
            description = "Parcel options test",
            areaSqm = 1024,
            ownerId = ownerId,
            musicUrl = "",
            mediaUrl = "",
            totalPrims = 12,
            maxPrims = 300,
            parcelFlags =
            ParcelFlags.ALLOW_TERRAFORM or
                ParcelFlags.ALLOW_GROUP_OBJECT_ENTRY or
                ParcelFlags.SHOW_DIRECTORY,
        )
        setSessionParcelAndOwner(host.session, parcel, ownerId)
        host.subViews.select(ScreenSubViewRegistry.SCREEN_PARCEL, "permissions")

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                ParcelAdminScreen(host = host)
            }
        }

        val _ = composeRule.onNodeWithText("Allow Edit Terrain").performScrollTo().assertIsDisplayed()
        val _ = composeRule.onNodeWithText("Allow Group Object Entry").performScrollTo().assertIsDisplayed()
        val _ = composeRule.onNodeWithText("Show Place in Search").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun accessTabDisablesGroupAccessWithoutAssignedGroupAndValidatesPassInputs() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val ownerId = UUID.fromString("bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb")
        val parcel = ParcelInfo(
            localId = 12,
            name = "Solo Venue",
            description = "No group assigned",
            areaSqm = 512,
            ownerId = ownerId,
            musicUrl = "",
            mediaUrl = "",
            totalPrims = 5,
            maxPrims = 150,
            groupId = Messages.NULL_UUID,
            parcelFlags = 0L,
            passPrice = 0,
            passHours = 0f,
        )
        setSessionParcelAndOwner(host.session, parcel, ownerId)
        host.subViews.select(ScreenSubViewRegistry.SCREEN_PARCEL, "access")

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                ParcelAdminScreen(host = host)
            }
        }

        val _ = composeRule.onNodeWithTag("parcel_pass_card").assertIsDisplayed()
        val _ = composeRule
            .onNodeWithTag("parcel_access_group_switch")
            .performScrollTo()
            .assertIsDisplayed()
            .assertIsOff()
            .assertIsNotEnabled()
        val _ = composeRule
            .onNodeWithText(app.getString(R.string.settings_parcel_admin_allow_group_access_no_group))
            .performScrollTo()
            .assertIsDisplayed()

        // Enable Sell Passes with 0 price and 0 hours, then click Apply -> inline validation errors appear.
        val _ = composeRule
            .onNodeWithTag("parcel_pass_sell_switch")
            .performScrollTo()
            .assertIsEnabled()
            .performClick()
            .assertIsOn()
        val _ = composeRule
            .onNodeWithTag("parcel_pass_apply")
            .performScrollTo()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        val _ = composeRule
            .onNodeWithText(app.getString(R.string.settings_parcel_admin_pass_price_invalid))
            .assertIsDisplayed()
        val _ = composeRule
            .onNodeWithText(app.getString(R.string.settings_parcel_admin_pass_hours_invalid))
            .assertIsDisplayed()

        // Entering valid values clears errors on input change.
        val priceInput = composeRule.onNodeWithTag("parcel_pass_price_input")
        val _ = priceInput.performScrollTo()
        priceInput.performTextClearance()
        priceInput.performTextInput("50")
        val hoursInput = composeRule.onNodeWithTag("parcel_pass_hours_input")
        val _ = hoursInput.performScrollTo()
        hoursInput.performTextClearance()
        hoursInput.performTextInput("2.5")
        composeRule.waitForIdle()

        composeRule
            .onNodeWithText(app.getString(R.string.settings_parcel_admin_pass_price_invalid))
            .assertDoesNotExist()
        composeRule
            .onNodeWithText(app.getString(R.string.settings_parcel_admin_pass_hours_invalid))
            .assertDoesNotExist()
    }

    @Test
    fun accessTabEnablesGroupAccessToggleWhenParcelHasAssignedGroup() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val ownerId = UUID.fromString("cccccccc-cccc-cccc-cccc-cccccccccccc")
        val groupId = UUID.fromString("dddddddd-dddd-dddd-dddd-dddddddddddd")
        val parcel = ParcelInfo(
            localId = 13,
            name = "Club Lounge",
            description = "Group venue",
            areaSqm = 2048,
            ownerId = ownerId,
            musicUrl = "",
            mediaUrl = "",
            totalPrims = 80,
            maxPrims = 500,
            groupId = groupId,
            parcelFlags = ParcelFlags.USE_ACCESS_GROUP or ParcelFlags.USE_PASS_LIST,
            passPrice = 100,
            passHours = 4f,
        )
        setSessionParcelAndOwner(host.session, parcel, ownerId)
        host.subViews.select(ScreenSubViewRegistry.SCREEN_PARCEL, "access")

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                ParcelAdminScreen(host = host)
            }
        }

        val _ = composeRule
            .onNodeWithTag("parcel_access_group_switch")
            .performScrollTo()
            .assertIsDisplayed()
            .assertIsEnabled()
            .assertIsOn()
        val _ = composeRule
            .onNodeWithTag("parcel_pass_sell_switch")
            .performScrollTo()
            .assertIsDisplayed()
            .assertIsEnabled()
            .assertIsOn()
    }

    @Test
    fun computeParcelBanExpiryEpochSecondsHandlesAlwaysAndTemporaryBounds() {
        val now = 1_700_000_000L
        assertEquals(0, computeParcelBanExpiryEpochSeconds(ParcelBanDurationMode.ALWAYS, 24, now))
        assertEquals(
            (now + 3600L).toInt(),
            computeParcelBanExpiryEpochSeconds(ParcelBanDurationMode.TEMPORARY, 1, now),
        )
        assertEquals(
            (now + 24L * 3600L).toInt(),
            computeParcelBanExpiryEpochSeconds(ParcelBanDurationMode.TEMPORARY, 24, now),
        )
        assertEquals(
            (now + 8766L * 3600L).toInt(),
            computeParcelBanExpiryEpochSeconds(ParcelBanDurationMode.TEMPORARY, 8766, now),
        )
        assertEquals(
            (now + 3600L).toInt(),
            computeParcelBanExpiryEpochSeconds(ParcelBanDurationMode.TEMPORARY, 0, now),
        )
        assertEquals(
            (now + 8766L * 3600L).toInt(),
            computeParcelBanExpiryEpochSeconds(ParcelBanDurationMode.TEMPORARY, 99_999, now),
        )
    }

    @Test
    fun parseParcelBanHoursAndUpsertReplacesExistingEntryTimestamp() {
        assertEquals(1, parseParcelBanHours("1"))
        assertEquals(24, parseParcelBanHours("24"))
        assertEquals(168, parseParcelBanHours(" 168 "))
        assertEquals(8766, parseParcelBanHours("8766"))
        assertNull(parseParcelBanHours(""))
        assertNull(parseParcelBanHours("0"))
        assertNull(parseParcelBanHours("-5"))
        assertNull(parseParcelBanHours("8767"))
        assertNull(parseParcelBanHours("abc"))

        val firstId = UUID.fromString("11111111-1111-1111-1111-111111111111")
        val secondId = UUID.fromString("22222222-2222-2222-2222-222222222222")
        val existing = listOf(
            ParcelAccessEntry(agentId = firstId, time = 0, name = "Alex Mercer"),
            ParcelAccessEntry(agentId = secondId, time = 1_700_010_000, name = "Maya Lin"),
        )
        val updated = upsertParcelBanEntry(
            existing = existing,
            agentId = firstId,
            expiryEpochSeconds = 1_700_086_400,
            name = "Alex Mercer",
        )
        assertEquals(2, updated.size)
        assertEquals(secondId, updated[0].agentId)
        assertEquals(1_700_010_000, updated[0].time)
        assertEquals(firstId, updated[1].agentId)
        assertEquals(1_700_086_400, updated[1].time)
    }

    @Test
    fun formatParcelBanRemainingDurationCoversAlwaysHoursMinutesSecondsAndExpired() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val now = 1_700_000_000L

        assertEquals("Always", formatParcelBanRemainingDuration(app, 0, now))
        assertEquals("Always", formatParcelBanRemainingDuration(app, -100, now))
        assertEquals(
            "23h 45m left",
            formatParcelBanRemainingDuration(app, (now + 23L * 3600L + 45L * 60L).toInt(), now),
        )
        assertEquals(
            "24h left",
            formatParcelBanRemainingDuration(app, (now + 24L * 3600L).toInt(), now),
        )
        assertEquals(
            "45m left",
            formatParcelBanRemainingDuration(app, (now + 45L * 60L).toInt(), now),
        )
        assertEquals(
            "30s left",
            formatParcelBanRemainingDuration(app, (now + 30L).toInt(), now),
        )
        assertEquals("Expired", formatParcelBanRemainingDuration(app, now.toInt(), now))
        assertEquals("Expired", formatParcelBanRemainingDuration(app, (now - 120L).toInt(), now))
    }

    @Test
    fun banDurationDialogValidatesBoundsSupportsPresetsAndEmitsExpiry() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val fixedNow = 1_700_000_000L
        val confirmedValues = mutableListOf<Int>()

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                ParcelBanDurationDialog(
                    residentName = "Jordan Vale",
                    onConfirm = { confirmedValues.add(it) },
                    onDismiss = {},
                    nowEpochSecondsProvider = { fixedNow },
                )
            }
        }

        val _ = composeRule.onNodeWithTag("parcel_ban_duration_dialog").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("parcel_ban_duration_confirm").assertIsEnabled()

        // Presets populate the hours input.
        val _ = composeRule.onNodeWithTag("parcel_ban_duration_preset_1h").performClick()
        val _ = composeRule.onNodeWithTag("parcel_ban_duration_hours_input").assertTextContains("1")
        val _ = composeRule.onNodeWithTag("parcel_ban_duration_preset_7d").performClick()
        val _ = composeRule.onNodeWithTag("parcel_ban_duration_hours_input").assertTextContains("168")

        // Out-of-bounds and empty inputs disable confirmation and show validation error.
        val hoursField = composeRule.onNodeWithTag("parcel_ban_duration_hours_input")
        hoursField.performTextClearance()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("parcel_ban_duration_confirm").assertIsNotEnabled()
        val _ = composeRule
            .onNodeWithText(app.getString(R.string.settings_parcel_admin_ban_duration_hours_invalid))
            .assertIsDisplayed()

        hoursField.performTextInput("0")
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("parcel_ban_duration_confirm").assertIsNotEnabled()

        hoursField.performTextClearance()
        hoursField.performTextInput("8767")
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("parcel_ban_duration_confirm").assertIsNotEnabled()

        // Switching to Always re-enables confirm and emits 0.
        val _ = composeRule.onNodeWithTag("parcel_ban_duration_always").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("parcel_ban_duration_confirm").assertIsEnabled().performClick()
        assertEquals(listOf(0), confirmedValues)

        // Switching back to Temporary and selecting 24h emits now + 24 * 3600.
        val _ = composeRule.onNodeWithTag("parcel_ban_duration_temporary").performClick()
        val _ = composeRule.onNodeWithTag("parcel_ban_duration_preset_24h").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("parcel_ban_duration_confirm").assertIsEnabled().performClick()
        assertEquals(listOf(0, (fixedNow + 24L * 3600L).toInt()), confirmedValues)
    }

    @Test
    fun accessTabRendersBanExpiryBadgesAndOpensDurationDialogOnManualBan() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val ownerId = UUID.fromString("eeeeeeee-eeee-eeee-eeee-eeeeeeeeeeee")
        val timedId = UUID.fromString("11111111-2222-3333-4444-555555555551")
        val expiredId = UUID.fromString("11111111-2222-3333-4444-555555555552")
        val permanentId = UUID.fromString("11111111-2222-3333-4444-555555555553")
        val targetUuid = "11111111-2222-3333-4444-555555555554"
        val now = System.currentTimeMillis() / 1000L

        val parcel = ParcelInfo(
            localId = 14,
            name = "Moderation Courtyard",
            description = "Ban expiry test",
            areaSqm = 1024,
            ownerId = ownerId,
            musicUrl = "",
            mediaUrl = "",
            totalPrims = 10,
            maxPrims = 250,
            parcelFlags = 0L,
        )
        setSessionParcelAndOwner(host.session, parcel, ownerId)
        setSessionParcelBannedList(
            host.session,
            listOf(
                ParcelAccessEntry(
                    agentId = timedId,
                    time = (now + 23L * 3600L + 45L * 60L + 30L).toInt(),
                    name = "Alex Mercer",
                ),
                ParcelAccessEntry(
                    agentId = expiredId,
                    time = (now - 120L).toInt(),
                    name = "Maya Lin",
                ),
                ParcelAccessEntry(
                    agentId = permanentId,
                    time = 0,
                    name = "GriefBot99",
                ),
            ),
        )
        host.subViews.select(ScreenSubViewRegistry.SCREEN_PARCEL, "access")

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                ParcelAdminScreen(host = host)
            }
        }

        val _ = composeRule
            .onNodeWithTag("parcel_ban_expiry_$timedId")
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextContains("23h 45m left")
        val _ = composeRule
            .onNodeWithTag("parcel_ban_expiry_$expiredId")
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextContains("Expired")
        val _ = composeRule
            .onNodeWithTag("parcel_ban_expiry_$permanentId")
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextContains("Always")

        // Entering a UUID and clicking Ban Resident opens the duration dialog.
        val _ = composeRule
            .onNodeWithTag("parcel_resident_uuid_fallback")
            .performScrollTo()
            .performClick()
        val uuidInput = composeRule.onNodeWithTag("parcel_resident_uuid_input")
        val _ = uuidInput.performScrollTo()
        uuidInput.performTextInput(targetUuid)
        val _ = composeRule
            .onNodeWithText(app.getString(R.string.settings_parcel_admin_ban_resident))
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("parcel_ban_duration_dialog").assertIsDisplayed()
    }
}
