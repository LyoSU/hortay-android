package dev.lyo.hortay.ui.timeline

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import dev.lyo.hortay.data.ForwardOrigin
import dev.lyo.hortay.data.PostContent
import dev.lyo.hortay.data.TdMedia
import dev.lyo.hortay.data.TimelinePost
import dev.lyo.hortay.data.isUnreadAt
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.ImmutableMap
import kotlinx.collections.immutable.ImmutableSet
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.collections.immutable.toPersistentMap

/**
 * The read-state slice of a post that [clusterFeed] hid: enough to tell whether it is
 * still unread under a chat's cursor, without carrying the post itself into every
 * [FeedAnnotation] equality check.
 *
 * @property highestId the post's highest message id (album-aware, like [isUnreadAt]).
 */
@Immutable
data class FoldedPost(
    val chatId: Long,
    val highestId: Long,
    val date: Long,
)

/**
 * What a kept feed row says about the posts folded into it.
 *
 * @property forwardedBy channels that forwarded the same original post; their copies are
 *   hidden and this row stands for all of them.
 * @property forwardCopies read state of those hidden copies (any chat, including a second
 *   copy in the kept row's own chat). Same content as the kept row, so they are acked
 *   together with it and keep the row unread while any of them is.
 * @property seriesHidden newer posts of the same burst folded under this row (0 = none).
 * @property seriesKey key of this row, the series' current kept row.
 * @property seriesMemberKeys keys of EVERY post of the burst, the kept row included. The
 *   "expand" action records all of them, so the series stays open when it later grows at
 *   either end (see [clusterFeed]).
 * @property seriesFolded read state of the folded (hidden) members, newest first. They
 *   have never been on screen, so reading the kept row does NOT ack them — they keep the
 *   row unread until the series is expanded and they are read in place.
 * @property seriesLatest excerpt of the newest folded post, so the freshest update of a
 *   burst (an air-raid all-clear, a correction) is readable without expanding it.
 * @property coveredBy other channels that wrote about the same story in their own words
 *   ([StoryClusterer], merged in by [withStoryCoverage]). Display only: nothing is hidden,
 *   so it plays no part in read state — [rowHasUnread] ignores it.
 * @property story set when this row stands for a whole "Головне" story (step 3 of
 *   [clusterFeed]): the row is drawn as the story ([StoryFeedRow]), and the story's other
 *   posts are hidden behind it ([FeedStory.folded]).
 */
@Immutable
data class FeedAnnotation(
    val forwardedBy: ImmutableList<ChannelBadge> = persistentListOf(),
    val forwardCopies: ImmutableList<FoldedPost> = persistentListOf(),
    val seriesHidden: Int = 0,
    val seriesKey: String? = null,
    val seriesMemberKeys: ImmutableList<String> = persistentListOf(),
    val seriesFolded: ImmutableList<FoldedPost> = persistentListOf(),
    val seriesLatest: String? = null,
    val coveredBy: ImmutableList<ChannelBadge> = persistentListOf(),
    val story: FeedStory? = null,
)

/**
 * One "Головне" story as a feed row draws it — everything the three views show, read off the
 * digest's [dev.lyo.hortay.data.stories.Story] once per digest pass ([feedStorySourceOf]), so a
 * view / reaction tick never rebuilds it.
 *
 * @property id [dev.lyo.hortay.data.stories.Story.id]; opens the story screen.
 * @property headline the same headline the Top stories list shows (the representative post's).
 * @property channels the channels that wrote about it, earliest first.
 * @property picture the story's photo (its `photoPost`'s first picture), if any.
 * @property details the latest post that brought something new, if the story has one.
 * @property folded read state of the story's posts hidden behind this row (filled by
 *   [clusterFeed]), each with the forward copies that row stood for. They were never on
 *   screen, so the dwell on the row does NOT ack them: they keep the row unread until the
 *   story is opened or marked read.
 */
@Immutable
data class FeedStory(
    val id: String,
    val headline: PostHeadline,
    val channels: ImmutableList<ChannelBadge>,
    val sourceCount: Int,
    val picture: TdMedia?,
    val firstDate: Long,
    val lastDate: Long,
    val details: FeedStoryDetails?,
    val folded: ImmutableList<FoldedStoryMember> = persistentListOf(),
)

