package app.linkpoint.viewer

import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.TeleportHistoryEntry
import app.linkpoint.viewer.data.ChatLogRecord
import app.linkpoint.viewer.data.ChatLogStore
import app.linkpoint.viewer.data.JoystickHorizontalMode
import app.linkpoint.viewer.data.RecentTeleportCodec
import app.linkpoint.viewer.data.SavedAccountCodec
import app.linkpoint.viewer.data.SavedAccountProfile
import app.linkpoint.viewer.ui.InventoryActionLogic
import app.linkpoint.viewer.ui.InventoryPrimaryTapDecision
import app.linkpoint.viewer.ui.VirtualJoystickMath
import java.io.File
import java.util.UUID
import kotlin.io.path.createTempDirectory
import org.junit.Assert.*
import org.junit.Test

class MobileDailyDriverTest {

    @Test
    fun `VirtualJoystickMath handles deadzone, forward-run detent, turn mode, and strafe mode`() {
        // Inside deadzone: active touch, zero movement
        val (idle, _) = VirtualJoystickMath.resolve(
            dxPx = 5f,
            dyPx = -5f,
            maxRadiusPx = 100f,
            horizontalMode = JoystickHorizontalMode.TURN,
        )
        assertTrue(idle.active)
        assertEquals(0, idle.forwardDir)
        assertEquals(0, idle.strafeDir)
        assertEquals(0f, idle.turnRate)
        assertFalse(idle.runDetent)

        // Straight up past outer run threshold -> forward + run detent
        val (sprint, _) = VirtualJoystickMath.resolve(
            dxPx = 0f,
            dyPx = -95f,
            maxRadiusPx = 100f,
            horizontalMode = JoystickHorizontalMode.TURN,
        )
        assertEquals(1, sprint.forwardDir)
        assertTrue(sprint.runDetent)

        // Right drag in TURN mode -> negative turn rate (clockwise), no strafe
        val (turnRight, _) = VirtualJoystickMath.resolve(
            dxPx = 80f,
            dyPx = 0f,
            maxRadiusPx = 100f,
            horizontalMode = JoystickHorizontalMode.TURN,
        )
        assertEquals(0, turnRight.strafeDir)
        assertTrue(turnRight.turnRate < -0.5f)

        // Left drag in STRAFE mode -> positive strafe (+1), zero turn
        val (strafeLeft, _) = VirtualJoystickMath.resolve(
            dxPx = -80f,
            dyPx = 0f,
            maxRadiusPx = 100f,
            horizontalMode = JoystickHorizontalMode.STRAFE,
        )
        assertEquals(1, strafeLeft.strafeDir)
        assertEquals(0f, strafeLeft.turnRate)
    }

    @Test
    fun `ChatLogStore persists, filters, lists channels, exports plain text, and clears`() {
        val tempDir: File = createTempDirectory("linkpoint_chat_logs_test").toFile()
        try {
            val store = ChatLogStore(tempDir)
            val account = "agni_Jane.Doe"
            store.append(
                account,
                ChatLogRecord(
                    timestampMs = 1_700_000_000_000L,
                    channelKey = ChatLogStore.CHANNEL_LOCAL,
                    channelLabel = "Local Chat",
                    senderName = "Alice",
                    message = "Meet at the sandbox!\tNow",
                    outgoing = false,
                ),
            )
            store.append(
                account,
                ChatLogRecord(
                    timestampMs = 1_700_000_060_000L,
                    channelKey = "im_123",
                    channelLabel = "IM · Bob",
                    senderName = "Jane Doe",
                    message = "On my way\nwith the new AO",
                    outgoing = true,
                ),
            )

            val loaded = store.loadAll(account)
            assertEquals(2, loaded.size)
            assertEquals("Meet at the sandbox!\tNow", loaded[0].message)
            assertEquals("On my way\nwith the new AO", loaded[1].message)

            val channels = ChatLogStore.channels(loaded)
            assertEquals(3, channels.size)
            assertEquals(ChatLogStore.CHANNEL_ALL, channels[0].first)

            val onlyIm = ChatLogStore.filter(loaded, query = "ao", channelKey = "im_123")
            assertEquals(1, onlyIm.size)
            assertEquals("IM · Bob", onlyIm[0].channelLabel)

            val export = ChatLogStore.formatPlainTextExport(loaded, accountLabel = "Jane Doe")
            assertTrue(export.contains("# Linkpoint Chat Log — Jane Doe"))
            assertTrue(export.contains("Alice: Meet at the sandbox!"))
            assertTrue(export.contains("You: On my way"))

            store.clear(account)
            assertTrue(store.loadAll(account).isEmpty())
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `SavedAccountCodec round-trips, deduplicates, and sorts by most recent login`() {
        val older = SavedAccountProfile(
            gridKey = "agni",
            gridLabel = "Second Life",
            residentName = "Main Resident",
            startLocation = "last",
            lastLoginMs = 1_000L,
        )
        val newer = SavedAccountProfile(
            gridKey = "osgrid",
            gridLabel = "OSGrid | Main",
            residentName = "Builder Alt",
            startLocation = "home",
            lastLoginMs = 5_000L,
        )
        val dupOlder = older.copy(residentName = "main resident", lastLoginMs = 999L)

        val raw = SavedAccountCodec.encode(listOf(older, newer, dupOlder))
        val decoded = SavedAccountCodec.decode(raw)
        assertEquals(2, decoded.size)
        assertEquals("Builder Alt", decoded[0].residentName)
        assertEquals("OSGrid | Main", decoded[0].gridLabel)
        assertEquals("Main Resident", decoded[1].residentName)
    }

    @Test
    fun `InventoryActionLogic routes textures to preview and recognizes animations`() {
        val texItem = InventoryItem(
            id = UUID.randomUUID(),
            parentId = UUID.randomUUID(),
            name = "Fabric Swatch",
            assetId = UUID.randomUUID(),
            assetType = InventoryActionLogic.ASSET_TEXTURE,
            invType = 0,
            description = "",
        )
        assertEquals(
            InventoryPrimaryTapDecision.OPEN_TEXTURE_PREVIEW,
            InventoryActionLogic.primaryTapDecision(texItem),
        )
        assertEquals("Texture", InventoryActionLogic.assetTypeLabel(InventoryActionLogic.ASSET_TEXTURE))
        assertEquals("Animation", InventoryActionLogic.assetTypeLabel(InventoryActionLogic.ASSET_ANIMATION))
    }

    @Test
    fun `RecentTeleportCodec round-trips, escapes, deduplicates, and sorts newest first`() {
        val older = TeleportHistoryEntry("Ahern | Hub", 101L, 128f, 128f, 30f, 1_000L)
        val nearby = TeleportHistoryEntry("Ahern | Hub", 101L, 128.4f, 128.2f, 30f, 2_000L)
        val newest = TeleportHistoryEntry("Sandbox \\ Plaza", 202L, 64f, 192f, 24f, 5_000L)

        val encoded = RecentTeleportCodec.encode(listOf(older, nearby, newest))
        val decoded = RecentTeleportCodec.decode(encoded)
        assertEquals(2, decoded.size)
        assertEquals("Sandbox \\ Plaza", decoded[0].regionName)
        assertEquals(202L, decoded[0].regionHandle)
        assertEquals("Ahern | Hub", decoded[1].regionName)
        assertEquals(2_000L, decoded[1].timestampMs)
    }
}
