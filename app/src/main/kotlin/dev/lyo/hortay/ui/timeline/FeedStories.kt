package dev.lyo.hortay.ui.timeline

import dev.lyo.hortay.data.TimelinePost
import dev.lyo.hortay.data.stories.StoriesDigest
import dev.lyo.hortay.data.stories.Story
import dev.lyo.hortay.data.stories.storyChannelBadge
import dev.lyo.hortay.data.stories.storyPictureOf
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.collections.immutable.toPersistentSet

/**
 * The stories of [digest] the feed may fold ([clusterFeed] step 3): every multi-source story,
 * in digest order. Trending single posts are never folded — there is nothing to fold. Built
 * once per digest pass (the digest flow emits only on a recompute), so the screen can key its
 * clustering on the result without a view / reaction tick rebuilding it.
 */
internal fun feedStorySources(digest: StoriesDigest?): ImmutableList<FeedStorySource> {
    if (digest == null) return persistentListOf()
    return digest.stories.mapNotNull(::feedStorySourceOf).toImmutableList()
}

/** [story] as a feed row draws it, with the keys of its posts; null for a trending post. */
internal fun feedStorySourceOf(story: Story): FeedStorySource? {
    if (story.trending || story.posts.size < 2) return null
    val headline = postHeadline(story.representative.publishedContent)
    return FeedStorySource(
        story = FeedStory(
            id = story.id,
            headline = headline,
            channels = story.channels,
            sourceCount = story.sourceCount,
            picture = story.photoPost?.let { storyPictureOf(it) }?.media,
            firstDate = story.firstDate,
            lastDate = story.lastDate,
            details = storyDetailsOf(story, headline.title),
        ),
        memberKeys = story.members.map { it.feedKey() }.toPersistentSet(),
    )
}

/**
 * The latest post of [story] that brought something new, with one sentence of it: the post
 * behind the story's figure change ([Story.update]), else the newest timeline entry marked
 * new, else the second source the story quotes ([Story.quote]). Null when none of them is a
 * post of the story or none has a whole sentence to show.
 */
private fun storyDetailsOf(story: Story, headlineTitle: String): FeedStoryDetails? {
    val byKey = HashMap<String, TimelinePost>(story.posts.size)
    for (p in story.posts) byKey[p.feedKey()] = p
    fun badgeOf(p: TimelinePost) = story.channels.firstOrNull { it.chatId == p.chatId } ?: storyChannelBadge(p)

    story.update?.let { update ->
        val post = byKey[update.key] ?: return@let
        val excerpt = storySentence(post.publishedContent.captionMasked, prefer = update.to, skip = headlineTitle)
        if (excerpt != null) return FeedStoryDetails(badgeOf(post), post.date, excerpt)
    }
    story.timeline.lastOrNull { it.newFact && !it.first }?.let { entry ->
        val post = entry.post
        val excerpt = storySentence(post.publishedContent.captionMasked, prefer = null, skip = headlineTitle)
        if (excerpt != null) return FeedStoryDetails(badgeOf(post), post.date, excerpt)
    }
    story.quote?.let { quote ->
        val post = byKey[quote.key] ?: return@let
        val excerpt = clampSentence(quote.text.trim()).takeIf { it.isNotEmpty() }
            ?: storySentence(post.publishedContent.captionMasked, prefer = null, skip = headlineTitle)
        if (excerpt != null) return FeedStoryDetails(badgeOf(post), post.date, excerpt)
    }
    return null
}

/**
 * One whole sentence of [text]: the first one holding [prefer] (the new figure), else the first
 * one that isn't the headline ([skip]) — a line already on the row says nothing twice — else
 * the first one at all. Sentences break at `.`, `!`, `?` or `…` followed by a capital or a digit,
 * and at line ends; a leading emoji or bullet is dropped, and fragments without
 * [STORY_SENTENCE_MIN_LETTERS] letters ("⚡️ Терміново") don't count. A sentence longer than
 * [STORY_SENTENCE_MAX_CHARS] is shortened at a word boundary ([clampSentence]).
 */
internal fun storySentence(text: String, prefer: String?, skip: String?): String? {
    val sentences = text.lineSequence()
        .flatMap { line -> SENTENCE_BREAK.split(line).asSequence() }
        .map { it.trim().dropWhile { c -> !c.isLetterOrDigit() && c !in SENTENCE_OPENERS }.trim() }
        .filter { s -> s.count { it.isLetter() } >= STORY_SENTENCE_MIN_LETTERS && !s.startsWith("http") }
        .toList()
    if (sentences.isEmpty()) return null
    val skipKey = skip?.trim()?.take(SKIP_PREFIX_CHARS)?.takeIf { it.isNotEmpty() }
    fun isHeadline(s: String) = skipKey != null && (s.startsWith(skipKey) || skipKey.startsWith(s.take(SKIP_PREFIX_CHARS)))
    val chosen = prefer?.takeIf { it.isNotBlank() }?.let { figure -> sentences.firstOrNull { figure in it } }
        ?: sentences.firstOrNull { !isHeadline(it) }
        ?: sentences.first()
    return clampSentence(chosen)
}

/** [sentence] as is when short enough, else cut at the last word boundary with an ellipsis. */
internal fun clampSentence(sentence: String): String {
    if (sentence.length <= STORY_SENTENCE_MAX_CHARS) return sentence
    val cut = sentence.lastIndexOf(' ', STORY_SENTENCE_MAX_CHARS)
    if (cut <= 0) return sentence
    return sentence.substring(0, cut).trimEnd(',', ';', ':', '—', '-', ' ') + "…"
}

private val SENTENCE_BREAK = Regex("""(?<=[.!?…])\s+(?=[\p{Lu}\p{Lt}\d«"„])""")
private val SENTENCE_OPENERS = setOf('«', '"', '„', '(')
private const val STORY_SENTENCE_MIN_LETTERS = 20
private const val STORY_SENTENCE_MAX_CHARS = 200
private const val SKIP_PREFIX_CHARS = 40
