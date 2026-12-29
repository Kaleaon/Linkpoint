package app.linkpoint.viewer.ui

import app.linkpoint.viewer.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Contract tests for the dedicated Parcel Objects tab, auto-return timer, selective owner return,
 * Landing Point & Teleport Routing card, and scoped `ParcelUpdateFlags` saves in [ParcelAdminScreen].
 */
class ParcelObjectsAndLandingUiTest {
    private fun readAppSource(relPath: String): String {
        val candidates = listOf(File(relPath), File("app", relPath))
        val file =
            candidates.firstOrNull { it.exists() }
                ?: error("Could not locate $relPath from ${File(".").absolutePath}")
        return file.readText()
    }

    @Test
    fun parcelAdminScreenWiresObjectsTabAutoReturnAndSelectiveOwnerReturn() {
        val src = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/ParcelAdminScreen.kt")
        val rootSrc = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/Root.kt")
        assertTrue("Must define ParcelAdminTab.OBJECTS", src.contains("OBJECTS(\"Objects\", labelRes = R.string.enum_parcel_admin_tab_objects)"))
        assertTrue("Must wire objects sub-view to ParcelAdminTab.OBJECTS", src.contains("\"objects\" -> ParcelAdminTab.OBJECTS"))
        assertTrue(
            "Must expose objects entry in CSUB[SCREEN_PARCEL] with parcel_tab_ test tag",
            app.linkpoint.viewer.ScreenSubViewRegistry.CSUB[app.linkpoint.viewer.ScreenSubViewRegistry.SCREEN_PARCEL]
                ?.any { it.id == "objects" } == true &&
                rootSrc.contains("ScreenSubViewRegistry.SCREEN_PARCEL -> \"parcel_tab_\${entry.id}\""),
        )
        assertTrue("Must request parcel object owners on Objects tab", src.contains("requestParcelObjectOwners()"))
        assertTrue("Must collect parcelObjectOwners", src.contains("parcelObjectOwners.collectAsState()"))
        assertTrue("Must define modular ParcelObjectsSection", src.contains("private fun ParcelObjectsSection("))
        assertTrue("Must provide auto-return input and apply button", src.contains("parcel_auto_return_input") && src.contains("parcel_auto_return_apply"))
        assertTrue("Must call setParcelAutoReturn", src.contains("host.session.setParcelAutoReturn("))
        assertTrue("Must use ThemedCheckboxRow for per-owner selection", src.contains("ThemedCheckboxRow("))
        assertTrue("Must gate Return Selected behind ConfirmDestructiveDialog", src.contains("parcel_return_selected") && src.contains("parcel_confirm_return_selected"))
        assertTrue("Must call returnParcelObjects with RT_LIST (16L)", src.contains("returnParcelObjects(16L, selectedIdsToReturn)"))
        assertFalse("Must not use raw Material Checkbox", Regex("""(?<![A-Za-z0-9_])Checkbox\s*\(""").containsMatchIn(src))
    }

    @Test
    fun parcelAdminScreenWiresLandingPointCardAndScopedParcelUpdateFlags() {
        val src = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/ParcelAdminScreen.kt")
        assertTrue("Must render Landing Point card in Options tab", src.contains("parcel_landing_card"))
        assertTrue(
            "Must provide Blocked, Landing Point, and Anywhere routing chips",
            src.contains("parcel_landing_blocked") &&
                src.contains("parcel_landing_point") &&
                src.contains("parcel_landing_anywhere"),
        )
        assertTrue("Must provide Set to Here, Clear, and Apply Landing buttons", src.contains("parcel_landing_set_here") && src.contains("parcel_landing_clear") && src.contains("parcel_landing_apply"))
        assertTrue("General tab must save with ParcelUpdateFlags.GENERAL", src.contains("ParcelUpdateFlags.GENERAL"))
        assertTrue("Options flags must save with ParcelUpdateFlags.OPTIONS_FLAGS", src.contains("ParcelUpdateFlags.OPTIONS_FLAGS"))
        assertTrue("Landing card must save with ParcelUpdateFlags.LANDING", src.contains("ParcelUpdateFlags.LANDING"))
    }

    @Test
    fun validateParcelPassInputEnforcesPositivePriceAndHoursWhenEnabled() {
        val valid =
            validateParcelPassInput(
                sellPasses = true,
                priceText = " 50 ",
                hoursText = " 2.5 ",
            )
        assertTrue(valid.isValid)
        assertEquals(50, valid.passPrice)
        assertEquals(2.5f, valid.passHours, 0.0001f)
        assertNull(valid.priceErrorRes)
        assertNull(valid.hoursErrorRes)

        val zeroValues =
            validateParcelPassInput(
                sellPasses = true,
                priceText = "0",
                hoursText = "0",
            )
        assertFalse(zeroValues.isValid)
        assertEquals(R.string.settings_parcel_admin_pass_price_invalid, zeroValues.priceErrorRes)
        assertEquals(R.string.settings_parcel_admin_pass_hours_invalid, zeroValues.hoursErrorRes)

        val invalidText =
            validateParcelPassInput(
                sellPasses = true,
                priceText = "-10",
                hoursText = "NaN",
            )
        assertFalse(invalidText.isValid)
        assertEquals(R.string.settings_parcel_admin_pass_price_invalid, invalidText.priceErrorRes)
        assertEquals(R.string.settings_parcel_admin_pass_hours_invalid, invalidText.hoursErrorRes)

        val infiniteHours =
            validateParcelPassInput(
                sellPasses = true,
                priceText = "25",
                hoursText = "Infinity",
            )
        assertFalse(infiniteHours.isValid)
        assertNull(infiniteHours.priceErrorRes)
        assertEquals(R.string.settings_parcel_admin_pass_hours_invalid, infiniteHours.hoursErrorRes)
    }

    @Test
    fun validateParcelPassInputAllowsSavingImmediatelyWhenDisabled() {
        val blankDisabled =
            validateParcelPassInput(
                sellPasses = false,
                priceText = "",
                hoursText = "",
                fallbackPrice = 40,
                fallbackHours = 3f,
            )
        assertTrue(blankDisabled.isValid)
        assertEquals(40, blankDisabled.passPrice)
        assertEquals(3f, blankDisabled.passHours, 0.0001f)
        assertNull(blankDisabled.priceErrorRes)
        assertNull(blankDisabled.hoursErrorRes)

        val zeroDisabled =
            validateParcelPassInput(
                sellPasses = false,
                priceText = "0",
                hoursText = "0",
                fallbackPrice = 40,
                fallbackHours = 3f,
            )
        assertTrue(zeroDisabled.isValid)
        assertEquals(0, zeroDisabled.passPrice)
        assertEquals(0f, zeroDisabled.passHours, 0.0001f)
    }

    @Test
    fun formatParcelPassHoursInputFormatsWholeDecimalAndNonPositiveValues() {
        assertEquals("0", formatParcelPassHoursInput(0f))
        assertEquals("0", formatParcelPassHoursInput(-1f))
        assertEquals("0", formatParcelPassHoursInput(Float.NaN))
        assertEquals("1", formatParcelPassHoursInput(1f))
        assertEquals("24", formatParcelPassHoursInput(24.0f))
        assertEquals("1.5", formatParcelPassHoursInput(1.5f))
    }
}
