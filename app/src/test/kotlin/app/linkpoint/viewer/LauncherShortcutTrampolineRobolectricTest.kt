package app.linkpoint.viewer

import android.content.Intent
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.viewer.data.SavedAccountProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class LauncherShortcutTrampolineRobolectricTest {

    @Test
    fun mainActivityIgnoresExternalLauncherShortcutIntents() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        host.dismissPendingInboundActions()
        host.prefs.startLocation = "last"
        val landmarkId = UUID.randomUUID()

        val spoofedIntents = listOf(
            Intent(app, MainActivity::class.java).apply {
                action = LauncherShortcutActions.ACTION_TELEPORT_HOME
            },
            Intent(app, MainActivity::class.java).apply {
                action = LauncherShortcutActions.ACTION_UPLOAD_TEXTURE
            },
            Intent(app, MainActivity::class.java).apply {
                action = LauncherShortcutActions.ACTION_TELEPORT_LANDMARK
                putExtra(LauncherShortcutActions.EXTRA_LANDMARK_ASSET_ID, landmarkId.toString())
                putExtra(LauncherShortcutActions.EXTRA_LANDMARK_NAME, "Spoofed Landmark")
            },
            Intent(app, MainActivity::class.java).apply {
                action = LauncherShortcutActions.ACTION_SWITCH_ACCOUNT
                putExtra(LauncherShortcutActions.EXTRA_GRID_KEY, "agni")
                putExtra(LauncherShortcutActions.EXTRA_RESIDENT_NAME, "Alice Resident")
            },
            Intent(app, MainActivity::class.java).apply {
                action = LauncherShortcutActions.ACTION_EQUIP_OUTFIT
                putExtra(LauncherShortcutActions.EXTRA_OUTFIT_FOLDER_ID, UUID.randomUUID().toString())
                putExtra(LauncherShortcutActions.EXTRA_OUTFIT_NAME, "Spoofed Outfit")
            },
            Intent(app, MainActivity::class.java).apply {
                action = LauncherShortcutActions.ACTION_OPEN_FRIEND_IM
                putExtra(LauncherShortcutActions.EXTRA_FRIEND_AGENT_ID, UUID.randomUUID().toString())
                putExtra(LauncherShortcutActions.EXTRA_FRIEND_NAME, "Spoofed Friend")
            },
            Intent(app, MainActivity::class.java).apply {
                action = LauncherShortcutActions.ACTION_OPEN_FRIEND_PROFILE
                putExtra(LauncherShortcutActions.EXTRA_FRIEND_AGENT_ID, UUID.randomUUID().toString())
                putExtra(LauncherShortcutActions.EXTRA_FRIEND_NAME, "Spoofed Friend")
            },
        )

        for (spoofed in spoofedIntents) {
            val controller = Robolectric.buildActivity(MainActivity::class.java, spoofed).setup()
            try {
                assertNull(
                    "MainActivity must ignore ${spoofed.action} for pendingShortcutAction",
                    host.pendingShortcutAction.value,
                )
                assertNull(
                    "MainActivity must ignore ${spoofed.action} for pendingInboundUpload",
                    host.pendingInboundUpload.value,
                )
                assertEquals(
                    "MainActivity must not mutate startLocation from ${spoofed.action}",
                    "last",
                    host.prefs.startLocation,
                )
            } finally {
                val _ = controller.pause().stop().destroy()
            }
        }
    }

    @Test
    fun trampolineDispatchesTeleportHomeAndOpensMainActivity() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        host.dismissPendingInboundActions()
        host.prefs.startLocation = "last"

        val intent = Intent(app, LauncherShortcutActivity::class.java).apply {
            action = LauncherShortcutActions.ACTION_TELEPORT_HOME
        }
        val controller = Robolectric.buildActivity(LauncherShortcutActivity::class.java, intent)
        val activity = controller.create().get()
        try {
            assertTrue(activity.isFinishing)
            assertEquals("home", host.prefs.startLocation)
            assertEquals(PendingShortcutAction.TeleportHome, host.pendingShortcutAction.value)
            val nextIntent = Shadows.shadowOf(activity).nextStartedActivity
            assertNotNull("Trampoline must launch MainActivity", nextIntent)
            assertEquals(MainActivity::class.java.name, nextIntent.component?.className)
            assertNull("MainActivity launch intent must not forward shortcut action", nextIntent.action)
        } finally {
            host.dismissPendingInboundActions()
            val _ = controller.destroy()
        }
    }

    @Test
    fun trampolineDispatchesUploadTextureAndLandmarkShortcuts() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        host.dismissPendingInboundActions()

        val uploadIntent = Intent(app, LauncherShortcutActivity::class.java).apply {
            action = LauncherShortcutActions.ACTION_UPLOAD_TEXTURE
        }
        val uploadController = Robolectric.buildActivity(LauncherShortcutActivity::class.java, uploadIntent)
        val uploadActivity = uploadController.create().get()
        try {
            assertTrue(uploadActivity.isFinishing)
            assertEquals(PendingInboundUpload.OpenTextureMode, host.pendingInboundUpload.value)
            val nextIntent = Shadows.shadowOf(uploadActivity).nextStartedActivity
            assertNotNull(nextIntent)
            assertEquals(MainActivity::class.java.name, nextIntent.component?.className)
        } finally {
            host.dismissPendingInboundActions()
            val _ = uploadController.destroy()
        }

        val landmarkAssetId = UUID.randomUUID()
        val landmarkIntent = Intent(app, LauncherShortcutActivity::class.java).apply {
            action = LauncherShortcutActions.ACTION_TELEPORT_LANDMARK
            putExtra(LauncherShortcutActions.EXTRA_LANDMARK_ASSET_ID, landmarkAssetId.toString())
            putExtra(LauncherShortcutActions.EXTRA_LANDMARK_NAME, "Home Sandbox")
        }
        val landmarkController = Robolectric.buildActivity(LauncherShortcutActivity::class.java, landmarkIntent)
        val landmarkActivity = landmarkController.create().get()
        try {
            assertTrue(landmarkActivity.isFinishing)
            assertEquals(
                PendingShortcutAction.TeleportLandmark(
                    assetId = landmarkAssetId,
                    landmarkName = "Home Sandbox",
                ),
                host.pendingShortcutAction.value,
            )
            val nextIntent = Shadows.shadowOf(landmarkActivity).nextStartedActivity
            assertNotNull(nextIntent)
            assertEquals(MainActivity::class.java.name, nextIntent.component?.className)
        } finally {
            host.dismissPendingInboundActions()
            val _ = landmarkController.destroy()
        }
    }

    @Test
    fun trampolineRejectsMalformedShortcutWithoutLaunchingMainActivity() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        host.dismissPendingInboundActions()

        val malformedIntent = Intent(app, LauncherShortcutActivity::class.java).apply {
            action = LauncherShortcutActions.ACTION_TELEPORT_LANDMARK
            putExtra(LauncherShortcutActions.EXTRA_LANDMARK_ASSET_ID, "not-a-uuid")
        }
        val controller = Robolectric.buildActivity(LauncherShortcutActivity::class.java, malformedIntent)
        val activity = controller.create().get()
        try {
            assertTrue(activity.isFinishing)
            assertNull(Shadows.shadowOf(activity).nextStartedActivity)
            assertNull(host.pendingShortcutAction.value)
        } finally {
            val _ = controller.destroy()
        }
    }

    @Test
    fun dynamicShortcutPublisherTargetsNonExportedLauncherShortcutActivity() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val landmarkAssetId = UUID.randomUUID()
        val accounts = listOf(
            SavedAccountProfile(
                gridKey = "agni",
                gridLabel = "Second Life",
                residentName = "Alice Resident",
                lastLoginMs = 1_700_000_000_000L,
            ),
        )
        val landmarks = listOf(
            InventoryItem(
                id = UUID.randomUUID(),
                parentId = UUID.randomUUID(),
                name = "Favorite Plaza",
                assetId = landmarkAssetId,
                assetType = 3,
                invType = 3,
                description = "",
            ),
        )

        LauncherShortcutPublisher.publish(app, accounts, landmarks)
        val dynamicShortcuts = ShortcutManagerCompat.getDynamicShortcuts(app)
        val managed = dynamicShortcuts.filter { it.id in LauncherShortcutPublisher.MANAGED_DYNAMIC_SHORTCUT_IDS }
        assertEquals(2, managed.size)
        for (shortcut in managed) {
            assertEquals(
                "Dynamic shortcut ${shortcut.id} must target non-exported LauncherShortcutActivity",
                LauncherShortcutActivity::class.java.name,
                shortcut.intent.component?.className,
            )
        }
    }

    @Test
    fun trampolineDispatchesOutfitFriendImAndFriendProfileDeepLinks() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        host.dismissPendingInboundActions()

        val outfitFolderId = UUID.randomUUID()
        val outfitIntent = LauncherShortcutPlanner.buildEquipOutfitIntent(
            context = app,
            folderId = outfitFolderId,
            outfitName = "Cyberpunk Jacket",
        )
        val outfitController = Robolectric.buildActivity(LauncherShortcutActivity::class.java, outfitIntent)
        val outfitActivity = outfitController.create().get()
        try {
            assertTrue(outfitActivity.isFinishing)
            assertEquals(
                PendingShortcutAction.EquipOutfit(
                    folderId = outfitFolderId,
                    outfitName = "Cyberpunk Jacket",
                ),
                host.pendingShortcutAction.value,
            )
            assertEquals(
                MainActivity::class.java.name,
                Shadows.shadowOf(outfitActivity).nextStartedActivity?.component?.className,
            )
        } finally {
            host.dismissPendingInboundActions()
            val _ = outfitController.destroy()
        }

        val friendId = UUID.randomUUID()
        val friendImIntent = LauncherShortcutPlanner.buildOpenFriendImIntent(
            context = app,
            agentId = friendId,
            friendName = "Maya Resident",
        )
        val imController = Robolectric.buildActivity(LauncherShortcutActivity::class.java, friendImIntent)
        val imActivity = imController.create().get()
        try {
            assertTrue(imActivity.isFinishing)
            assertEquals(
                PendingShortcutAction.OpenFriendIm(
                    agentId = friendId,
                    friendName = "Maya Resident",
                ),
                host.pendingShortcutAction.value,
            )
            assertEquals(
                MainActivity::class.java.name,
                Shadows.shadowOf(imActivity).nextStartedActivity?.component?.className,
            )
        } finally {
            host.dismissPendingInboundActions()
            val _ = imController.destroy()
        }

        val friendProfileIntent = LauncherShortcutPlanner.buildOpenFriendProfileIntent(
            context = app,
            agentId = friendId,
            friendName = "Maya Resident",
        )
        val profileController = Robolectric.buildActivity(LauncherShortcutActivity::class.java, friendProfileIntent)
        val profileActivity = profileController.create().get()
        try {
            assertTrue(profileActivity.isFinishing)
            assertEquals(
                PendingShortcutAction.OpenFriendProfile(
                    agentId = friendId,
                    friendName = "Maya Resident",
                ),
                host.pendingShortcutAction.value,
            )
            assertEquals(
                MainActivity::class.java.name,
                Shadows.shadowOf(profileActivity).nextStartedActivity?.component?.className,
            )
        } finally {
            host.dismissPendingInboundActions()
            val _ = profileController.destroy()
        }
    }

    @Test
    fun systemSearchIndexingPrivacyTogglePersistsState() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        host.setSystemSearchIndexingEnabled(false)
        assertEquals(false, host.systemSearchIndexingEnabled.value)
        assertEquals(false, host.prefs.systemSearchIndexingEnabled)
        host.setSystemSearchIndexingEnabled(true)
        assertEquals(true, host.systemSearchIndexingEnabled.value)
        assertEquals(true, host.prefs.systemSearchIndexingEnabled)
    }
}
