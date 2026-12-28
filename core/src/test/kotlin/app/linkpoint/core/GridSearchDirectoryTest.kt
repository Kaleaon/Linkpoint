package app.linkpoint.core

import app.linkpoint.core.login.Grid
import app.linkpoint.core.login.LoginClient
import app.linkpoint.core.login.LoginRequest
import app.linkpoint.core.mock.MockGrid
import app.linkpoint.core.model.DirClassifiedResult
import app.linkpoint.core.model.DirEventResult
import app.linkpoint.core.model.DirGroupResult
import app.linkpoint.core.model.DirPeopleResult
import app.linkpoint.core.model.DirPlaceResult
import app.linkpoint.core.model.GridSearchDirectory
import app.linkpoint.core.model.GridSearchPlaceCategory
import app.linkpoint.core.model.GridSearchTab
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.net.Incoming
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.UrlConnectionHttp
import app.linkpoint.core.net.WireReader
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class GridSearchDirectoryTest {

    @Test
    fun encodeQueryFlagsEncodesMaturityBitmasksPerTab() {
        // Places, Events, Groups use DFQ_BASE + DFQ_INC_* bits.
        for (tab in listOf(GridSearchTab.PLACES, GridSearchTab.EVENTS, GridSearchTab.GROUPS)) {
            assertEquals(
                GridSearchDirectory.DFQ_BASE or GridSearchDirectory.DFQ_INC_PG or GridSearchDirectory.DFQ_INC_MATURE,
                GridSearchDirectory.encodeQueryFlags(tab, includeGeneral = true, includeModerate = true, includeAdult = false),
            )
            assertEquals(
                GridSearchDirectory.DFQ_BASE or GridSearchDirectory.DFQ_INC_PG or GridSearchDirectory.DFQ_INC_MATURE or GridSearchDirectory.DFQ_INC_ADULT,
                GridSearchDirectory.encodeQueryFlags(tab, includeGeneral = true, includeModerate = true, includeAdult = true),
            )
            assertEquals(
                GridSearchDirectory.DFQ_BASE or GridSearchDirectory.DFQ_INC_ADULT,
                GridSearchDirectory.encodeQueryFlags(tab, includeGeneral = false, includeModerate = false, includeAdult = true),
            )
        }

        // Classifieds uses CLASSIFIED_QUERY_INC_* bits.
        assertEquals(
            GridSearchDirectory.CLASSIFIED_QUERY_INC_PG or GridSearchDirectory.CLASSIFIED_QUERY_INC_MATURE,
            GridSearchDirectory.encodeQueryFlags(
                GridSearchTab.CLASSIFIEDS,
                includeGeneral = true,
                includeModerate = true,
                includeAdult = false,
            ),
        )
        assertEquals(
            GridSearchDirectory.CLASSIFIED_QUERY_INC_PG or
                GridSearchDirectory.CLASSIFIED_QUERY_INC_MATURE or
                GridSearchDirectory.CLASSIFIED_QUERY_INC_ADULT,
            GridSearchDirectory.encodeQueryFlags(
                GridSearchTab.CLASSIFIEDS,
                includeGeneral = true,
                includeModerate = true,
                includeAdult = true,
            ),
        )

        // People ignores maturity bits and uses DFQ_PEOPLE.
        assertEquals(
            GridSearchDirectory.DFQ_PEOPLE,
            GridSearchDirectory.encodeQueryFlags(
                GridSearchTab.PEOPLE,
                includeGeneral = false,
                includeModerate = false,
                includeAdult = true,
            ),
        )
    }

    @Test
    fun paginationHelpersComputeOffsetsAndPageNumbers() {
        assertEquals(100, GridSearchDirectory.pageSize(GridSearchTab.PLACES))
        assertEquals(100, GridSearchDirectory.pageSize(GridSearchTab.EVENTS))
        assertEquals(100, GridSearchDirectory.pageSize(GridSearchTab.GROUPS))
        assertEquals(100, GridSearchDirectory.pageSize(GridSearchTab.PEOPLE))
        assertEquals(16, GridSearchDirectory.pageSize(GridSearchTab.CLASSIFIEDS))

        assertEquals(100, GridSearchDirectory.nextQueryStart(0, GridSearchTab.PLACES))
        assertEquals(200, GridSearchDirectory.nextQueryStart(100, GridSearchTab.PLACES))
        assertEquals(0, GridSearchDirectory.previousQueryStart(100, GridSearchTab.PLACES))
        assertEquals(0, GridSearchDirectory.previousQueryStart(0, GridSearchTab.PLACES))

        assertEquals(16, GridSearchDirectory.nextQueryStart(0, GridSearchTab.CLASSIFIEDS))
        assertEquals(32, GridSearchDirectory.nextQueryStart(16, GridSearchTab.CLASSIFIEDS))
        assertEquals(16, GridSearchDirectory.previousQueryStart(32, GridSearchTab.CLASSIFIEDS))

        assertEquals(1, GridSearchDirectory.pageNumber(0, GridSearchTab.PLACES))
        assertEquals(2, GridSearchDirectory.pageNumber(100, GridSearchTab.PLACES))
        assertEquals(3, GridSearchDirectory.pageNumber(32, GridSearchTab.CLASSIFIEDS))
        assertEquals(GridSearchPlaceCategory.ARTS, GridSearchPlaceCategory.fromId(3))
        assertEquals(GridSearchPlaceCategory.ANY, GridSearchPlaceCategory.fromId(999))
    }

    @Test
    fun dirQueryBuildersEncodeFiltersCategoryRegionAndQueryStart() {
        val agentId = UUID.randomUUID()
        val sessionId = UUID.randomUUID()
        val queryId = UUID.randomUUID()

        val placesFlags = GridSearchDirectory.encodeQueryFlags(
            GridSearchTab.PLACES,
            includeGeneral = false,
            includeModerate = true,
            includeAdult = true,
        )
        val placesPacket = Messages.dirPlacesQuery(
            agentId = agentId,
            sessionId = sessionId,
            queryId = queryId,
            queryText = "jazz",
            queryFlags = placesFlags,
            category = GridSearchPlaceCategory.ARTS.id,
            simName = "Ahern",
            queryStart = 100,
        )
        val pr = WireReader(placesPacket.body)
        assertEquals(agentId, pr.uuid())
        assertEquals(sessionId, pr.uuid())
        assertEquals(queryId, pr.uuid())
        assertEquals("jazz", pr.str1())
        assertEquals(placesFlags, pr.u32())
        assertEquals(GridSearchPlaceCategory.ARTS.id and 0xFF, pr.u8())
        assertEquals("Ahern", pr.str1())
        assertEquals(100, pr.s32())

        val classifiedFlags = GridSearchDirectory.encodeQueryFlags(
            GridSearchTab.CLASSIFIEDS,
            includeGeneral = true,
            includeModerate = false,
            includeAdult = true,
        )
        val classifiedPacket = Messages.dirClassifiedQuery(
            agentId = agentId,
            sessionId = sessionId,
            queryId = queryId,
            queryText = "shop",
            queryFlags = classifiedFlags,
            category = 4L,
            queryStart = 16,
        )
        val cr = WireReader(classifiedPacket.body)
        assertEquals(agentId, cr.uuid())
        assertEquals(sessionId, cr.uuid())
        assertEquals(queryId, cr.uuid())
        assertEquals("shop", cr.str1())
        assertEquals(classifiedFlags, cr.u32())
        assertEquals(4L, cr.u32())
        assertEquals(16, cr.s32())
    }

    @Test
    fun sessionSearchPaginationZeroResultsAndClearReset() = runBlocking<Unit> {
        MockGrid().start().use { grid ->
            val http = UrlConnectionHttp(EndpointPolicy.ALLOW_LOCAL)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val login = LoginClient.login(
                    http,
                    LoginRequest(Grid("mock", "Mock", grid.loginUrl), "Search Tester", "pw", deviceId = "grid-search-test"),
                )
                val session = ViewerSession(http, scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
                session.connect(login)

                // Initial state has not searched yet.
                assertFalse(session.gridSearch.value.hasSearched)
                assertFalse(session.gridSearch.value.hasMore)
                assertEquals(0, session.gridSearch.value.queryStart)

                // Page 1 places search with filters.
                session.searchDirectory(
                    tab = GridSearchTab.PLACES,
                    query = "jazz",
                    includeGeneral = true,
                    includeModerate = true,
                    includeAdult = false,
                    placeCategory = GridSearchPlaceCategory.ARTS.id,
                    regionFilter = "Ahern",
                    queryStart = 0,
                )
                val qidPage1 = session.gridSearch.value.queryId!!
                assertTrue(session.gridSearch.value.searching)
                assertFalse(session.gridSearch.value.hasSearched)
                assertEquals(GridSearchPlaceCategory.ARTS.id, session.gridSearch.value.placeCategory)
                assertEquals("Ahern", session.gridSearch.value.regionFilter)

                // Full page (100 items) sets hasSearched = true and hasMore = true.
                val page1Places = List(100) { idx ->
                    DirPlaceResult(UUID(1L, idx.toLong() + 1L), "Jazz Club #$idx", false, false, 100f - idx)
                }
                session.applyDirReply(Incoming.DirPlacesReply(qidPage1, page1Places))
                assertFalse(session.gridSearch.value.searching)
                assertTrue(session.gridSearch.value.hasSearched)
                assertTrue(session.gridSearch.value.hasMore)
                assertEquals(100, session.gridSearch.value.places.size)

                // Advancing to page 2 replaces page 1 results and preserves active filters.
                session.searchDirectory(
                    tab = GridSearchTab.PLACES,
                    query = "jazz",
                    includeGeneral = true,
                    includeModerate = true,
                    includeAdult = false,
                    placeCategory = GridSearchPlaceCategory.ARTS.id,
                    regionFilter = "Ahern",
                    queryStart = GridSearchDirectory.nextQueryStart(0, GridSearchTab.PLACES),
                )
                val qidPage2 = session.gridSearch.value.queryId!!
                assertEquals(100, session.gridSearch.value.queryStart)
                assertTrue(session.gridSearch.value.places.isEmpty())

                val page2Places = listOf(DirPlaceResult(UUID(2L, 1L), "Harbor Jazz Pavilion", true, false, 45f))
                session.applyDirReply(Incoming.DirPlacesReply(qidPage2, page2Places))
                assertFalse(session.gridSearch.value.searching)
                assertTrue(session.gridSearch.value.hasSearched)
                assertFalse(session.gridSearch.value.hasMore)
                assertEquals(listOf("Harbor Jazz Pavilion"), session.gridSearch.value.places.map { it.name })

                // Zero-result group search marks hasSearched = true and hasMore = false.
                session.searchDirectory(GridSearchTab.GROUPS, "nonexistent-group")
                val qidGroups = session.gridSearch.value.queryId!!
                session.applyDirReply(Incoming.DirGroupsReply(qidGroups, emptyList()))
                assertFalse(session.gridSearch.value.searching)
                assertTrue(session.gridSearch.value.hasSearched)
                assertFalse(session.gridSearch.value.hasMore)
                assertTrue(session.gridSearch.value.groups.isEmpty())

                // Classifieds full page (16 items) sets hasMore = true.
                session.searchDirectory(GridSearchTab.CLASSIFIEDS, "boots", classifiedCategory = 1L)
                val qidClassifieds = session.gridSearch.value.queryId!!
                val classifieds = List(16) { idx ->
                    DirClassifiedResult(UUID(3L, idx.toLong() + 1L), "Boots #$idx", 0L, 0L, 50)
                }
                session.applyDirReply(Incoming.DirClassifiedReply(qidClassifieds, classifieds))
                assertTrue(session.gridSearch.value.hasSearched)
                assertTrue(session.gridSearch.value.hasMore)

                // Events and People replies also set hasSearched = true.
                session.searchDirectory(GridSearchTab.EVENTS, "concert")
                session.applyDirReply(
                    Incoming.DirEventsReply(
                        session.gridSearch.value.queryId!!,
                        listOf(DirEventResult(UUID.randomUUID(), "Live Jazz", 10L, "Tonight", 100L, 0L)),
                    ),
                )
                assertTrue(session.gridSearch.value.hasSearched)
                assertFalse(session.gridSearch.value.hasMore)

                session.searchPeople("Mock")
                session.applyDirReply(
                    Incoming.DirPeopleReply(
                        session.gridSearch.value.queryId!!,
                        listOf(DirPeopleResult(UUID.randomUUID(), "Mock", "Resident", true)),
                    ),
                )
                assertTrue(session.gridSearch.value.hasSearched)
                assertEquals(1, session.gridSearch.value.people.size)

                // Clearing resets results, queryStart, and hasSearched.
                session.clearGridSearch()
                val cleared = session.gridSearch.value
                assertNull(cleared.queryId)
                assertEquals("", cleared.query)
                assertEquals(0, cleared.queryStart)
                assertFalse(cleared.searching)
                assertFalse(cleared.hasSearched)
                assertFalse(cleared.hasMore)
                assertTrue(cleared.places.isEmpty())
                assertTrue(cleared.people.isEmpty())

                session.logout()
            } finally {
                scope.cancel()
            }
        }
    }
}
