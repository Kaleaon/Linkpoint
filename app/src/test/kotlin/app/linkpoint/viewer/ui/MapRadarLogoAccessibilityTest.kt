package app.linkpoint.viewer.ui

import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsConfiguration
import androidx.compose.ui.semantics.SemanticsModifier
import androidx.compose.ui.semantics.SemanticsProperties
import app.linkpoint.core.model.NearbyAvatar
import app.linkpoint.core.scene.AltitudeRelation
import app.linkpoint.core.scene.MiniMapAvatarPip
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.scene.WaypointTarget
import app.linkpoint.viewer.theme.ColorContrast
import app.linkpoint.viewer.theme.LayoutPacks
import app.linkpoint.viewer.theme.Palettes
import app.linkpoint.viewer.theme.buildLinkpointColorScheme
import app.linkpoint.viewer.ui.crystal.CrystalLoaderDefaults
import app.linkpoint.viewer.ui.crystal.LinkpointCrystalDefaults
import app.linkpoint.viewer.ui.crystal.TeleportCrystalHeroDefaults
import app.linkpoint.viewer.ui.crystal.crystalImageSemantics
import app.linkpoint.viewer.ui.logo.LinkpointLogoColours
import app.linkpoint.viewer.ui.logo.LinkpointLogoSpec
import app.linkpoint.viewer.ui.logo.LinkpointLogoVariant
import app.linkpoint.viewer.ui.logo.linkpointLogoSemantics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.UUID

class MapRadarLogoAccessibilityTest {

    private fun resolveAppFile(relativePath: String): File {
        val direct = File(relativePath)
        if (direct.exists()) return direct
        return File("app/$relativePath")
    }

    @Test
    fun testMapGridSummarySemanticsAndFallbackFormatting() {
        assertEquals(
            "5 by 5 region map centered on current region Ahern",
            MapScreenAccessibility.formatMapGridDescription("Ahern", 997, 1002),
        )
        assertEquals(
            "5 by 5 region map centered on current region 1000, 1001",
            MapScreenAccessibility.formatMapGridDescription(null, 1000, 1001),
        )
        assertEquals(
            "5 by 5 region map centered on current region 1000, 1001",
            MapScreenAccessibility.formatMapGridDescription("   ", 1000, 1001),
        )

        val modifier = Modifier.mapGridSummarySemantics(
            "5 by 5 region map centered on current region Ahern",
        )
        val semanticsConfig = (modifier as SemanticsModifier).semanticsConfiguration
        assertFalse(
            "Map grid must not clear descendant tile semantics so individual tiles remain focusable",
            semanticsConfig.isClearingSemantics,
        )
        assertEquals(
            "5 by 5 region map centered on current region Ahern",
            semanticsConfig[SemanticsProperties.PaneTitle],
        )

        // Tile content descriptions cover online, current, unnamed, and offline water tiles
        assertEquals(
            "Ahern, grid 997, 1002, current region",
            MapScreenAccessibility.formatTileContentDescription("Ahern", 997, 1002, isCurrent = true, isOnline = true),
        )
        assertEquals(
            "Region at grid 998, 1002",
            MapScreenAccessibility.formatTileContentDescription(null, 998, 1002, isCurrent = false, isOnline = true),
        )
        assertEquals(
            "Offline water tile at 999, 1002",
            MapScreenAccessibility.formatTileContentDescription(null, 999, 1002, isCurrent = false, isOnline = false),
        )
    }

    @Test
    fun testMapScreenTileSemanticsCenterMarkerAndImeActionInSource() {
        val source = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/MapScreen.kt").readText()
        assertTrue(source.contains("contentDescription = null"))
        assertFalse(source.contains("contentDescription = \"Region \${t.x}, \${t.y}\""))
        assertTrue(source.contains("map_center_reticle"))
        assertTrue(source.contains("map_center_badge"))
        assertTrue(source.contains("ImeAction.Go"))
        val worldStrings = resolveAppFile("src/main/res/values/strings_world.xml").readText()
        assertTrue(source.contains("label = { Text(stringResource(R.string.world_map_teleport_to_region_or_slurl)) }"))
        assertTrue(worldStrings.contains("Teleport to region or SLurl"))
    }