/**
 * "Живі Новини додали о 19:15: …" — the latest post of a story that brought new facts.
 *
 * @property excerpt one whole sentence of that post, never cut mid-word.
 */
@Immutable
data class FeedStoryDetails(
    val channel: ChannelBadge,
    val date: Long,
    val excerpt: String,
)

/**
 * A story post hidden behind the story's row, with the forward copies its own row had
 * swallowed (same content: one unread unit while the post OR any copy is unread).
 */
@Immutable
data class FoldedStoryMember(
    val post: FoldedPost,
    val copies: ImmutableList<FoldedPost> = persistentListOf(),
)

/**
 * A story [clusterFeed] may fold: what its row draws, and the feed keys ([feedKey]) of every
 * post it holds.
 */
@Immutable
data class FeedStorySource(
    val story: FeedStory,
    val memberKeys: ImmutableSet<String>,
)

/**
 * @property posts the rows that stay visible, in input order.
 * @property annotations per visible row key, what that row stands for.
 * @property keptKeyOf hidden post key → key of the VISIBLE row that swallowed it. Lets a
 *   caller holding a key that clustering has since hidden (a scroll anchor captured before
 *   older history joined a burst, an accepted arrival that folded into a series) resolve
 *   it to the row that now stands for it.
 * @property ackCompanions visible row key → the hidden forward copies acked together with
 *   that row (same original, so reading one is reading all).
 * @property storyCompanions story row key → the forward copies of the story posts hidden
 *   behind it. Not acked by the row's dwell; marked read with the story from the feed (the
 *   story's own read marks cover its posts, not copies in other chats).
 */
@Immutable
data class ClusteredFeed(
    val posts: List<TimelinePost>,
    val annotations: ImmutableMap<String, FeedAnnotation>,
    val keptKeyOf: ImmutableMap<String, String> = persistentMapOf(),
    val ackCompanions: ImmutableMap<String, ImmutableList<TimelinePost>> = persistentMapOf(),
    val storyCompanions: ImmutableMap<String, ImmutableList<TimelinePost>> = persistentMapOf(),
) {
    /** [key] itself if it is a visible row, else the visible row that swallowed it. */
    fun resolveKey(key: String): String = keptKeyOf[key] ?: key
}

/**
 * Annotations for the visible rows plus the row actions, for PostCard: "expand this series"
 * and "show the posts behind the also-covered-by line" ([onOpenCoverage], null where the
 * screen offers no such sheet). Both take the row key and must be stable references — a new
 * instance invalidates the whole feed through [LocalFeedAnnotations].
 */
@Immutable
class FeedAnnotations(
    val byKey: ImmutableMap<String, FeedAnnotation>,
    val onExpandSeries: (String) -> Unit,
    val onOpenCoverage: ((String) -> Unit)? = null,
    /** Opens a story's screen by [FeedStory.id]; null where the feed folds no stories. */
    val onOpenStory: ((String) -> Unit)? = null,
    /** Marks the story behind the row (row key) read; null hides the story swipe. */
    val onMarkStoryRead: ((String) -> Unit)? = null,
)

val LocalFeedAnnotations = staticCompositionLocalOf<FeedAnnotations?> { null }

/** Gap between neighbouring posts of one channel that still counts as the same burst. */
internal const val SERIES_GAP_MS = 15 * 60 * 1000L

/** Fewest consecutive posts of one channel that fold into a series. */
internal const val SERIES_MIN_POSTS = 4

private const val SERIES_EXCERPT_CHARS = 90

