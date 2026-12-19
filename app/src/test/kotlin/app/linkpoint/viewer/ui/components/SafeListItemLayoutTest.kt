package app.linkpoint.viewer.ui.components

import androidx.compose.ui.layout.AlignmentLine
import androidx.compose.ui.layout.LayoutIdParentData
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Regression tests for GitHub issue #46 (fatal `IllegalArgumentException` inside Material3
 * `ListItemMeasurePolicy` when `leadingContent` + `trailingContent` + horizontal padding exceed
 * available width, passing a negative width into `TextStringSimpleNode.minIntrinsicHeight`).
 */
class SafeListItemLayoutTest {

    private class RecordingPlaceable(
        width: Int,
        height: Int,
    ) : Placeable() {
        var placedAt: IntOffset? = null
            private set

        init {
            measuredSize = androidx.compose.ui.unit.IntSize(width, height)
        }

        override fun get(alignmentLine: AlignmentLine): Int = AlignmentLine.Unspecified

        override fun placeAt(
            position: IntOffset,
            zIndex: Float,
            layerBlock: (androidx.compose.ui.graphics.GraphicsLayerScope.() -> Unit)?,
        ) {
            placedAt = position
        }
    }

    private class FakeMeasurable(
        private val id: String,
        private val desiredWidth: Int,
        private val desiredHeight: Int,
    ) : Measurable {
        var receivedConstraints: Constraints? = null
            private set
        var lastPlaceable: RecordingPlaceable? = null
            private set

        override val parentData: Any = object : LayoutIdParentData {
            override val layoutId: Any = id
        }

        override fun measure(constraints: Constraints): Placeable {
            // Re-validate constraints through Compose's real Constraints constructor just like
            // ParagraphLayoutCache.intrinsicHeight -> Constraints(...) does at runtime.
            val validated = Constraints(
                minWidth = constraints.minWidth,
                maxWidth = constraints.maxWidth,
                minHeight = constraints.minHeight,
                maxHeight = constraints.maxHeight,
            )
            receivedConstraints = validated
            val w = desiredWidth.coerceIn(validated.minWidth, validated.maxWidth)
            val h = desiredHeight.coerceIn(validated.minHeight, validated.maxHeight)
            return RecordingPlaceable(w, h).also { lastPlaceable = it }
        }

        override fun minIntrinsicWidth(height: Int): Int = desiredWidth
        override fun maxIntrinsicWidth(height: Int): Int = desiredWidth
        override fun minIntrinsicHeight(width: Int): Int {
            // Mimic ParagraphLayoutCache.intrinsicHeight(width) which throws if width < 0.
            Constraints(minWidth = 0, maxWidth = width)
            return desiredHeight
        }

        override fun maxIntrinsicHeight(width: Int): Int {
            Constraints(minWidth = 0, maxWidth = width)
            return desiredHeight
        }
    }

    private class FakeMeasureScope(
        override val density: Float = 1f,
        override val fontScale: Float = 1f,
        override val layoutDirection: LayoutDirection = LayoutDirection.Ltr,
    ) : MeasureScope {
        override fun layout(
            width: Int,
            height: Int,
            alignmentLines: Map<AlignmentLine, Int>,
            rulers: (androidx.compose.ui.layout.RulerScope.() -> Unit)?,
            placementBlock: Placeable.PlacementScope.() -> Unit,
        ): MeasureResult = object : MeasureResult {
            override val width: Int = width
            override val height: Int = height
            override val alignmentLines: Map<AlignmentLine, Int> = alignmentLines
            override val rulers: (androidx.compose.ui.layout.RulerScope.() -> Unit)? = rulers
            override fun placeChildren() {
                val scope = object : Placeable.PlacementScope() {
                    override val parentWidth: Int = width
                    override val parentLayoutDirection: LayoutDirection = layoutDirection
                }
                scope.placementBlock()
            }
        }
    }

    private fun resolveAppFile(relativePath: String): File {
        val direct = File(relativePath)
        if (direct.exists()) return direct
        return File("app/$relativePath")
    }

    @Test
    fun measureDoesNotCrashWhenLeadingAndTrailingExceedPhoneWidth() {
        // Reproduces Issue #46: 360dp phone width with 12dp leading dot and 449dp trailing row
        // (6 IconButtons + TextButton) at 1x and 2.5x font scales.
        val policy = SafeListItemMeasurePolicy(
            horizontalPadding = 16.dp,
            verticalPadding = 10.dp,
            itemSpacing = 12.dp,
            minHeight = 56.dp,
        )

        for (fontScale in listOf(1.0f, 1.5f, 2.0f, 2.5f)) {
            val scope = FakeMeasureScope(density = 1f, fontScale = fontScale)
            val leading = FakeMeasurable(SAFE_LIST_SLOT_LEADING, desiredWidth = 12, desiredHeight = 12)
            val content = FakeMeasurable(SAFE_LIST_SLOT_CONTENT, desiredWidth = 220, desiredHeight = (40 * fontScale).toInt())
            val trailing = FakeMeasurable(SAFE_LIST_SLOT_TRAILING, desiredWidth = (368 * fontScale).toInt(), desiredHeight = 48)

            val result = with(policy) {
                scope.measure(
                    measurables = listOf(leading, content, trailing),
                    constraints = Constraints(minWidth = 360, maxWidth = 360),
                )
            }
            result.placeChildren()

            assertEquals(360, result.width)
            assertTrue("Height must be >= minHeight", result.height >= 56)
            val contentConstraints = content.receivedConstraints!!
            assertTrue("Content minWidth must be >= 0", contentConstraints.minWidth >= 0)
            assertTrue(
                "Content maxWidth must be >= minWidth (was ${contentConstraints.maxWidth})",
                contentConstraints.maxWidth >= contentConstraints.minWidth,
            )
            assertEquals("Content maxWidth should clamp to 0 when trailing fills row", 0, contentConstraints.maxWidth)
        }
    }

