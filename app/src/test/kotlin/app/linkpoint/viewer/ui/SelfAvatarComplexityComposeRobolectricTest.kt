package app.linkpoint.viewer.ui

import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.scene.AttachmentComplexity
import app.linkpoint.core.scene.AvatarComplexity
import app.linkpoint.core.scene.AvatarComplexityReport
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.SculptInfo
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.Vec3
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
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
class SelfAvatarComplexityComposeRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun avatarHealthSheetShowsUnavailableComplexityWhenNoSceneAvatarExists() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        app.host.updateSelfAvatarComplexity(null)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                AvatarHealthSheet(
                    host = app.host,
                    onResetSkeleton = {},
                    onClose = {},
                )
            }
        }

        val section = composeRule.onNodeWithTag("avatar_health_complexity_section")
        val _ = section.performScrollTo()
        val _ = section.assertExists()
        val _ = composeRule.onNodeWithTag("avatar_health_complexity_status")
            .assertTextContains("unavailable", substring = true, ignoreCase = true)
    }

    @Test
    fun avatarHealthSheetDisplaysSelfComplexityBreakdownAndDetachButtons() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val hairItemId = UUID.randomUUID()
        val coatItemId = UUID.randomUUID()
        val report = AvatarComplexityReport(
            avatarId = UUID.randomUUID(),
            localId = 1L,
            score = 148_250,
            attachmentCount = 2,
            triangleEstimate = 64_200,
            isJellyDoll = false,
            attachments = listOf(
                AttachmentComplexity(
                    localId = 101L,
                    attachItemId = hairItemId,
                    displayName = "Cyberpunk Rigged Hair",
                    attachmentPoint = 2,
                    score = 42_600,
                    triangleEstimate = 17_000,
                    isMesh = true,
                ),
                AttachmentComplexity(
                    localId = 102L,
                    attachItemId = coatItemId,
                    displayName = "Velvet Trench Coat",
                    attachmentPoint = 9,
                    score = 34_150,
                    triangleEstimate = 13_600,
                    isMesh = true,
                ),
            ),
        )
        app.host.setMaxAvatarComplexity(120_000)
        app.host.updateSelfAvatarComplexity(report)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                AvatarHealthSheet(
                    host = app.host,
                    onResetSkeleton = {},
                    onClose = {},
                )
            }
        }

        val section = composeRule.onNodeWithTag("avatar_health_complexity_section")
        val _ = section.performScrollTo()
        val _ = section.assertExists()
        val _ = composeRule.onNodeWithText("148,250", substring = true).assertExists()
        val _ = composeRule.onNodeWithText("64,200", substring = true).assertExists()
        val _ = composeRule.onNodeWithText("Cyberpunk Rigged Hair").assertExists()
        val _ = composeRule.onNodeWithText("Velvet Trench Coat").assertExists()
        val _ = composeRule.onNodeWithTag("avatar_health_complexity_detach_101")
            .assertHeightIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithTag("avatar_health_complexity_detach_102")
            .assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun outfitsScreenShowsSelfArcCardSortToggleAndPerAttachmentCosts() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val selfId = UUID.randomUUID()
        val hairItemId = UUID.randomUUID()
        val watchItemId = UUID.randomUUID()

        app.host.setMaxAvatarComplexity(120_000)
        app.host.session.scene.putForTest(
            SimObject(
                localId = 1L,
                fullId = selfId,
                pcode = PCode.AVATAR,
                position = Vec3(128f, 128f, 25f),
            ),
        )
        app.host.session.scene.putForTest(
            SimObject(
                localId = 10L,
                fullId = UUID.randomUUID(),
                parentId = 1L,
                attachmentPoint = 21,
                attachItemId = watchItemId,
                pcode = PCode.PRIM,
            ),
        )
        app.host.session.scene.putForTest(
            SimObject(
                localId = 11L,
                fullId = UUID.randomUUID(),
                parentId = 1L,
                attachmentPoint = 2,
                attachItemId = hairItemId,
                pcode = PCode.PRIM,
                sculpt = SculptInfo(UUID.randomUUID(), type = 5),
            ),
        )

        val report = AvatarComplexityReport(
            avatarId = selfId,
            localId = 1L,
            score = 148_250,
            attachmentCount = 2,
            triangleEstimate = 64_200,
            isJellyDoll = false,
            attachments = listOf(
                AttachmentComplexity(
                    localId = 11L,
                    attachItemId = hairItemId,
                    displayName = "Cyberpunk Rigged Hair",
                    attachmentPoint = 2,
                    score = 42_600,
                    triangleEstimate = 17_000,
                    isMesh = true,
                ),
                AttachmentComplexity(
                    localId = 10L,
                    attachItemId = watchItemId,
                    displayName = "Smart Watch",
                    attachmentPoint = 21,
                    score = 8_200,
                    triangleEstimate = 3_200,
                    isMesh = false,
                ),
            ),
        )
        app.host.updateSelfAvatarComplexity(report)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                OutfitsAppearanceScreen(host = app.host)
            }
        }

        val _ = composeRule.onNode(hasScrollToNodeAction())
            .performScrollToNode(hasTestTag("outfits_self_arc_card"))
        val _ = composeRule.onNodeWithTag("outfits_self_arc_card").assertExists()
        val _ = composeRule.onNodeWithText("148,250", substring = true).assertExists()
        val _ = composeRule.onNodeWithText("Above 120,000 limit", substring = true).assertExists()

        val sortChip = composeRule.onNodeWithTag("outfits_sort_by_arc_chip")
        val _ = sortChip.assertHeightIsAtLeast(48.dp)
        val _ = sortChip.performClick()
        composeRule.waitForIdle()
    }

    @Test
    fun resolveSelfAvatarComplexityReturnsNullWhenNoSceneAvatarAndNoRendererReport() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        app.host.updateSelfAvatarComplexity(null)
        assertNull(app.host.resolveSelfAvatarComplexity())

        val report = AvatarComplexityReport(
            avatarId = UUID.randomUUID(),
            localId = 9L,
            score = AvatarComplexity.BASE_SYSTEM_AVATAR_COST + 5_000,
            attachmentCount = 1,
            triangleEstimate = 4_200,
            isJellyDoll = false,
        )
        app.host.updateSelfAvatarComplexity(report)
        val resolved = app.host.resolveSelfAvatarComplexity()
        assertNotNull(resolved)
        assertEquals(report.score, resolved!!.score)
        assertTrue(resolved.triangleEstimate == 4_200)
    }
}
