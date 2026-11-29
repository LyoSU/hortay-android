<!--
Maintainer notes:
- INDEX, not tutorial. Setup / "what this is" → README.md. Rationale → header KDoc next to code.
- Every rule must be verifiable: "Use X" / "Don't Y", not "be mindful of X".
- 3+ sentences of rationale = move it into a code comment.
-->

# Architecture

Modules, load-bearing decisions, hard rules, and conventions. Pair with [README.md](README.md) for setup.

## Language policy

- **Code, comments, identifiers, commit messages — English only.**
- **User-facing strings — never hardcoded.** New strings go into `values/strings.xml` (default English) AND every `values-<lang>/strings.xml` mirror, in the same commit. Currently shipping: en (default), uk, ru, es, de, fr, it, pt-rBR, pl, tr, in (Indonesian — Android legacy code), fa, ar. `lintRelease`'s `MissingTranslation` error gate enforces this. Use `<plurals>` with the CLDR forms each locale requires (en: one/other; uk/ru/pl: one/few/many/other; es/it/de/tr/fa: one/other; fr/pt-rBR: one/many/other; ar: zero/one/two/few/many/other; in: other only).
- **Talk to the user in their language** (UA/PL/EN/…). Code stays English.

## Two modes

1. **Authenticated (TDLib)** — full MTProto. Persistence is TDLib's own (`useFileDatabase` / `useChatInfoDatabase` / `useMessageDatabase = true`).
2. **Guest / anonymous** — read `t.me/s/<u>` without credentials. Persistence in `web.db` (SQLDelight). Activated via `GuestModeStore` flag.

Single-process, single-Activity. `MainActivity` routes: `auth.Ready → MainScaffold` → `isGuest → WebModeScaffold` → else `AuthScreen`. Subscriptions (DataStore `SubscriptionsStore`) survive both transitions.

## Architecture (4 modules)

- **`:app`** — Compose UI, `AppGraph` (manual DI), repositories, ViewModels. JVM 17.
- **`:libtdlib`** — Vendored TDLib JNI (`org.drinkless.tdlib.{Client,TdApi}.java`) + `jniLibs`. Don't hand-edit the `.java` files — `scripts/update-tdlib.sh` will clobber them.
- **`:libwebm`** — Vendored minimal ffmpeg/libvpx WebM (VP9+alpha) software decoder (`libhortaywebm.so`), built by `scripts/build-ffmpeg.sh`. Parses untrusted media.
- **`:baselineprofile`** — Macrobenchmark, AOT cold-start profile.

DI built in `HortayApp.onCreate` as `graph: AppGraph`, accessed via `(application as HortayApp).graph`. Heavy singletons (`MediaCache`, `CustomEmoji`, `ExoPlayerPool`, `ReadCursors`) injected via CompositionLocal in `MainActivity`.

**Modularization trigger.** Stay single-`:app` until any of: > 300 Kotlin files in `:app/src/main`, cold build > 60 s on dev hardware, or > 1 active contributor. Cut lines are already encoded by packages — `data/web/*` → `:data-web`, `ui/timeline/*` + `ui/main/*` → `:feature-timeline`, `ui/theme/*` + `ui/components/*` → `:core-ui`. Until then, enforce boundaries with `internal` visibility, not separate modules.

## Load-bearing — don't change without reading the rationale in place

