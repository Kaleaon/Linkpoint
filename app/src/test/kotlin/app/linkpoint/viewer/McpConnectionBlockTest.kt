package app.linkpoint.viewer

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class McpConnectionBlockTest {

    @Test
    fun readyHttpBlockCarriesEverythingAnAgentNeeds() {
        val block = McpConnectionBlock.build(
            transport = McpConnectionBlock.TRANSPORT_HTTP,
            endpointUrl = "https://tunnel.example.org/mcp",
            bearerToken = "bearer-1234567890",
            tlsFingerprintSha256 = "AA:BB:CC",
            serverRunning = true,
        )
        assertTrue(block.contains("Status: READY"))
        assertTrue(block.contains("Endpoint: https://tunnel.example.org/mcp"))
        assertTrue(block.contains("Authorization: Bearer bearer-1234567890"))
        assertTrue(block.contains("TLS certificate SHA-256: AA:BB:CC"))
        assertTrue(block.contains("initialize"))
        assertTrue(block.contains("tools/list"))
        assertFalse(block.contains("Relay registration token"))
    }

    @Test
    fun readyRelayBlockCarriesBothTokensAndEnvelopeNote() {
        val block = McpConnectionBlock.build(
            transport = McpConnectionBlock.TRANSPORT_RELAY,
            endpointUrl = "wss://relay.example.org/relay/room?role=client",
            bearerToken = "bearer-1234567890",
            relayToken = "relay-0987654321",
            serverRunning = true,
        )
        assertTrue(block.contains("Status: READY"))
        // Shared relay block spec: the per-enable client token rides as
        // "Token:" and the agent presents it as the Bearer credential at
        // relay upgrade; the relay registration token never enters the block.
        assertTrue(block.contains("Token: bearer-1234567890"))
        assertTrue(block.contains("Authorization: Bearer <Token>"))
        assertTrue(block.contains("Relay: wss://relay.example.org/relay/room"))
        assertFalse(block.contains("relay-0987654321"))
    }

    @Test
    fun placeholderEndpointIsNotReadyAndSaysWhy() {
        val block = McpConnectionBlock.build(
            transport = McpConnectionBlock.TRANSPORT_RELAY,
            endpointUrl = "wss://your-relay.example.com/mcp-relay",
            bearerToken = "bearer-1234567890",
            relayToken = "relay-0987654321",
            serverRunning = true,
        )
        assertTrue(block.contains("Status: NOT READY YET"))
        assertTrue(block.contains("placeholder"))
        assertFalse(block.contains("Status: READY"))
    }

    @Test
    fun stoppedServerIsNotReadyButKeepsConfiguredValues() {
        val block = McpConnectionBlock.build(
            transport = McpConnectionBlock.TRANSPORT_HTTP,
            endpointUrl = "http://127.0.0.1:8765/mcp",
            bearerToken = "bearer-1234567890",
            serverRunning = false,
        )
        assertTrue(block.contains("Status: NOT READY YET"))
        assertTrue(block.contains("not started yet"))
        assertTrue(block.contains("not over the internet"))
        assertTrue(block.contains("Endpoint: http://127.0.0.1:8765/mcp"))
        assertTrue(block.contains("Authorization: Bearer bearer-1234567890"))
    }

    @Test
    fun blankTokenIsNotReadyAndNeverPrintsAnEmptyBearerLine() {
        val block = McpConnectionBlock.build(
            transport = McpConnectionBlock.TRANSPORT_HTTP,
            endpointUrl = "http://127.0.0.1:8765/mcp",
            bearerToken = "  ",
            serverRunning = true,
        )
        assertTrue(block.contains("Status: NOT READY YET"))
        assertTrue(block.contains("no Bearer token"))
        assertFalse(block.contains("Authorization: Bearer"))
    }

    @Test
    fun lanEndpointIsNotReadyForInternetAgent() {
        val block = McpConnectionBlock.build(
            transport = McpConnectionBlock.TRANSPORT_HTTP,
            endpointUrl = "https://192.168.1.40:8765/mcp",
            bearerToken = "bearer-1234567890",
            serverRunning = true,
        )
        assertTrue(block.contains("Status: NOT READY YET"))
        assertTrue(block.contains("not over the internet"))
        assertTrue(block.contains("Internet WSS Relay"))
        assertTrue(McpConnectionBlock.isLocalOnlyEndpoint("http://127.0.0.1:8765/mcp"))
        assertTrue(McpConnectionBlock.isLocalOnlyEndpoint("https://10.0.0.5:8765/mcp"))
        assertFalse(McpConnectionBlock.isLocalOnlyEndpoint("wss://relay.example.org/relay/room"))
    }

    @Test
    fun clientRelayEndpointFlipsAppRoleToClient() {
        assertTrue(
            McpConnectionBlock.clientRelayEndpoint(
                "wss://relay.example.org/relay/room123?role=app",
            ) == "wss://relay.example.org/relay/room123?role=client",
        )
        assertTrue(
            McpConnectionBlock.clientRelayEndpoint(
                "wss://relay.example.org/relay/room123",
            ) == "wss://relay.example.org/relay/room123?role=client",
        )
    }

    @Test
    fun placeholderDetectionCoversScreenStandIns() {
        assertTrue(McpConnectionBlock.isPlaceholderEndpoint(""))
        assertTrue(McpConnectionBlock.isPlaceholderEndpoint("https://<wifi-ip>:8765/mcp"))
        assertTrue(McpConnectionBlock.isPlaceholderEndpoint("https://your-tunnel.example.com/mcp"))
        assertFalse(McpConnectionBlock.isPlaceholderEndpoint("http://127.0.0.1:8765/mcp"))
        assertFalse(McpConnectionBlock.isPlaceholderEndpoint("wss://relay.example.org/relay/room"))
    }
}