/**
 * Declutters the merged feed without merging rows: copies of one forwarded original and
 * the tail of a posting burst are HIDDEN, and the row that stays carries a
 * [FeedAnnotation] saying what it stands for.
 *
 * Row identity stays one post per row — see [FeedItem] for why reshaping rows (the old
 * Thread grouping) broke scroll anchoring. Clustering only ever REMOVES rows; a row that
 * stays keeps its own key.
 *
 * The kept row is the EARLIEST post of a forward cluster (the original, when the user
 * follows its source) and the OLDEST loaded post of a series, so a new arrival only ever
 * joins an existing cluster behind its kept row. That choice is NOT stable against older
 * history hydrating (channel-push prefetch, first-sign-in backfill, pagination): a still
 * older post can join a burst or a forward cluster and become the new kept row, hiding
 * the previous one. Two things keep that survivable:
 *  - Expansion is tracked by member keys, not by the kept key: a run counts as expanded
 *    when ANY of its members is in [expandedSeries], and the expand action records every
 *    member key ([FeedAnnotation.seriesMemberKeys]). A series therefore stays open when it
 *    grows at either end, and when two runs merge across a newly loaded post.
 *  - [ClusteredFeed.keptKeyOf] maps every hidden key to the visible row that swallowed
 *    it, so a scroll anchor or an arrivals target naming a now-hidden post resolves to
 *    the right row instead of being lost.
 *
 * [posts] is in feed data order (newest first). Comments ([TimelinePost.parentId]) and
 * deleted tombstones are never folded.
 *
 * Step 3 folds a "Головне" story ([stories], multi-source only) into one row: when at least
 * two rows that are still visible after steps 1–2 are posts of the story, the OLDEST of them
 * stays (by date, then id — the same rule as a series, so a newer member only ever joins
 * behind it and the kept key holds) and the others are hidden. A row counts only when its OWN
 * post is a story member and it is not a folded series row: a series row stands for posts of
 * its channel the story doesn't hold, and hiding them behind the story would leave them
 * unreachable and the row unread for ever. A member a step-2 series already hid stays in that
 * series. A hidden member row's forward copies go with it ([FoldedStoryMember.copies],
 * [ClusteredFeed.storyCompanions]).
 *
 * @param expandedSeries post keys of series the user opened; a run with any member here
 *   stays fully visible.
 * @param foldForwards step 1 (copies of one forwarded original); its own Settings switch.
 * @param foldSeries step 2 (a channel's posting burst); its own Settings switch.
 * @param stories step 3 (stories of the digest; trending posts never come here). Empty = off.
 */
