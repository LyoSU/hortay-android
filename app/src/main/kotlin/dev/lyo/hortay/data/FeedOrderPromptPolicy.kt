package dev.lyo.hortay.data

/**
 * When the one-time "newest on top or at the bottom?" question may appear. Pure, so the
 * gates are unit-tested; the inputs come from [OnboardingStore] and the feed.
 *
 * Never in the reader's first session: the question used to cover the very first post a
 * new reader ever got, before they had read anything to have an opinion about. It now
 * waits for a second launch day ([OnboardingStore.recordLaunchDay]'s distinct-day counter,
 * shared with the rate prompt; the counter only moves on a process start, so a session
 * that runs past midnight is still the first one). It still needs posts on screen — over
 * an empty feed the choice has nothing to point at. Installs that predate the question
 * report it as answered ([OnboardingStore.feedOrderChosen]), so they are never asked.
 */
object FeedOrderPromptPolicy {

    /** Distinct launch days an install needs before the question may appear. */
    const val MIN_LAUNCH_DAYS: Int = 2

    fun shouldAsk(chosen: Boolean, hasPosts: Boolean, launchDays: Int): Boolean =
        !chosen && hasPosts && launchDays >= MIN_LAUNCH_DAYS
}
