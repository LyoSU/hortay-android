package dev.lyo.hortay.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.drinkless.tdlib.TdApi

/**
 * Session cache of Telegram's server accent palette — the colours behind message accent ids
 * ≥ 7 that [resolvePeerNameColorArgb] needs to paint a peer's name. TDLib pushes the whole
 * palette once, early, as [TdApi.UpdateAccentColors]; the registry keeps the last snapshot as
 * a [StateFlow] that `MainActivity` provides to the authenticated UI as `LocalPeerNamePalette`.
 *
 * Sibling of [ProfileAccentRegistry], which holds the PROFILE palette — a different palette
 * that must never colour names.
 *
 * Wiped on logout (registered with `AppGraph.session.onEnd`) so the next account starts from
 * the built-in colours until its own palette arrives.
 */
class PeerNamePaletteRegistry {
    private val _palette = MutableStateFlow(PeerNamePalette.Empty)
    val palette: StateFlow<PeerNamePalette> = _palette.asStateFlow()

    /** Collect the palette update. Call once at graph build. */
    fun bind(updates: SharedFlow<TdApi.Update>, scope: CoroutineScope) {
        scope.launch {
            updates.collect { u -> if (u is TdApi.UpdateAccentColors) ingest(u.colors) }
        }
    }

    fun ingest(colors: Array<TdApi.AccentColor>?) {
        _palette.value = PeerNamePalette.from(colors)
    }

    fun clear() {
        _palette.value = PeerNamePalette.Empty
    }
}