internal fun clusterFeed(
    posts: List<TimelinePost>,
    expandedSeries: Set<String>,
    badgeFor: (TimelinePost) -> ChannelBadge,
    foldForwards: Boolean = true,
    foldSeries: Boolean = true,
    stories: List<FeedStorySource> = emptyList(),
): ClusteredFeed {
    if (posts.size < 2) return ClusteredFeed(posts, persistentMapOf())
    val annotations = HashMap<String, FeedAnnotation>()
    val keptKeyOf = HashMap<String, String>()
    val companions = HashMap<String, ImmutableList<TimelinePost>>()

    // 1. One original, many forwards → keep the earliest copy, list the other channels.
    val byOriginal = if (foldForwards) {
        posts.filter { it.isFoldable() }.groupBy { it.originalIdentity() }
    } else {
        emptyMap()
    }
    // Keyed by row key, not the post itself: a data-class hash would walk every post's
    // whole content tree on each feed rebuild.
    val hidden = HashSet<String>()
    for ((_, copies) in byOriginal) {
        if (copies.size < 2) continue
        val kept = copies.minWith(compareBy<TimelinePost> { it.date }.thenBy { it.id })
        val keptKey = kept.feedKey()
        val others = copies.filter { it !== kept }
        others.forEach {
            val key = it.feedKey()
            hidden += key
            keptKeyOf[key] = keptKey
        }
        val forwarders = others
            .filter { it.chatId != kept.chatId }
            .distinctBy { it.chatId }
            .map(badgeFor)
            .toImmutableList()
        companions[keptKey] = others.toImmutableList()
        annotations[keptKey] = FeedAnnotation(
            forwardedBy = forwarders,
            forwardCopies = others.map { it.folded() }.toImmutableList(),
        )
    }
    val afterForwards = if (hidden.isEmpty()) posts else posts.filter { it.feedKey() !in hidden }

    // 2. A burst of one channel → keep its oldest post, fold the newer ones under it.
    val result = ArrayList<TimelinePost>(afterForwards.size)
    var i = 0
    while (i < afterForwards.size) {
        var end = i
        val head = afterForwards[i]
        if (foldSeries && head.isFoldable()) {
            while (end + 1 < afterForwards.size) {
                val next = afterForwards[end + 1]
                val sameBurst = next.isFoldable() && next.chatId == head.chatId &&
                    afterForwards[end].date - next.date <= SERIES_GAP_MS
                if (!sameBurst) break
                end++
            }
        }
        val run = afterForwards.subList(i, end + 1)
        val memberKeys = if (run.size >= SERIES_MIN_POSTS) run.map { it.feedKey() } else emptyList()
        val expanded = memberKeys.any { it in expandedSeries }
        if (run.size >= SERIES_MIN_POSTS && !expanded) {
            val oldest = run.last()
            val key = memberKeys.last()
            result += oldest
            val folded = run.subList(0, run.size - 1)
            for (k in 0 until memberKeys.size - 1) keptKeyOf[memberKeys[k]] = key
            val previous = annotations[key] ?: FeedAnnotation()
            annotations[key] = previous.copy(
                seriesHidden = folded.size,
                seriesKey = key,
                seriesMemberKeys = memberKeys.toImmutableList(),
                seriesFolded = folded.map { it.folded() }.toImmutableList(),
                seriesLatest = run.first().publishedContent.captionPlain
                    .lineSequence().firstOrNull { it.isNotBlank() }?.trim()?.take(SERIES_EXCERPT_CHARS),
            )
        } else {
            result += run
        }
        i = end + 1
    }

    // 3. Several channels' posts about one story → keep the oldest, hide the rest behind it.
    val storyCompanions = HashMap<String, ImmutableList<TimelinePost>>()
    if (stories.isNotEmpty()) {
        val storyHidden = HashSet<String>()
        val claimed = HashSet<String>()
        // One pass over the rows: each candidate row by key, so a story looks its members up
        // instead of scanning the whole feed once per story.
        val wanted = HashSet<String>()
        for (source in stories) wanted += source.memberKeys
        val candidates = HashMap<String, TimelinePost>()
        for (p in result) {
            if (!p.isFoldable()) continue
            val key = p.feedKey()
            if (key in wanted && (annotations[key]?.seriesHidden ?: 0) == 0) candidates[key] = p
        }
        for (source in stories) {
            val members = source.memberKeys.mapNotNull { key -> if (key in claimed) null else candidates[key] }
            if (members.size < 2) continue
            val kept = members.minWith(compareBy<TimelinePost> { it.date }.thenBy { it.id })
            val keptKey = kept.feedKey()
            val folded = ArrayList<FoldedStoryMember>(members.size - 1)
            val copies = ArrayList<TimelinePost>()
            for (member in members) {
                val key = member.feedKey()
                claimed += key
                if (member === kept) continue
                storyHidden += key
                keptKeyOf[key] = keptKey
                folded += FoldedStoryMember(
                    post = member.folded(),
                    copies = annotations[key]?.forwardCopies ?: persistentListOf(),
                )
                companions[key]?.let { copies += it }
            }
            if (copies.isNotEmpty()) storyCompanions[keptKey] = copies.toImmutableList()
            annotations[keptKey] = (annotations[keptKey] ?: FeedAnnotation()).copy(
                story = source.story.copy(folded = folded.toImmutableList()),
            )
        }
        if (storyHidden.isNotEmpty()) result.removeAll { it.feedKey() in storyHidden }
    }

    // A hidden key can point at a row a later step hid in turn (forward → series, forward →
    // story): chase every chain to the row that is actually visible. Each step maps a key
    // only onto a row still visible at that step, so chains are short and acyclic; the bound
    // is a guard, not a rule.
    val resolved = HashMap<String, String>(keptKeyOf.size)
    for (hiddenKey in keptKeyOf.keys) {
        var target = keptKeyOf.getValue(hiddenKey)
        var hops = 0
        while (hops < keptKeyOf.size) {
            target = keptKeyOf[target] ?: break
            hops++
        }
        resolved[hiddenKey] = target
    }
    // Annotations of rows that are no longer visible are dropped with them.
    annotations.keys.retainAll(result.mapTo(HashSet()) { it.feedKey() })
    companions.keys.retainAll(annotations.keys)
    return ClusteredFeed(
        posts = result,
        annotations = annotations.toPersistentMap(),
        keptKeyOf = resolved.toPersistentMap(),
        ackCompanions = companions.toPersistentMap(),
        storyCompanions = storyCompanions.toPersistentMap(),
    )
}

