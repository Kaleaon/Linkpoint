package app.linkpoint.viewer.ui.components

import app.linkpoint.core.model.GridSearchState
import app.linkpoint.core.model.GridSearchTab
import kotlinx.coroutines.CancellationException

/**
 * Shared state contract for asynchronous data loading across viewer screens.
 *
 * Distinguishes pre-load [Idle], active [Loading], non-empty [Loaded], zero-match [Empty],
 * [TimedOut], and failure [Error] states so UI surfaces never conflate errors or timeouts
 * with empty data.
 */
sealed interface AsyncLoadState<out T> {
    data object Idle : AsyncLoadState<Nothing>

    data class Loading(val label: String? = null) : AsyncLoadState<Nothing>

    data class Loaded<out T>(val data: T) : AsyncLoadState<T>

    data class Empty(val message: String? = null) : AsyncLoadState<Nothing>

    data class TimedOut(val message: String? = null) : AsyncLoadState<Nothing>

    data class Error(val message: String? = null) : AsyncLoadState<Nothing>
}

/**
 * Shared state contract for user-initiated asynchronous actions (e.g. saving properties,
 * voice moderation, starting voice calls, or copying and wearing object contents).
 */
sealed interface AsyncActionFeedback {
    data object Idle : AsyncActionFeedback

    data class Running(val label: String? = null) : AsyncActionFeedback

    data class Success(val message: String) : AsyncActionFeedback

    data class Error(val message: String) : AsyncActionFeedback
}

/**
 * Maps a [GridSearchState] snapshot and the items for [tab] into an [AsyncLoadState].
 *
 * - Returns [AsyncLoadState.Loading] while searching for [tab].
 * - Returns [AsyncLoadState.Loaded] when [items] is non-empty.
 * - Returns [AsyncLoadState.TimedOut] when [tab] timed out without results.
 * - Returns [AsyncLoadState.Empty] when [tab] completed a search with zero matches.
 * - Returns [AsyncLoadState.Idle] before any search has run for [tab].
 */
fun <T> resolveGridSearchLoadState(
    searchState: GridSearchState,
    tab: GridSearchTab,
    items: List<T>,
): AsyncLoadState<List<T>> = when {
    searchState.searching && searchState.tab == tab -> AsyncLoadState.Loading()
    items.isNotEmpty() -> AsyncLoadState.Loaded(items)
    searchState.timedOut && searchState.tab == tab -> AsyncLoadState.TimedOut()
    searchState.hasSearched && searchState.tab == tab -> AsyncLoadState.Empty()
    else -> AsyncLoadState.Idle
}

/**
 * Combines a folder fetch [folderState] with currently loaded [items] for inventory pickers.
 */
fun <T> resolveInventoryPickerLoadState(
    folderState: AsyncLoadState<Unit>,
    items: List<T>,
): AsyncLoadState<List<T>> = when (folderState) {
    is AsyncLoadState.Loading -> AsyncLoadState.Loading(folderState.label)

    is AsyncLoadState.Error -> AsyncLoadState.Error(folderState.message)

    is AsyncLoadState.TimedOut -> AsyncLoadState.TimedOut(folderState.message)

    is AsyncLoadState.Idle,
    is AsyncLoadState.Empty,
    is AsyncLoadState.Loaded,
    -> if (items.isEmpty()) AsyncLoadState.Empty() else AsyncLoadState.Loaded(items)
}

/**
 * Runs a nullable async [fetch] and maps the result to [AsyncLoadState.Loaded] or
 * [AsyncLoadState.Error], always rethrowing [CancellationException].
 */
suspend fun <T : Any> loadAsyncOrError(
    errorMessage: String,
    fetch: suspend () -> T?,
): AsyncLoadState<T> = try {
    val loaded = fetch()
    if (loaded != null) {
        AsyncLoadState.Loaded(loaded)
    } else {
        AsyncLoadState.Error(errorMessage)
    }
} catch (e: CancellationException) {
    throw e
} catch (_: Exception) {
    AsyncLoadState.Error(errorMessage)
}

/**
 * Runs a list async [fetch] and maps the result to [AsyncLoadState.Loaded], [AsyncLoadState.Empty],
 * or [AsyncLoadState.Error], always rethrowing [CancellationException].
 */
suspend fun <T> loadAsyncListOrError(
    errorMessage: String,
    emptyMessage: String? = null,
    fetch: suspend () -> List<T>,
): AsyncLoadState<List<T>> = try {
    val loaded = fetch()
    if (loaded.isEmpty()) {
        AsyncLoadState.Empty(emptyMessage)
    } else {
        AsyncLoadState.Loaded(loaded)
    }
} catch (e: CancellationException) {
    throw e
} catch (_: Exception) {
    AsyncLoadState.Error(errorMessage)
}