    @Test
    fun testRadarCompassBearingsAllEightSectors() {
        assertEquals(app.linkpoint.viewer.R.string.social_radar_compass_north, RadarAccessibility.compassBearing(dx = 0.0, dy = 20.0))
        assertEquals(app.linkpoint.viewer.R.string.social_radar_compass_north_east, RadarAccessibility.compassBearing(dx = 15.0, dy = 15.0))
        assertEquals(app.linkpoint.viewer.R.string.social_radar_compass_east, RadarAccessibility.compassBearing(dx = 20.0, dy = 0.0))
        assertEquals(app.linkpoint.viewer.R.string.social_radar_compass_south_east, RadarAccessibility.compassBearing(dx = 15.0, dy = -15.0))
        assertEquals(app.linkpoint.viewer.R.string.social_radar_compass_south, RadarAccessibility.compassBearing(dx = 0.0, dy = -20.0))
        assertEquals(app.linkpoint.viewer.R.string.social_radar_compass_south_west, RadarAccessibility.compassBearing(dx = -15.0, dy = -15.0))
        assertEquals(app.linkpoint.viewer.R.string.social_radar_compass_west, RadarAccessibility.compassBearing(dx = -20.0, dy = 0.0))
        assertEquals(app.linkpoint.viewer.R.string.social_radar_compass_north_west, RadarAccessibility.compassBearing(dx = -15.0, dy = 15.0))

        // Verify sector boundary transitions around North (337.5°..22.5°)
        assertEquals(app.linkpoint.viewer.R.string.social_radar_compass_north, RadarAccessibility.compassBearing(dx = 3.5, dy = 10.0)) // ~19.3°
        assertEquals(app.linkpoint.viewer.R.string.social_radar_compass_north_east, RadarAccessibility.compassBearing(dx = 5.0, dy = 10.0)) // ~26.6°
        assertEquals(app.linkpoint.viewer.R.string.social_radar_compass_north, RadarAccessibility.compassBearing(dx = -3.5, dy = 10.0)) // ~340.7°
        assertEquals(app.linkpoint.viewer.R.string.social_radar_compass_north_west, RadarAccessibility.compassBearing(dx = -5.0, dy = 10.0)) // ~333.4°
    }

    @Test
    fun testRadarSaturatingRoundedMetersAndUnknownBearings() {
        // In-range values round exactly as roundToInt does.
        assertEquals(14, RadarAccessibility.saturatingRoundedMeters(14.4))
        assertEquals(15, RadarAccessibility.saturatingRoundedMeters(14.5))
        assertEquals(-14, RadarAccessibility.saturatingRoundedMeters(-14.4))
        assertEquals(0, RadarAccessibility.saturatingRoundedMeters(0.0))
        // Wire-corrupt magnitudes saturate instead of throwing.
        assertEquals(Int.MAX_VALUE, RadarAccessibility.saturatingRoundedMeters(1e30))
        assertEquals(
            Int.MAX_VALUE,
            RadarAccessibility.saturatingRoundedMeters(Double.POSITIVE_INFINITY),
        )
        assertEquals(
            Int.MIN_VALUE,
            RadarAccessibility.saturatingRoundedMeters(Double.NEGATIVE_INFINITY),
        )
        assertEquals(Int.MAX_VALUE, RadarAccessibility.saturatingRoundedMeters(Float.POSITIVE_INFINITY))
        // NaN is unknown, never a fabricated distance or direction.
        assertNull(RadarAccessibility.saturatingRoundedMeters(Double.NaN))
        assertNull(RadarAccessibility.saturatingRoundedMeters(Float.NaN))
        // Unknown wire distances are never in chat range and never
        // render as a negative measurement; genuine 0 stays 0/in-range.
        assertTrue(RadarAccessibility.isInChatRange(0f))
        assertTrue(RadarAccessibility.isInChatRange(20f))
        assertFalse(RadarAccessibility.isInChatRange(20.1f))
        assertFalse(RadarAccessibility.isInChatRange(-5f))
        assertFalse(RadarAccessibility.isInChatRange(Float.NaN))
        assertFalse(RadarAccessibility.isInChatRange(Float.POSITIVE_INFINITY))
        assertEquals(0, RadarAccessibility.displayRoundedMeters(0f))
        assertEquals(14, RadarAccessibility.displayRoundedMeters(14.4f))
        assertNull(RadarAccessibility.displayRoundedMeters(-5f))
        assertNull(RadarAccessibility.displayRoundedMeters(Float.NaN))
        assertNull(RadarAccessibility.displayRoundedMeters(Float.POSITIVE_INFINITY))
        // Same position: bearing undefined, never fabricated North.
        assertNull(RadarAccessibility.compassBearing(dx = 0.0, dy = 0.0))
        assertNull(RadarAccessibility.compassBearing(dx = Double.NaN, dy = 10.0))
        assertNull(RadarAccessibility.compassBearing(dx = 10.0, dy = Double.POSITIVE_INFINITY))

        // A huge explicit distance saturates in the summary; an unknown
        // one falls back to the computed distance instead of crashing.
        val selfPos = floatArrayOf(128f, 128f, 25f)
        val huge = listOf(
            NearbyAvatar(UUID(0L, 6L), "Far Resident", x = 200, y = 128, z = 25, distance = 1e30),
        )
        assertEquals(
            UiText.StringResource(
                app.linkpoint.viewer.R.string.social_radar_summary_nearest_bearing,
                UiText.PluralResource(app.linkpoint.viewer.R.plurals.social_radar_avatars_nearby, 1, 1),
                UiText.PluralResource(app.linkpoint.viewer.R.plurals.social_radar_meters, Int.MAX_VALUE, Int.MAX_VALUE),
                UiText.StringResource(app.linkpoint.viewer.R.string.social_radar_compass_east),
            ),
            RadarAccessibility.summarizeRadar(huge, selfPos),
        )
        val unknown = listOf(
            NearbyAvatar(UUID(0L, 7L), "Near Resident", x = 138, y = 128, z = 25, distance = Double.NaN),
        )
        assertEquals(
            UiText.StringResource(
                app.linkpoint.viewer.R.string.social_radar_summary_nearest_bearing,
                UiText.PluralResource(app.linkpoint.viewer.R.plurals.social_radar_avatars_nearby, 1, 1),
                UiText.PluralResource(app.linkpoint.viewer.R.plurals.social_radar_meters, 10, 10),
                UiText.StringResource(app.linkpoint.viewer.R.string.social_radar_compass_east),
            ),
            RadarAccessibility.summarizeRadar(unknown, selfPos),
        )
        assertEquals(
            "Near Resident",
            RadarAccessibility.findNearestAvatar(unknown, selfPos)?.name,
        )
        // No usable distance at all: no nearest, count alone.
        assertNull(RadarAccessibility.findNearestAvatar(unknown, selfPosition = null))
        assertEquals(
            UiText.StringResource(
                app.linkpoint.viewer.R.string.social_radar_summary_base,
                UiText.PluralResource(app.linkpoint.viewer.R.plurals.social_radar_avatars_nearby, 1, 1),
            ),
            RadarAccessibility.summarizeRadar(unknown, selfPosition = null),
        )
    }

