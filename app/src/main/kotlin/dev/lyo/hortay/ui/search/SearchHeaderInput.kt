package dev.lyo.hortay.ui.search

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SearchBarDefaults
import androidx.compose.material3.SearchBarState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.lyo.hortay.ui.components.TopBarEdgeTail
import dev.lyo.hortay.ui.components.rememberTopBarIslandPresence
import dev.lyo.hortay.ui.icons.Symbol
import dev.lyo.hortay.ui.theme.islandContainerColor
import dev.lyo.hortay.ui.theme.islandSurface
import dev.lyo.hortay.ui.theme.scrollEdgeFade

/**
 * Input row of the full-screen post searches ([ChannelsSearchScreen] and the guest
 * `WebSearchScreen`), in the islands of the app's other headers: a circle island with the back
 * button, then a pill island holding the search field with its placeholder and clear button.
 * Islands sit 16 dp from the screen edges. Unlike a top bar's islands they are always drawn —
 * a text field needs its container at rest too.
 *
 * The field stays Material's [SearchBarDefaults.InputField]: it requests focus (and so the
 * keyboard) when [searchBarState] expands and sends the IME search action to [onSearch]. Its
 * own container is transparent; the pill is the container. `ExpandedFullScreenSearchBar`
 * measures this slot at a fixed [SearchBarDefaults.InputFieldHeight] (56 dp, also the field's
 * minimum height) and adds 8 dp above and below it, so both islands are that tall — one row
 * height, the back circle matching the pill — and the row carries no vertical padding.
 * The search bar clips this slot to its 56 dp height, so the islands' soft shadow shows only
 * at their sides.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SearchHeaderInput(
    textFieldState: TextFieldState,
    searchBarState: SearchBarState,
    onSearch: (String) -> Unit,
    placeholder: String,
    onBack: () -> Unit,
    backContentDescription: String,
    clearContentDescription: String,
) {
    val container = islandContainerColor()
    val outline = MaterialTheme.colorScheme.outlineVariant
    val onClear: () -> Unit = remember(textFieldState) { { textFieldState.clearText() } }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = ISLAND_EDGE_MARGIN),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(ISLAND_GAP),
    ) {
        Box(
            modifier = Modifier
                .islandSurface(container = container, outline = outline, shape = CircleShape)
                .clip(CircleShape)
                // Icon only, no text: a fixed size keeps the island a circle.
                .size(SearchBarDefaults.InputFieldHeight),
            contentAlignment = Alignment.Center,
        ) {
            IconButton(onClick = onBack) {
                Symbol(name = "arrow_back", contentDescription = backContentDescription)
            }
        }
        Box(
            modifier = Modifier
                .weight(1f)
                .heightIn(min = SearchBarDefaults.InputFieldHeight)
                .islandSurface(container = container, outline = outline, shape = CircleShape)
                .clip(CircleShape),
            contentAlignment = Alignment.CenterStart,
        ) {
            SearchBarDefaults.InputField(
                textFieldState = textFieldState,
                searchBarState = searchBarState,
                onSearch = onSearch,
                modifier = Modifier.fillMaxWidth(),
                placeholder = {
                    Text(
                        text = placeholder,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                trailingIcon = if (textFieldState.text.isNotEmpty()) {
                    {
                        IconButton(onClick = onClear) {
                            Symbol(name = "close", contentDescription = clearContentDescription)
                        }
                    }
                } else {
                    null
                },
                colors = SearchBarDefaults.inputFieldColors(
                    focusedContainerColor = Color.Transparent,
                    unfocusedContainerColor = Color.Transparent,
                    disabledContainerColor = Color.Transparent,
                ),
            )
        }
    }
}

/**
 * The search header's scroll edge, placed over a result list (after it, in the same [BoxScope]):
 * the canvas fading to transparent over [TopBarEdgeTail] from the top of the results, so they
 * dissolve under the header instead of being cut at its edge. Drawn only while [listState] is
 * scrolled away from its top — at rest it would veil the first result. A zero-height element
 * with no pointer input: it never takes a touch.
 */
@Composable
internal fun BoxScope.SearchResultsEdgeFade(listState: LazyListState) {
    val scrolled by remember(listState) { derivedStateOf { listState.canScrollBackward } }
    val presence = rememberTopBarIslandPresence(scrollBehavior = null, scrolled = scrolled)
    val canvas = MaterialTheme.colorScheme.background
    Spacer(
        modifier = Modifier
            .align(Alignment.TopStart)
            .fillMaxWidth()
            .scrollEdgeFade(
                canvas = canvas,
                tail = TopBarEdgeTail,
                presence = { presence.value },
                solidHeight = { 0f },
            ),
    )
}

/** Between the screen edge and an island, as in the other headers. */
private val ISLAND_EDGE_MARGIN = 16.dp

/** Between the back circle and the field pill. */
private val ISLAND_GAP = 8.dp
