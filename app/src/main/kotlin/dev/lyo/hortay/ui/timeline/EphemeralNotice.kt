package dev.lyo.hortay.ui.timeline

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.lyo.hortay.R
import dev.lyo.hortay.ui.icons.Symbol
import kotlinx.coroutines.launch

/**
 * Takes back a bot's private version of a message — (chatId, messageId) — and returns
 * whether TDLib accepted it; the card swaps back when `updateMessageEphemeralContent(null)`
 * arrives. Backed by `PostsRepository.restoreEphemeral` (`deleteMessageEphemeralContent`).
 */
typealias EphemeralRestorer = suspend (chatId: Long, messageId: Long) -> Boolean

/**
 * "Show original" handler. Provided by the signed-in scaffold only; null in guest mode and
 * previews (no ephemeral content there), which hides the action.
 */
val LocalEphemeralRestorer = staticCompositionLocalOf<EphemeralRestorer?> { null }

/**
 * The quiet line under a post or comment a bot replaced for this reader alone
 * (`TimelinePost.isEphemeral`): an eye, "Only you can see this", and a "Show original" text
 * action. Quiet tier and no container of its own (ARCHITECTURE.md → intensity and container
 * budgets): it is a status line, not a block. The action is a [TextButton] — role, 48 dp
 * touch target and a label that grows with font scale come with it — and is disabled while
 * the request is in flight; the line itself goes when TDLib confirms the revert.
 */
@Composable
internal fun EphemeralNotice(
    chatId: Long,
    messageId: Long,
    modifier: Modifier = Modifier,
) {
    val restorer = LocalEphemeralRestorer.current
    val scope = rememberCoroutineScope()
    var pending by remember(chatId, messageId) { mutableStateOf(false) }
    Row(
        modifier = modifier.fillMaxWidth().heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Symbol(name = "visibility", tint = MaterialTheme.colorScheme.onSurfaceVariant, size = 16.dp)
        Spacer(Modifier.width(6.dp))
        Text(
            text = stringResource(R.string.ephemeral_only_you),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        if (restorer != null) {
            TextButton(
                onClick = {
                    if (pending) return@TextButton
                    pending = true
                    scope.launch {
                        try {
                            restorer(chatId, messageId)
                        } finally {
                            pending = false
                        }
                    }
                },
                enabled = !pending,
                contentPadding = PaddingValues(horizontal = 8.dp),
            ) {
                Text(
                    text = stringResource(R.string.ephemeral_show_original),
                    style = MaterialTheme.typography.labelLarge,
                )
            }
        }
    }
}
