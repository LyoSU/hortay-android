package dev.lyo.hortay.ui.web

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.lyo.hortay.data.TimelinePost
import dev.lyo.hortay.data.web.WebSearchResult
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** What the search inside a guest channel shows. */
@Immutable
internal data class WebChannelSearchState(
    /** The trimmed query [posts] belong to; blank when it is too short to search. */
    val query: String = "",
    val posts: ImmutableList<TimelinePost> = persistentListOf(),
    val phase: Phase = Phase.Idle,
    /** Older matches wait on t.me above this id; null when the last page was reached. */
    val nextBefore: Long? = null,
) {
    enum class Phase {
        /** Nothing in flight: no query, or everything asked for has arrived. */
        Idle,
        Loading,
        LoadingOlder,

        /** The first page didn't arrive; [posts] holds only what was stored on the device. */
        Offline,
        RateLimited,

        /** The first page arrived, an older one didn't. */
        OlderFailed,
    }
}

/**
 * Search inside one guest channel: the posts already in `web.db` at once, then t.me's own
 * search over the channel's whole history ([dev.lyo.hortay.data.web.WebChannelSearch]). Lives
 * in a ViewModel because the screen leaves composition while a result is open on top of it,
 * and Back has to find the query and the results where they were.
 *
 * Requests: one [DEBOUNCE_MS] after the last keystroke, and one per older page the reader
 * scrolls to. A new query cancels both. Nothing is retried without a tap.
 */
internal class WebChannelSearchViewModel(
    private val stored: suspend (query: String) -> List<TimelinePost>,
    private val remote: suspend (query: String, before: Long?) -> WebSearchResult,
) : ViewModel() {

    private val _active = MutableStateFlow(false)
    val active: StateFlow<Boolean> = _active.asStateFlow()

    /** The text in the field, as typed. */
    private val _query = MutableStateFlow("")
    val query: StateFlow<String> = _query.asStateFlow()

    private val _state = MutableStateFlow(WebChannelSearchState())
    val state: StateFlow<WebChannelSearchState> = _state.asStateFlow()

    private data class Request(val query: String, val attempt: Int)

    private val requests = MutableStateFlow(Request("", 0))
    private var olderJob: Job? = null

    init {
        @OptIn(ExperimentalCoroutinesApi::class)
        viewModelScope.launch { requests.collectLatest { run(it) } }
    }

    fun setActive(active: Boolean) {
        _active.value = active
        if (!active) setQuery("")
    }

    fun setQuery(text: String) {
        _query.value = text
        val query = text.trim().takeIf { it.length >= MIN_QUERY_LENGTH }.orEmpty()
        // A space typed after the word is the same search.
        if (query == requests.value.query) return
        olderJob?.cancel()
        if (query.isEmpty()) _state.value = WebChannelSearchState()
        requests.value = Request(query, attempt = 0)
    }

    /** Asks again for whatever failed: the first page, or the older one. */
    fun retry() {
        when (_state.value.phase) {
            WebChannelSearchState.Phase.OlderFailed -> loadOlder()
            WebChannelSearchState.Phase.Offline, WebChannelSearchState.Phase.RateLimited ->
                requests.update { it.copy(attempt = it.attempt + 1) }
            else -> Unit
        }
    }

    /** The next page of older matches; a no-op while one is in flight or none is left. */
    fun loadOlder() {
        val from = _state.value
        val before = from.nextBefore ?: return
        if (from.phase != WebChannelSearchState.Phase.Idle && from.phase != WebChannelSearchState.Phase.OlderFailed) return
        _state.value = from.copy(phase = WebChannelSearchState.Phase.LoadingOlder)
        olderJob = viewModelScope.launch {
            val result = remote(from.query, before)
            _state.update { now ->
                // Asked while the next query waited out its debounce: not its page.
                if (now.query != from.query) return@update now
                when (result) {
                    is WebSearchResult.Page -> now.copy(
                        posts = mergeSearchHits(now.posts, result.posts),
                        phase = WebChannelSearchState.Phase.Idle,
                        nextBefore = result.nextBefore,
                    )
                    WebSearchResult.RateLimited, WebSearchResult.Failed ->
                        now.copy(phase = WebChannelSearchState.Phase.OlderFailed)
                }
            }
        }
    }

    private suspend fun run(request: Request) {
        val query = request.query
        if (query.isEmpty()) return
        // A retry is a tap, not typing: it goes out at once.
        if (request.attempt == 0) delay(DEBOUNCE_MS)
        val held = stored(query)
        _state.value = WebChannelSearchState(query, held.toImmutableList(), WebChannelSearchState.Phase.Loading)
        _state.value = when (val result = remote(query, null)) {
            is WebSearchResult.Page -> WebChannelSearchState(
                query = query,
                posts = mergeSearchHits(held, result.posts),
                nextBefore = result.nextBefore,
            )
            WebSearchResult.RateLimited -> _state.value.copy(phase = WebChannelSearchState.Phase.RateLimited)
            WebSearchResult.Failed -> _state.value.copy(phase = WebChannelSearchState.Phase.Offline)
        }
    }

    internal companion object {
        const val DEBOUNCE_MS = 450L

        /** One letter matches nearly every post and is never a finished word. */
        const val MIN_QUERY_LENGTH = 2
    }
}

/**
 * Both lists as one, newest first. t.me's copy wins: it is fresher and marks the matched words.
 * Stored matches t.me didn't return stay — it matches whole words, the device any part of one.
 */
internal fun mergeSearchHits(held: List<TimelinePost>, found: List<TimelinePost>): ImmutableList<TimelinePost> =
    (found + held).distinctBy { it.id }.sortedByDescending { it.id }.toImmutableList()
