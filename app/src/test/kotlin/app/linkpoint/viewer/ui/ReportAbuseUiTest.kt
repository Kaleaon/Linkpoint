package app.linkpoint.viewer.ui

import app.linkpoint.core.model.AbuseReportCategory
import app.linkpoint.core.scene.Vec3
import app.linkpoint.viewer.ViewerHost
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.UUID

class ReportAbuseUiTest {

    private fun readUiSource(fileName: String): String {
        val candidates = listOf(
            File("src/main/kotlin/app/linkpoint/viewer/ui/$fileName"),
            File("app/src/main/kotlin/app/linkpoint/viewer/ui/$fileName"),
        )
        return candidates.firstOrNull { it.isFile }?.readText(Charsets.UTF_8)
            ?: error("Could not locate $fileName from ${File(".").absolutePath}")
    }

    @Test
    fun canSubmitRequiresCategoryAndNonBlankSummary() {
        assertFalse(ReportAbuseValidation.canSubmit(null, "Harassment", isSubmitting = false))
        assertFalse(ReportAbuseValidation.canSubmit(AbuseReportCategory.HARASSMENT_VERBAL_ABUSE, "", isSubmitting = false))
        assertFalse(ReportAbuseValidation.canSubmit(AbuseReportCategory.HARASSMENT_VERBAL_ABUSE, "   ", isSubmitting = false))
        assertFalse(ReportAbuseValidation.canSubmit(AbuseReportCategory.HARASSMENT_VERBAL_ABUSE, "Valid", isSubmitting = true))
        assertFalse(ReportAbuseValidation.canSubmit(AbuseReportCategory.HARASSMENT_VERBAL_ABUSE, "Valid", isSubmitting = false, submitted = true))
        assertTrue(ReportAbuseValidation.canSubmit(AbuseReportCategory.HARASSMENT_VERBAL_ABUSE, "Valid summary", isSubmitting = false))
    }

    @Test
    fun formatLocationUsesEmDashForUnknownValues() {
        assertEquals("— —", ReportAbuseValidation.formatLocation(null, null))
        assertEquals("Sandcastle (128, 64, 24)", ReportAbuseValidation.formatLocation("Sandcastle", Vec3(128.2f, 64.4f, 23.8f)))
    }

    @Test
    fun abuseReportTargetPreservesPrePopulatedMetadata() {
        val offender = UUID.randomUUID()
        val obj = UUID.randomUUID()
        val pos = Vec3(12f, 34f, 56f)
        val target = ViewerHost.AbuseReportTarget(
            abuserId = offender,
            abuserName = "Griefer Resident",
            objectId = obj,
            objectName = "Cage Prim",
            position = pos,
            regionName = "Sandbox",
        )
        assertEquals(offender, target.abuserId)
        assertEquals("Griefer Resident", target.abuserName)
        assertEquals(obj, target.objectId)
        assertEquals("Cage Prim", target.objectName)
        assertEquals(pos, target.position)
        assertEquals("Sandbox", target.regionName)
    }

    @Test
    fun allFourEntryPointsExposeReportAbuse() {
        val worldSheet = readUiSource("WorldActionSheet.kt")
        val profileDialog = readUiSource("ProfileExtrasDialog.kt")
        val peopleScreens = readUiSource("PeopleScreens.kt")
        val moreScreens = readUiSource("MoreScreens.kt")

        assertTrue(worldSheet.contains("world_action_report_abuse"))
        assertTrue(worldSheet.contains("host.openAbuseReport"))
        assertTrue(profileDialog.contains("profile_report_abuse_btn"))
        assertTrue(profileDialog.contains("host.openAbuseReport"))
        assertTrue(peopleScreens.contains("friend_report_abuse_"))
        assertTrue(peopleScreens.contains("radar_action_report_abuse"))
        assertTrue(moreScreens.contains("REPORT_ABUSE"))
        assertTrue(moreScreens.contains("host.openAbuseReport"))
    }
}
