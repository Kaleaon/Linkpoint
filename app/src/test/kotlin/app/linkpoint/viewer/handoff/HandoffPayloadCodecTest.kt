package app.linkpoint.viewer.handoff

import app.linkpoint.viewer.LoginUi
import app.linkpoint.viewer.ui.LoginRecoveryUiLogic
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HandoffPayloadCodecTest {
    @Test
    fun `round-trip encoding preserves navigation, region, and local release token under 4KB`() {
        val serviceId = HandoffNonceUtil.generateServiceId()
        val nonce = HandoffNonceUtil.generateNonce()
        val payload = HandoffPayload(
            tab = "world",
            moreScreen = "events",
            gridKey = "agni",
            regionName = "Ahern",
            x = 128,
            y = 140,
            z = 27,
            localServiceId = serviceId,
            localNonce = nonce,
        )

        val encoded = HandoffPayloadCodec.encodeToMap(payload)
        assertTrue(
            "Serialized handoff payload must stay under 4KB, was ${HandoffPayloadCodec.serializedByteSize(encoded)} bytes",
            HandoffPayloadCodec.serializedByteSize(encoded) < HandoffPayloadCodec.MAX_PAYLOAD_BYTES,
        )
        assertTrue(encoded.keys.all { it in HandoffPayloadCodec.ALLOWED_KEYS })

        val decoded = HandoffPayloadCodec.decodeFromMap(encoded)
        assertNotNull(decoded)
        assertEquals("WORLD", decoded!!.tab)
        assertEquals("EVENTS", decoded.moreScreen)
        assertEquals("agni", decoded.gridKey)
        assertEquals("Ahern", decoded.regionName)
        assertEquals(128, decoded.x)
        assertEquals(140, decoded.y)
        assertEquals(27, decoded.z)
        assertEquals(serviceId, decoded.localServiceId)
        assertEquals(nonce, decoded.localNonce)
        assertTrue(decoded.hasLocalReleaseToken)
    }

    @Test
    fun `payload serialization enforces 4KB cap and excludes PII or credential keys`() {
        val longRegion = "A".repeat(600)
        val payload = HandoffPayload(
            tab = "CHAT",
            gridKey = "custom_grid_" + "x".repeat(200),
            regionName = longRegion,
            x = 999,
            y = -50,
            z = 99999,
            localServiceId = HandoffNonceUtil.generateServiceId(),
            localNonce = HandoffNonceUtil.generateNonce(),
        )

        val encoded = HandoffPayloadCodec.encodeToMap(payload)
        val bytes = HandoffPayloadCodec.serializedByteSize(encoded)
        assertTrue("Expected < 4096 bytes, got $bytes", bytes < HandoffPayloadCodec.MAX_PAYLOAD_BYTES)

        val forbiddenSubstrings = listOf("password", "secret", "avatar", "username", "session_id", "mfa")
        for (key in encoded.keys) {
            val lower = key.lowercase()
            assertFalse("Unexpected sensitive key in handoff payload: $key", forbiddenSubstrings.any { it in lower })
        }

        // Extra unknown/PII keys injected into a map must be ignored on decode.
        val polluted = encoded.toMutableMap().apply {
            put("avatar_name", "Secret Resident")
            put("password", "hunter2")
        }
        val decoded = HandoffPayloadCodec.decodeFromMap(polluted)
        assertNotNull(decoded)
        assertEquals(255, decoded!!.x)
        assertEquals(0, decoded.y)
        assertEquals(4095, decoded.z)
    }

    @Test
    fun `web fallback URL encodes canonical maps secondlife SLURL`() {
        val payload = HandoffPayload(
            regionName = "Helping Haven Gateway",
            x = 42,
            y = 109,
            z = 26,
        )
        assertEquals(
            "https://maps.secondlife.com/secondlife/Helping%20Haven%20Gateway/42/109/26",
            HandoffPayloadCodec.buildWebFallbackUrl(payload),
        )
        assertNull(HandoffPayloadCodec.buildWebFallbackUrl(HandoffPayload(regionName = null)))
    }

    @Test
    fun `nonce utility generates unique tokens and compares in constant time`() {
        val firstId = HandoffNonceUtil.generateServiceId()
        val secondId = HandoffNonceUtil.generateServiceId()
        val firstNonce = HandoffNonceUtil.generateNonce()
        val secondNonce = HandoffNonceUtil.generateNonce()

        assertTrue(firstId.startsWith("lp-ho-"))
        assertNotEquals(firstId, secondId)
        assertNotEquals(firstNonce, secondNonce)
        assertTrue(HandoffNonceUtil.constantTimeEquals(firstNonce, firstNonce))
        assertFalse(HandoffNonceUtil.constantTimeEquals(firstNonce, secondNonce))
        assertFalse(HandoffNonceUtil.constantTimeEquals(firstNonce, ""))
        assertFalse(HandoffNonceUtil.constantTimeEquals("", firstNonce))
    }

    @Test
    fun `login recovery logic shows guided retry only for already_logged_in failures`() {
        assertTrue(
            LoginRecoveryUiLogic.shouldShowAlreadyLoggedInRetry(
                LoginUi.Failed(message = "Already logged in", code = "already_logged_in"),
            ),
        )
        assertFalse(
            LoginRecoveryUiLogic.shouldShowAlreadyLoggedInRetry(
                LoginUi.Failed(message = "Bad credentials", code = "bad_credentials"),
            ),
        )
        assertFalse(LoginRecoveryUiLogic.shouldShowAlreadyLoggedInRetry(LoginUi.Idle))
    }
}
