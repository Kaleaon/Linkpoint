package app.linkpoint.viewer

import app.linkpoint.core.login.Grid
import app.linkpoint.core.tools.PairingPayload
import app.linkpoint.core.tools.PairingPayloadCodec
import app.linkpoint.core.tools.SlurlDestination
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.UUID

class ViewerUriRouterTest {
    private val agentId = UUID.fromString("11111111-2222-3333-4444-555555555555")
    private val groupId = UUID.fromString("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee")
    private val parcelId = UUID.fromString("99999999-8888-7777-6666-555555555555")

    private class FakeRouteTarget(
        override var isConnected: Boolean = true,
        override var customGrids: List<Grid> = emptyList(),
    ) : ViewerUriRouteTarget {
        var disconnectedTeleport: Pair<SlurlDestination, String?>? = null
        var confirmTeleport: SlurlDestination? = null
        var openedWorldMap: SlurlDestination? = null
        var openedProfile: UUID? = null
        var openedIm: UUID? = null
        var openedGroupProfile: UUID? = null
        var openedGroupChat: UUID? = null
        var openedParcelInfo: UUID? = null
        var confirmChatCommand: Pair<Int, String>? = null
        var webCaution: Triple<String, String, String?>? = null
        var localRegionPairing: PairingPayload.LocalRegion? = null
        var routineTrigger: Pair<PairingPayload.RoutineTrigger, String?>? = null
        val breadcrumbs = mutableListOf<Pair<String, String>>()

        override fun onDisconnectedTeleport(
            destination: SlurlDestination,
            resolvedGridKey: String?,
        ) {
            disconnectedTeleport = destination to resolvedGridKey
        }

        override fun onConfirmTeleport(destination: SlurlDestination) {
            confirmTeleport = destination
        }

        override fun onOpenWorldMap(destination: SlurlDestination) {
            openedWorldMap = destination
        }

        override fun onOpenProfile(agentId: UUID) {
            openedProfile = agentId
        }

        override fun onOpenIm(agentId: UUID) {
            openedIm = agentId
        }

        override fun onOpenGroupProfile(groupId: UUID) {
            openedGroupProfile = groupId
        }

        override fun onOpenGroupChat(groupId: UUID) {
            openedGroupChat = groupId
        }

        override fun onOpenParcelInfo(parcelId: UUID) {
            openedParcelInfo = parcelId
        }

        override fun onConfirmChatCommand(
            channel: Int,
            message: String,
        ) {
            confirmChatCommand = channel to message
        }

        override fun onOpenWebUrlCaution(
            url: String,
            host: String,
            sourceLabel: String?,
        ) {
            webCaution = Triple(url, host, sourceLabel)
        }

        override fun onLocalRegionPairing(payload: PairingPayload.LocalRegion) {
            localRegionPairing = payload
        }

        override fun onRunRoutineTrigger(
            payload: PairingPayload.RoutineTrigger,
            sourceLabel: String?,
        ) {
            routineTrigger = payload to sourceLabel
        }

        override fun onRecordBreadcrumb(
            category: String,
            message: String,
        ) {
            breadcrumbs += category to message
        }
    }

    @Test
    fun connectedRouterDispatchesAllViewerUriActions() {
        val target = FakeRouteTarget(isConnected = true)
        val router = ViewerUriRouter(target)

        assertTrue(router.route("secondlife://Ahern/128/128/25"))
        assertEquals(SlurlDestination("Ahern", 128, 128, 25), target.confirmTeleport)
        assertNull(target.openedWorldMap)

        target.confirmTeleport = null
        assertTrue(router.route("secondlife:///app/worldmap/Sandbox/40/50/25"))
        assertEquals(SlurlDestination("Sandbox", 40, 50, 25), target.openedWorldMap)
        assertNull(target.confirmTeleport)

        assertTrue(router.route("secondlife:///app/agent/$agentId/about"))
        assertEquals(agentId, target.openedProfile)

        assertTrue(router.route("secondlife:///app/agent/$agentId/im"))
        assertEquals(agentId, target.openedIm)

        assertTrue(router.route("secondlife:///app/group/$groupId/about"))
        assertEquals(groupId, target.openedGroupProfile)

        assertTrue(router.route("secondlife:///app/group/$groupId/chat"))
        assertEquals(groupId, target.openedGroupChat)

        assertTrue(router.route("secondlife:///app/parcel/$parcelId/about"))
        assertEquals(parcelId, target.openedParcelInfo)

        assertTrue(router.route("secondlife:///app/chat/7/ping%20sim"))
        assertEquals(7 to "ping sim", target.confirmChatCommand)

        assertTrue(router.route("https://events.secondlife.com/live", sourceLabel = "SL Events Bot"))
        assertEquals(
            Triple("https://events.secondlife.com/live", "events.secondlife.com", "SL Events Bot"),
            target.webCaution,
        )
    }

