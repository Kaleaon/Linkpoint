package app.linkpoint.core

import app.linkpoint.core.model.ObjectInspectInfo
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.net.Incoming
import app.linkpoint.core.net.UrlConnectionHttp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import java.util.UUID

/**
 * Verifies [ViewerSession.handleObjectProperties] overwrites cached `touchName` and `sitName`
 * directly (so `llSetTouchText("")` and `llSetSitText("")` clear stale labels) while
 * [ViewerSession.handleObjectPropertiesFamily] continues to preserve cached labels.
 */
class ObjectPropertiesMergeTest {

    private val noopHttp = UrlConnectionHttp(EndpointPolicy.ALLOW_LOCAL)

    private fun withSession(block: (ViewerSession) -> Unit) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val session = createTestViewerSession(http = noopHttp, scope = scope)
            block(session)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun emptyTouchNameAndSitNameClearCachedLabelsWhilePreservingOtherFallbacks() = withSession { session ->
        val objectId = UUID(0x1000L, 1L)
        val ownerId = UUID(0x2000L, 1L)
        val creatorId = UUID(0x3000L, 1L)
        val groupId = UUID(0x4000L, 1L)
        val lastOwnerId = UUID(0x5000L, 1L)

        session.handleObjectProperties(
            Incoming.ObjectProperties(
                listOf(
                    ObjectInspectInfo(
                        objectId = objectId,
                        creatorId = creatorId,
                        ownerId = ownerId,
                        groupId = groupId,
                        lastOwnerId = lastOwnerId,
                        baseMask = 0x11L,
                        ownerMask = 0x22L,
                        groupMask = 0x33L,
                        everyoneMask = 0x44L,
                        nextOwnerMask = 0x55L,
                        saleType = 1,
                        salePrice = 25,
                        name = "Custom Console",
                        description = "Interactive terminal",
                        touchName = "Activate",
                        sitName = "Operate",
                    ),
                ),
            ),
        )

        val initial = session.objectProperties.value[objectId]
        assertNotNull(initial)
        assertEquals("Activate", initial!!.touchName)
        assertEquals("Operate", initial.sitName)

        // Incoming ObjectProperties with empty touchName/sitName (e.g. after llSetTouchText("") / llSetSitText("")).
        session.handleObjectProperties(
            Incoming.ObjectProperties(
                listOf(
                    ObjectInspectInfo(
                        objectId = objectId,
                        creatorId = null,
                        ownerId = null,
                        groupId = null,
                        lastOwnerId = null,
                        baseMask = 0L,
                        ownerMask = 0L,
                        groupMask = 0L,
                        everyoneMask = 0L,
                        nextOwnerMask = 0L,
                        saleType = 0,
                        salePrice = 0,
                        name = "",
                        description = "",
                        touchName = "",
                        sitName = "",
                    ),
                ),
            ),
        )

        val cleared = session.objectProperties.value[objectId]
        assertNotNull(cleared)
        assertEquals("", cleared!!.touchName)
        assertEquals("", cleared.sitName)
        assertEquals("", session.objectPropertiesFor(0L, objectId)?.touchName)
        assertEquals("", session.objectPropertiesFor(0L, objectId)?.sitName)
        // Other fields still retain fallback behavior.
        assertEquals("Custom Console", cleared.name)
        assertEquals("Interactive terminal", cleared.description)
        assertEquals(ownerId, cleared.ownerId)
        assertEquals(creatorId, cleared.creatorId)
        assertEquals(groupId, cleared.groupId)
        assertEquals(lastOwnerId, cleared.lastOwnerId)
        assertEquals(0x11L, cleared.baseMask)
        assertEquals(0x22L, cleared.ownerMask)
        assertEquals(0x33L, cleared.groupMask)
        assertEquals(0x44L, cleared.everyoneMask)
        assertEquals(0x55L, cleared.nextOwnerMask)
    }

    @Test
    fun touchNameAndSitNameUpdateIndependentlyAndAcceptWhitespaceOverwrite() = withSession { session ->
        val objectId = UUID(0x1000L, 2L)

        session.handleObjectProperties(
            Incoming.ObjectProperties(
                listOf(
                    ObjectInspectInfo(
                        objectId = objectId,
                        name = "Bench",
                        touchName = "Ring Bell",
                        sitName = "Relax",
                    ),
                ),
            ),
        )

        // Clear only touchName; keep sitName non-empty.
        session.handleObjectProperties(
            Incoming.ObjectProperties(
                listOf(
                    ObjectInspectInfo(
                        objectId = objectId,
                        name = "Bench",
                        touchName = "",
                        sitName = "Relax",
                    ),
                ),
            ),
        )
        assertEquals("", session.objectProperties.value[objectId]?.touchName)
        assertEquals("Relax", session.objectProperties.value[objectId]?.sitName)

        // Restore touchName and clear only sitName.
        session.handleObjectProperties(
            Incoming.ObjectProperties(
                listOf(
                    ObjectInspectInfo(
                        objectId = objectId,
                        name = "Bench",
                        touchName = "Knock",
                        sitName = "",
                    ),
                ),
            ),
        )
        assertEquals("Knock", session.objectProperties.value[objectId]?.touchName)
        assertEquals("", session.objectProperties.value[objectId]?.sitName)

        // Whitespace-only values overwrite directly without falling back to prior labels.
        session.handleObjectProperties(
            Incoming.ObjectProperties(
                listOf(
                    ObjectInspectInfo(
                        objectId = objectId,
                        name = "Bench",
                        touchName = "   ",
                        sitName = "  ",
                    ),
                ),
            ),
        )
        assertEquals("   ", session.objectProperties.value[objectId]?.touchName)
        assertEquals("  ", session.objectProperties.value[objectId]?.sitName)
    }

    @Test
    fun followUpObjectPropertiesFamilyPreservesNonEmptyTouchAndSitNames() = withSession { session ->
        val objectId = UUID(0x1000L, 3L)
        val ownerId = UUID(0x2000L, 3L)

        session.handleObjectProperties(
            Incoming.ObjectProperties(
                listOf(
                    ObjectInspectInfo(
                        objectId = objectId,
                        ownerId = ownerId,
                        name = "Portal",
                        description = "Old desc",
                        touchName = "Teleport",
                        sitName = "Ride",
                    ),
                ),
            ),
        )

        // ObjectPropertiesFamily omits touchName and sitName on the wire and must preserve cached values.
        session.handleObjectPropertiesFamily(
            Incoming.ObjectPropertiesFamily(
                requestFlags = 0L,
                objectId = objectId,
                ownerId = ownerId,
                groupId = UUID(0L, 0L),
                name = "Portal Updated",
                description = "New desc",
                baseMask = 0x7FFFFFFFL,
                ownerMask = 0x7FFFFFFFL,
                groupMask = 0x7FFFFFFFL,
                everyoneMask = 0x7FFFFFFFL,
                nextOwnerMask = 0x7FFFFFFFL,
                saleType = 0,
                salePrice = 0,
                lastOwnerId = UUID(0L, 0L),
            ),
        )
        session.flushPendingObjectMetadata()

        val updated = session.objectProperties.value[objectId]
        assertNotNull(updated)
        assertEquals("Portal Updated", updated!!.name)
        assertEquals("New desc", updated.description)
        assertEquals("Teleport", updated.touchName)
        assertEquals("Ride", updated.sitName)
    }
}