    @Test
    fun testRadarSpatialSummaryFormattingAndEdgeCases() {
        val selfPos = floatArrayOf(128f, 128f, 25f)

        // Empty nearby list
        assertEquals(
            UiText.StringResource(app.linkpoint.viewer.R.string.social_radar_empty_avatars),
            RadarAccessibility.summarizeRadar(emptyList(), selfPos),
        )

        // Multiple avatars: picks nearest and reports rounded distance + compass bearing
        val avatars = listOf(
            NearbyAvatar(UUID(0L, 1L), "Far Resident", x = 200, y = 128, z = 25, distance = 72.0),
            NearbyAvatar(UUID(0L, 2L), "Nearest Resident", x = 136, y = 136, z = 25, distance = 12.1),
            NearbyAvatar(UUID(0L, 3L), "Mid Resident", x = 100, y = 100, z = 25, distance = 39.6),
        )
        assertEquals(
            UiText.StringResource(
                app.linkpoint.viewer.R.string.social_radar_summary_nearest_bearing,
                UiText.PluralResource(app.linkpoint.viewer.R.plurals.social_radar_avatars_nearby, 3, 3),
                UiText.PluralResource(app.linkpoint.viewer.R.plurals.social_radar_meters, 12, 12),
                UiText.StringResource(app.linkpoint.viewer.R.string.social_radar_compass_north_east),
            ),
            RadarAccessibility.summarizeRadar(avatars, selfPos),
        )

        // Singular avatar + singular 1 meter unit + fallback distance computation when distance is null
        val singleAvatar = listOf(
            NearbyAvatar(UUID(0L, 4L), "Solo Resident", x = 128, y = 127, z = 25, distance = null),
        )
        assertEquals(
            UiText.StringResource(
                app.linkpoint.viewer.R.string.social_radar_summary_nearest_bearing,
                UiText.PluralResource(app.linkpoint.viewer.R.plurals.social_radar_avatars_nearby, 1, 1),
                UiText.PluralResource(app.linkpoint.viewer.R.plurals.social_radar_meters, 1, 1),
                UiText.StringResource(app.linkpoint.viewer.R.string.social_radar_compass_south),
            ),
            RadarAccessibility.summarizeRadar(singleAvatar, selfPos),
        )

        // Same horizontal coordinates (dx = 0, dy = 0)
        val overheadAvatar = listOf(
            NearbyAvatar(UUID(0L, 5L), "Skyplatform Resident", x = 128, y = 128, z = 45, distance = 20.0),
        )
        assertEquals(
            UiText.StringResource(
                app.linkpoint.viewer.R.string.social_radar_summary_nearest_here,
                UiText.PluralResource(app.linkpoint.viewer.R.plurals.social_radar_avatars_nearby, 1, 1),
                UiText.PluralResource(app.linkpoint.viewer.R.plurals.social_radar_meters, 20, 20),
            ),
            RadarAccessibility.summarizeRadar(overheadAvatar, selfPos),
        )

        // Unknown self position: never invents a compass bearing (FAKE_DATA_POLICY)
        assertEquals(
            UiText.StringResource(
                app.linkpoint.viewer.R.string.social_radar_summary_nearest,
                UiText.PluralResource(app.linkpoint.viewer.R.plurals.social_radar_avatars_nearby, 3, 3),
                UiText.PluralResource(app.linkpoint.viewer.R.plurals.social_radar_meters, 12, 12),
            ),
            RadarAccessibility.summarizeRadar(avatars, selfPosition = null),
        )
        assertEquals(
            UiText.StringResource(
                app.linkpoint.viewer.R.string.social_radar_summary_base,
                UiText.PluralResource(app.linkpoint.viewer.R.plurals.social_radar_avatars_nearby, 1, 1),
            ),
            RadarAccessibility.summarizeRadar(singleAvatar, selfPosition = null),
        )

        // Verify interactive radar_canvas semantics: customActions with nearest avatar & center action
        val summaryText = "Region radar: 3 avatars nearby, nearest 12 meters North-East"
        val nearest = RadarAccessibility.findNearestAvatar(avatars, selfPos)
        assertEquals("Nearest Resident", nearest?.name)

        var selectedFromAction: UUID? = null
        var centerActivated = 0
        val interactiveConfig = SemanticsConfiguration().apply(
            RadarAccessibility.buildRadarCanvasSemantics(
                summary = summaryText,
                nearestAvatar = nearest,
                tapToTeleportMode = true,
                onSelectNearest = { selectedFromAction = it.id },
                onActivateCenter = { centerActivated++ },
            ),
        )
        assertEquals(listOf(summaryText), interactiveConfig[SemanticsProperties.ContentDescription])
        assertEquals("Tap mode: Teleport", interactiveConfig[SemanticsProperties.StateDescription])
        val radarActions = interactiveConfig[SemanticsActions.CustomActions]
        assertEquals(listOf("Select Nearest Resident", "Teleport to region center"), radarActions.map { it.label })
        val _ = radarActions[0].action()
        val _ = radarActions[1].action()
        assertEquals(nearest?.id, selectedFromAction)
        assertEquals(1, centerActivated)

        // When nearby is empty, omit nearest-avatar action and keep center walk/teleport action
        val emptyRadarConfig = SemanticsConfiguration().apply(
            RadarAccessibility.buildRadarCanvasSemantics(
                summary = RadarAccessibility.EMPTY_SUMMARY,
                nearestAvatar = null,
                tapToTeleportMode = false,
                onSelectNearest = { selectedFromAction = it.id },
                onActivateCenter = { centerActivated++ },
            ),
        )
        assertEquals("Tap mode: Walk To", emptyRadarConfig[SemanticsProperties.StateDescription])
        assertEquals(
            listOf("Walk to region center"),
            emptyRadarConfig[SemanticsActions.CustomActions].map { it.label },
        )

        // Keyboard activation on radar_canvas
        var keyActivated = 0
        assertTrue(RadarAccessibility.handleRadarKeyEvent(Key.Enter, KeyEventType.KeyDown) { keyActivated++ })
        assertTrue(RadarAccessibility.handleRadarKeyEvent(Key.Spacebar, KeyEventType.KeyDown) { keyActivated++ })
        assertFalse(RadarAccessibility.handleRadarKeyEvent(Key.Enter, KeyEventType.KeyUp) { keyActivated++ })
        assertFalse(RadarAccessibility.handleRadarKeyEvent(Key.Escape, KeyEventType.KeyDown) { keyActivated++ })
        assertEquals(2, keyActivated)

        // Verify clickable resident & radar object rows carry Role.Button and selected state in PeopleScreens.kt
        val peopleSource = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/PeopleScreens.kt").readText()
        assertEquals(
            "FriendsScreen, RadarScreen avatar, and RadarScreen object clickable rows should specify role = Role.Button",
            3,
            Regex("""role\s*=\s*Role\.Button""").findAll(peopleSource).count(),
        )
        assertTrue(
            "RadarScreen resident rows should expose selected semantics",
            peopleSource.contains(".semantics { selected = isSelected }"),
        )
    }

