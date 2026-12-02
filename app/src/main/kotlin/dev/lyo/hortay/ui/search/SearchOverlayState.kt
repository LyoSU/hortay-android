package dev.lyo.hortay.ui.search

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import dev.lyo.hortay.data.TimelinePost
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf

/**
 * Scaffold-hoisted state of the full-screen post search (signed-in [ChannelsSearchScreen] and
 * the guest `WebSearchScreen`): open flag, query, the last results and their scroll position.
 *
 * Why hoisted: the search bar is a full-screen dialog window, so a screen pushed on the
 * Navigation 3 back stack would sit UNDER it — a result tap has to close the overlay before the
 * push. Keeping the results here (instead of in a `remember` inside the dialog) and re-showing
 * the overlay when the pushed entry is popped makes Back from a result return to the search with
 * its query, results and scroll intact, without a second server round trip. The overlay is never
 * kept mounted while hidden: a dialog window would stay above the pushed screen.
 *
 * The return works on back-stack depth only ([armReturn] / [onBackStackSize]): the depth right
 * after the result's entry was pushed is remembered, and the first time the stack drops below it
 * the overlay reopens. Deeper drills from that entry (channel → comments → back) don't trigger it.
 * Only one Back handler is active at any time: while the overlay is closed, NavDisplay owns Back
 * (and its predictive animation); while it is open, the dialog does.
 *
 * Plain `remember` holder, deliberately NOT saveable — navigation resets on process death and
 * cold launch must land on the Feed top (ARCHITECTURE.md → "Navigation 3 detail stack").
 */
@Stable
class SearchOverlayState internal constructor() {
    /** The query field; outlives the overlay so reopening shows what the reader looked for last. */
    val textFieldState: TextFieldState = TextFieldState()

    /** Scroll position of the result list, kept across a result → Back round trip. */
    val listState: LazyListState = LazyListState()

    var isOpen: Boolean by mutableStateOf(false)
        private set

    /** Last results shown, and the query they belong to. */
    var results: ImmutableList<TimelinePost> by mutableStateOf(persistentListOf())
        private set
    var resultsQuery: String? by mutableStateOf(null)
        private set

    /**
     * Whether [results] may be shown without asking again: true only between a result tap and
     * the reopen that Back from it triggers. A manual open re-runs the query (results can be
     * hours old by then), still painting the previous list while the new one loads.
     */
    var resultsReusable: Boolean = false
        private set

    /** Set when the overlay reopened because the reader came back from a result. */
    private var restoredFromResult = false
    private var returnDepth: Int? = null

    /** Opens the overlay; a non-null [prefill] replaces the query (hashtag taps). */
    fun open(prefill: String? = null) {
        if (prefill != null && prefill != textFieldState.text.toString()) {
            textFieldState.setTextAndPlaceCursorAtEnd(prefill)
        }
        returnDepth = null
        resultsReusable = false
        restoredFromResult = false
        isOpen = true
    }

    fun close() {
        isOpen = false
    }

    /**
     * Called right after a result's destination was pushed: [depth] is the back-stack size
     * including that entry. Popping below it reopens the overlay ([onBackStackSize]).
     */
    fun armReturn(depth: Int) {
        returnDepth = depth
        resultsReusable = true
    }

    /** Feed of the live back-stack size from the scaffold. */
    fun onBackStackSize(size: Int) {
        val depth = returnDepth ?: return
        if (size < depth) {
            returnDepth = null
            restoredFromResult = true
            isOpen = true
        }
    }

    /**
     * True once per reopen-after-result: the screen then keeps the keyboard down so the
     * restored results stay in view instead of being covered by the IME.
     */
    fun consumeRestoredFromResult(): Boolean {
        val restored = restoredFromResult
        restoredFromResult = false
        return restored
    }

    /**
     * Stores the results of [query]. A different query than the one on screen scrolls the list
     * back to the top; a refresh of the same query keeps the reader's position.
     */
    fun storeResults(query: String, list: ImmutableList<TimelinePost>) {
        if (query != resultsQuery) listState.requestScrollToItem(0)
        results = list
        resultsQuery = query
    }

    /** Results already stored for [query], or null. */
    fun resultsFor(query: String): ImmutableList<TimelinePost>? =
        results.takeIf { resultsQuery == query }
}

@Composable
fun rememberSearchOverlayState(): SearchOverlayState = remember { SearchOverlayState() }
