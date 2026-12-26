package dev.lyo.hortay.data

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.transform

/**
 * At most one value per [periodMs], always the newest. The first value passes at once and the
 * last one is never lost. Unlike `sample`, nothing ticks while the source is quiet and the
 * first value isn't held back a period; unlike `debounce`, a steady burst can't starve it.
 */
internal fun <T> Flow<T>.throttleLatest(periodMs: Long): Flow<T> =
    conflate().transform { value ->
        emit(value)
        delay(periodMs)
    }