    @Test
    fun measureHandlesExtremeNarrowWidthsAndTightConstraintsWithoutCrashing() {
        val policy = SafeListItemMeasurePolicy()
        val narrowWidths = listOf(0, 8, 16, 32, 48, 120, 200, 240, 320, 411)

        for (density in listOf(1.0f, 2.625f, 3.0f)) {
            val scope = FakeMeasureScope(density = density, fontScale = 2.0f)
            for (maxW in narrowWidths) {
                val leading = FakeMeasurable(SAFE_LIST_SLOT_LEADING, desiredWidth = (24 * density).toInt(), desiredHeight = (24 * density).toInt())
                val content = FakeMeasurable(SAFE_LIST_SLOT_CONTENT, desiredWidth = (180 * density).toInt(), desiredHeight = (44 * density).toInt())
                val trailing = FakeMeasurable(SAFE_LIST_SLOT_TRAILING, desiredWidth = (200 * density).toInt(), desiredHeight = (48 * density).toInt())

                val result = with(policy) {
                    scope.measure(
                        measurables = listOf(leading, content, trailing),
                        constraints = Constraints(minWidth = 0, maxWidth = maxW),
                    )
                }
                result.placeChildren()

                assertEquals(maxW, result.width)
                assertTrue(result.height >= 0)
                for (m in listOf(leading, content, trailing)) {
                    val c = m.receivedConstraints!!
                    assertTrue(c.minWidth >= 0 && c.maxWidth >= c.minWidth)
                    assertTrue(c.minHeight >= 0 && c.maxHeight >= c.minHeight)
                    val pos = m.lastPlaceable!!.placedAt!!
                    assertTrue("Placed x must be >= 0 (was ${pos.x})", pos.x >= 0)
                    assertTrue("Placed y must be >= 0 (was ${pos.y})", pos.y >= 0)
                }
            }
        }
    }

    @Test
    fun measureHandlesUnboundedWidthAndTightHeight() {
        val policy = SafeListItemMeasurePolicy(
            horizontalPadding = 16.dp,
            verticalPadding = 10.dp,
            itemSpacing = 12.dp,
            minHeight = 56.dp,
        )
        val scope = FakeMeasureScope(density = 1f)

        val leading = FakeMeasurable(SAFE_LIST_SLOT_LEADING, desiredWidth = 24, desiredHeight = 24)
        val content = FakeMeasurable(SAFE_LIST_SLOT_CONTENT, desiredWidth = 140, desiredHeight = 36)
        val trailing = FakeMeasurable(SAFE_LIST_SLOT_TRAILING, desiredWidth = 80, desiredHeight = 48)

        val unbounded = with(policy) {
            scope.measure(
                measurables = listOf(leading, content, trailing),
                constraints = Constraints(minWidth = 0, maxWidth = Constraints.Infinity),
            )
        }
        unbounded.placeChildren()
        // 16 + 24 + 12 + 140 + 12 + 80 + 16 = 300
        assertEquals(300, unbounded.width)
        assertEquals(68, unbounded.height) // max(56, 48 + 20)

        val tightHeight = with(policy) {
            scope.measure(
                measurables = listOf(leading, content, trailing),
                constraints = Constraints(minWidth = 360, maxWidth = 360, minHeight = 40, maxHeight = 40),
            )
        }
        tightHeight.placeChildren()
        assertEquals(360, tightHeight.width)
        assertEquals(40, tightHeight.height)
    }