/**
 * The feed as [StoryClusterer] reads it: top-level, live, non-service posts with text.
 *
 * Forwards of ANY origin (channel, chat, user, hidden user) are left out. A story needs
 * [STORY_MIN_CHATS] channels that each wrote their own text; a forward is someone else's
 * text, so counting it let an original in A, its forward in B and one independent post in
 * C pass as three channels when only two wrote anything. The same rule keeps every story
 * peer an independently written post, so a peer can never be a forward copy that
 * [clusterFeed] hid.
 *
 * The result has structural equality ([StoryPost] is a data class), and none of the fields
 * move on a view / reaction / comment-count tick, so a caller can drop such ticks with
 * `distinctUntilChanged` before doing any clustering work.
 */
internal fun storyInputOf(feed: List<TimelinePost>): List<StoryPost> = feed.mapNotNull { p ->
    if (p.parentId != null || p.isDeleted || p.forwardOrigin != null) return@mapNotNull null
    // What the channel published, never a bot's private version for this reader.
    if (p.publishedContent is PostContent.Service) return@mapNotNull null
    val text = p.publishedContent.captionPlain
    if (text.isBlank()) return@mapNotNull null
    StoryPost(key = p.feedKey(), chatId = p.chatId, date = p.date, text = text, version = p.editDate)
}

/**
 * Everything [withStoryCoverage] reads from the feed: per chat present in [posts], the badge
 * of its newest post there. The chat set is the scope (folder / archive / All), the badge is
 * how a listed channel is drawn.
 *
 * Exists so the screen can key the annotations on THIS rather than on the post list: a
 * view / reaction tick re-emits the list but leaves every badge equal ([ChannelBadge] has
 * structural equality, avatar bytes included), so the provided [FeedAnnotations] stays the
 * same instance and the `staticCompositionLocalOf` it rides in does not invalidate the whole
 * feed on every tick.
 */
internal fun storyScopeOf(
    posts: List<TimelinePost>,
    badgeFor: (TimelinePost) -> ChannelBadge,
): ImmutableMap<Long, ChannelBadge> {
    val newestOfChat = HashMap<Long, TimelinePost>()
    for (p in posts) {
        val held = newestOfChat[p.chatId]
        if (held == null || p.date > held.date) newestOfChat[p.chatId] = p
    }
    return newestOfChat.mapValues { badgeFor(it.value) }.toPersistentMap()
}

/**
 * [annotations] with "also covered by" ([FeedAnnotation.coveredBy]) merged in from
 * [storyPeers] (see [StoryClusterer]). Kept apart from [clusterFeed] on purpose: it never
 * hides, adds or re-keys a row, so the rows, keys, unread counting and scroll anchoring
 * that read [ClusteredFeed] stay exactly as [clusterFeed] made them — only the annotations
 * PostCard draws gain the extra line.
 *
 * [scope] is [storyScopeOf] over the feed in the current scope (folder / archive / All,
 * before [clusterFeed] hid anything): a peer counts only while its channel is in it, so a
 * folder tab does not name channels outside the folder. Channels already named in the row's
 * "forwarded by" line are left out, so no channel is listed twice — and the story must still
 * reach [STORY_MIN_CHATS] channels AFTER that: a forwarder is not independent coverage, so
 * a row whose remaining peers fall short gets no line at all rather than a one-channel
 * "also covered by". Each listed channel is drawn from [scope].
 */
internal fun withStoryCoverage(
    annotations: ImmutableMap<String, FeedAnnotation>,
    storyPeers: Map<String, List<StoryPeer>>,
    scope: Map<Long, ChannelBadge>,
): ImmutableMap<String, FeedAnnotation> {
    if (storyPeers.isEmpty()) return annotations
    val merged = HashMap<String, FeedAnnotation>(annotations)
    for ((key, peers) in storyPeers) {
        val existing = annotations[key]
        // A story row already IS the coverage: no "also covered by" under it.
        val listed = if (existing?.story != null) {
            emptyList()
        } else {
            coveragePeersOf(peers, existing?.forwardedBy.orEmpty(), scope)
        }
        if (listed.isEmpty()) continue
        merged[key] = (existing ?: FeedAnnotation()).copy(coveredBy = listed.map { it.second }.toImmutableList())
    }
    return merged.toPersistentMap()
}

