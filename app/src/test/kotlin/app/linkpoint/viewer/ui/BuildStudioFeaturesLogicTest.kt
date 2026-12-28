package app.linkpoint.viewer.ui

import app.linkpoint.core.model.ObjectInspectInfo
import app.linkpoint.core.model.ObjectPermissionsLogic
import app.linkpoint.core.scene.ObjectPhysicsData
import app.linkpoint.viewer.ScreenSubViewRegistry
import app.linkpoint.viewer.ui.components.LocaleFormatters
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale
import java.util.UUID

class BuildStudioFeaturesLogicTest {

    @Test
    fun localeFormattersParseDecimalHandlesCommaAndDotLocalesSafely() {
        val de = Locale.GERMANY
        val fr = Locale.FRANCE
        val root = Locale.ROOT

        assertEquals(1.25f, LocaleFormatters.parseFloat("1,25", de)!!, 1e-5f)
        assertEquals(1.25f, LocaleFormatters.parseFloat("1.25", de)!!, 1e-5f)
        assertEquals(-3.5f, LocaleFormatters.parseFloat("-3,5", fr)!!, 1e-5f)
        assertEquals(1250.5f, LocaleFormatters.parseFloat("1 250,5", fr)!!, 1e-4f)
        assertEquals(0.75f, LocaleFormatters.parseFloat("0.75", root)!!, 1e-5f)

        val roundTripDe = LocaleFormatters.formatTrimmedDecimal(2.4, 2, de)
        assertEquals("2,4", roundTripDe)
        assertEquals(2.4f, LocaleFormatters.parseFloat(roundTripDe, de)!!, 1e-5f)

        assertNull(LocaleFormatters.parseFloat("", de))
        assertNull(LocaleFormatters.parseFloat("abc", de))
        assertNull(LocaleFormatters.parseFloat("1,2,3", de))
        assertNull(LocaleFormatters.parseFloat("NaN", root))
        assertNull(LocaleFormatters.parseFloat("Infinity", root))
    }

    @Test
    fun canModifyObjectEnforcesOwnerGroupAndEveryonePermissions() {
        val agent = UUID.randomUUID()
        val other = UUID.randomUUID()
        val group = UUID.randomUUID()
        val objId = UUID.randomUUID()

        assertTrue(BuildStudioFeaturesLogic.canModifyObject(null, agent, group))
        assertTrue(
            BuildStudioFeaturesLogic.canModifyObject(
                ObjectInspectInfo(objectId = objId, ownerId = agent),
                agent,
                group,
            ),
        )
        assertTrue(
            BuildStudioFeaturesLogic.canModifyObject(
                ObjectInspectInfo(
                    objectId = objId,
                    ownerId = agent,
                    ownerMask = ObjectPermissionsLogic.PERM_MODIFY or ObjectPermissionsLogic.PERM_COPY,
                ),
                agent,
                group,
            ),
        )
        assertFalse(
            BuildStudioFeaturesLogic.canModifyObject(
                ObjectInspectInfo(
                    objectId = objId,
                    ownerId = agent,
                    ownerMask = ObjectPermissionsLogic.PERM_COPY,
                ),
                agent,
                group,
            ),
        )
        assertFalse(
            BuildStudioFeaturesLogic.canModifyObject(
                ObjectInspectInfo(
                    objectId = objId,
                    ownerId = other,
                    ownerMask = ObjectPermissionsLogic.PERM_ALL,
                    groupId = group,
                    groupMask = ObjectPermissionsLogic.PERM_COPY,
                ),
                agent,
                group,
            ),
        )
        assertTrue(
            BuildStudioFeaturesLogic.canModifyObject(
                ObjectInspectInfo(
                    objectId = objId,
                    ownerId = other,
                    ownerMask = ObjectPermissionsLogic.PERM_ALL,
                    groupId = group,
                    groupMask = ObjectPermissionsLogic.PERM_MODIFY,
                ),
                agent,
                group,
            ),
        )
        assertTrue(
            BuildStudioFeaturesLogic.canModifyObject(
                ObjectInspectInfo(
                    objectId = objId,
                    ownerId = other,
                    ownerMask = ObjectPermissionsLogic.PERM_ALL,
                    everyoneMask = ObjectPermissionsLogic.PERM_MODIFY,
                ),
                agent,
                null,
            ),
        )
    }

    @Test
    fun buildFlexibleAndPhysicsParamsParseCommaDecimalsAndClampRanges() {
        val de = Locale.GERMANY
        val flex = BuildStudioFeaturesLogic.buildFlexibleParams(
            softness = 5,
            gravity = 15f,
            drag = -2f,
            wind = 4.5f,
            tension = 2.5f,
            forceXRaw = "1,5",
            forceYRaw = "-2,25",
            forceZRaw = "20,0",
            locale = de,
        )
        assertNotNull(flex)
        assertEquals(3, flex!!.softness)
        assertEquals(10f, flex.gravity, 1e-4f)
        assertEquals(0f, flex.drag, 1e-4f)
        assertEquals(1.5f, flex.force.x, 1e-4f)
        assertEquals(-2.25f, flex.force.y, 1e-4f)
        assertEquals(10f, flex.force.z, 1e-4f)

        val physics = BuildStudioFeaturesLogic.buildPhysicsData(
            shapeType = ObjectPhysicsData.PHYSICS_SHAPE_CONVEX_HULL,
            densityRaw = "1200,5",
            frictionRaw = "0,75",
            restitutionRaw = "0,4",
            gravityRaw = "1,2",
            locale = de,
        )
        assertNotNull(physics)
        assertEquals(ObjectPhysicsData.PHYSICS_SHAPE_CONVEX_HULL, physics!!.physicsShapeType)
        assertEquals(1200.5f, physics.density, 1e-3f)
        assertEquals(0.75f, physics.friction, 1e-4f)
        assertEquals(0.4f, physics.restitution, 1e-4f)
        assertEquals(1.2f, physics.gravityMultiplier, 1e-4f)

        assertNull(
            BuildStudioFeaturesLogic.buildPhysicsData(
                shapeType = ObjectPhysicsData.PHYSICS_SHAPE_PRIM,
                densityRaw = "not-a-number",
                frictionRaw = "0,6",
                restitutionRaw = "0,5",
                gravityRaw = "1",
                locale = de,
            ),
        )
    }

    @Test
    fun screenBuildRegistryIncludesAndSelectsFeaturesSubView() {
        val entries = ScreenSubViewRegistry.CSUB[ScreenSubViewRegistry.SCREEN_BUILD].orEmpty()
        assertTrue(entries.any { it.id == "features" })
        val registry = ScreenSubViewRegistry()
        registry.select(ScreenSubViewRegistry.SCREEN_BUILD, "features")
        assertEquals("features", registry.activeSubView(ScreenSubViewRegistry.SCREEN_BUILD))
    }
}
