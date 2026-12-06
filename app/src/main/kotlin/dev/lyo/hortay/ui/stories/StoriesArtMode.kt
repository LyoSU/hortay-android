package dev.lyo.hortay.ui.stories

/** What the empty "Головне" illustration acts out. */
internal enum class StoriesArtMode {
    /** The first pass is still running: channels circle in and out, the story card stays a sketch. */
    Gathering,

    /** Nothing big yet: channels drift together into one story card, hold, and drift apart again. */
    Story,
}
