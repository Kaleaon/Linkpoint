package app.linkpoint.viewer.ui

import android.content.SharedPreferences
import app.linkpoint.core.scene.CameraRig
import app.linkpoint.core.tools.RlvaEngine
import app.linkpoint.core.tools.RlvaOwnerVerificationMode
import app.linkpoint.viewer.data.Prefs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.UUID

/**
 * Verifies that UI screens, renderers, and drawers wire RLVa enforcement gates
 * (`@showinv`, `@showworldmap`, `@tplure`, `@fartouch`, `@shownames`, `@showloc`,
 * `@setenv`, `@camdistmin`/`@camdistmax`, `@setsphere`) while keeping emergency
 * release controls in [RlvaAuditSheet] unobstructed.
 */
class RlvaUiGatesTest {

    private fun readAppSource(relativePath: String): String {
        val candidates = listOf(
            File("src/main/kotlin/$relativePath"),
            File("app/src/main/kotlin/$relativePath"),
        )
        val file = candidates.firstOrNull { it.exists() }
            ?: error("Could not locate $relativePath from ${File(".").absolutePath}")
        return file.readText()
    }

    @Test
    fun `screens and drawers enforce rlva gates without hiding emergency release controls`() {
        val infoScreens = readAppSource("app/linkpoint/viewer/ui/InfoScreens.kt")
        assertTrue("InventoryScreen must check canOpenInventory()", infoScreens.contains("canOpenInventory()"))
        assertTrue("InventoryScreen must render RlvaLockedScreenPlaceholder", infoScreens.contains("RlvaLockedScreenPlaceholder"))
        assertTrue("InventoryScreen must expose inventory_rlva_locked tag", infoScreens.contains("inventory_rlva_locked"))

        val systemDialogHost = readAppSource("app/linkpoint/viewer/ui/SystemDialogSheetHost.kt")
        assertTrue("OfferSheetContent must check canAcceptTeleportLure", systemDialogHost.contains("canAcceptTeleportLure("))
        assertTrue("OfferSheetContent must respect canShowNames()", systemDialogHost.contains("canShowNames()"))

        val mapScreen = readAppSource("app/linkpoint/viewer/ui/MapScreen.kt")
        assertTrue("MapScreen must check canOpenWorldMap()", mapScreen.contains("canOpenWorldMap()"))
        assertTrue("MapScreen must render RlvaLockedScreenPlaceholder", mapScreen.contains("RlvaLockedScreenPlaceholder"))
        assertTrue("MapScreen must check canShowLocation()", mapScreen.contains("canShowLocation()"))

        val worldScreen = readAppSource("app/linkpoint/viewer/ui/WorldScreen.kt")
        assertTrue("WorldScreen quick-touch must check maxTouchDistanceMeters()", worldScreen.contains("maxTouchDistanceMeters()"))
        assertTrue("WorldScreen must check canAlwaysRun()", worldScreen.contains("canAlwaysRun()"))
        assertTrue("WorldScreen must check canTempRun()", worldScreen.contains("canTempRun()"))
        assertTrue("WorldScreen must check canSitGround()", worldScreen.contains("canSitGround()"))
        assertTrue("WorldScreen must render rlva_vision_sphere_overlay", worldScreen.contains("rlva_vision_sphere_overlay"))
        assertTrue("WorldScreen must observe rlvaVisionSphere", worldScreen.contains("rlvaVisionSphere"))

        val actionSheet = readAppSource("app/linkpoint/viewer/ui/WorldActionSheet.kt")
        assertTrue("WorldActionSheet must check maxTouchDistanceMeters()", actionSheet.contains("maxTouchDistanceMeters()"))
        assertTrue("WorldActionSheet must check maxSitDistanceMeters()", actionSheet.contains("maxSitDistanceMeters()"))
        assertTrue("WorldActionSheet must check canSit()", actionSheet.contains("canSit()"))
        assertTrue("WorldActionSheet must check canShowNames()", actionSheet.contains("canShowNames()"))

        val phototools = readAppSource("app/linkpoint/viewer/ui/PhototoolsDrawer.kt")
        assertTrue("PhototoolsDrawer must check canSetEnvironment()", phototools.contains("canSetEnvironment()"))
        assertTrue("PhototoolsDrawer must expose phototools_rlva_env_locked tag", phototools.contains("phototools_rlva_env_locked"))

        val peopleScreens = readAppSource("app/linkpoint/viewer/ui/PeopleScreens.kt")
        assertTrue("PeopleScreens must check canShowNames()", peopleScreens.contains("canShowNames()"))
        assertTrue("PeopleScreens must check canShowLocation()", peopleScreens.contains("canShowLocation()"))

        val root = readAppSource("app/linkpoint/viewer/ui/Root.kt")
        assertTrue("Root must check canShowLocation()", root.contains("canShowLocation()"))

        val socialRlva = readAppSource("app/linkpoint/viewer/ui/SocialAndRlvaUi.kt")
        assertTrue("RlvaAuditSheet must surface canAlwaysRun()", socialRlva.contains("canAlwaysRun()"))
        assertTrue("RlvaAuditSheet must surface canTempRun()", socialRlva.contains("canTempRun()"))
        assertTrue("RlvaAuditSheet must surface canSitGround()", socialRlva.contains("canSitGround()"))
        assertTrue("RlvaAuditSheet must surface maxSitDistanceMeters()", socialRlva.contains("maxSitDistanceMeters()"))
        assertTrue("RlvaAuditSheet must always retain emergency clear chip", socialRlva.contains("rlva_emergency_clear"))
        assertTrue("RlvaAuditSheet must always retain disable RLVa chip", socialRlva.contains("rlva_disable_button"))

        val filamentRenderer = readAppSource("app/linkpoint/viewer/world/WorldRenderer.kt")
        assertTrue("WorldRenderer must apply RLVa min/max distance limits", filamentRenderer.contains("applyDistanceLimits("))

        val glesRenderer = readAppSource("app/linkpoint/viewer/world/gles/GlesWorldRenderer.kt")
        assertTrue("GlesWorldRenderer must apply RLVa min/max distance limits", glesRenderer.contains("applyDistanceLimits("))
    }

