package app.linkpoint.core.model

import app.linkpoint.core.ViewerIdentity
import app.linkpoint.core.net.Messages
import app.linkpoint.core.scene.Vec3
import java.util.UUID

/** Constants for Second Life `UserReport` / `SendUserReportWithScreenshot` payloads. */
object AbuseReportConstants {
    /** Official Viewer `COMPLAINT_REPORT` (`llfloaterreporter.h` / `lluseroperation.h`). */
    const val COMPLAINT_REPORT: Int = 3
}

/**
 * Standard Second Life abuse report categories matching Official Viewer
 * `indra/newview/skins/default/xui/en/floater_report_abuse.xml` (`llfloaterreporter.cpp`).
 */
enum class AbuseReportCategory(val id: Int, val label: String) {
    AGE_PLAY(1, "Age > Age play"),
    AGE_ADULT_ON_TEEN(2, "Age > Adult resident on Teen Second Life"),
    ASSAULT_COMBAT_SANDBOX(3, "Assault > Combat Sandbox / Unsafe Area"),
    ASSAULT_SAFE_AREA(4, "Assault > Safe Area"),
    ASSAULT_SHOOTING_PUSHING(5, "Assault > Shooting, pushing, or shoving another Resident"),
    DISCLOSURE_REAL_WORLD_INFO(6, "Disclosure > Real world information"),
    DISCLOSURE_MONITORING_CONVERSATIONS(7, "Disclosure > Remotely monitoring conversations"),
    DISCLOSURE_POSTED_LOGS(8, "Disclosure > Shared or posted conversation logs"),
    DISTURBING_PEACE_REGION_RESOURCES(9, "Disturbing the peace > Unfair use of region resources"),
    DISTURBING_PEACE_EXCESSIVE_SCRIPTS(10, "Disturbing the peace > Excessive scripted objects"),
    DISTURBING_PEACE_OBJECT_LITTERING(11, "Disturbing the peace > Object littering"),
    DISTURBING_PEACE_REPETITIVE_SPAM(12, "Disturbing the peace > Repetitive spam"),
    DISTURBING_PEACE_ADVERT_SPAM(13, "Disturbing the peace > Unwanted advert spam"),
    FRAUD_LINDEN_DOLLAR(14, "Fraud > L$"),
    FRAUD_LAND(15, "Fraud > Land"),
    FRAUD_PYRAMID_SCHEME(16, "Fraud > Pyramid scheme or chain letter"),
    FRAUD_US_DOLLAR(17, "Fraud > US$"),
    HARASSMENT_AD_FARMS(18, "Harassment > Advertising farms / visual spam"),
    HARASSMENT_DEFAMATION(19, "Harassment > Defaming individuals or groups"),
    HARASSMENT_IMPEDING_MOVEMENT(20, "Harassment > Impeding movement"),
    HARASSMENT_SEXUAL(21, "Harassment > Sexual harassment"),
    HARASSMENT_SOLICITATIONS(22, "Harassment > Solicitations / inciting others to violate ToS"),
    HARASSMENT_VERBAL_ABUSE(23, "Harassment > Verbal abuse"),
    INDECENCY_OFFENSIVE_CONTENT(24, "Indecency > Broadly offensive content or conduct"),
    INDECENCY_AVATAR_NAME(25, "Indecency > Inappropriate avatar name"),
    INDECENCY_MATURE_IN_PG(26, "Indecency > Mature content in PG region"),
    INDECENCY_INAPPROPRIATE_IN_MATURE(27, "Indecency > Inappropriate content in Mature region"),
    IP_CONTENT_REMOVAL(28, "Intellectual property infringement > Content removal"),
    IP_COPYBOT(29, "Intellectual property infringement > CopyBot or permissions exploit"),
    INTOLERANCE(30, "Intolerance"),
    LAND_ENCROACHMENT_OBJECTS(31, "Land > Encroachment > Objects/textures"),
    LAND_ENCROACHMENT_PARTICLES(32, "Land > Encroachment > Particles"),
    LAND_ENCROACHMENT_TREES(33, "Land > Encroachment > Trees/plants"),
    WAGERING_GAMBLING(34, "Wagering / gambling"),
    OTHER(35, "Other"),
    ;

    companion object {
        fun fromId(id: Int): AbuseReportCategory? = entries.firstOrNull { it.id == id }
    }
}

/** Input payload for submitting a Second Life abuse report via capability or UDP fallback. */
data class AbuseReportRequest(
    val category: AbuseReportCategory,
    val summary: String,
    val details: String = "",
    val abuserId: UUID? = null,
    val abuserName: String? = null,
    val objectId: UUID? = null,
    val objectName: String? = null,
    val position: Vec3? = null,
    val regionName: String? = null,
    val regionId: UUID? = null,
    val screenshotJ2kBytes: ByteArray? = null,
    val screenshotId: UUID? = null,
    val reportType: Int = AbuseReportConstants.COMPLAINT_REPORT,
    val checkFlags: Int = 0,
    val versionString: String? = null,
)

/** Transport path actually used to deliver an abuse report to the simulator. */
enum class AbuseReportTransport {
    CAPABILITY_WITH_SCREENSHOT,
    UDP_FALLBACK,
}

/** Confirmation returned by [app.linkpoint.core.ViewerSession.submitAbuseReport]. */
data class AbuseReportResult(
    val transport: AbuseReportTransport,
    val screenshotUploaded: Boolean,
    val screenshotId: UUID? = null,
    val message: String,
)

/** Pure-JVM serializer for `SendUserReportWithScreenshot` LLSD request payloads. */
object AbuseReportCodec {
    fun toLlsdMap(
        request: AbuseReportRequest,
        resolvedPosition: Vec3,
        resolvedRegionName: String,
        resolvedRegionId: UUID,
        resolvedScreenshotId: UUID,
        resolvedVersionString: String = ViewerIdentity.IDENTITY,
    ): Map<String, Any> = linkedMapOf(
        "report-type" to (request.reportType and 0xFF),
        "category" to (request.category.id and 0xFF),
        "position" to listOf(
            resolvedPosition.x.toDouble(),
            resolvedPosition.y.toDouble(),
            resolvedPosition.z.toDouble(),
        ),
        "check-flags" to (request.checkFlags and 0xFF),
        "screenshot-id" to resolvedScreenshotId,
        "object-id" to (request.objectId ?: Messages.NULL_UUID),
        "abuser-id" to (request.abuserId ?: Messages.NULL_UUID),
        "abuse-region-name" to resolvedRegionName,
        "abuse-region-id" to resolvedRegionId,
        "summary" to request.summary.trim(),
        "details" to request.details.trim(),
        "version-string" to resolvedVersionString,
    )
}
