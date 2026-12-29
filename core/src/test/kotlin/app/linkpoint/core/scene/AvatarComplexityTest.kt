package app.linkpoint.core.scene

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class AvatarComplexityTest {

    @Test
    fun evaluatePopulatesPerAttachmentBreakdownSortedDescendingAndSumsToTotalScore() {
        val avId = UUID.randomUUID()
        val avatar = SimObject(localId = 1L, fullId = avId, pcode = PCode.AVATAR)
        val hairFullId = UUID.randomUUID()
        val hairItemId = UUID.randomUUID()
        val coatFullId = UUID.randomUUID()
        val coatItemId = UUID.randomUUID()
        val watchFullId = UUID.randomUUID()
        val watchItemId = UUID.randomUUID()

        val watch = SimObject(
            localId = 10L,
            fullId = watchFullId,
            parentId = 1L,
            attachmentPoint = 21,
            attachItemId = watchItemId,
            pcode = PCode.PRIM,
        )
        val hair = SimObject(
            localId = 11L,
            fullId = hairFullId,
            parentId = 1L,
            attachmentPoint = 2,
            attachItemId = hairItemId,
            pcode = PCode.PRIM,
            sculpt = SculptInfo(UUID.randomUUID(), type = 5),
        )
        val coat = SimObject(
            localId = 12L,
            fullId = coatFullId,
            parentId = 1L,
            attachmentPoint = 9,
            attachItemId = coatItemId,
            pcode = PCode.PRIM,
            sculpt = SculptInfo(UUID.randomUUID(), type = 5),
            hasFlexible = true,
        )

        val trianglesByLocalId = mapOf(
            10L to 120,
            11L to 12_000,
            12L to 6_000,
        )
        val namesByLocalId = mapOf(
            10L to "Smart Watch",
            11L to "Rigged Hair",
            12L to "Velvet Coat",
        )

        val report = AvatarComplexity.evaluate(
            avatar = avatar,
            bodyAttachments = listOf(watch, hair, coat),
            triangleLookup = { trianglesByLocalId[it.localId] ?: AvatarComplexity.defaultTriangleEstimate(it) },
            maxComplexity = 25_000,
            isSelf = true,
            nameLookup = { namesByLocalId[it.localId] },
        )

        assertFalse("Self avatar must never JellyDoll", report.isJellyDoll)
        assertEquals(3, report.attachments.size)
        assertEquals(listOf(11L, 12L, 10L), report.attachments.map { it.localId })
        assertTrue(report.attachments[0].score > report.attachments[1].score)
        assertTrue(report.attachments[1].score > report.attachments[2].score)
        assertEquals(
            report.score,
            AvatarComplexity.BASE_SYSTEM_AVATAR_COST + report.attachments.sumOf { it.score },
        )

        val heaviest = report.attachments[0]
        assertEquals(hairFullId, heaviest.fullId)
        assertEquals(hairItemId, heaviest.attachItemId)
        assertEquals("Rigged Hair", heaviest.displayName)
        assertEquals(2, heaviest.attachmentPoint)
        assertEquals(12_000, heaviest.triangleEstimate)
        assertTrue(heaviest.isMesh)

        val lightest = report.attachments[2]
        assertEquals(watchFullId, lightest.fullId)
        assertEquals(watchItemId, lightest.attachItemId)
        assertEquals("Smart Watch", lightest.displayName)
        assertEquals(21, lightest.attachmentPoint)
        assertEquals(120, lightest.triangleEstimate)
        assertFalse(lightest.isMesh)
    }

    @Test
    fun evaluateAggregatesLinkedChildPrimsIntoRootAttachmentEntry() {
        val avatar = SimObject(localId = 1L, fullId = UUID.randomUUID(), pcode = PCode.AVATAR)
        val rootItemId = UUID.randomUUID()
        val rootPrim = SimObject(
            localId = 100L,
            fullId = UUID.randomUUID(),
            parentId = 1L,
            attachmentPoint = 1,
            attachItemId = rootItemId,
            pcode = PCode.PRIM,
        )
        val childMesh = SimObject(
            localId = 101L,
            fullId = UUID.randomUUID(),
            parentId = 100L,
            attachmentPoint = 0,
            pcode = PCode.PRIM,
            sculpt = SculptInfo(UUID.randomUUID(), type = 5),
        )
        val childPrim = SimObject(
            localId = 102L,
            fullId = UUID.randomUUID(),
            parentId = 100L,
            attachmentPoint = 0,
            pcode = PCode.PRIM,
        )

        val report = AvatarComplexity.evaluate(
            avatar = avatar,
            bodyAttachments = listOf(rootPrim, childMesh, childPrim),
            triangleLookup = { obj ->
                when (obj.localId) {
                    100L -> 100
                    101L -> 4_000
                    else -> 200
                }
            },
            nameLookup = { if (it.localId == 100L) "Wing Linkset" else "Child" },
        )

        assertEquals(1, report.attachments.size)
        val entry = report.attachments.single()
        assertEquals(100L, entry.localId)
        assertEquals(rootItemId, entry.attachItemId)
        assertEquals("Wing Linkset", entry.displayName)
        assertEquals(1, entry.attachmentPoint)
        assertEquals(4_300, entry.triangleEstimate)
        assertTrue("Linkset with a mesh child should be marked as mesh", entry.isMesh)
        assertEquals(
            report.score,
            AvatarComplexity.BASE_SYSTEM_AVATAR_COST + entry.score,
        )
    }

    @Test
    fun reportDefaultsAttachmentsToEmptyListForBackwardsCompatibility() {
        val report = AvatarComplexityReport(
            avatarId = UUID.randomUUID(),
            localId = 42L,
            score = AvatarComplexity.BASE_SYSTEM_AVATAR_COST,
            attachmentCount = 0,
            triangleEstimate = 2_400,
            isJellyDoll = false,
        )
        assertTrue(report.attachments.isEmpty())
    }

    @Test
    fun evaluateAppliesHysteresisForAutoBystandersInDeadband() {
        val avatar = SimObject(localId = 1L, fullId = UUID.randomUUID(), pcode = PCode.AVATAR)
        val meshAttachment = SimObject(
            localId = 10L,
            fullId = UUID.randomUUID(),
            parentId = 1L,
            attachmentPoint = 2,
            pcode = PCode.PRIM,
            sculpt = SculptInfo(UUID.randomUUID(), type = 5),
        )
        // Score = BASE_SYSTEM_AVATAR_COST (1,500) + (tris * 2.5f).toInt() + 150
        // With ceiling = 100,000, release margin = 85,000.
        // 37,000 tris -> 1,500 + 92,500 + 150 = 94,150 (inside [85,000, 100,000] deadband)
        // 40,000 tris -> 1,500 + 100,000 + 150 = 101,650 (> 100,000)
        // 33,000 tris -> 1,500 + 82,500 + 150 = 84,150 (< 85,000)
        val ceiling = 100_000

        val aboveCeiling = AvatarComplexity.evaluate(
            avatar = avatar,
            bodyAttachments = listOf(meshAttachment),
            triangleLookup = { 40_000 },
            maxComplexity = ceiling,
            wasJellyDolled = false,
        )
        assertTrue(aboveCeiling.score > ceiling)
        assertTrue("Score above ceiling must enter JellyDoll", aboveCeiling.isJellyDoll)

        val deadbandNotYetJelly = AvatarComplexity.evaluate(
            avatar = avatar,
            bodyAttachments = listOf(meshAttachment),
            triangleLookup = { 37_000 },
            maxComplexity = ceiling,
            wasJellyDolled = false,
        )
        assertTrue(deadbandNotYetJelly.score in 85_000..ceiling)
        assertFalse("Fresh bystander inside deadband below ceiling must stay full mesh", deadbandNotYetJelly.isJellyDoll)

        val deadbandWasJelly = AvatarComplexity.evaluate(
            avatar = avatar,
            bodyAttachments = listOf(meshAttachment),
            triangleLookup = { 37_000 },
            maxComplexity = ceiling,
            wasJellyDolled = true,
        )
        assertTrue("Previously JellyDolled bystander inside deadband must remain JellyDolled", deadbandWasJelly.isJellyDoll)

        val belowReleaseMargin = AvatarComplexity.evaluate(
            avatar = avatar,
            bodyAttachments = listOf(meshAttachment),
            triangleLookup = { 33_000 },
            maxComplexity = ceiling,
            wasJellyDolled = true,
        )
        assertTrue(belowReleaseMargin.score < 85_000)
        assertFalse("Bystander dropping below release margin must exit JellyDoll", belowReleaseMargin.isJellyDoll)
    }

    @Test
    fun evaluateHonorsImmediateExemptionsEvenWhenPreviouslyJellyDolled() {
        val avatar = SimObject(localId = 1L, fullId = UUID.randomUUID(), pcode = PCode.AVATAR)
        val meshAttachment = SimObject(
            localId = 10L,
            fullId = UUID.randomUUID(),
            parentId = 1L,
            attachmentPoint = 2,
            pcode = PCode.PRIM,
            sculpt = SculptInfo(UUID.randomUUID(), type = 5),
        )
        val ceiling = 100_000

        val selfReport = AvatarComplexity.evaluate(
            avatar = avatar,
            bodyAttachments = listOf(meshAttachment),
            triangleLookup = { 50_000 },
            maxComplexity = ceiling,
            isSelf = true,
            wasJellyDolled = true,
        )
        assertFalse("isSelf must never be JellyDolled", selfReport.isJellyDoll)

        val alwaysRenderReport = AvatarComplexity.evaluate(
            avatar = avatar,
            bodyAttachments = listOf(meshAttachment),
            triangleLookup = { 50_000 },
            maxComplexity = ceiling,
            override = AvatarRenderOverride.ALWAYS_RENDER,
            wasJellyDolled = true,
        )
        assertFalse("ALWAYS_RENDER must release JellyDoll immediately", alwaysRenderReport.isJellyDoll)

        val alwaysJellyReport = AvatarComplexity.evaluate(
            avatar = avatar,
            bodyAttachments = listOf(meshAttachment),
            triangleLookup = { 1_000 },
            maxComplexity = ceiling,
            override = AvatarRenderOverride.ALWAYS_JELLYDOLL,
            wasJellyDolled = false,
        )
        assertTrue("ALWAYS_JELLYDOLL must JellyDoll regardless of low score", alwaysJellyReport.isJellyDoll)

        val unlimitedReport = AvatarComplexity.evaluate(
            avatar = avatar,
            bodyAttachments = listOf(meshAttachment),
            triangleLookup = { 50_000 },
            maxComplexity = 0,
            wasJellyDolled = true,
        )
        assertFalse("Unlimited (0) ceiling must release JellyDoll immediately", unlimitedReport.isJellyDoll)
    }
}
