package app.linkpoint.core.tools

import app.linkpoint.core.model.Friend
import app.linkpoint.core.net.Messages
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class ContactSetsTest {
    private val aliceId = UUID.fromString("11111111-1111-1111-1111-111111111111")
    private val bobId = UUID.fromString("22222222-2222-2222-2222-222222222222")
    private val carolId = UUID.fromString("33333333-3333-3333-3333-333333333333")
    private val selfId = UUID.fromString("99999999-9999-9999-9999-999999999999")

    @Test
    fun resolveDefaultsForResidentInNoSet() {
        val resolved = ContactSets.resolve(ContactSetState.EMPTY, aliceId)
        assertTrue(resolved.sets.isEmpty())
        assertNull(resolved.primarySet)
        assertNull(resolved.colorArgb)
        assertNull(resolved.alias)
        assertTrue(resolved.shouldNotifyPresence)
        assertEquals("Alice Resident", resolved.displayName("Alice Resident"))
    }

    @Test
    fun multiSetColorAndAlertResolutionIsDeterministic() {
        val red = 0xFFC62828L
        val blue = 0xFF1565C0L
        var state = ContactSetState.EMPTY
        state = ContactSets.createSet(
            state = state,
            name = "Close Friends",
            colorArgb = red,
            notifyPresence = false,
            memberIds = listOf(aliceId, bobId),
            id = "set-close",
            now = 100L,
        )
        state = ContactSets.createSet(
            state = state,
            name = "Club Staff",
            colorArgb = blue,
            notifyPresence = true,
            memberIds = listOf(aliceId, carolId),
            id = "set-staff",
            now = 200L,
        )
        state = ContactSets.setAlias(state, aliceId, "DJ Ali")

        // Alice is in both Close Friends (first, red, notify=false) and Club Staff (second, blue, notify=true).
        // Color resolves deterministically from the first set; presence alert stays true because one set enables it.
        val alice = ContactSets.resolve(state, aliceId)
        assertEquals(listOf("set-close", "set-staff"), alice.sets.map { it.id })
        assertEquals("set-close", alice.primarySet?.id)
        assertEquals(red, alice.colorArgb)
        assertEquals("DJ Ali", alice.alias)
        assertEquals("DJ Ali", alice.displayName("Alice Resident"))
        assertTrue(alice.shouldNotifyPresence)

        // Bob is only in Close Friends (notify=false) -> presence alerts suppressed.
        val bob = ContactSets.resolve(state, bobId)
        assertEquals(red, bob.colorArgb)
        assertFalse(bob.shouldNotifyPresence)

        // Blocked resident never gets a Contact Set color override.
        val blockedAlice = ContactSets.resolve(state, aliceId, isBlocked = true)
        assertNull(blockedAlice.colorArgb)
        assertEquals("DJ Ali", blockedAlice.alias)
    }

    @Test
    fun multiSetAllMutedSuppressesPresenceAlerts() {
        var state = ContactSetState.EMPTY
        state = ContactSets.createSet(
            state = state,
            name = "Quiet A",
            notifyPresence = false,
            memberIds = listOf(aliceId),
            id = "a",
        )
        state = ContactSets.createSet(
            state = state,
            name = "Quiet B",
            notifyPresence = false,
            memberIds = listOf(aliceId),
            id = "b",
        )
        assertFalse(ContactSets.shouldNotifyPresence(state, aliceId))
        assertTrue(ContactSets.shouldNotifyPresence(state, bobId))
    }

    @Test
    fun defensiveDecodeHandlesCorruptOversizedAndInvalidData() {
        assertEquals(ContactSetState.EMPTY, ContactSets.decode(null))
        assertEquals(ContactSetState.EMPTY, ContactSets.decode(""))
        assertEquals(ContactSetState.EMPTY, ContactSets.decode("{not-valid-json"))

        val oversizedPayload = """
            {
              "schemaVersion": 99,
              "sets": [
                {
                  "id": "dup",
                  "name": "  ${"A".repeat(80)}\nLine2  ",
                  "colorArgb": 255,
                  "notifyPresence": false,
                  "sortByOnline": false,
                  "memberIds": [
                    "${aliceId.toString().uppercase()}",
                    "$aliceId",
                    "not-a-uuid",
                    "${Messages.NULL_UUID}"
                  ],
                  "createdAt": 0,
                  "updatedAt": -5
                },
                {
                  "id": "dup",
                  "name": "Duplicate ID Dropped",
                  "colorArgb": 123456
                },
                {
                  "id": "blank-name",
                  "name": "   ",
                  "colorArgb": 123456
                },
                {
                  "id": "zero-color",
                  "name": "Zero Color",
                  "colorArgb": 0
                }
              ],
              "aliases": {
                "${aliceId.toString().uppercase()}": "  ${"B".repeat(100)}  ",
                "bad-uuid": "Ignored",
                "$bobId": "   "
              }
            }
        """.trimIndent()

        val decoded = ContactSets.decode(oversizedPayload, now = 5000L)
        assertEquals(ContactSets.SCHEMA_VERSION, decoded.schemaVersion)
        assertEquals(2, decoded.sets.size)

        val first = decoded.sets[0]
        assertEquals("dup", first.id)
        assertEquals(ContactSets.MAX_SET_NAME_LENGTH, first.name.length)
        assertFalse(first.name.contains('\n'))
        // Opaque alpha enforced: 0xFF0000FF
        assertEquals(0xFF0000FFL, first.colorArgb)
        assertFalse(first.notifyPresence)
        assertFalse(first.sortByOnline)
        assertEquals(listOf(aliceId.toString()), first.memberIds)
        assertEquals(5000L, first.createdAt)
        assertEquals(5000L, first.updatedAt)

        val second = decoded.sets[1]
        assertEquals("zero-color", second.id)
        assertEquals(ContactSets.DEFAULT_COLOR_ARGB, second.colorArgb)

        assertEquals(1, decoded.aliases.size)
        assertEquals("B".repeat(ContactSets.MAX_ALIAS_LENGTH), decoded.aliases[aliceId.toString()])
    }

    @Test
    fun encodeDecodeRoundTripPreservesState() {
        var state = ContactSetState.EMPTY
        state = ContactSets.createSet(
            state = state,
            name = "Builders",
            colorArgb = 0xFF00838FL,
            notifyPresence = true,
            sortByOnline = false,
            memberIds = listOf(aliceId, bobId),
            id = "builders",
            now = 1234L,
        )
        state = ContactSets.setAlias(state, bobId, "Master Builder")
        val encoded = ContactSets.encode(state)
        val decoded = ContactSets.decode(encoded, now = 9999L)
        assertEquals(state, decoded)
    }

    @Test
    fun onlineBatchRecipientsFiltersOfflineSelfAndNullAndCapsCount() {
        val set = ContactSet(
            id = "staff",
            name = "Staff",
            memberIds = listOf(
                aliceId.toString(),
                bobId.toString(),
                carolId.toString(),
                selfId.toString(),
            ),
        )
        val friends = listOf(
            Friend(id = aliceId, name = "Alice", rightsGiven = 0, rightsHas = 0, online = true),
            Friend(id = bobId, name = "Bob", rightsGiven = 0, rightsHas = 0, online = false),
            Friend(id = carolId, name = "Carol", rightsGiven = 0, rightsHas = 0, online = true),
            Friend(id = selfId, name = "Self", rightsGiven = 0, rightsHas = 0, online = true),
            Friend(id = Messages.NULL_UUID, name = "Null", rightsGiven = 0, rightsHas = 0, online = true),
        )

        val recipients = ContactSets.onlineBatchRecipients(set, friends, selfId = selfId, maxCount = 10)
        assertEquals(listOf(aliceId, carolId), recipients.map { it.id })

        val capped = ContactSets.onlineBatchRecipients(set, friends, selfId = selfId, maxCount = 1)
        assertEquals(listOf(aliceId), capped.map { it.id })
    }
}