    @Test
    fun measureAllocatesExpectedContentBudgetAtNormalPhoneWidth() {
        val policy = SafeListItemMeasurePolicy(
            horizontalPadding = 16.dp,
            verticalPadding = 10.dp,
            itemSpacing = 12.dp,
            minHeight = 56.dp,
        )
        val scope = FakeMeasureScope(density = 1f)
        val leading = FakeMeasurable(SAFE_LIST_SLOT_LEADING, desiredWidth = 24, desiredHeight = 24)
        val content = FakeMeasurable(SAFE_LIST_SLOT_CONTENT, desiredWidth = 500, desiredHeight = 32)
        val trailing = FakeMeasurable(SAFE_LIST_SLOT_TRAILING, desiredWidth = 80, desiredHeight = 40)

        val result = with(policy) {
            scope.measure(
                measurables = listOf(leading, content, trailing),
                constraints = Constraints(minWidth = 400, maxWidth = 400),
            )
        }
        result.placeChildren()

        // available = 400 - 32 = 368; leadingOccupied = 24 + 12 = 36; trailingOccupied = 80 + 12 = 92
        // contentMaxWidth = 368 - 36 - 92 = 240
        assertEquals(240, content.receivedConstraints!!.maxWidth)
        assertEquals(16, leading.lastPlaceable!!.placedAt!!.x)
        assertEquals(52, content.lastPlaceable!!.placedAt!!.x)
        assertEquals(400 - 16 - 80, trailing.lastPlaceable!!.placedAt!!.x)
    }

    @Test
    fun vulnerableScreensUseSafeListItemAndPreserveTestTags() {
        val peopleSrc = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/PeopleScreens.kt").readText()
        assertFalse("PeopleScreens.kt must not use fragile Material3 ListItem(", Regex("""(?<![A-Za-z0-9_])ListItem\s*\(""").containsMatchIn(peopleSrc))
        assertTrue("PeopleScreens.kt must use SafeListItem", peopleSrc.contains("SafeListItem("))
        for (tag in listOf(
            "friend_row_",
            "friend_detail_sheet",
            "friend_offer_tp_",
            "friend_request_tp_",
            "friend_remove_",
            "friend_block_",
            "radar_row_",
            "radar_selected_action_bar",
            "radar_action_teleport",
            "radar_action_block",
        )) {
            assertTrue("PeopleScreens.kt must preserve testTag $tag", peopleSrc.contains(tag))
        }

        val chatSrc = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/ChatScreen.kt").readText()
        assertFalse("ChatScreen.kt must not use fragile Material3 ListItem(", Regex("""(?<![A-Za-z0-9_])ListItem\s*\(""").containsMatchIn(chatSrc))
        assertTrue("ChatScreen.kt must use SafeListItem", chatSrc.contains("SafeListItem("))
        assertTrue("ChatScreen.kt must preserve group_chat_item_ tag", chatSrc.contains("group_chat_item_"))

        val moreSrc = listOf(
            "MoreScreens.kt",
            "ContactsScreen.kt",
            "CalendarScreen.kt",
            "SettingsScreen.kt",
            "BlockedListScreen.kt",
            "ProfileScreen.kt",
        ).joinToString("\n") { resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/$it").readText() }
        assertFalse("MoreScreens.kt must not use fragile Material3 ListItem(", Regex("""(?<![A-Za-z0-9_])ListItem\s*\(""").containsMatchIn(moreSrc))
        assertTrue("MoreScreens.kt must use SafeListItem", moreSrc.contains("SafeListItem("))
        assertTrue("MoreScreens.kt must preserve contact_open_profile_ tag", moreSrc.contains("contact_open_profile_"))
        assertTrue("MoreScreens.kt must preserve blocked_unblock_ tag", moreSrc.contains("blocked_unblock_"))

        val infoSrc = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/InfoScreens.kt").readText()
        assertFalse("InfoScreens.kt must not use fragile Material3 ListItem(", Regex("""(?<![A-Za-z0-9_])ListItem\s*\(""").containsMatchIn(infoSrc))
        assertTrue("InfoScreens.kt must use SafeListItem", infoSrc.contains("SafeListItem("))

        val areaSearchSrc = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/AreaSearchPanel.kt").readText()
        for (tag in listOf("area_search_row_", "area_search_touch_", "area_search_stand_", "area_search_sit_", "area_search_inspect_")) {
            assertTrue("AreaSearchPanel.kt must preserve testTag $tag", areaSearchSrc.contains(tag))
        }
    }

    @Test
    fun noRawMaterial3ListItemAnywhereInUi() {
        // Issues #46/#55: Material3 ListItemMeasurePolicy can throw
        // IllegalArgumentException (maxWidth >= minWidth) whenever leading +
        // trailing + padding exceed the available width. Every row uses
        // SafeListItem instead; keep it that way.
        val uiDir = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui")
        val ktFiles = uiDir.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
        assertTrue("Expected Kotlin UI source files under $uiDir", ktFiles.isNotEmpty())
        val rawListItemRegex = Regex("""(?<![A-Za-z0-9_])ListItem\s*\(""")
        val violations = mutableListOf<String>()
        for (file in ktFiles) {
            val content = file.readText()
            for (match in rawListItemRegex.findAll(content)) {
                val lineNum = content.substring(0, match.range.first).count { it == '\n' } + 1
                violations += "${file.name}:$lineNum"
            }
            if (content.contains("import androidx.compose.material3.ListItem")) {
                violations += "${file.name}:import"
            }
        }
        assertTrue(
            "Raw Material3 ListItem found (use SafeListItem): $violations",
            violations.isEmpty(),
        )
    }
}
