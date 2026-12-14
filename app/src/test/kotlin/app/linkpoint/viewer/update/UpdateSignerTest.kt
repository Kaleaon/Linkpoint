package app.linkpoint.viewer.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateSignerTest {

    private fun sig(seed: String): ByteArray = seed.toByteArray(Charsets.UTF_8)

    // ---- sha256Hex ------------------------------------------------------

    @Test
    fun `sha256 hex is the known digest of the input`() {
        // SHA-256 of the empty input and of "abc" are fixed public vectors.
        assertEquals(
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            UpdateSigner.sha256Hex(ByteArray(0)),
        )
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            UpdateSigner.sha256Hex(sig("abc")),
        )
    }

    // ---- signaturesMatch --------------------------------------------------

    @Test
    fun `identical signer matches`() {
        assertTrue(
            UpdateSigner.signaturesMatch(
                installed = listOf(sig("linkpoint-key")),
                apk = listOf(sig("linkpoint-key")),
            ),
        )
    }

    @Test
    fun `different signer does not match`() {
        assertFalse(
            UpdateSigner.signaturesMatch(
                installed = listOf(sig("linkpoint-key")),
                apk = listOf(sig("someone-elses-key")),
            ),
        )
    }

    @Test
    fun `match is order-insensitive across multiple signers`() {
        assertTrue(
            UpdateSigner.signaturesMatch(
                installed = listOf(sig("key-a"), sig("key-b")),
                apk = listOf(sig("key-b"), sig("key-a")),
            ),
        )
    }

    @Test
    fun `a subset or superset of signers does not match`() {
        assertFalse(
            UpdateSigner.signaturesMatch(
                installed = listOf(sig("key-a")),
                apk = listOf(sig("key-a"), sig("key-b")),
            ),
        )
        assertFalse(
            UpdateSigner.signaturesMatch(
                installed = listOf(sig("key-a"), sig("key-b")),
                apk = listOf(sig("key-a")),
            ),
        )
    }

    @Test
    fun `an empty side never matches`() {
        assertFalse(UpdateSigner.signaturesMatch(emptyList(), listOf(sig("key-a"))))
        assertFalse(UpdateSigner.signaturesMatch(listOf(sig("key-a")), emptyList()))
        assertFalse(UpdateSigner.signaturesMatch(emptyList(), emptyList()))
    }

    @Test
    fun `duplicate certificates collapse to the same set`() {
        assertTrue(
            UpdateSigner.signaturesMatch(
                installed = listOf(sig("key-a"), sig("key-a")),
                apk = listOf(sig("key-a")),
            ),
        )
    }

    @Test
    fun `release signer rejects apk signed with a different or retired debug certificate`() {
        val releaseCert = sig("private-release-signing-cert")
        val retiredDebugCert = sig("retired-debug-keystore-cert")
        assertFalse(
            UpdateSigner.signaturesMatch(
                installed = listOf(releaseCert),
                apk = listOf(retiredDebugCert),
            ),
        )
        assertFalse(
            UpdateSigner.signaturesMatch(
                installed = listOf(retiredDebugCert),
                apk = listOf(releaseCert),
            ),
        )
    }
}
