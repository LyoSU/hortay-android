package dev.lyo.hortay.data.stories

import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sqrt

/*
 * "Most important" for the "Головне" list, without a topic classifier — the idea borrowed from
 * nyan's ranker (independent newsrooms + views per hour, outlier-smoothed), scaled down to one
 * reader's pool. Everything here reads fields the pool already holds: no request of its own.
 *
 *   importance = sources × √ratio × ½^(age / half-life) × (1.15 if a fresh update)
 *
 * - sources: the story's independent sources ([storySources]: forwards, copies and mutual
 *   forwarders count once). Linear, the strongest signal: velocity can at most double a story's
 *   weight or cut it by 30 % (√ratio spans 0.71–2).
 * - ratio: how much faster than their channels' usual the story's posts gather views
 *   ([storyVelocity]). Unknown (no views, a fresh channel, guest posts not yet counted) is
 *   1.0 — neutral, so the score degrades to sources + recency.
 * - age: from the story's latest post; a story still being reported stays up.
 */

/** A story's weight halves every this long after its latest post. */
internal const val STORY_RANK_HALF_LIFE_MS = 8L * 60 * 60 * 1000

/** The velocity ratio is clamped to this range before its square root is taken. */
internal const val STORY_RANK_MIN_RATIO = 0.5
internal const val STORY_RANK_MAX_RATIO = 4.0

/** An update ("4 → 5") no older than [STORY_RANK_UPDATE_FRESH_MS] lifts the story a little. */
internal const val STORY_RANK_UPDATE_BOOST = 1.15
internal const val STORY_RANK_UPDATE_FRESH_MS = 3L * 60 * 60 * 1000

/**
 * Scores within one step (×1.3) of each other keep their previous order: views tick and
 * time passes between passes, and a list that reshuffles on every recompute reads as noise.
 */
internal const val STORY_RANK_STEP = 1.3

/** A story leaves its previous step only past this share of a step beyond its edges. */
internal const val STORY_RANK_HYSTERESIS = 0.3

/** Fewest comparable posts for the looser per-channel baseline of [relativeVelocity]. */
internal const val RELATIVE_MIN_COMPARABLE = 3

/** The looser baseline compares posts up to this many times younger or older. */
internal const val RELATIVE_AGE_SPREAD = 6L

/**
 * A story's importance (see the file header). [velocityRatio] ≤ 0 means unknown.
 * [updateDate] is the date of its [StoryUpdate], if any.
 */
internal fun storyImportance(
    sourceCount: Int,
    velocityRatio: Double,
    lastDate: Long,
    updateDate: Long?,
    nowMs: Long,
): Double {
    val ratio = if (velocityRatio > 0.0) velocityRatio.coerceIn(STORY_RANK_MIN_RATIO, STORY_RANK_MAX_RATIO) else 1.0
    val ageMs = max(0L, nowMs - lastDate)
    val decay = 0.5.pow(ageMs.toDouble() / STORY_RANK_HALF_LIFE_MS)
    val update = if (updateDate != null && nowMs - updateDate <= STORY_RANK_UPDATE_FRESH_MS) STORY_RANK_UPDATE_BOOST else 1.0
    return max(1, sourceCount) * sqrt(ratio) * decay * update
}

/**
 * A post's views per hour against its channel's usual: [velocityRatio] (posts of similar age)
 * when the channel has enough of them, else the same median over a wider age band
 * ([RELATIVE_AGE_SPREAD]) and fewer posts ([RELATIVE_MIN_COMPARABLE]) — a ranking signal
 * needs less proof than the "Popular" label does. Null when the channel has too few posts
 * with views to judge.
 */
internal fun relativeVelocity(views: Int, ageMs: Long, others: List<Pair<Int, Long>>): Double? {
    velocityRatio(views, ageMs, others)?.let { return it }
    val age = max(ageMs, VELOCITY_MIN_AGE_MS)
    val comparable = others.filter { (_, a) ->
        val oa = max(a, VELOCITY_MIN_AGE_MS)
        oa >= age / RELATIVE_AGE_SPREAD && oa <= age * RELATIVE_AGE_SPREAD
    }
    if (comparable.size < RELATIVE_MIN_COMPARABLE) return null
    val velocities = comparable.map { (v, a) -> viewVelocity(v, a) }.sorted()
    val mid = velocities.size / 2
    val median = if (velocities.size % 2 == 1) velocities[mid] else (velocities[mid - 1] + velocities[mid]) / 2
    if (median <= 0.0) return null
    return viewVelocity(views, ageMs) / median
}

/**
 * One velocity for a story from its posts' [relativeVelocity] ratios, keyed by source
 * ([storySources]): a source counts once (its best post), the single best source is smoothed
 * down to the second when there are three or more (one viral repost must not carry the
 * story — nyan's `debiased_views`), and the rest are averaged geometrically, so a ratio of 4
 * and one of ¼ cancel out. 0 when no source has a ratio.
 */
internal fun storyVelocity(ratiosBySource: List<Pair<String, Double>>): Double {
    val best = HashMap<String, Double>()
    for ((source, r) in ratiosBySource) {
        if (r > 0.0) best[source] = max(best[source] ?: 0.0, r)
    }
    if (best.isEmpty()) return 0.0
    val sorted = best.values.sortedDescending().toMutableList()
    if (sorted.size >= 3) sorted[0] = sorted[1]
    return exp(sorted.sumOf { ln(it) } / sorted.size)
}

/**
 * What the previous ordering pass left: each story's step and rank. Kept by [StoryEngine]
 * for the process (wiped with it on logout); a cold start just orders afresh.
 */
internal data class StoryRankState(
    val steps: Map<String, Int> = emptyMap(),
    val ranks: Map<String, Int> = emptyMap(),
)

/** [score]'s step ([STORY_RANK_STEP]), held at [previous] while within [STORY_RANK_HYSTERESIS] of it. */
internal fun storyRankStep(score: Double, previous: Int?): Int {
    if (score <= 0.0) return Int.MIN_VALUE
    val x = ln(score) / ln(STORY_RANK_STEP)
    if (previous != null && x > previous - STORY_RANK_HYSTERESIS && x < previous + 1 + STORY_RANK_HYSTERESIS) return previous
    return floor(x).toInt()
}

/**
 * Orders [stories] by [scoreOf], most important first, and returns the state for the next
 * pass. Stories in one step keep their previous relative order (new ones after them), then
 * the higher score, then the id — deterministic for the same input and state.
 */
internal fun rankStories(
    stories: List<Story>,
    scoreOf: (Story) -> Double,
    previous: StoryRankState,
): Pair<List<Story>, StoryRankState> {
    val scores = HashMap<String, Double>(stories.size)
    val steps = HashMap<String, Int>(stories.size)
    for (s in stories) {
        val score = scoreOf(s)
        scores[s.id] = score
        steps[s.id] = storyRankStep(score, previous.steps[s.id])
    }
    val ordered = stories.sortedWith(
        compareByDescending<Story> { steps.getValue(it.id) }
            .thenBy { previous.ranks[it.id] ?: Int.MAX_VALUE }
            .thenByDescending { scores.getValue(it.id) }
            .thenBy { it.id },
    )
    val ranks = HashMap<String, Int>(ordered.size)
    ordered.forEachIndexed { i, s -> ranks[s.id] = i }
    return ordered to StoryRankState(steps, ranks)
}