| What | Rationale lives in | TL;DR |
|---|---|---|
| TDLib two-stage update pipeline | `data/TdClient.kt:71-89` | UNLIMITED Channel → SharedFlow(64). |
| MediaCache single-coroutine reducer | `data/MediaCache.kt:125-138` | `fileEvents` Channel = one writer. |
| MediaCache stall watchdog | `data/MediaCache.kt:149-178` | 3 regimes; skip under `WaitingForNetwork`. |
| PostsRepository concurrency | `data/posts/PostsRepository.kt` (refreshMutex KDoc) | `refreshMutex` serialises batch refresh; live ingest runs OUTSIDE mutex via `MutableStateFlow.update` CAS-loop. Lambdas to `_posts.update {}` MUST be pure functions of the snapshot. |
| PostsRepository cold-start contract | `data/posts/PostsRepository.kt:triggerInitialSync` + `handleNewChat` | Event-driven: `LoadChats(Main)` + `LoadChats(Archive)` trigger the update stream; `UpdateNewChat` ingests `chat.lastMessage` directly. No harvest, no GetChats, no 2 s wait. **Don't reintroduce `GetChat × N` / `GetChatHistory × N`** — FLOOD_WAIT class (tdlib/td#743: `GetChatHistory` is server-capped at 30 req / 30 s). td_api.tl: `loadChats` delivers chats "through updates"; `getChats` is "for informational purposes only". |
| First-sign-in backfill | `data/posts/PostsRepository.kt:runFirstSignInBackfill` | **Narrow exception** to the row above. After `triggerInitialSync` returns, fetches `GetChatHistory(limit=BACKFILL_POSTS_PER_CHAT)` for the top-`BACKFILL_TOP_K` channels by `chat.positions[ChatListMain].order` desc, spaced `BACKFILL_THROTTLE_MS = 300 ms` apart — the server caps `GetChatHistory` per 30 s window (30 requests per Aliaksei Levin, tdlib/td#743; 60 measured on one account, see the constants' KDoc), a count rather than a rate, and **going over earns account-global FLOOD_WAIT for minutes**. The call count (`BACKFILL_TOP_K`), not the spacing, is what keeps the burst inside one window. Single 420/429 returns from the loop without marking the one-shot `ColdStartBackfillStore` flag done — next session retries. Flag reset on logout via `AppGraph.runLogoutCleanup`. Every networked `GetChatHistory` is counted in `TdClient.historyWindow` (`data/HistoryRequestWindow.kt`); the backfill waits below `BACKFILL_WINDOW_CEILING` (25) only when user-driven calls already fill the window. Don't lift `BACKFILL_TOP_K` above ~25 without re-reading Levin's quote and benchmarking against user-driven RPCs sharing the same bucket. |
| Read without joining | `data/subscriptions/FollowedChannelsStore.kt` + `FollowedChannels.kt` + `FollowedChannelsRefresher.kt` (class KDocs), `data/posts/PostsRepository.kt` (`refreshFollowedChannel`, `restoreFollowedLocally`, `FeedMembership`) | **Narrow exception** to the cold-start contract row. Public channels the account follows without `JoinChat` sit in the merged "All" feed (never in Telegram folders or Archive). Telegram streams their posts only while the chat is open, so a foreground-only refresher polls them: **ONE** `GetChatHistory` page per check, albums coalesced `onlyLocal = true`; per-channel backoff 5 → 10 → 20 → 40 → 60 min, reset on new posts; before each call it waits on the shared `HistoryRequestWindow` below `FOLLOWED_WINDOW_CEILING` = 10 (≈20 of the server's 30 stay free for the user; ≤ 10 is also the MTProto short-poll guidance); FLOOD_WAIT stops the sweep. Unavailable (400/403, or the chat missing from TDLib's store) first gets ONE rehydrate — `SearchPublicChat(handle)`, spaced ≥ `FOLLOWED_REHYDRATE_SPACING_MS` = 3 s (server-throttled `resolveUsername`) — and one retried page if it resolves to the same non-member channel; a different chat id or a failure marks it unavailable, which leaves the backoff schedule but is re-checked on pull-to-refresh and every `FOLLOWED_UNAVAILABLE_RECHECK_MS` = 24 h (foreground), flipping back to Ok on success. Cold start restores each channel's last seen message offline (`GetMessageLocally`), no network. Telegram keeps no read cursor or unread count for a non-member: the cursor is local (store, monotonic, max-merged into `chatReadCursors`), seeded history enters as read, and on join the local cursor is pushed with `ViewMessages(force_read)` BEFORE the entry is dropped. Cap `FOLLOWED_CHANNELS_MAX` = 100. No t.me in TDLib mode (privacy boundary, see `ChannelDiscoveryRepository` KDoc). **Don't:** networked album coalesce or a multi-page walk in the refresher, infer deletions from id gaps, keep followed chats opened to get live updates, poll in the background. |
| UpdateChatLastMessage race buffer | `data/posts/PostsRepository.kt` (`pendingLastMessages`) | An `UpdateChatLastMessage` arriving before its matching `UpdateNewChat` is stashed, then flushed by `handleNewChat`. Closes the cold-start window that previously dropped these and waited for the next PTR. |
| Compose stability chain | `data/PostContent.kt`, `TimelinePost.kt` | `@Immutable` end-to-end. |
| Cold-start snapshot | `data/TimelineSnapshotStore.kt` + `TimelineViewModel.init` | Snapshot restore fires immediately; the live update stream from `AppGraph`-driven `triggerInitialSync` overwrites it via `foldRawIntoCurrent`. |
| FLOOD_WAIT global gate | `data/TdClient.kt` (`send`, `isOfflineRequest`) | Single `AtomicLong` deadline. Recognise **both 420 and 429**. `send` also records every networked `GetChatHistory` in `historyWindow` (`HistoryRequestWindow`). Documented-offline requests (`GetChat`, `GetUser`, `GetSupergroup`, `GetMessageLocally`, `GetFile`, …) bypass the gate — they never reach the server. A `send` timeout surfaces as `TdException(SEND_TIMEOUT_CODE)`, **never** as `TimeoutCancellationException` (a `CancellationException` that `warnUnlessCancelled` would rethrow, killing consumer loops). |
| TDLib quirks (album sync, stall) | `data/MediaCache.kt:55-71` + `data/posts/PostsRepository.kt:67-74` | Album sync: no "album complete" signal — `media_album_id` only groups members (td_api.tl), hence debounce + coalesce. Stall: `tdlib/td#2585`. |
| Cold-start album rehydration | `data/posts/AlbumCoalescer.kt` (`coalesce` + `albumCandidateIds`) + `data/posts/PostsRepository.kt` (`requestAlbumRepair`) | Cold start only volunteers `chat.lastMessage` (1 album member). **Layer 1:** the `onlyLocal=true` branch derives sibling ids from the channel id-stride invariant (`serverId << 20`, `ALBUM_ID_STRIDE`) and pulls them via `GetMessageLocally` (per-message local index — works on a cold history cache, unlike `GetChatHistory`, which needs the in-memory history list TDLib doesn't build before OpenChat). **Layer 2:** degraded albums (one member) are repaired by a throttled, deduped networked coalesce when their card is focused (`requestAlbumRepair`, fed from the TimelineScreen focus tracker). The repair fires for EVERY focused degraded card — only the OpenChat/CloseChat swap in the focus tracker is gated on a chat transition; an earlier `focusChat == opened` early-return silently starved repairs (and viewMessages re-acks) for consecutive cards of one channel. The repair retries an under-returning surround window (`ALBUM_REPAIR_FETCH_ATTEMPTS`) — TDLib may serve only the locally-cached anchor on the first `GetChatHistory` pass. Live `UpdateChatLastMessage` album echoes join the same debounce buffer as their `UpdateNewMessage` siblings (deduped by id) instead of triggering a parallel coalesce. Snapshot is no longer a source of album membership — only a cold-paint fallback (`fullRestore`). **Don't reintroduce `GetChatHistory(onlyLocal=true)` for cold-start album recovery** — it can't see cold-cached siblings. **Don't reintroduce a snapshot-based album upgrade** (`upgradeDegradedAlbums` was removed) — membership is owned at read time by Layers 1+2. |
| Web-mode SQL portability | `app/src/main/sqldelight/.../web/db/*.sq` | All upserts via `INSERT OR IGNORE` + `UPDATE` — **not** `ON CONFLICT DO UPDATE`. Android 8/9 SQLite < 3.24. FTS5 skipped. |
| Web-mode media TTL | `data/web/Post.sq` + `WebFeedSource.DEFAULT_MEDIA_TTL_MS` + `refetchForStaleMediaUrl` | t.me/s/ CDN URLs live 1–4 h. Two refresh paths: reactive (Coil load error 401/403/410 → `LocalWebStaleMedia` → `refetchForStaleMediaUrl`, per-URL dedup + per-channel cooldown) and proactive (TTL sweep sets `forceMediaRefresh`, which bypasses the ingest fingerprint guard — deliberately NOT set on a plain pull-to-refresh). |
| Guest-mode routing | `MainActivity.kt` | `auth.Ready → MainScaffold` → `isGuest → WebModeScaffold` → `AuthScreen`. |
| StartupCoordinator | `data/StartupCoordinator.kt` | `Booting → Active` gates speculative work. |
| Navigation 3 detail stack | `ui/main/MainScaffold.kt`, `ui/web/WebModeScaffold.kt`, `data/nav/NavKeys.kt`, `AppGraph.kt` (`backStack`) | Both scaffolds drive one `NavDisplay` over a graph-scoped `SnapshotStateList<AppNavKey>` shared across modes. `HomeKey` renders the tab scaffold; detail keys push on top. Predictive back, per-entry saveable state + `ViewModelStore` are framework-owned (entry decorators). All three transition specs (forward, pop, predictive pop) are left BARE — plain `slideInHorizontally`/`slideOutHorizontally` with no explicit `animationSpec`, the canonical Nav3 config. A `fastSpatialSpec` spring made the predictive-back seek jerk at the start of the drag (non-linear response near 0 when scrubbed by finger progress); don't add a spec back to "settle faster" (see the KDoc in `MainScaffold.kt`). Each `entryProvider` carries self-healing no-op entries for the other mode's keys (shared stack can carry a foreign key across a mode flip; `NavDisplay` requires an entry for every key). NOT `@Serializable` / NOT restored across process death (cold launch → Feed top). See `data/nav/NavKeys.kt` KDoc. |
| ReadCursors / OldestUnreadFirst | `data/ReadCursors.kt`, `ui/timeline/LocalReadCursors.kt` | `PersistentMap` + CompositionLocal; snapshot frozen at refresh boundaries. |
| Tap-navigation contract | `data/TapNavigation.kt`, `ui/main/MainScaffold.kt` (`pushChannel`, `CHANNEL_PUSH_PREFETCH_TIMEOUT_MS`) | **Channels:** push AWAITS `loadChannelHistory` up to 400 ms, then mounts `ChannelKey` (warm/cache opens stay instant via cooldown short-circuit). **Comments:** still fire-and-forget. Destination-side `SCREEN_MOUNT_GRACE_MS` (120 ms × `ValueAnimator.getDurationScale()`) suppresses skeleton flicker as a backstop. The channel exception exists because the cold-start `UpdateNewChat → handleNewChat` ingest seeds the slice with exactly one post per channel (the `chat.lastMessage` snapshot); in OldestUnreadFirst those 79 older posts hydrating into the slice read as a "stretching" jump that the destination-side gate alone couldn't hide. NOTE: the reverse feed now renders via `reverseLayout` over always-descending data (see `data/SettingsStore.kt` `FeedOrder` KDoc + `ui/timeline/ReverseFeedLayout.kt`), so older posts hydrate at the high-index/top edge away from the anchored bottom — the 400 ms await is retained pending a separate evaluation of whether it's still needed. |
| Interaction-stream contract | `data/posts/PostsRepository.kt:viewMessages` + `data/ChatPresence.kt:isOpen` + `ui/timeline/TimelineScreen.kt` (focus tracker) | TDLib streams `updateMessageInteractionInfo` only for OPEN chats (td_api.tl `openChat`: "in supergroups and channels all updates are received only for opened chats"). Merged feed obeys "usually one chat opened" (tdlib/td#2695) by OpenChat-ing the **dominant-visible** post's chat — NOT `firstVisibleItem`, which on full-width cards is often the partially-clipped neighbour. `viewMessages` picks `force_read` from `ChatPresence.isOpen(chat)`: `false` when open (canonical "user is actively reading"), `true` when closed (closed-chat read-state workaround). The focus tracker must **re-ack the focused post's ids via viewMessages AFTER OpenChat**, in the same `NonCancellable` block — read-ack dwell (500 ms) fires before focus dwell (600 ms), so without the re-ack the focused post's only viewMessages call would have happened with the chat still closed and `force_read=true`. The re-ack (and the Layer-2 album repair) runs for **every** focused post — only the OpenChat/CloseChat swap is gated on a chat transition — but the re-ack only re-sends ids the read-ack dwell already accepted (60 % visible + idle + RESUMED): the focus tracker has none of those gates, so it must never be the first thing that marks a post read; a former `focusChat == opened` early-return starved both for consecutive cards of one channel. ChannelScreen doesn't need the re-ack because `ChannelViewModel.init` opens the chat before any viewMessages. |
| Channel-post reactions: known limitations | (TDLib upstream, no app-side workaround) | (a) `updateMessageInteractionInfo` does NOT push the **initial** reaction (0 → 1) on a channel post — observed app-side (no upstream confirmation): the stream only wakes on the second reaction. Real-world impact: counts may show `N=2` instead of `N=1` for a few seconds on freshly-reacted posts. (b) Reactions on **non-focused** posts in the merged feed are eventual-consistent — only the focused chat's stream is live. Both are accepted as TDLib design constraints; do not add periodic `viewMessages` re-pokes or `GetMessage` polls "to fix" them — `GetMessage` reads local DB only (returns the same stale value), and Levin has not endorsed periodic re-pokes as a workaround. If user reports make this UX gap significant, the only known-working escape is a point-targeted `GetChatHistory(focusedId+1, offset=-1, limit=1)` which forces a server refetch — but that fights the cold-start FLOOD_WAIT inviolant and should be gated carefully. |
| Interaction-buffer merge-on-put | `data/posts/InteractionInfoBuffer.kt` (`InteractionInfoBuffer`, `mergeInteractionInfo`) | TDLib often emits two back-to-back `updateMessageInteractionInfo` updates for the same message — first one with fresh views/replies but `reactions=null` ("see your local copy"), then one with the new `reactions`. Buffer inserts go through `ConcurrentHashMap.merge` with null-preserve per field; a naive `put` lets a later null-reactions heartbeat overwrite an earlier non-null one inside a 200 ms coalesce window. |
| Arrivals commit only via NewPostsPill | `ui/timeline/TimelineScreen.kt` (pill render KDoc) + `ui/timeline/SmartScroll.kt:awaitRowsCommitted` | Pill visible whenever `scopedPendingNew` is non-empty. Tap → `acceptIds` → `awaitRowsCommitted` → `smartScrollTo` (the wait is key-based: with feed grouping an arrival can fold into an existing row, so the row count need not grow). **Don't reintroduce `atTop`/`atBottom` auto-accept** — see pill render KDoc for the two prior iterations and why they fail. PTR uses its own `vm.acceptPending()`. |
| WebM (VP9+alpha) decode pipeline | `data/media/WebmFrameCache.kt` + `ui/media/WebmAlphaImage.kt` + `:libwebm` (`scripts/build-ffmpeg.sh`) | Android/MediaCodec can't decode the VP9 alpha plane (androidx/media#1388) — hardware decode → opaque square. A *minimal* ffmpeg (vp9+matroska+swscale only) software-decodes WebM to RGBA; a shared byte-bounded `WebmFrameCache` (keyed `(id,sizePx)`) decodes each short loop once and a single `WebmAnimationClock` ticks all instances, so N inline emoji = N cheap `Canvas` draws, not N players. **Never broaden the ffmpeg build beyond vp9/webm/swscale** — hardware-decodable media (MP4/H.264/HEVC/opaque-VP9, AAC/Opus) stays on ExoPlayer; software-decoding it regresses battery/thermal. ExoPlayer now serves MP4/round + guest-mode (URL) WebM only. |
| Spoiler particle engine | `ui/media/SpoilerParticles.kt` (object KDoc) + `SpoilerParticleSim.kt` / `SpoilerRipple.kt` / `SpoilerOverlay.kt`, `ui/text/SpoilerReveal.kt` | Every spoiler cover on screen (text runs, photos, videos, album cells, the channel media grid) samples **one shared particle tile** per kind (`SpoilerTileKind`), advanced by **one clock that runs only while a spoiler was drawn in the last 120 ms** (`ACTIVE_WINDOW_NS`) — off screen or idle, nothing ticks. Reveal ripples are draw-phase reads of the shared frame time, never a recomposition per frame. **Never one animator per spoiler; no AGSL / GL surface per spoiler** — N spoilers must stay N cheap tile draws. A tap on any text spoiler reveals every spoiler of that text at once, as Telegram does. |
| Live-delete dissolve ("Thanos") | `ui/media/DissolveEffect.kt` (KDoc) + `DissolveField.kt`, `data/LiveDeletion.kt`, `PostsRepository.handleDeleted` / `CommentsRepository` (`liveDeletions`) | Repositories emit a `LiveDeletion` hint BEFORE the list drops the rows: only for permanent, non-`fromCache` deletes that remove whole rows (`rowsRemovedWhole`, evaluated on a snapshot outside the CAS lambda). Never where the archive keeps that chat's deletions as tombstones (`ArchiveSettings.keepsDeletionsFor`: archive on + Deletions capture on + chat not excluded — the feed's tombstone gate is the same per-chat check, read once per update), nor for album trims, or anchor-with-survivors re-ingest; hides, filters, refresh and logout never emit. Rows draw through their own `GraphicsLayer` behind a plain `graphicsLayer {}` so scrolling never re-records them; the visible part is snapshotted on the hint and handed to ONE overlay per screen. Frame time comes from the spoiler engine's on-demand clock, read in the draw phase; with no effect running the overlay draws nothing and requests no frames. API 29+ draws one `drawVertices` per effect; 26–28 uses coarse per-cell `drawBitmap`. Capped at `MAX_CONCURRENT` = 4. Off under reduced motion. **No GL surface / TextureView / AGSL per effect, no per-particle objects, no `animateItem` brought back to the feed for it.** |
| Post archive schema (v3) | `sqldelight-archive/.../db/2.sqm` header, `data/archive/ArchiveStore.kt`, `ArchiveMigrations.kt` (`GuardedSqlDriver`), `ArchivedMediaFile.sq` | `ArchivedMessage` (one row per message; deletion = `deleted_at_ms`, never a marker row) + `MessageVersion` (ordered by explicit `sort_at_ms`: edit date, else publication, else observed; `origin` says how it was seen). Retention and the cap remove **whole messages** by `last_event_at_ms` (cap: never-changed messages older than `CAP_BASELINE_PROTECTION_MS` (3 days) first, then everything else by age — a fresh baseline must not be evicted before the histories, or its later deletion finds nothing held). Media: `MessageVersion.media_sha` is the only reference; files go via the orphan sweep (1 h grace) — **don't reintroduce ref-counting**. `hash_version` < `ContentNormalizer.HASH_VERSION` is re-hashed before a mismatch counts, then upgraded in place. Migrations: `.sqm` + raw-SQL `AfterVersion` step in the open-helper transaction, SQLite 3.18 syntax only. A failing open/migration serves an in-memory stand-in (`isAvailable = false`), never deletes the file. `PostSnapshotLegacy` (v1 rows kept by `2.sqm`) is dropped by `ArchiveRepository.clear()` and by the first migration of the next release. `clear()` with the archive unavailable deletes the real `archive.db` + `archive_media/` via `wipeArchiveStorage` — a deletion the user asked for is honoured. |
| Guest new-post notifications (tier 3) | `data/web/WebNotifyCoordinator.kt` + `WebNotifyCheck.kt` (class KDocs), `WebFeedSource.fetchNewestInBackground`, `WebFeedScheduler` (tier list) | Opt-in per channel (`channel.notify`, 7.sqm); a WorkManager periodic check exists **only** in guest mode with a bell on — no FCM, no work otherwise. Each run: skipped in the foreground, newest page per bell-on channel only (no `?after=` walk, no gap fill), sequential, ends at the first rate-limit sign, always `Result.success`. **No view report** from it (nobody saw those posts). `notified_seq` only moves up: bell on = newest stored post, foreground sweeps / leaving the foreground = everything stored, opening or reading the channel. |
| Web proxy routing | `data/proxy/WebProxyRouting.kt` (class KDoc) + `WebProxyRoute.kt`, `AppGraph.webHttpClient` / `webMediaHttpClient` | The app's own HTTPS (guest pages, emoji JSON, TGS, suggestions, views ping, Coil images, ExoPlayer URL media) follows TDLib's enabled proxy — TDLib runs unauthorised in guest mode, so one pool serves both modes. SOCKS5 runs in our own socket (`Socks5Handshake`, RFC 1928/1929, host name sent to the proxy, per-host 240.x placeholder DNS) — **not** `java.net.Authenticator` / `Socket(Proxy)`; HTTP-with-CONNECT via OkHttp's selector + `proxyAuthenticator`; MTProto / HTTP-only go direct and the guest Proxy screen says so. With a usable proxy enabled there is **no direct fallback**; a route change closes every socket of the old route and evicts the pool. Every app HTTP client must be `webHttpClient` or derived from it with `newBuilder()` — a fresh `OkHttpClient()` or `DefaultHttpDataSource` leaks around the proxy. |
| Rich-message math renderer (jlatexmath) | `ui/rich/RichMath.kt` + `app/proguard-rules.pro` (keep-rule comment) + the `build(rich)` commit body for `f4e7db1` | `ru.noties:jlatexmath-android` — offline pure-Canvas jLaTeXMath port (GPLv2+CE, GPL-3-compatible; ~2.1 MB, upstream archived-but-stable with zero transitive deps). The engine resolves macro/symbol/font handlers REFLECTIVELY from bundled XML — **the `-keep org.scilab.forge.jlatexmath.** / ru.noties.jlatexmath.**` rules are load-bearing**; stripping them crashes release on the first rendered formula. Parse is wrapped in `runCatching` → monospace fallback; never throw to the UI. Don't add a WebView-based math path — feed/reading surfaces must stay WebView-free. |

## Critical identifiers

| Identifier | Why it's load-bearing |
|---|---|
| `dev.lyo.hortay` (+ `.beta`, `.debug`) | applicationId, namespace, signing identity. The suffixes let the Play build, beta and debug install side by side. |
| `org.drinkless.tdlib` | TDLib upstream FQCN. Renaming breaks JNI symbol lookup in libtdjni.so. |
| `:libwebm` / `libhortaywebm.so` / `dev.lyo.hortay.webm.WebmAlphaNative` | Vendored minimal-ffmpeg WebM(VP9+alpha) decoder. The JNI method name `Java_dev_lyo_hortay_webm_WebmAlphaNative_nativeDecode` and the `Raw` ctor signature must match the C in `libwebm/src/main/cpp`. Built by `scripts/build-ffmpeg.sh` (host NDK; libs gitignored). |
| Release keystore (`storeFile` + `keyAlias` from `keystore.properties`) | Release signing identity. Losing it = losing the upgrade path for installed users. |
| `HortayApp.graph` | Process-singleton DI root. |
| `LocalMediaCache` / `LocalCustomEmoji` / `LocalExoPlayerPool` / `LocalReadCursors` / `LocalProfileAccent` / `LocalWebStaleMedia` / `LocalReactionEmojiIcons` / `LocalUpdateUi` | CompositionLocal heavy-singleton injection (`LocalWebStaleMedia` is the guest-mode stale-media reporter: null in TDLib mode, wired in `WebModeScaffold`; `LocalReactionEmojiIcons` is the Telegram reaction-artwork resolver: provided by `MainActivity` around the authenticated UI only, null in guest mode and under `EmojiStyle.System`; `LocalUpdateUi` carries the updater + "What's new" sheet state from `LinkAwareScaffold` to Settings/About, null outside the post-auth scaffolds). |

## Hard rules

### Architecture & DI

Each `❌` carries a **Revisit:** clause — the concrete condition that would justify reopening the decision. Without that condition, the answer is no.

- ❌ Hilt / Dagger / Koin. DI is manual (`AppGraph`). **Revisit:** > 1 active contributor, or `AppGraph` > 60 properties, or multi-module split lands.
- ❌ Firebase / Crashlytics / Sentry / analytics / phone-home. INTERNET is for TDLib, anonymous `t.me/s/`, and the read-only public suggested-channels list (fetched via the jsDelivr CDN, `cdn.jsdelivr.net`, which mirrors this repo's `suggestions.json`; no user data is sent). **Revisit:** never — privacy-as-feature.
- ❌ Room. SQLDelight 2.4 owns `web.db`; TDLib owns its own. **Revisit:** never (no shared scope).
- ❌ OkHttp / Retrofit / Ktor as a general HTTP client. OkHttp is declared directly only for the web-mode `t.me/s/` pipeline + custom-emoji JSON, and that one proxy-routed client also backs Coil (`coil-network-okhttp`) and ExoPlayer URL media (`media3-datasource-okhttp`). **Revisit:** if a typed REST backend joins the stack (none planned).
- ❌ FCM / push. TDLib `RegisterDevice` + `UpdateNotification`. **Revisit:** if TDLib push proves unreliable in field reports.
- ❌ ViewBinding / Fragments. Compose-only, single-Activity. **Revisit:** never.
- ✅ Navigation 3 (`androidx.navigation3` + `NavDisplay`). The revisit condition on the old hand-rolled `NavStack`/`NavEntry` rule fired — Nav3 shipped overlay/scene primitives that subsume it — so the stack was migrated (see the "Navigation 3 detail stack" load-bearing row). Typed `AppNavKey` keys, framework-owned predictive back + per-entry state/VM, one shared graph-scoped back stack. ❌ the older `androidx.navigation-compose` typed-routes API — Nav3's polymorphic-key model fits the overlay-heavy nav and process-death-reset contract that typed routes don't.
- ✅ SQLDelight 2.4 for local app-owned databases only: `web.db` (guest mode) and the opt-in post-archive `ArchiveDatabase`. TDLib owns its own storage; no other app DB.

### TDLib usage

- ❌ Direct `client.send` from UI / Composable. Go through a repository (FLOOD_WAIT gate + UserMessageBus error routing live there).
- ❌ `GetChat × N` / `GetChatHistory × N` per-channel fan-out on cold-start. 200 channels × `GetChatHistory(80)` = instant FLOOD_WAIT. On-demand paths (`loadChannelHistory`, `loadOlder`, `loadHistoryAround`) are fine.
- ✅ Followed (read-without-joining) channels are a narrow, budgeted exception to the rule above: one `GetChatHistory` page per channel per backoff step, foreground only, under `FOLLOWED_WINDOW_CEILING` on the shared window — see the "Read without joining" load-bearing row.
- ❌ Parsing FLOOD_WAIT from error message strings. `TdClient` handles it centrally (420 + 429) — extend the helper if needed.
- ❌ Hand-editing `libtdlib/.../{Client,TdApi}.java` — vendored upstream.
- ❌ `LOG_VERBOSITY > 1`.
- ✅ `OpenChat` / `CloseChat` / `ViewMessages` go through `ChatPresence`. Wrap critical pairs in `NonCancellable` so a cancelled scope can't leave a chat opened without its `CloseChat` (td_api.tl: "many useful activities depend on the chat being opened or closed").
- ✅ Every session-scoped state holder registers its logout wipe with `AppGraph.session.onEnd(name) { … }` (`data/AccountSession.kt`), next to where it is constructed — not an ad-hoc `loggedOut.collect`. Hooks run in registration order; one failing hook doesn't abort the rest. Account-bound background work launches in `session.scope`, which logout cancels. Includes process-wide sets and Composable state.

### Compose

- ❌ `rememberSaveable` for top-level navigation (`selectedTab`, `channelStack`). Cold launch must land on Home top-of-feed.
- ❌ Literal `tween(...)` for transitions. Use `MotionScheme.{default,fast}{Spatial,Effects}Spec()`.
- ❌ Stripping `@Immutable` from `TimelinePost` / `PostContent` graph. Silent skippability regression.
- ❌ Substituting `PersistentList` / `PersistentMap` with `List` / `Map` "for simplicity".
- ❌ Passing heavy singletons as Composable params (caused constructor explosion on 600-row PostCard). Use CompositionLocal.
- ❌ Blocking comments / user-profile / other non-channel pushes on a prefetch. The destination-side anti-flicker grace (`SCREEN_MOUNT_GRACE_MS`, 120 ms) is the right tool for those — the original sender slot is invisible past the slide-in so the prefetch has free runway. **Exception: channel pushes** await `loadChannelHistory` up to `CHANNEL_PUSH_PREFETCH_TIMEOUT_MS` (400 ms) because OldestUnreadFirst + cold-start `Chat.lastMessage` harvest leaves the slice with one post — without the await, 79 older posts hydrate mid-frame and the user reads it as a "stretching" jump. (Reverse feed now uses `reverseLayout` over descending data; the await is retained pending re-evaluation — see the load-bearing table row.) See `ui/main/MainScaffold.kt` `pushChannel`.
- ❌ Hardcoding a skeleton-grace number per screen. Screen-mount loading states use `rememberDeferredLoading(graceMs = SCREEN_MOUNT_GRACE_MS)` (120 ms, anti-flicker); media file-IO uses the default `LOADING_OVERLAY_GRACE_MS` (600 ms, longer latency budget). Two calibrated constants, not knobs to retune ad-hoc.
- ❌ Push-side flags on an `AppNavKey` that override screen-side loading (e.g. `preloadTimedOut`, `instantSkeleton`). They leak push logic into the model and turn one decision into two — the screen already has all the data it needs (its own state) to decide.
- ✅ Material 3 Expressive: `MaterialExpressiveTheme` + `MotionScheme.expressive()`.
- ✅ Predictive back: `PredictiveBackHandler` + `Animatable` + `graphicsLayer`. Only one handler `enabled = true` at any time.
- ✅ Lambdas in `LazyColumn`/`LazyRow` items wrapped in `remember(...)` with stable keys. Inline `{ … }` capturing non-stable scope breaks skipping under scroll.
- ✅ Read state: `ReadCursors` is the single source of truth, consumed via `LocalReadCursors`. Cursors are monotonic — clamp on every seed/update (`if (new > existing) put`) to survive logout/login races.
- ✅ `rememberDeferredLoading` scales its grace by `ValueAnimator.getDurationScale()` via `effectiveSkeletonGrace` — reduced motion (system / developer options) collapses the grace to 0 and paints the skeleton on the first Loading frame.
- ✅ Intensity budget. Every surface is `quiet` (feed body, list rows, recurring controls), `clear` (navigation, selected state, secondary actions) or `expressive` (one primary action, key transition or brand moment per screen). Shape morphs, `MaterialShapes` silhouettes and bouncy springs belong to `expressive` only — a screen where everything is expressive has no hierarchy.
- ✅ Container budget. Inside a post card or sheet: at most one nested authored container per three content units, at most two levels deep (card → quote / code / poll / preview, never a third). Separate with spacing or a surface-role change before reaching for an outline; shadows only for elements that really float over content.
- ✅ Visible UI changes are checked against: longest locale strings (de / uk / ru), an RTL locale (ar / fa), font scale 2.0, dark theme, dynamic and brand colour, IME open, edge-to-edge insets. Text-bearing controls use `heightIn(min = …)`, never a fixed `height(…)` — fixed heights clip at large font scale.

### i18n & a11y

- ❌ Hardcoded user-facing strings. Always `values/strings.xml` + every `values-<lang>/strings.xml` mirror in the same commit (see language policy at the top of this file for the full list and CLDR plural forms).
- ❌ Replying to the user in English when they write in another language.
- ✅ `<plurals>` for counts. `contentDescription` via `stringResource(...)`.
- ✅ Every clickable Row/Box that isn't `IconButton`/`Button` gets `Modifier.clickable(role = Role.Button)` + meaningful `contentDescription`.

### Build & release

- ❌ `enableV1Signing = true` — AGP 9 + R8 zip layout breaks JarInputStream v1.
- ❌ `x86_64` in release `abiFilters` — +24 MB libtdjni.so for zero users.
- ❌ Bumping `versionCode` by hand. It's auto-derived from `git rev-list --count HEAD` (the `androidComponents.onVariants` versionCode block in `app/build.gradle.kts`).
- ❌ `bundleRelease` without a fresh commit — same versionCode → Play returns 409. Workflow: commit → bundle.
- ❌ Building a store artifact without `-PhortayDistribution`. `play` (AAB) and `fdroid` must never carry the self-updater or `REQUEST_INSTALL_PACKAGES` (Play restricts the permission, F-Droid forbids self-updating builds); `release.yml` fails the run if one does.
- ❌ Editing `fastlane/metadata/android/*/{title,short_description,full_description}.txt` by hand — they are generated from `playstore/listing/` by `scripts/release/sync-fastlane.sh`. Changelogs there are the exception: written once by `scripts/release/prepare.sh`.

### Workspace

- ❌ New `.md` files without an explicit user request. README + CHANGELOG + ARCHITECTURE + SECURITY is the full set.
- ❌ TODO comments, commented-out dead code, debug `println`s.
- ❌ Compressing header KDocs that say "tried X, broke Y" — they're load-bearing for onboarding.
- ✅ Conventional commits, scope = package: `feat(timeline):`, `perf(media):`, `build(beta):`.
- ✅ `@Immutable` / `@Stable` on every data class that reaches Compose.

### Changelog

CHANGELOG.md is release notes for a user, not a PR description. Rationale lives elsewhere (commit body, load-bearing KDoc, this file). Aggressive editing of entries is OK — write the entry as it should be read on release day, not as a stream of consciousness during the fix.

- ❌ Multi-sentence paragraphs per bullet. One sentence, one change. Two sentences max only if the second is "no behaviour change" / "see CommitX for rationale".
- ❌ File paths, line numbers, function names in bullets (`PostsRepository.refreshLocked`, `TdClient.kt:71-89`). Internal — belongs in commits / KDoc.
- ❌ TDLib / Android issue links, "per Aliaksei Levin on tdlib/td#N" citations, RFC numbers. Internal.
- ❌ "Two compounding root causes…", "the previous fix…", post-mortem narrative. Internal.
- ❌ Reformulating from the developer's POV ("fixed bug in foo()"). Use the user's POV ("X works again" / "Y no longer Z").
- ✅ Categories in Keep-a-Changelog order: **Added** → **Changed** → **Fixed** → **Performance** → **Architecture** → **Build**. Skip empty ones.
- ✅ English; UI strings keep their original glyphs (`⭐`, `→`, `↓ N`, `@handle`).
- ✅ New entries go under `## [Unreleased]`. On release: rename `[Unreleased]` to `## [X.Y.Z] — YYYY-MM-DD` (em-dash, ISO date) and start a fresh `## [Unreleased]` block on top.
- ✅ When a single fix sentence loses load-bearing context, point at the durable home (`ARCHITECTURE.md → "Load-bearing"`, the file's KDoc, the commit) — never re-explain inline.
- ✅ Before adding a bullet under `[Unreleased]`, check it isn't already there in a different phrasing. Merge variants of the same user-visible change.

## Commands

```bash
./gradlew :app:installDebug
./gradlew :app:assembleRelease           # release APK (needs keystore.properties)
./gradlew :app:assembleBeta              # beta, applicationId.beta, versionCode = git commit count
./gradlew test                           # JUnit 5 unit tests
./gradlew :app:lintRelease               # lint (release variant, incl. MissingTranslation) — pre-commit gate; does not run R8
./gradlew :app:generateBaselineProfile   # AOT profile (~3–5 min on device)
./scripts/update-tdlib.sh [SHA]          # Bump TDLib (Docker, ~10–15 min)
adb logcat -s TdClient MediaCache PostsRepository ChatPresence
```

Toolchain: JDK 17, Gradle 9.9.2, AGP 9.5.3, Kotlin 2.4.21 (K2) — `gradle/libs.versions.toml` and the wrapper are the source of truth. Compose Compiler via `org.jetbrains.kotlin.plugin.compose`.

### Verifying rules

- **Compose skippability** — Compose Compiler stability reports are wired via the Kotlin Compose plugin; check `app/build/compose_compiler/` after a build. New `@Stable`/`@Immutable` regressions show up as "unstable" classes in the graph.
- **Translations parity** — `./gradlew :app:lintRelease` flags `MissingTranslation`. CI gate.
- **Cold-start budget** — `:baselineprofile` macrobenchmark + `adb logcat -s PostsRepository` (look for `GetChat`/`GetChatHistory` storms).
- **Static analysis (Compose stability + Kotlin smells)** — `./gradlew :app:detekt` (config: `config/detekt/detekt.yml`, baseline: `config/detekt/baseline.xml`). Not bundled into `lintRelease` — heavy on dev hardware; CI gate adds it explicitly. Compose rules from `nlopez/compose-rules` surface `Modifier` ordering, `UnstableCollections` (platform `List`/`Map` reaching Composables), `CompositionLocalAllowlist` and the rest of the Compose-specific smells. Run `./gradlew :app:detektBaseline` once after enabling to seed the baseline; commit the regenerated file.

## Setup delta on top of README

- `keystore.properties` at the repo root (gitignored) supplies `storeFile`, `storePassword`, `keyAlias`, `keyPassword`. AGP enables release signing only when this file exists (the `gradle.taskGraph.whenReady` signing check in `app/build.gradle.kts`).
- Beta uses the same keystore + auto-versionCode from git.
- `gradle.properties` carries `HORTAY_CHILD_SAFETY_POLICY_URL` / `HORTAY_PRIVACY_POLICY_URL` for CSAE compliance.

## Distribution channels

One codebase, four kinds of build, picked by `-PhortayDistribution` (read at the top of `app/build.gradle.kts`, exposed as `BuildConfig.DISTRIBUTION`):

| Channel | Who builds it | Updates | Self-updater |
|---|---|---|---|
| `play` | `release.yml` → AAB | Google Play | off |
| `github` | `release.yml` → `hortay-X.apk` on the release | in-app, from `releases/latest/download/update.json` | on |
| `fdroid` | F-Droid's build server (and `release.yml` → `hortay-X-fdroid.apk` for reproducibility checks) | F-Droid | off |
| `source` (default) | anyone else, local builds | none | off |

The beta is always GitHub (`releases/download/beta/update.json`). Debug builds can point the updater at a local manifest with `-PhortayUpdateManifestUrl=` (+ `-PhortayDebugVersionCode=`) to exercise the whole flow.

Self-update wiring lives only in the channels that use it: `BuildConfig.UPDATE_MANIFEST_URL` is empty elsewhere, and `src/selfUpdate/AndroidManifest.xml` (the `REQUEST_INSTALL_PACKAGES` permission + `UpdateInstallReceiver`) is merged only when the URL is set. At runtime `AppUpdater.enabled` is also false when a store installed the copy (Play, F-Droid clients, Obtainium, Accrescent) — the store owns its updates.

Updater contract (`data/update/`, class KDocs):

- `update.json` is unsigned on purpose; trust comes from the APK: SHA-256 from the manifest, then package name, versionCode and **signing certificate** compared with this install before the `PackageInstaller` session is committed. Only https URLs on GitHub hosts are accepted outside debug.
- Network: one GET per `UpdatePolicy.AUTO_CHECK_INTERVAL_MS` (6 h) on resume, never in the background, through `webMediaHttpClient` so it follows the reader's proxy; About → Check automatically turns it off. **Don't** add a WorkManager check or a notification — the reader opted into an app that is quiet in the background.
- The sheet opens by itself once per version (`promptedVersionCode`), "Skip this version" silences the version, the Settings banner stays until install or skip. Download state is process-scoped (`AppUpdater.state`); a finished download watched in the sheet hands straight to the installer.
- "What's new" (`WhatsNew`) reads `assets/whatsnew/`, generated by `WhatsNewAssetsTask` from the fastlane changelog of the build's versionCode (beta/debug: `fastlane/changelog-next/`). Shown once after an update, never on a fresh install; in every channel.

User changelog: `fastlane/changelog-next/<locale>.txt` (≤ 500 chars, plain text, `•` bullets) → `scripts/release/prepare.sh` → `fastlane/metadata/android/<locale>/changelogs/<versionCode>.txt`. One text for F-Droid, Play release notes (`whatsNewDirectory`), `update.json` notes and the in-app sheets. Write it for readers: what they will notice, in their words — CHANGELOG.md keeps the full log.

F-Droid: recipe draft in `scripts/fdroid/dev.lyo.hortay.yml`. Native code is built from source there by `scripts/build-tdlib-host.sh` (the Docker builder's steps on the host) and `scripts/build-ffmpeg.sh`. `dependenciesInfo.includeInApk = false` keeps Google's encrypted dependency blob out of every APK (F-Droid's scanner rejects it). `UpdateCheckMode: HTTP` reads versionCode/versionName from `update.json`, since the commit-count versionCode is not in the build script.

## Versioning

- `versionCode` for release and beta is auto-derived from `git rev-list --count HEAD` (the `androidComponents.onVariants` versionCode block in `app/build.gradle.kts`).
- `versionCode = 1` in `defaultConfig` is a sentinel for debug builds.
- `versionName` is manual for local builds; CI overrides it from the release tag via `-PhortayVersionName=X.Y.Z` (`app/build.gradle.kts` defaultConfig). Beta auto-appends `-beta-<sha>`.
- TDLib pin: `scripts/tdlib-version.txt` (auto-generated). Dedicated commit `chore(tdlib): bump to <sha>` per bump.
- Native debug symbols: `scripts/update-tdlib.sh` (default `KEEP_DEBUG=1`) extracts unstripped libs into `libtdlib/build/tdlib-unstripped/<abi>/libtdjni.so`. AGP `debugSymbolLevel = "FULL"` packages them into the AAB.

## CI/CD

GitHub Actions owns the build/publish lifecycle — release artifacts are never built on a developer machine. Workflows in `.github/workflows/`:

- **`ci.yml`** — push/PR gate: detekt + unit tests + `lintRelease`. No real secrets → safe on fork PRs.
- **`release.yml`** — tag `v*` (or manual dispatch) → one build per channel (Play AAB, self-updating GitHub APK, F-Droid-channel APK) → GitHub Release (CHANGELOG section as notes) with `update.json` + `SHA256SUMS`; checks that only the GitHub APK carries `REQUEST_INSTALL_PACKAGES` and warns when the release has no user changelog. Google Play upload runs when the `PLAY_SERVICE_ACCOUNT_JSON` secret is present (internal track). (FULL native symbols for the AAB are deferred — see the KEEP_DEBUG note below.)
- **`beta.yml`** — (also publishes `update.json` with the `fastlane/changelog-next` notes, so betas update in-app) after a **green CI run** on `main` (`workflow_run`, so testers never get a build that failed the gate) → signed `dev.lyo.hortay.beta` APK → single rolling `beta` pre-release. Checks out the exact commit CI validated (`workflow_run.head_sha`).
- **`tdlib.yml`** — manual TDLib bump on a **native x86_64 runner** (no Rosetta; hours → ~30 min). Runs `update-tdlib.sh`, smoke-compiles `:app`, warms the CI cache, and opens a PR with only `scripts/tdlib-version.txt`. The native libs / bindings are gitignored — CI rebuilds them from the pin on a cache miss.

Load-bearing:

- **release/beta MUST build `:libwebm`** — the composite `.github/actions/setup-ffmpeg` installs the NDK and restores (or builds via `scripts/build-ffmpeg.sh`) the gitignored libvpx/ffmpeg static libs that `:libwebm` links into `libhortaywebm.so`. **Never add `-x :libwebm:buildCMakeRelWithDebInfo` to a release/beta build** — that ships an artifact with no WebM(VP9+alpha) decoder and it SIGILLs on the first WebM sticker. (`ci.yml` excludes it deliberately — the lint/test gate never packages the `.so` and the ffmpeg libs aren't built there.) The ffmpeg build (~10-15 min) is cached, keyed on `scripts/build-ffmpeg.sh`, so it reruns only when the recipe changes.
- **TDLib artifacts are gitignored** (`libtdlib/.gitignore`: `*.so`, `TdApi.java`, `Client.java`). The only tracked TDLib state is `scripts/tdlib-version.txt`. Every CI job restores the libs from one `actions/cache` (composite `.github/actions/setup-tdlib`) keyed on the pin **plus the build recipe** (`update-tdlib.sh` + `tdlib-builder/**`, so a recipe change invalidates — not just a version bump), or builds them on a miss. `tdlib.yml` warms this one cache, so after a bump merges ci/release/beta all hit it.
- **CI builds TDLib stripped (`KEEP_DEBUG=0`).** Under AGP 9.3 the two `:libtdlib` jniLibs srcDirs (`src/main/jniLibs` + `build/tdlib-unstripped`) each holding `libtdjni.so` trip `MergeSourceSetFolders` "Duplicate resources" — the old last-srcDir-wins override is gone. So the unstripped overlay is NOT staged in CI, and release AABs currently ship without rich `libtdjni.so` symbolication. **Re-enabling FULL symbols needs the overlay reworked to a single srcDir** (put the unstripped `.so` directly in `src/main/jniLibs`, let AGP strip for packaging + extract symbols) — not a second overlapping srcDir.
- **Signing/creds in secrets** — `KEYSTORE_BASE64` (+ `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`) and `TELEGRAM_API_ID`/`TELEGRAM_API_HASH`, materialised into gitignored `keystore.properties` + `local.properties` by `.github/actions/setup-signing`. **Only** tag / push-to-main / dispatch workflows consume them — GitHub never exposes secrets to fork PRs.
- **16 KB page-size gate** — release/beta run `.github/actions/verify-16kb` after the APK is built (`zipalign -c -P 16` + every arm64 `.so` LOAD segment aligned >= 0x4000); Play rejects non-16 KB-compatible native code. `beta.yml` additionally requires the triggering CI run to be a `push` from this repository, and `release.yml` requires the commit to be an ancestor of `origin/main`.
- **Injection hardening** — every `workflow_dispatch` input is routed through `env:` and validated against a strict allowlist before touching a shell/awk command.
- **`gh` for releases** — GitHub Releases are cut with the built-in `gh` CLI + `GITHUB_TOKEN`, not a third-party action (smaller supply-chain surface).