    @Test
    fun `more screens exposes rlva owner verification mode and trusted owners controls`() {
        val moreScreens = readAppSource("app/linkpoint/viewer/ui/SettingsScreen.kt")
        assertTrue("MoreScreens must expose OWNER_ONLY selector chip", moreScreens.contains("settings_rlva_mode_owner_only"))
        assertTrue("MoreScreens must expose TRUSTED_OWNERS selector chip", moreScreens.contains("settings_rlva_mode_trusted_owners"))
        assertTrue("MoreScreens must expose ALLOW_ALL selector chip", moreScreens.contains("settings_rlva_mode_allow_all"))
        assertTrue("MoreScreens must expose trusted owner UUID input", moreScreens.contains("settings_rlva_trusted_owner_input"))
        assertTrue("MoreScreens must expose trusted owner add button", moreScreens.contains("settings_rlva_trusted_owner_add"))
    }

    @Test
    fun `prefs defaults rlva owner verification to owner only and persists mode and trusted owners`() {
        val map = LinkedHashMap<String, Any?>()
        val prefs = Prefs(
            object : SharedPreferences {
                override fun getAll(): MutableMap<String, *> = LinkedHashMap(map)
                override fun getString(key: String?, defValue: String?): String? = map[key] as? String ?: defValue
                override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = defValues
                override fun getInt(key: String?, defValue: Int): Int = (map[key] as? Int) ?: defValue
                override fun getLong(key: String?, defValue: Long): Long = (map[key] as? Long) ?: defValue
                override fun getFloat(key: String?, defValue: Float): Float = (map[key] as? Float) ?: defValue
                override fun getBoolean(key: String?, defValue: Boolean): Boolean = (map[key] as? Boolean) ?: defValue
                override fun contains(key: String?): Boolean = map.containsKey(key)
                override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
                override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
                override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
                    private val pending = LinkedHashMap<String, Any?>()
                    private val removals = LinkedHashSet<String>()
                    private var clearAll = false
                    override fun putString(key: String?, value: String?) = apply { if (key != null) pending[key] = value }
                    override fun putStringSet(key: String?, values: MutableSet<String>?) = this
                    override fun putInt(key: String?, value: Int) = apply { if (key != null) pending[key] = value }
                    override fun putLong(key: String?, value: Long) = apply { if (key != null) pending[key] = value }
                    override fun putFloat(key: String?, value: Float) = apply { if (key != null) pending[key] = value }
                    override fun putBoolean(key: String?, value: Boolean) = apply { if (key != null) pending[key] = value }
                    override fun remove(key: String?) = apply { if (key != null) removals += key }
                    override fun clear() = apply { clearAll = true }
                    override fun commit(): Boolean {
                        apply()
                        return true
                    }
                    override fun apply() {
                        if (clearAll) map.clear()
                        for (k in removals) map.remove(k)
                        for ((k, v) in pending) {
                            if (v == null) map.remove(k) else map[k] = v
                        }
                    }
                }
            },
        )

        assertEquals(RlvaOwnerVerificationMode.OWNER_ONLY, prefs.rlvaOwnerVerificationMode)
        assertTrue(prefs.loadRlvaTrustedOwners().isEmpty())

        prefs.rlvaOwnerVerificationMode = RlvaOwnerVerificationMode.TRUSTED_OWNERS
        assertEquals(RlvaOwnerVerificationMode.TRUSTED_OWNERS, prefs.rlvaOwnerVerificationMode)

        val ownerA = UUID.randomUUID()
        val ownerB = UUID.randomUUID()
        prefs.saveRlvaTrustedOwners(setOf(ownerA, ownerB, RlvaEngine.NULL_UUID))
        assertEquals(setOf(ownerA, ownerB), prefs.loadRlvaTrustedOwners())

        prefs.rlvaOwnerVerificationMode = RlvaOwnerVerificationMode.ALLOW_ALL
        assertEquals(RlvaOwnerVerificationMode.ALLOW_ALL, prefs.rlvaOwnerVerificationMode)
    }

    @Test
    fun `vision sphere overlay alpha and camera distance restore cleanly when rlva is cleared`() {
        val rlva = RlvaEngine(enabled = true)
        val rig = CameraRig()
        val objId = UUID.randomUUID()

        rlva.processCommand(
            objId,
            "Blindfold",
            "@camdistmin:1.5=n,camdistmax:3.0=n,setsphere=n,setsphere_distmin:0.5=force,setsphere_distmax:3.0=force,setsphere_valuemax:0.9=force",
        )
        rig.applyDistanceLimits(rlva.minCameraDistanceMeters(), rlva.maxCameraDistanceMeters())
        assertEquals(3.0f, rig.distance, 1e-3f)
        assertTrue(rlva.visionSphereState().active)
        assertTrue(rlva.visionSphereState().computeOverlayAlpha(rig.distance) > 0.8f)

        rlva.clearAll()
        rig.applyDistanceLimits(rlva.minCameraDistanceMeters(), rlva.maxCameraDistanceMeters())
        assertFalse(rlva.visionSphereState().active)
        assertEquals(0f, rlva.visionSphereState().computeOverlayAlpha(rig.distance), 1e-3f)
        rig.zoom(5.0f)
        assertEquals(8.0f, rig.distance, 1e-3f)
    }
}
