package app.linkpoint.viewer.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.EstateAccessDeltaFlags
import app.linkpoint.core.model.EstateAccessState
import app.linkpoint.core.model.EstateSettingsState
import app.linkpoint.core.model.NearbyAvatar
import app.linkpoint.core.model.ParcelInfo
import app.linkpoint.core.model.RegionFlags
import app.linkpoint.core.model.RegionInfo
import app.linkpoint.core.net.Circuit
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.net.Incoming
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.PacketCodec
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class EstateAdminTabsComposeRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val testScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var activeCircuit: Circuit? = null
    private var receiverSocket: DatagramSocket? = null

    private val selfId = UUID.fromString("11111111-1111-1111-1111-111111111111")
    private val otherId = UUID.fromString("22222222-2222-2222-2222-222222222222")
    private val grieferId = UUID.fromString("33333333-3333-3333-3333-333333333333")

    @After
    fun tearDown() {
        activeCircuit?.close()
        activeCircuit = null
        receiverSocket?.close()
        receiverSocket = null
        testScope.cancel()
    }

    @Suppress("UNCHECKED_CAST")
    private fun configureSession(
        session: ViewerSession,
        connected: Boolean,
        agentId: UUID = selfId,
        region: RegionInfo,
        accessState: EstateAccessState = EstateAccessState(),
        settingsState: EstateSettingsState = EstateSettingsState(),
        nearby: List<NearbyAvatar> = emptyList(),
        knownNames: Map<UUID, String> = emptyMap(),
    ): DatagramSocket? {
        val stateField = ViewerSession::class.java.getDeclaredField("_state")
        stateField.isAccessible = true
        (stateField.get(session) as MutableStateFlow<ConnectionState>).value =
            if (connected) ConnectionState.CONNECTED else ConnectionState.DISCONNECTED

        val agentField = ViewerSession::class.java.getDeclaredField("agentIdBacking")
        agentField.isAccessible = true
        agentField.set(session, agentId)

        val sessionIdField = ViewerSession::class.java.getDeclaredField("sessionIdBacking")
        sessionIdField.isAccessible = true
        sessionIdField.set(session, UUID.fromString("99999999-9999-9999-9999-999999999999"))

        val regionField = ViewerSession::class.java.getDeclaredField("_region")
        regionField.isAccessible = true
        (regionField.get(session) as MutableStateFlow<RegionInfo?>).value = region

        val accessField = ViewerSession::class.java.getDeclaredField("_estateAccess")
        accessField.isAccessible = true
        (accessField.get(session) as MutableStateFlow<EstateAccessState>).value = accessState

        val settingsField = ViewerSession::class.java.getDeclaredField("_estateSettings")
        settingsField.isAccessible = true
        (settingsField.get(session) as MutableStateFlow<EstateSettingsState>).value = settingsState

        val nearbyField = ViewerSession::class.java.getDeclaredField("_nearby")
        nearbyField.isAccessible = true
        (nearbyField.get(session) as MutableStateFlow<List<NearbyAvatar>>).value = nearby

        val namesField = ViewerSession::class.java.getDeclaredField("_knownNames")
        namesField.isAccessible = true
        (namesField.get(session) as MutableStateFlow<Map<UUID, String>>).value = knownNames

        val circuitField = ViewerSession::class.java.getDeclaredField("circuit")
        circuitField.isAccessible = true
        activeCircuit?.close()
        receiverSocket?.close()

        val sock = if (connected) {
            DatagramSocket(0, InetAddress.getByName("127.0.0.1")).apply {
                soTimeout = 3_000
            }
        } else {
            null
        }
        receiverSocket = sock
        activeCircuit = if (sock != null) {
            Circuit(
                scope = testScope,
                remote = InetSocketAddress("127.0.0.1", sock.localPort),
                endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
            ).apply { start() }
        } else {
            null
        }
        circuitField.set(session, activeCircuit)
        return sock
    }

    private fun sampleParcel() = ParcelInfo(
        localId = 1,
        name = "Aurelia Plaza",
        description = "Private estate parcel",
        areaSqm = 4096,
        ownerId = otherId,
        maxPrims = 1000,
        totalPrims = 120,
        musicUrl = "",
        mediaUrl = "",
        parcelFlags = 0L,
    )

    @Test
    fun estateToolsRendersAllFourTabsAndDisablesWriteActionsForNonManagers() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val _ = configureSession(
            session = app.host.session,
            connected = true,
            region = RegionInfo(
                name = "Aurelia Private Estate",
                access = 21,
                handle = 1L,
                simOwner = otherId,
                isEstateManager = false,
                regionFlags = RegionFlags.BLOCK_TERRAFORM or RegionFlags.DISABLE_SCRIPTS,
                maxAgents = 40,
                objectBonusFactor = 1.5f,
            ),
            accessState = EstateAccessState(
                estateId = 42L,
                bannedAgents = listOf(grieferId),
                loaded = true,
            ),
            settingsState = EstateSettingsState(
                estateId = 42L,
                estateName = "Aurelia Private Estate",
                estateFlags = RegionFlags.EXTERNALLY_VISIBLE,
                loaded = true,
            ),
            knownNames = mapOf(grieferId to "Vex Nightshade"),
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    EstateToolsSection(
                        host = app.host,
                        parcel = sampleParcel(),
                        onFeedback = {},
                    )
                }
            }
        }

        // Read-only banner visible for non-managers
        val _ = composeRule.onNodeWithTag("estate_admin_read_only_banner").performScrollTo().assertIsDisplayed()

        // All 4 tabs render with >= 48dp touch targets
        val _ = composeRule.onNodeWithTag("estate_admin_tab_access").performScrollTo().assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithTag("estate_admin_tab_region").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithTag("estate_admin_tab_debug").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithTag("estate_admin_tab_estate").assertIsDisplayed().assertHeightIsAtLeast(48.dp)

        // Access tab write actions disabled
        val _ = composeRule.onNodeWithText("Vex Nightshade").performScrollTo().assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("estate_access_remove_$grieferId").assertIsNotEnabled()
        val _ = composeRule.onNodeWithTag("estate_action_tp_home_all_btn").performScrollTo().assertIsNotEnabled()
        val _ = composeRule.onNodeWithTag("estate_action_kick_estate_btn").performScrollTo().assertIsNotEnabled()

        // Region tab write actions disabled
        val _ = composeRule.onNodeWithTag("estate_admin_tab_region").performScrollTo().performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("estate_region_apply_btn").performScrollTo().assertIsNotEnabled()

        // Debug tab write actions disabled
        val _ = composeRule.onNodeWithTag("estate_admin_tab_debug").performScrollTo().performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("estate_debug_apply_btn").performScrollTo().assertIsNotEnabled()

        // Estate tab write actions disabled
        val _ = composeRule.onNodeWithTag("estate_admin_tab_estate").performScrollTo().performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("estate_setting_apply_btn").performScrollTo().assertIsNotEnabled()
    }

    @Test
    fun estateToolsEnablesControlsAndConfirmsDestructiveActionsForManagers() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val _ = configureSession(
            session = app.host.session,
            connected = true,
            region = RegionInfo(
                name = "Aurelia Private Estate",
                access = 21,
                handle = 1L,
                simOwner = otherId,
                isEstateManager = true,
                regionFlags = RegionFlags.DISABLE_SCRIPTS,
                maxAgents = 50,
                objectBonusFactor = 1.0f,
            ),
            accessState = EstateAccessState(estateId = 42L, loaded = true),
            settingsState = EstateSettingsState(estateId = 42L, estateName = "Aurelia Private Estate", loaded = true),
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    EstateToolsSection(
                        host = app.host,
                        parcel = sampleParcel(),
                        onFeedback = {},
                    )
                }
            }
        }

        composeRule.onNodeWithTag("estate_admin_read_only_banner").assertDoesNotExist()
        val _ = composeRule.onNodeWithTag("estate_action_tp_home_all_btn").performScrollTo().assertIsEnabled().performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("estate_tp_home_all_confirm_btn").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("estate_tp_home_all_dismiss_btn").performClick()
        composeRule.waitForIdle()

        // Debug tab confirms before disabling scripts
        val _ = composeRule.onNodeWithTag("estate_admin_tab_debug").performScrollTo().performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("estate_debug_apply_btn").performScrollTo().assertIsEnabled().performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("estate_debug_confirm_btn").assertIsDisplayed()
    }

    @Test
    fun radarHidesEstateBanForRegularResidents() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val _ = configureSession(
            session = app.host.session,
            connected = true,
            region = RegionInfo(
                name = "Public Sandbox",
                access = 13,
                handle = 1L,
                simOwner = otherId,
                isEstateManager = false,
            ),
            nearby = listOf(
                NearbyAvatar(id = grieferId, name = "Vex Nightshade", x = 128, y = 128, z = 25, distance = 12.0),
            ),
            knownNames = mapOf(grieferId to "Vex Nightshade"),
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                RadarScreen(host = app.host)
            }
        }

        val _ = composeRule.onNodeWithTag("radar_row_$grieferId").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("radar_moderation_toggle_$grieferId").performScrollTo().performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("radar_moderation_bar_$grieferId").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("radar_action_estate_ban").assertDoesNotExist()
    }

    @Test
    fun radarShowsEstateBanForEstateManagersAndSendsEstateAccessDeltaAfterConfirmation() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val sock = configureSession(
            session = app.host.session,
            connected = true,
            region = RegionInfo(
                name = "Aurelia Private Estate",
                access = 21,
                handle = 1L,
                simOwner = otherId,
                isEstateManager = true,
            ),
            nearby = listOf(
                NearbyAvatar(id = grieferId, name = "Vex Nightshade", x = 128, y = 128, z = 25, distance = 12.0),
            ),
            knownNames = mapOf(grieferId to "Vex Nightshade"),
        )!!

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                RadarScreen(host = app.host)
            }
        }

        val _ = composeRule.onNodeWithTag("radar_row_$grieferId").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("radar_moderation_toggle_$grieferId").performScrollTo().performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("radar_action_estate_ban").performScrollTo().assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("radar_estate_ban_confirm_btn").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        // Verify UDP EstateOwnerMessage("estateaccessdelta", ...) was transmitted
        var receivedDelta: Incoming.EstateOwnerMessage? = null
        val buf = ByteArray(4096)
        val deadline = System.currentTimeMillis() + 3_000L
        while (System.currentTimeMillis() < deadline && receivedDelta == null) {
            val dp = DatagramPacket(buf, buf.size)
            sock.receive(dp)
            val pkt = PacketCodec.decode(dp.data, dp.length)
            if (pkt.messageId == Msg.EstateOwnerMessage) {
                val decoded = Messages.parse(pkt.messageId, pkt.body) as? Incoming.EstateOwnerMessage
                if (decoded?.method == "estateaccessdelta") {
                    receivedDelta = decoded
                }
            }
        }
        assertNotNull("Expected estateaccessdelta UDP packet after Radar Estate Ban confirmation", receivedDelta)
        assertEquals(
            listOf(selfId.toString(), EstateAccessDeltaFlags.BANNED_AGENT_ADD.toString(), grieferId.toString()),
            receivedDelta!!.params,
        )
    }
}