    @Test
    fun testMinimapAccessibilitySemanticsCustomActionsRlvaAndKeyboard() {
        val selfPos = Vec3(120f, 140f, 25f)
        val pips = listOf(
            MiniMapAvatarPip(UUID(0L, 1L), "Far Avatar", x = 220f, y = 200f, z = 25f, altitude = AltitudeRelation.LEVEL),
            MiniMapAvatarPip(UUID(0L, 2L), "Close Avatar", x = 125f, y = 142f, z = 30f, altitude = AltitudeRelation.ABOVE),
        )
        val nearest = MinimapAccessibility.findNearestPip(pips, selfPos)
        assertEquals("Close Avatar", nearest?.name)

        // Coordinates shown when rlvaCanShowLocation = true, hidden when false
        val descVisible = MinimapAccessibility.formatContentDescription(
            selfPos = selfPos,
            rlvaCanShowLocation = true,
            pipCount = pips.size,
            zoomLabel = "128m",
        )
        assertEquals(
            UiText.StringResource(
                app.linkpoint.viewer.R.string.world_minimap_cd_with_location,
                120,
                140,
                "128m",
                UiText.PluralResource(app.linkpoint.viewer.R.plurals.world_minimap_nearby_avatars, 2, 2),
            ),
            descVisible,
        )

        val descRestricted = MinimapAccessibility.formatContentDescription(
            selfPos = selfPos,
            rlvaCanShowLocation = false,
            pipCount = pips.size,
            zoomLabel = "128m",
        )
        assertEquals(
            UiText.StringResource(
                app.linkpoint.viewer.R.string.world_minimap_cd_restricted,
                "128m",
                UiText.PluralResource(app.linkpoint.viewer.R.plurals.world_minimap_nearby_avatars, 2, 2),
            ),
            descRestricted,
        )
        assertFalse((descRestricted as UiText.StringResource).args.contains(120))
        assertFalse(descRestricted.args.contains(140))

        val waypoint = WaypointTarget(x = 200f, y = 180f, label = null)
        assertEquals(
            "Camera-up, waypoint 200, 180",
            MinimapAccessibility.formatStateDescription(rotateWithCamera = true, activeWaypoint = waypoint, rlvaCanShowLocation = true),
        )
        assertEquals(
            "North-up, waypoint active",
            MinimapAccessibility.formatStateDescription(rotateWithCamera = false, activeWaypoint = waypoint, rlvaCanShowLocation = false),
        )

        // Custom actions include nearest avatar when pips is non-empty
        var walkedTo: Pair<Float, Float>? = null
        var teleportedTo: Pair<Float, Float>? = null
        val withPipsConfig = SemanticsConfiguration().apply(
            MinimapAccessibility.buildMinimapCanvasSemantics(
                description = "Mini-Map at 120, 140, zoom 128m, 2 nearby avatars",
                state = "Camera-up",
                nearestPip = nearest,
                onWalkToCenter = { walkedTo = 128f to 128f },
                onTeleportToCenter = { teleportedTo = 128f to 128f },
                onWalkToNearest = { pip -> walkedTo = pip.x to pip.y },
                onTeleportToNearest = { pip -> teleportedTo = pip.x to pip.y },
            ),
        )
        val withPipsActions = withPipsConfig[SemanticsActions.CustomActions]
        assertEquals(
            listOf(
                "Walk to region center",
                "Teleport to region center",
                "Walk to Close Avatar",
                "Teleport to Close Avatar",
            ),
            withPipsActions.map { it.label },
        )
        val _ = withPipsActions[2].action()
        assertEquals(125f to 142f, walkedTo)
        val _ = withPipsActions[3].action()
        assertEquals(125f to 142f, teleportedTo)

        // Empty pips omits nearest-avatar actions
        val emptyPipsConfig = SemanticsConfiguration().apply(
            MinimapAccessibility.buildMinimapCanvasSemantics(
                description = "Mini-Map, zoom 128m, 2 nearby avatars",
                state = "North-up",
                nearestPip = null,
                onWalkToCenter = { walkedTo = 128f to 128f },
                onTeleportToCenter = { teleportedTo = 128f to 128f },
                onWalkToNearest = { pip -> walkedTo = pip.x to pip.y },
                onTeleportToNearest = { pip -> teleportedTo = pip.x to pip.y },
            ),
        )
        assertEquals(
            listOf("Walk to region center", "Teleport to region center"),
            emptyPipsConfig[SemanticsActions.CustomActions].map { it.label },
        )

        // Keyboard walk vs Shift+teleport
        var walkCount = 0
        var tpCount = 0
        assertTrue(
            MinimapAccessibility.handleMinimapKeyEvent(
                key = Key.Enter,
                type = KeyEventType.KeyDown,
                isShiftPressed = false,
                onWalk = { walkCount++ },
                onTeleport = { tpCount++ },
            ),
        )
        assertTrue(
            MinimapAccessibility.handleMinimapKeyEvent(
                key = Key.Spacebar,
                type = KeyEventType.KeyDown,
                isShiftPressed = true,
                onWalk = { walkCount++ },
                onTeleport = { tpCount++ },
            ),
        )
        assertFalse(
            MinimapAccessibility.handleMinimapKeyEvent(
                key = Key.Enter,
                type = KeyEventType.KeyUp,
                isShiftPressed = false,
                onWalk = { walkCount++ },
                onTeleport = { tpCount++ },
            ),
        )
        assertEquals(1, walkCount)
        assertEquals(1, tpCount)
    }

