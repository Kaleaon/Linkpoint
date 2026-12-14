package app.linkpoint.viewer.ui

import androidx.activity.BackEventCompat
import app.linkpoint.viewer.ui.components.PredictiveBackDefaults
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class PredictiveBackTest {

    private fun resolveAppFile(relativePath: String): File {
        val candidates = listOf(
            File(relativePath),
            File("app/$relativePath"),
        )
        return candidates.firstOrNull { it.exists() }
            ?: error("Could not locate $relativePath from ${File(".").absolutePath}")
    }

    @Test
    fun drawerTransformSlidesRightAndFadesScrimProgressively() {
        val start = PredictiveBackDefaults.computeDrawerTransform(
            progress = 0f,
            widthPx = 400f,
            baseScrimAlpha = 0.55f,
            reducedMotion = false,
        )
        assertEquals(0f, start.translationX, 0.001f)
        assertEquals(0.55f, start.scrimAlpha, 0.001f)

        val mid = PredictiveBackDefaults.computeDrawerTransform(
            progress = 0.5f,
            widthPx = 400f,
            baseScrimAlpha = 0.55f,
            reducedMotion = false,
        )
        assertEquals(90f, mid.translationX, 0.001f)
        assertTrue("Scrim alpha should decrease mid-gesture", mid.scrimAlpha < start.scrimAlpha)
        assertTrue("Scrim alpha should remain non-negative", mid.scrimAlpha >= 0f)

        val full = PredictiveBackDefaults.computeDrawerTransform(
            progress = 1f,
            widthPx = 400f,
            baseScrimAlpha = 0.55f,
            reducedMotion = false,
        )
        assertEquals(180f, full.translationX, 0.001f)
        assertTrue("Full swipe scrim should be lighter than mid-swipe", full.scrimAlpha < mid.scrimAlpha)
    }

    @Test
    fun sheetTransformTranslatesDownwardAndScalesGently() {
        val start = PredictiveBackDefaults.computeSheetTransform(
            progress = 0f,
            heightPx = 800f,
            reducedMotion = false,
        )
        assertEquals(0f, start.translationY, 0.001f)
        assertEquals(1f, start.scale, 0.001f)
        assertEquals(1f, start.alpha, 0.001f)

        val full = PredictiveBackDefaults.computeSheetTransform(
            progress = 1f,
            heightPx = 800f,
            reducedMotion = false,
        )
        assertTrue("Sheet should translate downward", full.translationY > 0f)
        assertEquals(0.94f, full.scale, 0.001f)
        assertEquals(0.88f, full.alpha, 0.001f)
    }

    @Test
    fun contentHostTransformHonorsSwipeEdgeDirection() {
        val leftEdge = PredictiveBackDefaults.computeContentHostTransform(
            progress = 0.5f,
            swipeEdge = BackEventCompat.EDGE_LEFT,
            widthPx = 1000f,
            reducedMotion = false,
        )
        val rightEdge = PredictiveBackDefaults.computeContentHostTransform(
            progress = 0.5f,
            swipeEdge = BackEventCompat.EDGE_RIGHT,
            widthPx = 1000f,
            reducedMotion = false,
        )
        assertTrue("Left-edge swipe should shift content right (+X)", leftEdge.translationX > 0f)
        assertTrue("Right-edge swipe should shift content left (-X)", rightEdge.translationX < 0f)
        assertEquals(-leftEdge.translationX, rightEdge.translationX, 0.001f)
        assertEquals(leftEdge.scale, rightEdge.scale, 0.001f)
    }

    @Test
    fun reducedMotionClampsAllPredictiveTransformsToIdentity() {
        val drawer = PredictiveBackDefaults.computeDrawerTransform(
            progress = 0.7f,
            widthPx = 400f,
            baseScrimAlpha = 0.55f,
            reducedMotion = true,
        )
        assertEquals(0f, drawer.translationX, 0.001f)
        assertEquals(0.55f, drawer.scrimAlpha, 0.001f)

        val sheet = PredictiveBackDefaults.computeSheetTransform(
            progress = 0.7f,
            heightPx = 800f,
            reducedMotion = true,
        )
        assertEquals(0f, sheet.translationY, 0.001f)
        assertEquals(1f, sheet.scale, 0.001f)
        assertEquals(1f, sheet.alpha, 0.001f)

        val content = PredictiveBackDefaults.computeContentHostTransform(
            progress = 0.7f,
            swipeEdge = BackEventCompat.EDGE_LEFT,
            widthPx = 1000f,
            reducedMotion = true,
        )
        assertEquals(0f, content.translationX, 0.001f)
        assertEquals(1f, content.scale, 0.001f)
        assertEquals(1f, content.alpha, 0.001f)

        assertEquals(
            0f,
            PredictiveBackDefaults.computeZenChromePreviewAlpha(progress = 0.7f, reducedMotion = true),
            0.001f,
        )
        assertEquals(
            0.7f,
            PredictiveBackDefaults.computeZenChromePreviewAlpha(progress = 0.7f, reducedMotion = false),
            0.001f,
        )
    }

    @Test
    fun manifestEnablesOnBackInvokedCallbackAndAllNineUiFilesMigrateOffDiscreteBackHandler() {
        val manifest = resolveAppFile("src/main/AndroidManifest.xml").readText()
        assertTrue(
            "AndroidManifest.xml must declare android:enableOnBackInvokedCallback=\"true\" on <application>",
            manifest.contains("android:enableOnBackInvokedCallback=\"true\""),
        )

        val migratedFiles = listOf(
            "src/main/kotlin/app/linkpoint/viewer/ui/PlacesDrawer.kt",
            "src/main/kotlin/app/linkpoint/viewer/ui/NotificationCenterUi.kt",
            "src/main/kotlin/app/linkpoint/viewer/ui/WorldScreen.kt",
            "src/main/kotlin/app/linkpoint/viewer/ui/Root.kt",
            "src/main/kotlin/app/linkpoint/viewer/ui/MoreScreens.kt",
            "src/main/kotlin/app/linkpoint/viewer/ui/InfoScreens.kt",
            "src/main/kotlin/app/linkpoint/viewer/ui/ChatScreen.kt",
            "src/main/kotlin/app/linkpoint/viewer/ui/MeshUploadDialog.kt",
            "src/main/kotlin/app/linkpoint/viewer/ui/LoginScreen.kt",
        )

        val discreteImport = Regex("""import\s+androidx\.activity\.compose\.BackHandler\b""")
        val discreteCall = Regex("""(?<!Predictive)BackHandler\s*\(""")

        for (path in migratedFiles) {
            val src = resolveAppFile(path).readText()
            assertFalse("$path must not import discrete BackHandler", discreteImport.containsMatchIn(src))
            assertFalse("$path must not call discrete BackHandler", discreteCall.containsMatchIn(src))
            assertTrue(
                "$path must use PredictiveBackHandler or a PredictiveBack* wrapper",
                src.contains("PredictiveBackHandler(") ||
                    src.contains("PredictiveBackDrawerContainer(") ||
                    src.contains("PredictiveBackSheetContainer(") ||
                    src.contains("PredictiveBackContentHost("),
            )
        }
    }
}
