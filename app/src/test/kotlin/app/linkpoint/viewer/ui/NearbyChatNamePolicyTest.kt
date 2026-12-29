package app.linkpoint.viewer.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.UUID

class NearbyChatNamePolicyTest {

    private val self = UUID(1, 1)
    private val other = UUID(2, 2)
    private val fallback = "Resident"

    private fun display(
        name: String?,
        senderId: UUID? = other,
        isObject: Boolean = false,
        canShowNames: Boolean,
    ): String = NearbyChatNamePolicy.displaySender(
        name = name,
        senderId = senderId,
        selfId = self,
        isObject = isObject,
        canShowNames = canShowNames,
        localizedFallback = fallback,
    )

    @Test
    fun otherResidentShownWhenGateOpenAndFallbackWhenHidden() {
        assertEquals("Ada Lovelace", display("Ada Lovelace", canShowNames = true))
        assertEquals(fallback, display("Ada Lovelace", canShowNames = false))
    }

    @Test
    fun selfAndObjectAreExemptWhileHidden() {
        assertEquals("Me Myself", display("Me Myself", senderId = self, canShowNames = false))
        assertEquals("Vendor Box", display("Vendor Box", isObject = true, canShowNames = false))
    }

    @Test
    fun blankAndNullNamesUseFallback() {
        assertEquals(fallback, display(null, canShowNames = true))
        assertEquals(fallback, display("   ", canShowNames = false))
    }

    @Test
    fun localizedFallbackIsHonoured() {
        assertEquals(
            "Residente",
            NearbyChatNamePolicy.displaySender(
                name = "Ada Lovelace",
                senderId = other,
                selfId = self,
                isObject = false,
                canShowNames = false,
                localizedFallback = "Residente",
            ),
        )
    }

    @Test
    fun inlineLinkSenderIsNullWhileHiddenForOtherResidents() {
        assertNull(
            NearbyChatNamePolicy.inlineLinkSender("Ada Lovelace", other, self, false, false),
        )
        assertEquals(
            "Ada Lovelace",
            NearbyChatNamePolicy.inlineLinkSender("Ada Lovelace", other, self, false, true),
        )
        assertEquals(
            "Me Myself",
            NearbyChatNamePolicy.inlineLinkSender("Me Myself", self, self, false, false),
        )
        assertEquals(
            "Vendor Box",
            NearbyChatNamePolicy.inlineLinkSender("Vendor Box", other, self, true, false),
        )
        assertNull(NearbyChatNamePolicy.inlineLinkSender("  ", other, self, false, true))
    }

    @Test
    fun mentionCandidatesSuppressedWhileHidden() {
        val candidates = listOf("Ada Lovelace", "Grace Hopper")
        assertEquals(candidates, NearbyChatNamePolicy.mentionCandidates(candidates, true))
        assertEquals(emptyList<String>(), NearbyChatNamePolicy.mentionCandidates(candidates, false))
    }
}