    @Test
    fun disconnectedRouterMatchesSavedCustomGridAndRejectsSessionOnlyActions() {
        val customGrid =
            Grid(
                key = "custom_atlas",
                label = "Atlas OpenSim",
                loginUrl = "http://login.atlasgrid.example:8002/",
            )
        val target = FakeRouteTarget(isConnected = false, customGrids = listOf(customGrid))
        val router = ViewerUriRouter(target)

        assertTrue(router.route("hop://grid.atlasgrid.example:8002/Welcome/128/128/25"))
        assertEquals(
            SlurlDestination("Welcome", 128, 128, 25, gridHost = "grid.atlasgrid.example:8002") to "custom_atlas",
            target.disconnectedTeleport,
        )
        assertNull(target.confirmTeleport)
        assertNull(target.openedWorldMap)

        target.disconnectedTeleport = null
        assertTrue(router.route("secondlife:///app/worldmap/Sandbox/40/50/25"))
        assertEquals(
            SlurlDestination("Sandbox", 40, 50, 25) to null,
            target.disconnectedTeleport,
        )
        assertNull(target.confirmTeleport)
        assertNull(target.openedWorldMap)

        // Session-only app actions return false when disconnected
        assertFalse(router.route("secondlife:///app/agent/$agentId/about"))
        assertFalse(router.route("secondlife:///app/group/$groupId/about"))
        assertFalse(router.route("secondlife:///app/parcel/$parcelId/about"))
        assertFalse(router.route("secondlife:///app/chat/0/hello"))
        assertNull(target.openedProfile)
        assertNull(target.openedGroupProfile)
        assertNull(target.openedParcelInfo)
        assertNull(target.confirmChatCommand)
    }

    @Test
    fun rejectsMalformedUrisWithoutSideEffects() {
        val target = FakeRouteTarget(isConnected = true)
        val router = ViewerUriRouter(target)

        assertFalse(router.route(""))
        assertFalse(router.route("javascript:alert(1)"))
        assertFalse(router.route("secondlife:///app/agent/not-a-uuid/about"))
        assertFalse(router.route("secondlife:///app/group/$groupId/unknown"))
        assertFalse(router.route("secondlife:///app/chat/abc/hi"))
        assertTrue(target.breadcrumbs.isEmpty())
    }

    @Test
    fun routesLocalRegionPairingUriAndRejectsNonLanOrMcpPairingUris() {
        val target = FakeRouteTarget(isConnected = false)
        val router = ViewerUriRouter(target)

        val localRegionUri = PairingPayloadCodec.encodeLocalRegion(
            loginUrl = "http://192.168.1.42:9000/login",
            inviteCode = "48291037",
            label = "Studio LAN",
        )!!
        assertTrue(router.route(localRegionUri))
        assertEquals(
            PairingPayload.LocalRegion(
                loginUrl = "http://192.168.1.42:9000/login",
                inviteCode = "48291037",
                label = "Studio LAN",
            ),
            target.localRegionPairing,
        )

        // Loopback local-region URI must be rejected by PairingPayloadCodec
        assertFalse(router.route("linkpoint://pair/local-region?loginUrl=http%3A%2F%2F127.0.0.1%3A9000%2Flogin&inviteCode=48291037"))

        // MCP pairing URIs are for external clients, not viewer join
        val mcpUri = PairingPayloadCodec.encodeMcp("https://192.168.1.42:8443/mcp")!!
        assertFalse(router.route(mcpUri))
    }

    @Test
    fun routesValidRoutineTriggerUriAndRejectsMalformedRoutineUris() {
        val target = FakeRouteTarget(isConnected = true)
        val router = ViewerUriRouter(target)

        val validUri = PairingPayloadCodec.encodeRoutineTrigger("club_night_01")!!
        assertTrue(router.route(validUri, sourceLabel = "QR"))
        assertEquals(PairingPayload.RoutineTrigger("club_night_01") to "QR", target.routineTrigger)

        target.routineTrigger = null
        assertFalse(router.route("linkpoint://routine/club_night_01?extra=1"))
        assertFalse(router.route("linkpoint://routine/../escape"))
        assertFalse(router.route("linkpoint://routine/"))
        assertNull(target.routineTrigger)
    }

    @Test
    fun linkifiedMessageTextIsWiredIntoChatMiniFeedAndGroupNotices() {
        fun resolveAppFile(relativePath: String): File {
            val direct = File(relativePath)
            return if (direct.exists()) direct else File("app/$relativePath")
        }

        val linkified =
            resolveAppFile(
                "src/main/kotlin/app/linkpoint/viewer/ui/components/LinkifiedMessageText.kt",
            ).readText()
        assertTrue(linkified.contains("LinkAnnotation.Clickable"))
        assertTrue(linkified.contains("remember(messageId, rawText, linkColor)"))

        val chatScreen = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/ChatScreen.kt").readText()
        assertTrue(chatScreen.contains("LinkifiedMessageText("))

        val worldChatBar = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/WorldChatBar.kt").readText()
        assertTrue(worldChatBar.contains("LinkifiedMessageText("))

        val infoScreens = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/InfoScreens.kt").readText()
        assertTrue(infoScreens.contains("LinkifiedMessageText("))
    }
}