    @Test
    fun testMinimapAccessibilityAnnouncesSocialCountsAndMasksNamesUnderRlva() {
        val selfPos = Vec3(120f, 140f, 25f)
        val friendPip = MiniMapAvatarPip(
            id = UUID(0L, 10L),
            name = "Maya Chen",
            x = 126f,
            y = 144f,
            z = 25f,
            altitude = AltitudeRelation.LEVEL,
            relationship = app.linkpoint.core.scene.MiniMapRelationshipKind.FRIEND,
        )

        val descWithCounts = MinimapAccessibility.formatContentDescription(
            selfPos = selfPos,
            rlvaCanShowLocation = true,
            pipCount = 3,
            zoomLabel = "128m",
            friendCount = 1,
            blockedCount = 1,
        )
        assertEquals(
            UiText.StringResource(
                app.linkpoint.viewer.R.string.world_minimap_cd_with_location_roles,
                120,
                140,
                "128m",
                UiText.PluralResource(app.linkpoint.viewer.R.plurals.world_minimap_nearby_avatars, 3, 3),
                UiText.StringResource(
                    app.linkpoint.viewer.R.string.social_radar_list_join,
                    UiText.PluralResource(app.linkpoint.viewer.R.plurals.world_minimap_friend_count, 1, 1),
                    UiText.PluralResource(app.linkpoint.viewer.R.plurals.world_minimap_blocked_count, 1, 1),
                ),
            ),
            descWithCounts,
        )

        assertEquals("Maya Chen", MinimapAccessibility.displayNameForPip(friendPip, rlvaCanShowNames = true))
        assertEquals("A resident", MinimapAccessibility.displayNameForPip(friendPip, rlvaCanShowNames = false))

        var inspectedId: UUID? = null
        val maskedConfig = SemanticsConfiguration().apply(
            MinimapAccessibility.buildMinimapCanvasSemantics(
                description = "Mini-Map at 120, 140, zoom 128m, 3 nearby avatars, 1 friend, 1 blocked",
                state = "Camera-up",
                nearestPip = friendPip,
                onWalkToCenter = {},
                onTeleportToCenter = {},
                onWalkToNearest = {},
                onTeleportToNearest = {},
                rlvaCanShowNames = false,
                onSelectNearest = { pip -> inspectedId = pip.id },
            ),
        )
        val actions = maskedConfig[SemanticsActions.CustomActions]
        assertEquals(
            listOf(
                "Walk to region center",
                "Teleport to region center",
                "Inspect A resident",
                "Walk to A resident",
                "Teleport to A resident",
            ),
            actions.map { it.label },
        )
        val _ = actions[2].action()
        assertEquals(friendPip.id, inspectedId)
    }