/**
 * The story peers a row's "also covered by" line names, each with the badge it is drawn
 * with, in [peers] order (oldest first, as [StoryClusterer] returns them). Peers whose chat
 * is in [forwardedBy] (already named in the line above) or outside [scope] are left out, and
 * the result is empty when fewer than [STORY_MIN_CHATS] - 1 remain — the row then gets no
 * line at all.
 *
 * The one place this rule lives: [withStoryCoverage] draws the line from it and
 * [storyCoverageItems] lists the sheet behind the line from it, so the two never disagree on
 * which channels covered a story.
 */
internal fun coveragePeersOf(
    peers: List<StoryPeer>,
    forwardedBy: List<ChannelBadge>,
    scope: Map<Long, ChannelBadge>,
): List<Pair<StoryPeer, ChannelBadge>> {
    val forwarders = forwardedBy.mapTo(HashSet()) { it.chatId }
    val listed = peers.mapNotNull { peer ->
        if (peer.chatId in forwarders) null else scope[peer.chatId]?.let { peer to it }
    }
    return if (listed.size < STORY_MIN_CHATS - 1) emptyList() else listed
}

/**
 * One other channel's post about a story, as the "also covered by" sheet lists it.
 *
 * @property key the post's feed key ([feedKey]); stable item key for the sheet's list.
 * @property excerpt the post's plain text, as [storyInputOf] reads it.
 */
@Immutable
data class StoryCoverageItem(
    val key: String,
    val chatId: Long,
    val messageId: Long,
    val badge: ChannelBadge,
    val date: Long,
    val excerpt: String,
)

/**
 * The posts behind the "also covered by" line of the row [rowKey], resolved from the same
 * inputs as the line ([storyPeers], the row's clustering [annotation], [scope]) through
 * [coveragePeersOf], each looked up in [posts] (the scoped feed). A peer whose post is no
 * longer there (deleted, scope switched, story recomputed) is skipped; empty when the row has
 * no line any more.
 */
internal fun storyCoverageItems(
    rowKey: String,
    storyPeers: Map<String, List<StoryPeer>>,
    annotation: FeedAnnotation?,
    scope: Map<Long, ChannelBadge>,
    posts: List<TimelinePost>,
): ImmutableList<StoryCoverageItem> {
    val listed = coveragePeersOf(storyPeers[rowKey].orEmpty(), annotation?.forwardedBy.orEmpty(), scope)
    if (listed.isEmpty()) return persistentListOf()
    val wanted = listed.mapTo(HashSet()) { it.first.key }
    val byKey = HashMap<String, TimelinePost>(wanted.size)
    for (p in posts) {
        val key = p.feedKey()
        if (key in wanted) byKey[key] = p
    }
    return listed.mapNotNull { (peer, badge) ->
        val post = byKey[peer.key] ?: return@mapNotNull null
        StoryCoverageItem(
            key = peer.key,
            chatId = post.chatId,
            messageId = post.id,
            badge = badge,
            date = post.date,
            excerpt = post.publishedContent.captionPlain.trim(),
        )
    }.toImmutableList()
}

/**
 * True while the row standing for [post] has anything unread under [cursorOf]: the post
 * itself, a hidden forward copy, a folded series member, or a story post hidden behind a
 * story row (with its own forward copies). Each constituent is held to
 * the [minDate] recency floor by its own date (`<= 0` disables the floor).
 */
internal fun rowHasUnread(
    post: TimelinePost,
    annotation: FeedAnnotation?,
    minDate: Long = 0L,
    cursorOf: (Long) -> Long?,
): Boolean = countRowUnread(post, annotation, minDate, stopAtFirst = true, cursorOf = cursorOf) > 0

/**
 * How many unread posts the row for [post] stands for: one for the post and its forward
 * copies together (one piece of content, acked as one), plus one per unread folded series
 * member and one per story post hidden behind the row whose post or any forward copy is
 * unread (each is a distinct post the reader still has to see). Same recency floor as
 * [rowHasUnread].
 */
internal fun rowUnreadCount(
    post: TimelinePost,
    annotation: FeedAnnotation?,
    minDate: Long = 0L,
    cursorOf: (Long) -> Long?,
): Int = countRowUnread(post, annotation, minDate, stopAtFirst = false, cursorOf = cursorOf)

