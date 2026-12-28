package app.linkpoint.viewer

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalGridRuntimeTest {

    @After
    fun tearDown() {
        LocalGridRuntime.update(LocalGridStatus.Stopped)
    }

    @Test
    fun generateLocalSecretProducesSixteenCharacterRandomTokens() {
        val first = LocalGridService.generateLocalSecret()
        val second = LocalGridService.generateLocalSecret()
        assertEquals(16, first.length)
        assertEquals(16, second.length)
        assertTrue(first.all { it.isLetterOrDigit() })
        assertNotEquals(first, second)
    }

    @Test
    fun runtimeStoresSecretOnlyWhileHostingAndKeepsDeviceOnlyInviteCodeNull() {
        val secret = LocalGridService.generateLocalSecret()
        LocalGridRuntime.update(
            LocalGridStatus.Hosting(loginUrl = "http://127.0.0.1:19000/login", shareable = false, inviteCode = null),
            secret = secret,
        )
        val hosting = LocalGridRuntime.status.value as LocalGridStatus.Hosting
        assertNull(hosting.inviteCode)
        assertEquals(secret, LocalGridRuntime.activeSecret())

        LocalGridRuntime.update(LocalGridStatus.Stopped)
        assertNull(LocalGridRuntime.activeSecret())

        LocalGridRuntime.update(
            LocalGridStatus.Hosting(loginUrl = "http://192.168.1.10:19000/login", shareable = true, inviteCode = "12345678"),
            secret = "12345678",
        )
        assertEquals("12345678", LocalGridRuntime.activeSecret())

        LocalGridRuntime.update(LocalGridStatus.Failed("bind failed"))
        assertNull(LocalGridRuntime.activeSecret())
    }
}