    @Test
    fun testMinimapAccessibilityArrowKeyAndTalkBackPanActions() {
        // Without pan callbacks, arrow keys return false to preserve default focus traversal.
        assertFalse(
            MinimapAccessibility.handleMinimapKeyEvent(
                key = Key.DirectionUp,
                type = KeyEventType.KeyDown,
                isShiftPressed = false,
                onWalk = {},
                onTeleport = {},
            ),
        )

        val panEvents = mutableListOf<String>()
        assertTrue(
            MinimapAccessibility.handleMinimapKeyEvent(
                key = Key.DirectionUp,
                type = KeyEventType.KeyDown,
                isShiftPressed = false,
                onWalk = {},
                onTeleport = {},
                onPanNorth = { panEvents.add("N") },
                onPanSouth = { panEvents.add("S") },
                onPanEast = { panEvents.add("E") },
                onPanWest = { panEvents.add("W") },
            ),
        )
        assertTrue(
            MinimapAccessibility.handleMinimapKeyEvent(
                key = Key.DirectionDown,
                type = KeyEventType.KeyDown,
                isShiftPressed = false,
                onWalk = {},
                onTeleport = {},
                onPanNorth = { panEvents.add("N") },
                onPanSouth = { panEvents.add("S") },
                onPanEast = { panEvents.add("E") },
                onPanWest = { panEvents.add("W") },
            ),
        )
        assertTrue(
            MinimapAccessibility.handleMinimapKeyEvent(
                key = Key.DirectionRight,
                type = KeyEventType.KeyDown,
                isShiftPressed = false,
                onWalk = {},
                onTeleport = {},
                onPanNorth = { panEvents.add("N") },
                onPanSouth = { panEvents.add("S") },
                onPanEast = { panEvents.add("E") },
                onPanWest = { panEvents.add("W") },
            ),
        )
        assertTrue(
            MinimapAccessibility.handleMinimapKeyEvent(
                key = Key.DirectionLeft,
                type = KeyEventType.KeyDown,
                isShiftPressed = false,
                onWalk = {},
                onTeleport = {},
                onPanNorth = { panEvents.add("N") },
                onPanSouth = { panEvents.add("S") },
                onPanEast = { panEvents.add("E") },
                onPanWest = { panEvents.add("W") },
            ),
        )
        // KeyUp must not trigger pan callbacks.
        assertFalse(
            MinimapAccessibility.handleMinimapKeyEvent(
                key = Key.DirectionUp,
                type = KeyEventType.KeyUp,
                isShiftPressed = false,
                onWalk = {},
                onTeleport = {},
                onPanNorth = { panEvents.add("N_UP") },
            ),
        )
        assertEquals(listOf("N", "S", "E", "W"), panEvents)

        // TalkBack custom actions include localized Pan north/south/east/west when wired.
        val semanticPanEvents = mutableListOf<String>()
        val config = SemanticsConfiguration().apply(
            MinimapAccessibility.buildMinimapCanvasSemantics(
                description = "Mini-Map",
                state = "North-up",
                nearestPip = null,
                onWalkToCenter = {},
                onTeleportToCenter = {},
                panNorthLabel = "Pan north",
                panSouthLabel = "Pan south",
                panEastLabel = "Pan east",
                panWestLabel = "Pan west",
                onPanNorth = { semanticPanEvents.add("N") },
                onPanSouth = { semanticPanEvents.add("S") },
                onPanEast = { semanticPanEvents.add("E") },
                onPanWest = { semanticPanEvents.add("W") },
            ),
        )
        val actions = config[SemanticsActions.CustomActions]
        assertEquals(
            listOf(
                "Walk to region center",
                "Teleport to region center",
                "Pan north",
                "Pan south",
                "Pan east",
                "Pan west",
            ),
            actions.map { it.label },
        )
        for (idx in 2..5) {
            val _ = actions[idx].action()
        }
        assertEquals(listOf("N", "S", "E", "W"), semanticPanEvents)
    }