/**
 * [rowHasUnread] for navigation — the "↓ N" step, its badge, the cold-start / scope-switch
 * landing (`homeScrollIndex` in [TimelineScreen], [buildTimelineUiState]) and the
 * OldestUnreadFirst divider ([withBoundary]). Differs in one place: the story posts hidden
 * behind a story row ([FeedStory.folded]) count only while the row's own post (or one of its
 * forward copies) is unread.
 *
 * Why: the members are never acked by the row's dwell or by a "next unread" step — acking
 * one would move that whole channel's read cursor ([FeedStory.folded],
 * [ClusteredFeed.storyCompanions]); only the story's own "mark read" covers them. Counted
 * for navigation they kept a story row the jump target after the reader had read its post,
 * so every tap re-landed on it and every cold start anchored there. Once the row's own post
 * is read, the reader has seen the story: navigation moves on and never jumps back, while
 * the row's own unread look ([StoryFeedRow], [rowUnreadCount]) still says its other
 * reports are unread until the story is opened or marked read. A story row whose own post
 * is still unread stays a target, as any unread row.
 */
internal fun rowNeedsVisit(
    post: TimelinePost,
    annotation: FeedAnnotation?,
    minDate: Long = 0L,
    cursorOf: (Long) -> Long?,
): Boolean = countRowUnread(
    post, annotation, minDate, stopAtFirst = true, storyMembersOnlyWithSelf = true, cursorOf = cursorOf,
) > 0

/** [rowUnreadCount] under [rowNeedsVisit]'s rule — the "↓ N" badge. */
internal fun rowNavigationUnreadCount(
    post: TimelinePost,
    annotation: FeedAnnotation?,
    minDate: Long = 0L,
    cursorOf: (Long) -> Long?,
): Int = countRowUnread(
    post, annotation, minDate, stopAtFirst = false, storyMembersOnlyWithSelf = true, cursorOf = cursorOf,
)

private fun countRowUnread(
    post: TimelinePost,
    annotation: FeedAnnotation?,
    minDate: Long,
    stopAtFirst: Boolean,
    storyMembersOnlyWithSelf: Boolean = false,
    cursorOf: (Long) -> Long?,
): Int {
    fun recent(date: Long) = minDate <= 0L || date >= minDate
    var count = 0
    val selfUnread = recent(post.date) && post.isUnreadAt(cursorOf(post.chatId))
    val copyUnread = !selfUnread && annotation != null && annotation.forwardCopies.any {
        recent(it.date) && it.isUnreadAt(cursorOf(it.chatId))
    }
    if (selfUnread || copyUnread) {
        count++
        if (stopAtFirst) return count
    }
    annotation?.seriesFolded?.forEach {
        if (recent(it.date) && it.isUnreadAt(cursorOf(it.chatId))) {
            count++
            if (stopAtFirst) return count
        }
    }
    if (storyMembersOnlyWithSelf && !selfUnread && !copyUnread) return count
    annotation?.story?.folded?.forEach { member ->
        val unread = (recent(member.post.date) && member.post.isUnreadAt(cursorOf(member.post.chatId))) ||
            member.copies.any { recent(it.date) && it.isUnreadAt(cursorOf(it.chatId)) }
        if (unread) {
            count++
            if (stopAtFirst) return count
        }
    }
    return count
}

/** Same rule as [TimelinePost.isUnreadAt]: unread while the cursor sits below it. */
internal fun FoldedPost.isUnreadAt(cursor: Long?): Boolean = cursor != null && highestId > cursor

private fun TimelinePost.folded(): FoldedPost =
    FoldedPost(chatId = chatId, highestId = albumMessageIds.maxOrNull() ?: id, date = date)

private fun TimelinePost.isFoldable(): Boolean = parentId == null && !isDeleted

/**
 * The post a row ultimately shows: the forwarded source for a channel forward with a
 * known message id, otherwise the post itself.
 */
private fun TimelinePost.originalIdentity(): Pair<Long, Long> {
    val origin = forwardOrigin as? ForwardOrigin.Channel
    val sourceId = origin?.sourceMessageId
    return if (origin != null && sourceId != null && sourceId != 0L) origin.sourceChatId to sourceId
    else chatId to id
}

/** Same key as the feed row of this post — see [FeedItem.Post.key]. */
internal fun TimelinePost.feedKey(): String = feedItemKey(this)
