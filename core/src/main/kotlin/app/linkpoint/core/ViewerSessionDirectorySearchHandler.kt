package app.linkpoint.core

import app.linkpoint.core.model.GridSearchDirectory
import app.linkpoint.core.model.GridSearchFilter
import app.linkpoint.core.model.GridSearchState
import app.linkpoint.core.model.GridSearchTab
import app.linkpoint.core.net.Incoming
import app.linkpoint.core.net.Messages
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID

/**
 * Internal domain delegate for Grid Directory Search queries, timeouts, and reply aggregation
 * owned by [ViewerSession].
 */
internal class ViewerSessionDirectorySearchHandler(
    private val session: ViewerSession,
) {
    fun searchDirectory(
        tab: GridSearchTab,
        query: String,
        includeGeneral: Boolean = true,
        includeModerate: Boolean = true,
        includeAdult: Boolean = false,
        placeCategory: Int = GridSearchDirectory.PLACE_CATEGORY_ANY,
        classifiedCategory: Long = GridSearchDirectory.CLASSIFIED_CATEGORY_ANY,
        regionFilter: String = "",
        queryStart: Int = 0,
    ) {
        searchDirectory(
            tab = tab,
            query = query,
            filter = GridSearchFilter(
                includeGeneral = includeGeneral,
                includeModerate = includeModerate,
                includeAdult = includeAdult,
                placeCategory = placeCategory,
                classifiedCategory = classifiedCategory.toInt(),
                queryStart = queryStart,
            ),
            queryStart = queryStart,
            regionFilter = regionFilter,
        )
    }

    fun searchDirectory(
        tab: GridSearchTab,
        query: String,
        filter: GridSearchFilter,
        queryStart: Int = filter.queryStart,
        regionFilter: String = "",
    ) {
        session.requireConnected()
        val q = query.trim()
        val sim = regionFilter.trim()
        val effectiveStart = queryStart.coerceAtLeast(0)
        val effectiveFilter = filter.copy(queryStart = effectiveStart).normalized()
        val qid = UUID.randomUUID()
        session.activeSearchQueryId = qid
        session._gridSearch.value = GridSearchState(
            queryId = qid,
            tab = tab,
            query = q,
            filter = effectiveFilter,
            queryStart = effectiveStart,
            hasMorePages = false,
            searching = true,
            hasSearched = false,
            timedOut = false,
            includeGeneral = effectiveFilter.includeGeneral,
            includeModerate = effectiveFilter.includeModerate,
            includeAdult = effectiveFilter.includeAdult,
            placeCategory = effectiveFilter.placeCategory,
            classifiedCategory = effectiveFilter.classifiedCategory.toLong(),
            regionFilter = sim,
            hasMore = false,
        )
        val c = session.circuit!!
        when (tab) {
            GridSearchTab.PLACES -> c.send(
                Messages.dirPlacesQuery(
                    agentId = session.agentId,
                    sessionId = session.sessionId,
                    queryId = qid,
                    queryText = q,
                    queryFlags = effectiveFilter.placesQueryFlags(),
                    category = effectiveFilter.placeCategory,
                    simName = sim,
                    queryStart = effectiveStart,
                ),
            )

            GridSearchTab.LAND_SALES -> c.send(
                Messages.dirLandQuery(
                    agentId = session.agentId,
                    sessionId = session.sessionId,
                    queryId = qid,
                    queryFlags = effectiveFilter.landQueryFlags(),
                    searchType = effectiveFilter.landType.searchType,
                    price = effectiveFilter.maxPrice ?: 0,
                    area = effectiveFilter.minArea ?: 0,
                    queryStart = effectiveStart,
                ),
            )

            GridSearchTab.PEOPLE -> c.send(
                Messages.dirPeopleQuery(
                    agentId = session.agentId,
                    sessionId = session.sessionId,
                    queryId = qid,
                    queryText = q,
                    queryFlags = GridSearchFilter.DFQ_PEOPLE,
                    queryStart = effectiveStart,
                ),
            )

            GridSearchTab.EVENTS -> c.send(
                Messages.dirEventsQuery(
                    agentId = session.agentId,
                    sessionId = session.sessionId,
                    queryId = qid,
                    queryText = effectiveFilter.formattedEventQueryText(q),
                    queryFlags = effectiveFilter.eventsQueryFlags(),
                    queryStart = effectiveStart,
                ),
            )

            GridSearchTab.GROUPS -> c.send(
                Messages.dirGroupsQuery(
                    agentId = session.agentId,
                    sessionId = session.sessionId,
                    queryId = qid,
                    queryText = q,
                    queryFlags = effectiveFilter.groupsQueryFlags(),
                    queryStart = effectiveStart,
                ),
            )

            GridSearchTab.CLASSIFIEDS -> c.send(
                Messages.dirClassifiedQuery(
                    agentId = session.agentId,
                    sessionId = session.sessionId,
                    queryId = qid,
                    queryText = q,
                    queryFlags = effectiveFilter.classifiedMaturityFlags(),
                    category = effectiveFilter.classifiedCategory.toLong(),
                    queryStart = effectiveStart,
                ),
            )
        }
        val _ = session.scope.launch {
            delay(session.gridSearchTimeoutMs)
            if (session.activeSearchQueryId == qid && session._gridSearch.value.searching) {
                session._gridSearch.update { it.copy(searching = false, hasSearched = true, timedOut = true) }
            }
        }
    }

    fun clearGridSearch() {
        session.activeSearchQueryId = null
        session._gridSearch.value = GridSearchState()
    }

    fun applyDirReply(m: Incoming) {
        when (m) {
            is Incoming.DirPlacesReply -> if (session.activeSearchQueryId == null || m.queryId == session.activeSearchQueryId) {
                session._gridSearch.update { st ->
                    val base = if (st.queryId == null || st.queryId == m.queryId) st.places else emptyList()
                    val combined = (base + m.results).distinctBy { it.parcelId }
                    val more = st.hasMore || st.hasMorePages || m.hasMore ||
                        combined.size >= GridSearchDirectory.pageSize(GridSearchTab.PLACES)
                    st.copy(
                        searching = false,
                        hasSearched = true,
                        timedOut = false,
                        hasMore = more,
                        hasMorePages = more,
                        places = combined,
                    )
                }
            }

            is Incoming.DirLandReply -> if (session.activeSearchQueryId == null || m.queryId == session.activeSearchQueryId) {
                session._gridSearch.update { st ->
                    val base = if (st.queryId == null || st.queryId == m.queryId) st.landSales else emptyList()
                    val filtered = if (st.query.isBlank()) {
                        m.results
                    } else {
                        m.results.filter { it.name.contains(st.query, ignoreCase = true) }
                    }
                    val combined = (base + filtered).distinctBy { it.parcelId }
                    val more = st.hasMore || st.hasMorePages || m.hasMore ||
                        m.results.size >= GridSearchDirectory.pageSize(GridSearchTab.LAND_SALES)
                    st.copy(
                        searching = false,
                        hasSearched = true,
                        timedOut = false,
                        hasMore = more,
                        hasMorePages = more,
                        landSales = combined,
                    )
                }
            }

            is Incoming.DirPeopleReply -> if (session.activeSearchQueryId == null || m.queryId == session.activeSearchQueryId) {
                session._gridSearch.update { st ->
                    val base = if (st.queryId == null || st.queryId == m.queryId) st.people else emptyList()
                    val combined = (base + m.results).distinctBy { it.agentId }
                    val more = st.hasMore || st.hasMorePages || m.hasMore ||
                        combined.size >= GridSearchDirectory.pageSize(GridSearchTab.PEOPLE)
                    st.copy(
                        searching = false,
                        hasSearched = true,
                        timedOut = false,
                        hasMore = more,
                        hasMorePages = more,
                        people = combined,
                    )
                }
            }

            is Incoming.DirEventsReply -> if (session.activeSearchQueryId == null || m.queryId == session.activeSearchQueryId) {
                session._gridSearch.update { st ->
                    val base = if (st.queryId == null || st.queryId == m.queryId) st.events else emptyList()
                    val combined = (base + m.results).distinctBy { it.eventId }
                    val more = st.hasMore || st.hasMorePages || m.hasMore ||
                        combined.size >= GridSearchDirectory.pageSize(GridSearchTab.EVENTS)
                    st.copy(
                        searching = false,
                        hasSearched = true,
                        timedOut = false,
                        hasMore = more,
                        hasMorePages = more,
                        events = combined,
                    )
                }
            }

            is Incoming.DirGroupsReply -> if (session.activeSearchQueryId == null || m.queryId == session.activeSearchQueryId) {
                val updates = m.results.filter { it.groupName.isNotBlank() }.associate { it.groupId to it.groupName }
                if (updates.isNotEmpty()) session.applyGroupNames(updates)
                session._gridSearch.update { st ->
                    val base = if (st.queryId == null || st.queryId == m.queryId) st.groups else emptyList()
                    val combined = (base + m.results).distinctBy { it.groupId }
                    val more = st.hasMore || st.hasMorePages || m.hasMore ||
                        combined.size >= GridSearchDirectory.pageSize(GridSearchTab.GROUPS)
                    st.copy(
                        searching = false,
                        hasSearched = true,
                        timedOut = false,
                        hasMore = more,
                        hasMorePages = more,
                        groups = combined,
                    )
                }
            }

            is Incoming.DirClassifiedReply -> if (session.activeSearchQueryId == null || m.queryId == session.activeSearchQueryId) {
                session._gridSearch.update { st ->
                    val base = if (st.queryId == null || st.queryId == m.queryId) st.classifieds else emptyList()
                    val combined = (base + m.results).distinctBy { it.classifiedId }
                    val more = st.hasMore || st.hasMorePages || m.hasMore ||
                        combined.size >= GridSearchDirectory.pageSize(GridSearchTab.CLASSIFIEDS)
                    st.copy(
                        searching = false,
                        hasSearched = true,
                        timedOut = false,
                        hasMore = more,
                        hasMorePages = more,
                        classifieds = combined,
                    )
                }
            }

            else -> Unit
        }
    }
}