    @Test
    fun testLinkpointLogo200PercentFontScalingWithoutDivision() {
        val (titleSp, subtitleSp) = LinkpointLogoSpec.lockupFontSizesSp(containerWidthDp = 240f)
        assertTrue("Title sp must be readable (>= 14sp)", titleSp >= 14f)
        assertTrue("Subtitle sp must be readable (>= 11sp)", subtitleSp >= 11f)

        val density = 2.75f
        val titlePx100 = LinkpointLogoSpec.scaledTextPx(titleSp, density = density, fontScale = 1.0f)
        val titlePx200 = LinkpointLogoSpec.scaledTextPx(titleSp, density = density, fontScale = 2.0f)
        assertEquals(titlePx100 * 2f, titlePx200, 0.001f)

        val subtitlePx100 = LinkpointLogoSpec.scaledTextPx(subtitleSp, density = density, fontScale = 1.0f)
        val subtitlePx200 = LinkpointLogoSpec.scaledTextPx(subtitleSp, density = density, fontScale = 2.0f)
        assertEquals(subtitlePx100 * 2f, subtitlePx200, 0.001f)

        // Confirm LinkpointLogo.kt no longer divides by fontScale and uses composable Text nodes
        val logoSource = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/logo/LinkpointLogo.kt").readText()
        assertFalse(
            "LinkpointLogo must not cancel system font scaling by dividing by fontScale",
            logoSource.contains("/ (density * fontScale)") || logoSource.contains("/ fontScale"),
        )
        assertFalse(
            "Canvas drawLogoLockup must be replaced by composable Text nodes",
            logoSource.contains("fun DrawScope.drawLogoLockup"),
        )
        assertTrue("LinkpointLogo Full variant must render composable Text nodes", logoSource.contains("Text("))
    }

    @Test
    fun testLinkpointLogoLockupContrastAcrossAll144ThemeCombinations() {
        for (palette in Palettes.ALL) {
            for (layout in LayoutPacks.ALL) {
                val s = buildLinkpointColorScheme(palette, layout)
                val colours = LinkpointLogoColours(
                    pri = s.primary,
                    priC = s.primaryContainer,
                    sec = s.secondary,
                    sec2 = s.tertiary,
                    outv = s.outline,
                    surf = s.surface,
                    ink = s.onSurface,
                    ink2 = s.onSurfaceVariant,
                    bg = s.background,
                )
                val (titleColor, subtitleColor) = LinkpointLogoSpec.resolveLockupTextColours(colours)
                val tag = "${palette.key} × ${layout.key}"
                assertTrue(
                    "$tag lockup title contrast vs bg < 4.5",
                    ColorContrast.contrastRatio(titleColor, colours.bg) >= 4.45,
                )
                assertTrue(
                    "$tag lockup title contrast vs surf < 4.5",
                    ColorContrast.contrastRatio(titleColor, colours.surf) >= 4.45,
                )
                assertTrue(
                    "$tag lockup subtitle contrast vs bg < 4.5",
                    ColorContrast.contrastRatio(subtitleColor, colours.bg) >= 4.45,
                )
                assertTrue(
                    "$tag lockup subtitle contrast vs surf < 4.5",
                    ColorContrast.contrastRatio(subtitleColor, colours.surf) >= 4.45,
                )
            }
        }
    }

    @Test
    fun testLogoAndCrystalSemanticsAndReducedMotionHelpers() {
        // Mark default semantics -> Role.Image + "Linkpoint logo"
        val markMod = Modifier.linkpointLogoSemantics(
            LinkpointLogoVariant.Mark,
            LinkpointLogoSpec.DEFAULT_CONTENT_DESCRIPTION,
        )
        val markConfig = (markMod as SemanticsModifier).semanticsConfiguration
        assertTrue(markConfig.isClearingSemantics)
        assertEquals(Role.Image, markConfig[SemanticsProperties.Role])
        assertEquals(listOf("Linkpoint logo"), markConfig[SemanticsProperties.ContentDescription])

        // Full default semantics -> Role.Image + "Linkpoint, SecondLife Communicator" (merged)
        val fullMod = Modifier.linkpointLogoSemantics(
            LinkpointLogoVariant.Full,
            LinkpointLogoSpec.DEFAULT_CONTENT_DESCRIPTION,
        )
        val fullConfig = (fullMod as SemanticsModifier).semanticsConfiguration
        assertTrue(fullConfig.isMergingSemanticsOfDescendants)
        assertEquals(Role.Image, fullConfig[SemanticsProperties.Role])
        assertEquals(
            listOf("Linkpoint, SecondLife Communicator"),
            fullConfig[SemanticsProperties.ContentDescription],
        )

        // Decorative null contentDescription -> clears semantics with no Role or description
        val decorativeMod = Modifier.linkpointLogoSemantics(LinkpointLogoVariant.Mark, contentDescription = null)
        val decorativeConfig = (decorativeMod as SemanticsModifier).semanticsConfiguration
        assertTrue(decorativeConfig.isClearingSemantics)
        assertFalse(decorativeConfig.contains(SemanticsProperties.ContentDescription))
        assertFalse(decorativeConfig.contains(SemanticsProperties.Role))

        // CrystalLoader / LinkpointCrystal / TeleportCrystalHero Role.Image semantics
        val crystalMod = Modifier.crystalImageSemantics(CrystalLoaderDefaults.DEFAULT_CONTENT_DESCRIPTION)
        val crystalConfig = (crystalMod as SemanticsModifier).semanticsConfiguration
        assertEquals(Role.Image, crystalConfig[SemanticsProperties.Role])
        assertEquals(listOf("Loading"), crystalConfig[SemanticsProperties.ContentDescription])

        val heroMod = Modifier.crystalImageSemantics(TeleportCrystalHeroDefaults.DEFAULT_CONTENT_DESCRIPTION)
        val heroConfig = (heroMod as SemanticsModifier).semanticsConfiguration
        assertEquals(Role.Image, heroConfig[SemanticsProperties.Role])
        assertEquals(listOf("Teleport transition progress"), heroConfig[SemanticsProperties.ContentDescription])

        // Reduced motion static gates (ANIMATOR_DURATION_SCALE == 0f)
        assertTrue(CrystalLoaderDefaults.isReducedMotion(0f))
        assertFalse(CrystalLoaderDefaults.isReducedMotion(1f))
        assertFalse(LinkpointLogoSpec.shouldAnimate(animated = true, animatorDurationScale = 0f))
        assertFalse(LinkpointLogoSpec.shouldAnimate(animated = false, animatorDurationScale = 1f))
        assertTrue(LinkpointLogoSpec.shouldAnimate(animated = true, animatorDurationScale = 1f))
        assertFalse(LinkpointCrystalDefaults.shouldAnimate(animated = true, animatorDurationScale = 0f))
        assertFalse(LinkpointCrystalDefaults.shouldAnimate(animated = false, animatorDurationScale = 1f))
        assertTrue(LinkpointCrystalDefaults.shouldAnimate(animated = true, animatorDurationScale = 1f))
    }

    @Test
    fun testRadarCanvasCoordinateMappingAndAvatarDotHitTesting() {
        val w = 256f
        val h = 256f
        val selfX = 128f
        val selfY = 128f

        // Self is always centered at (w/2, h/2)
        val selfPos = RadarAccessibility.polarCoordsToCanvasOffset(selfX, selfY, selfX, selfY, w, h)
        assertEquals(128f, selfPos.x, 0.01f)
        assertEquals(128f, selfPos.y, 0.01f)

        // North (+Y) target maps above center (smaller canvas Y) at sqrt-scaled radius
        val northPos = RadarAccessibility.polarCoordsToCanvasOffset(selfX, selfY + 20f, selfX, selfY, w, h)
        assertEquals(128f, northPos.x, 0.01f)
        assertTrue(northPos.y < 128f)
        val chatRingPx = RadarAccessibility.polarRingRadiusPx(RadarAccessibility.SAY_RANGE_METERS, w, h)
        assertEquals(128f - chatRingPx, northPos.y, 0.05f)

        // Round-trip inverse polar mapping back to region coordinates
        val (rx, ry) = RadarAccessibility.polarCanvasOffsetToRegionCoords(northPos.x, northPos.y, selfX, selfY, w, h)
        assertEquals(selfX, rx, 0.1f)
        assertEquals(selfY + 20f, ry, 0.1f)

        val a1 = NearbyAvatar(UUID(0L, 10L), "Near Dot", x = 128, y = 148, z = 25, distance = 20.0)
        val a2 = NearbyAvatar(UUID(0L, 11L), "Far Dot", x = 200, y = 40, z = 25, distance = 80.0)
        val hit = RadarAccessibility.hitTestAvatarOnCanvas(
            tapX = northPos.x + 2f,
            tapY = northPos.y - 2f,
            selfX = selfX,
            selfY = selfY,
            canvasWidth = w,
            canvasHeight = h,
            nearby = listOf(a1, a2),
            hitRadiusPx = 20f,
        )
        assertEquals(a1.id, hit?.id)

        val miss = RadarAccessibility.hitTestAvatarOnCanvas(
            tapX = 128f,
            tapY = 128f,
            selfX = selfX,
            selfY = selfY,
            canvasWidth = w,
            canvasHeight = h,
            nearby = listOf(a1, a2),
            hitRadiusPx = 20f,
        )
        assertEquals(null, miss)
    }

    @Test
    fun testMapTileTapCoordinateMappingAndRegionHandleEncoding() {
        // Center of tile -> (128, 128)
        assertEquals(
            128f to 128f,
            MapScreenAccessibility.tileTapToLocalCoords(50f, 50f, 100f, 100f),
        )
        // Top-left corner clamps inside [1, 254] with North (+Y) at top
        assertEquals(
            1f to 254f,
            MapScreenAccessibility.tileTapToLocalCoords(0f, 0f, 100f, 100f),
        )
        // Bottom-right corner clamps inside [1, 254] with South (-Y) at bottom
        assertEquals(
            254f to 1f,
            MapScreenAccessibility.tileTapToLocalCoords(100f, 100f, 100f, 100f),
        )

        val handle = MapScreenAccessibility.regionHandleForGrid(1000, 1001)
        assertEquals(1000L * 256L, handle ushr 32)
        assertEquals(1001L * 256L, handle and 0xFFFF_FFFFL)
    }
}
