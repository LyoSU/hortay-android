# Changelog

[Keep a Changelog](https://keepachangelog.com) · [SemVer](https://semver.org). One user-visible change per bullet, one sentence. Rationale lives in commits and KDoc — not here.

## [Unreleased]

## [0.20.1] — 2027-01-01

### Fixed
- Without an account, hiding a channel from the feed no longer removes its saved posts from Saved.
- Without an account, voice messages show their length, and the progress line moves while they play.
- A voice message that needs a language pack to become text now has a button that opens the language packs.

## [0.20.0] — 2026-12-27

### Added
- On tablets, unfolded phones and wide windows the tabs sit in a rail at the side instead of a bar at the bottom, and stay there while you read a channel or a post.
- When the window is wide enough, the feed, Channels and Saved keep their list on screen and open posts and channels beside it, with the open one marked in the list, also without an account.
- Settings on a wide window open their pages next to the list of sections.

### Changed
- Marking a whole feed tab as read with a press and hold asks first when you are signed in, since Telegram can't undo it.
- Tapping a photo, a reaction or a quote in the results of a search across channels opens the post instead of doing nothing.
- On tablets and in landscape, comments and channels read without an account keep a comfortable reading width and stay clear of the navigation bar and the cutout.

### Fixed
- Photos and videos you already downloaded stay on the device for 30 days instead of being deleted a day after you last opened them.
- With snap scrolling on, a post taller than the screen scrolls page by page instead of jumping past the part you haven't read.
- Searching inside a channel shows when it is still searching or failed, with a retry button, instead of “no results”.
- A channel that fails to load says so and offers a retry instead of looking empty.
- A channel's info card that can't load offers a retry instead of saying “Loading…” forever, and its mute button flips back when Telegram refuses.
- “Open in Telegram”, reports without an account and a profile's Message button no longer open Hortay again.
- The first report shows how reports work right away, without the report sheet flashing first.
- A long profile card scrolls to its end on small screens and at large font sizes.
- Animated custom emoji no longer go blank for a moment when they appear.
- The full view of a wide table starts at its first column and row.
- In Arabic and Persian, tables and formulas fade at the edge that has more to swipe to.
- Animated video stickers stay still when animations are turned off in system settings.
- Settings switches are announced by screen readers as one switch instead of a button with a switch inside.
- Channels with nothing to offer on a long press no longer vibrate for it.

### Performance
- The app no longer makes Telegram reconnect each time you come back to it.
- Reading and saving posts no longer makes the whole feed recalculate.
- Without an account, the feed updates at a steady pace while channels refresh, and one emoji used many times is downloaded once.
- Large animated stickers and queued voice transcriptions use less memory at their peak.

### Build
- Navigation 3 1.2, Media3 1.11.2, Core 1.20 and Haze 2.3, and static analysis runs on detekt 2 with Kotlin's current compiler front end.
- Release notes for Google Play are cut at 500 characters instead of 500 bytes, so Ukrainian and Arabic notes are no longer halved.
- The release build drops code it kept without needing it.

## [0.19.1] — 2026-12-26

### Fixed
- In “Newest on top”, the new-posts button moves up with the header when it hides, instead of hanging over the middle of a post, and tapping it brings the hidden header back.
- Swiping to a feed tab that rests at its top brings the hidden header back, instead of leaving an empty strip above the first post.

## [0.19.0] — 2026-12-22

### Added
- Settings → Feed → Open on launch picks the feed tab the app starts on: All, one of your folders or the archive.

### Build
- Gradle 9.9.4, Compose BOM 2026.12.00, Coil 3.7.0 and refreshed CI actions.

## [0.18.0] — 2026-12-22

### Added
- About → Open-source licences lists the libraries and fonts the app is built with, each with its licence text.
- Without an account, a channel has its own search that finds old posts too, not only the ones the app has loaded, and highlights the words it found.

### Changed
- The guest privacy note and the README list everything Telegram's engine sends without an account, and the backup addresses it looks up when Telegram can't be reached.

### Fixed
- Without an account, people and channels with an animated profile photo show it as a still picture instead of just initials.
- Text hidden under a spoiler no longer shows in headlines, channel rows, reply quotes, the pinned message, Top stories, the post archive's list, the widget or notifications.
- Screen readers no longer read out spoilers before you reveal them, and offer to show the hidden text.
- Exporting the post archive leaves out the content of channels that forbid saving, and summaries and voice transcripts of their posts can no longer be copied.
- Signing out deletes the photos, videos and files the account downloaded, and removes the channels and posts named in the app's record of your reports.
- Posts that arrive while you are signing out, or saved posts still loading then, no longer show up for the next account.
- Starting the app offline or during a Telegram rate limit no longer leaves the channel list incomplete, or your profile, bookmarks and Premium features missing, until the next start.
- Posts and comments you read during a Telegram rate limit are marked read in your other Telegram apps even if you leave the screen.
- A photo or video you scroll away from and quickly back to no longer gets stuck loading.
- A reaction is no longer counted twice when Telegram's update arrives before the app's own.
- A caption edited right after an album is posted shows its new text.
- Leaving a long article while it loads no longer leaves a loading placeholder that never ends.
- Without an account, a picture or video whose link redirects or resolves to an address inside your own network is no longer loaded.
- Turning on a proxy and leaving the proxy screen right away no longer leaves the app's own connections without that proxy.
- If the app is closed while signing out, the previous account's post archive and other data are erased the next time it opens, before anyone can see them.
- Bookmarks belong to the account that saved them: another Telegram account, or reading without an account, no longer sees them.
- A channel you hid while signed in stays hidden, and sends no notifications, when you read it without an account.
- Turning off track details on the lock screen hides the playing track's title and cover at once.
- Turning off view counting also stops a view report that was already being sent.
- Model and speech-pack downloads pause when you leave the app and resume when you come back.
- The app's logs no longer contain channel names or what you searched for.
- The confirmation before opening a link shows the whole address, including the port and the site's real name for look-alike letters.
- A link preview shows the site it opens, and asks first when its title names a different site.
- The guest privacy note says that comments use Telegram's temporary cookies while they are open.
- An update download cut off partway resumes instead of being thrown away as a broken file.
- Signing out, or going back from the code or password step, keeps your proxies, and the app never connects without them in between.
- Going back from the code or password step no longer erases the post archive and other data you kept without an account.
- Channels you read without joining show their new posts while the app is open, even when none of their posts is on screen.
- A fullscreen video you paused stays paused when you come back to the app or unlock the phone.
- With the screen off, the next voice message or track in a channel starts on its own, also when you press Next or lock the phone while one is still loading, and the playback notification stays up in between.
- A video that fails to play tries once more and then shows a retry button instead of sitting frozen or downloading over and over, also without an account.
- Picking a language in the app on Android 12 and older also switches error messages and notifications right away.
- A link preview whose title names a different site asks first even when the address starts with a short part of that site's name or both sites share a hosting service.
- Without an account, a post the channel deleted disappears from the feed even when it was the channel's newest.
- Without an account, saved posts are no longer lost when the app's bookmark file gets damaged.
- Without an account, the posts of a channel you stopped following are removed from the device a day later, except the ones you saved.
- The home-screen widget, voice transcription settings and the topics you picked for channels survive a damaged data file or a full storage.
- Top stories no longer joins posts in Arabic or other untested scripts, or two posts in one language full of Latin tickers, into one story on the model alone.
- A story's source count no longer includes daily roundups that only mention it.
- With “Hide ads” on, news headlines that start with “Реклама:” or “Реклама —” are no longer hidden, while ad footers written that way still are.
- After a restart, Top stories keeps the stories you saw instead of rebuilding them.
- Smart grouping no longer stays off until the next restart after you come back to the app while it was freeing the model.
- A caption edited in a photo album updates right away even while Telegram is rate-limiting the app.
- Signing out while Telegram is rate-limiting the app no longer waits behind a pending refresh before the account's data is erased.
- Signing out while a channel is still loading can no longer show the previous account's posts as new.
- Signing in with another account right after a slow sign-out no longer risks leaving the new account's feed empty.
- Deleting the first files of several albums at once no longer leaves the rest of all but one album missing from the feed.
- If Telegram doesn't answer at startup, the app no longer forgets that its own connections must wait for a proxy.
- A paid post priced at one star says “1 star” instead of “1 stars”, in every language.
- Error messages read as whole sentences in French and Turkish, and “not found” errors say which action failed.
- The Polish Feed tab is no longer called “Kanał” next to the Channels tab.
- The Russian app addresses you the same way on every screen, and the Ukrainian app uses one word each for “post” and “hide”.
- A few labels left in English in Indonesian and French are translated.
- The French, Turkish and Ukrainian apps address you the same way on every screen, and labels left in English in several languages are translated.
- Error messages when adding a channel or signing in no longer include technical English text.
- Signing in from guest mode no longer promises commenting, which the app doesn't offer.
- The name and status on a profile's coloured header are easy to read on every colour.
- A post you opened from a link or a reply is highlighted once, not again on every update or when you come back to the channel.
- A post just above the “New posts” marker no longer stays blank after the app starts.
- Coming back to the feed or a channel keeps your place when the “New posts” marker was at the top of the screen.
- Pull-to-refresh in a channel moves the “New posts” marker to the right place.
- Tapping one channel, then another, then the first again opens the one you tapped last.
- The first post in the feed keeps its album position and video when the “while you were away” card appears or goes away.
- A sideways swipe between feed tabs that gets interrupted no longer leaves the feed shifted.
- The floating round video shows the next message when playback moves on, instead of staying on the old one.
- “Mark all as read” works when only channels you read without joining have unread posts.
- With “Hide ads” on, posts whose footer has “Реклама”, a blank line and a contact are no longer hidden.
- A muted phrase also hides posts where its words are separated by a line break or a no-break space.
- “Also covered by” no longer links posts over everyday words because of one old post in the feed.
- In Top stories, a channel that reposts several others no longer makes them count as one source, and an everyday word is no longer taken for the name of a channel called the same.
- Turning a voice message into text while Telegram is rate-limiting the app says so at once instead of loading for a long time.
- Starting another smart-grouping model download shows the first one as paused instead of stuck.
- Setting the device clock back no longer stops the feed from refreshing without an account.
- Without an account, comments and custom emoji also pause when Telegram limits requests, instead of prolonging the wait.
- Without an account, a quiet channel you just stopped following keeps its posts for a day, so following it again brings them back.
- Without an account, clearing the cache no longer removes a saved post that was downloaded after you saved it.
- Without an account, video stickers whose link expired and pictures whose address contains parentheses load again.
- Turning off the post archive and deleting it always finishes, even if you leave the screen right away.
- Short labels and meta lines no longer use “·” or end with a full stop, and “build” on the About screen is translated.

### Performance
- A channel you opened is no longer kept open while the phone is locked, the app is in the background or you've opened another channel from it.
- Opening or scrolling a channel full of replies no longer waits to load every post they reply to.
- With smart grouping on, the app no longer loads the grouping model when it has nothing to read or in battery saver, and never keeps a second copy of it in memory.
- Without an account, a channel whose newest post was deleted is no longer re-downloaded on every refresh, and the daily clean-up of old posts takes a fraction of the time.
- Smart grouping no longer holds up newer posts while the phone is hot, and turning it off, picking another model or deleting a speech pack frees its memory right away.
- Without an account, the app no longer checks channels in the background when its “New posts” notifications are turned off in system settings, and refreshing a channel with only saved posts no longer downloads extra old pages.
- Swiping between feed tabs does less work per frame.
- Long comment threads update faster when many reactions or comments arrive at once, and open without a long run of extra requests.

### Build
- ffmpeg, libvpx and OpenSSL are updated to newer releases with security fixes, and an oversized animated sticker is refused before it is opened.
- Speech packs are checked against pinned SHA-256 sums, and the Gradle download against a pinned checksum.
- A release takes only a plain version number, creates its tag right before publishing, and refuses to build from an incomplete git history.
- Every release and beta carries its signed build provenance as a downloadable file next to the APK, and the beta is built as the last step of the same checked run instead of a separate workflow.
- The WebM decoder's ffmpeg and libvpx sources are checked against pinned commits, the release's permission check fails closed, and the rolling beta is updated in place.

## [0.17.0] — 2026-12-11

### Changed
- Without an account and with no channels yet, the feed opens on a list of public channels to choose from — one tap adds a channel, a second tap removes it, nothing is added for you, and “Start reading” opens the feed when you are ready.
- The question about feed order no longer covers your first posts: it waits until you open the app on another day.
- Suggested channels are a refreshed set of active, well-read channels that open without an account, with new Business and Sport sections.
- Headers no longer turn into a coloured band when you scroll: content fades out under them, and Back and the header's buttons float in small rounded capsules.
- In the Channels tab the title scrolls away with the list.
- Search — across your channels and inside a channel — has a round Back button and a pill-shaped field instead of a grey band, and results fade out under them.
- Folder tabs above the feed sit in a floating pill with a capsule that glides to the selected tab, like the bottom navigation.
- In a channel, the name with its photo is a pill you can tap for channel info, and the pinned message is a floating card.
- Pop-up menus — on a channel row, in the Channels header, in the archive and on the Join button — have the rounded look of the post menu.

### Fixed
- Opening the app no longer briefly shows an empty feed — without an account, “Your channels are archived” — before your posts appear.
- Going back from a post opened in “For you” returns you to the same place in the list instead of its top.
- Joining a channel you were reading without joining keeps your place in it even when you join offline or while Telegram is rate-limiting the app.
- Posts you read while Telegram is rate-limiting the app are marked read in your other Telegram apps too, not only in Hortay.
- A disguised link in a post can no longer open a different website than the one it shows without asking first.
- With a SOCKS5 or HTTP proxy set, the app no longer briefly reaches t.me without it when Telegram's engine is slow to start, for example during a background check for new posts.
- An edited post no longer briefly shows its old text again after the feed loads more posts.
- Without an account, pictures and videos in posts no longer load from addresses inside your own network, such as your router.
- An oversized answer from a server can no longer make the app run out of memory while loading comments, custom emoji or channel suggestions.
- Post screenshots you shared are deleted when you sign out.
- When the app switches to another proxy by itself, its own connections no longer go out without a proxy for a moment, even if the switch fails.
- Signing in right after signing out no longer risks the previous account's cleanup erasing the new account's data or showing its leftovers.
- After you sign out and in with another account, Top stories no longer briefly shows the previous account's stories.
- Photos and videos copied by the post archive that can't be deleted right away when you delete the archive or sign out are removed the next time you open the app.
- Turning off “Count my views for channels” stops reporting at once, even for views the app was already sending.
- Opening a channel full of photo albums no longer risks a Telegram rate limit.
- Signing in right after adding or importing channels without an account stops the app's anonymous checks of those channels.
- Your place in a channel you read without joining is no longer lost when you read on while the app is saving it or joining the channel.
- With TalkBack on, video controls stay on screen while a video plays, and screen readers can show or hide them from the video itself.
- A post edited while its translation was loading no longer shows the translation of its old text.
- Without an account, a new-post notification no longer appears after you open the app, read the channel or turn its bell off while the background check is running.
- Screen readers call a photo or video under a spoiler “Hidden media” and offer to show it, instead of an unnamed button.
- Tapping one channel and then another right away opens the one you tapped last.

### Performance
- Channel suggestions appear at once, even offline on the first open, and update when the latest list arrives.
- In the background the app also lets go of its image cache and parsed sticker animations, including while audio keeps playing.
- Locking the phone or leaving the app no longer keeps the channel you were reading open in the background, also while Telegram is rate-limiting the app, which saves battery and data.
- Starting to read a channel without joining no longer downloads its posts twice.
- Search results and “For you” show up without first loading every post they reply to.

### Architecture
- Telegram's rate-limit gate is a separate component covered by unit tests.

### Build
- A memory benchmark measures the feed's peak while scrolling and what the app keeps once it is in the background, and the benchmark journeys follow the new channel picker.

## [0.16.1] — 2026-12-09

### Build
- F-Droid's build of TDLib now matches the release byte for byte: the native build no longer needs php, and TDLib's generated sources come out the same with or without it.
- The Compose lint rules run again in CI.
- Gradle 9.9.3.

## [0.16.0] — 2026-12-08

### Added
- Pressing and holding the “↓” unread button marks the whole tab read, also without an account.
- In guest mode, Channels tab rows look like the signed-in list — the newest post's text and time, an unread count and a small bell on channels that notify you — and notifications, hiding and unfollowing moved to the row's long-press menu.
- When Telegram offers its new feed to your account, the feed gets a “For you” tab with posts recommended from channels you don't follow, with “Interesting” / “Not interesting” in the post menu and topics to pick in Settings → Feed.
- Search has two tabs on a floating switch at the bottom — your channels, and all of Telegram with recommended posts and a search of public channels that uses only Telegram's free daily searches and never spends Stars.
- Channels joined only for Telegram's feed show up in the feed and the Channels tab right after the app starts, marked “Feed only”, and their card can move them back into your Telegram chats.
- Long comment threads load earlier comments as you scroll up, instead of stopping at the newest 200.
- A comment's long-press menu can select part of its text, translate the comment and report it, and the post above a thread can be translated and reported too.
- Channels can be marked as read one at a time — from a long-press on their row in the Channels tab or from the channel's info card.
- Settings has a “Connection & proxy” row on its main page, so the proxy screen no longer hides under Privacy.
- When the post archive is on, the Saved tab has a button that opens it.
- Tapping the Saved, Channels or Profile tab again scrolls it back to the top, as the Feed tab does.
- Swiping sideways over the feed moves between All, For you, your folders and the archive, the screen following your finger as in Telegram.
- Going back to a feed tab you already opened shows it right away where you left it, instead of a loading placeholder.
- A folder that hides read chats keeps the channels you are reading in it until you leave the folder, so its posts no longer vanish and jump under your finger.
- The feed has three views — Cards, Big photos and List — picked in Profile → Appearance → Feed view or switched with a two-finger pinch, and each tab and channel screen can keep its own.
- In List and Big photos, tapping a post opens it with its comments, as in Cards, pressing and holding it opens the same menu as a card, swiping it toward the end marks its whole channel as read, and swiping it the other way saves it.
- Tapping a reply's quote shows the post it answers in a sheet, with a button that jumps to it.
- Settings → Feed → Grouping has a separate switch for merging reposts, folding post series and showing “Also covered by”, instead of one switch for all three, and all three now work without an account too.
- Settings → Reading picks how much of a long post the feed shows before “Show more” — short, medium or the whole post.
- Settings → Reading has “Quiet cards”, which hides view and forward counts and other people's reactions under posts while keeping your own reaction.
- A post's long-press menu can read the post aloud with your phone's text-to-speech, with a strip to stop it while it plays.
- Voice messages and round videos can be turned into text — with Telegram's recognition, or with an on-device speech pack downloaded in Settings → Data and storage → Voice transcription, which also works without an account.
- A home-screen widget shows how many posts are unread and the newest headlines, also without an account.
- Long-pressing the app icon offers shortcuts to the channels you open most, also without an account.
- A fullscreen video keeps playing in a small picture-in-picture window when you leave the app.
- On Android 14 and newer, the share sheet for a post has “Copy link” and “Open in Telegram” buttons.
- Smart grouping can use an on-device model (EmbeddingGemma 2, or the larger BGE-M3, which best matches posts written in different languages), downloaded in Settings → Feed → Grouping, to find posts about the same story even when they are worded differently or written in another language — in “Also covered by” and in Top stories — also without an account, F-Droid build included.
- Switching between Cards, Big photos and List, or opening a post in List or Big photos, smoothly morphs the post instead of swapping it.
- Posts that three or more of your channels wrote on their own about the same news fold into one story row in the feed, with its channels, a photo and the latest new detail, and a “Top stories” button above the feed lists every story — also without an account.
- A story's screen shows how it developed: who reported first, which posts brought something new, and how many only repeated or reprinted it.
- After a break of four hours or more, the All feed can open with the top three stories from while you were away.
- Settings → Feed → Grouping → Top stories sets how many independent channels make a story, the order — by importance (how many channels, how much faster than usual they are read, how fresh) or by time — and whether reprints and identical photos count as evidence.
- In guest mode, tapping a channel's name opens its info card — description, subscriber and media counts, a grid of its saved photos and videos, notifications, link, share, hide, unsubscribe and report.
- The Channels tab can sort channels by topic — news, tech, sport, food and more — with a chip per topic to filter the list, and a channel's topic can be changed from its long-press menu or info card, also without an account.
- Settings → Feed has “Hide ads”, which keeps posts their channel marked as advertising out of the feed and Top stories in every language, also without an account.
- When a bot changes a post just for you after you tap one of its buttons, the post says “Only you can see this” and “Show original” brings back what the channel posted.
- After you join a channel or start reading it without joining, a low row of compact similar-channel cards takes the button's place, each with one-tap Join.
- An empty feed suggests a few channels — the ones your channels recommend, or Telegram's picks for a new account.

### Changed
- The new-posts and unread buttons over the feed are smaller and no longer cover posts, and the guest Channels tab has the same compact header as when signed in.
- Top stories, grouping, hiding ads, double-tap reactions and channel topics start switched off and can be turned on in Settings, so a fresh feed is plain and does no extra work.
- Settings pages are shorter and calmer: rows show their current value — the theme, the proxy in use, how many channels are hidden — instead of a sentence explaining them.
- Downloading a smart-grouping model or a speech pack starts on any network when you tap Download, and the separate “Wi-Fi only” switches are gone.
- The Profile tab is a short list of sections — Appearance, Reading, Feed, Language, Data and storage, Privacy and more — each opening its own page as in Telegram, with the current choice shown under its name.
- Profile opens with a card of your photo, name and channel count, and its sections sit in three labelled groups with coloured icons.
- Merging reposts, folding series, smart grouping and Top stories share one Grouping page under Settings → Feed.
- Top stories leads with the biggest story in a large card with its photo and sources, lists the rest below with a thumbnail each, and says at the top how long you were away and how many stories it found.
- In Top stories, a single post read far more than usual stays in the list below the stories several channels wrote and opens straight to the post.
- A channel you haven't joined has one Join button that asks whether to join in Telegram or read the channel in Hortay only, instead of two buttons side by side.
- In Top stories, a post or story read far more than usual is marked with a small ↗ before its channel and time instead of a line of text above the title.
- A story's screen has one button that marks all its posts read, saying they won't show as new in your feed, and swiping a story in Top stories does the same — “Open in feed” is gone, a tap on a source already opens its post.
- Leaving a channel asks for confirmation first, and warns when the channel is private and can only be rejoined with a new invite.
- Removing a post from the archive can be undone for a few seconds before it is deleted.
- Removing a proxy and clearing the media cache ask for confirmation first.
- Tapping a hashtag opens search across your channels with that hashtag filled in, instead of a “not available yet” message.
- Tapping a search result in guest mode opens the post with its comments in the app instead of leaving for Telegram.
- Hiding a channel from its info card offers the same choices as the post menu, and a channel hidden for a while shows when it comes back, such as “Hidden until 18:40”.
- The “every channel is hidden” empty feed opens the Channels tab on its hidden channels.
- The channel card's mute button says it mutes the channel's notifications in your Telegram apps.
- Closing the offer to move guest-mode channels to your account with a swipe or Back brings it back on the next launch — only “Not now” dismisses it for good — and the list shows channel names.
- When a proxy stops working and the only one left carries just Telegram, the app's other connections pause with a notice instead of quietly going out without a proxy, and the proxy page says how to resume them.
- Messages at the bottom of the screen wrap to a second line instead of cutting off, the action button moves under a long message, and warnings show a yellow triangle so they no longer look like errors.
- Counters, reaction chips, poll bars, the unread marker, comments and the audio progress bar settle smoothly instead of bouncing.
- The reading text size setting also enlarges poll questions and options, link previews, file rows, tables, reply quotes and fact-check notes, so a post's text grows together.
- Deleted posts kept by the archive are shown in grey at full text contrast instead of faded out.
- The “FAKE” warning is yellow and “SCAM” red in every colour theme, a quiz's right answer shows in green, and your own reaction has the same colour under the post and in the reaction picker.
- Labels over photos and videos share one darker backdrop that stays readable on bright pictures.
- The floating unread and new-posts counts show the real number in short form, like “1.2K”, instead of stopping at “99+”.
- The loading placeholder for the feed matches the shape of a real post, so the feed no longer shifts when posts appear.
- Wording across the app is clearer and more consistent: joining a channel uses one word everywhere, the online-status setting has one name, the post archive is no longer labelled like Telegram's archived chats, and error messages say what went wrong in plain words.
- Guest mode no longer writes the names of the channels you read, or invite links that fail to open, to the system log.
- Channel and author names in post headers and comments wear the colours Telegram gives them, in guest mode too.
- Avatars without a photo are Telegram-style gradient circles with the name's initials.
- The post's time now sits in the card's top corner in place of the ⋯ button; press and hold a post to open its actions.
- “Show more” expands a long post right in the feed and in channels with a smooth animation, and “Show less” folds it back — tapping the post still opens it with its comments.
- Replies, quotes and link previews take the colour of the channel or person they belong to, with Telegram's striped line for two- and three-colour names, and share one frame.
- Buttons under a post are small rounded tiles with the keyboard's bottom corners matching the card, as in Telegram.
- The “New posts” marker is a small pill instead of a line, so it no longer doubles up with the line between posts.
- Saving or unsaving a post with a swipe no longer shows a message — the row's bookmark mark shows it.
- The share arrow under a post shows only when the post has been forwarded, with the count — Share stays in the long-press menu — and the Profile header drops its subtitle.
- Replies show the date of the post they answer instead of its author, replies to another channel keep that channel's colour, and a run of replies no longer folds into a thread with a connecting line.
- “Also covered by” links Ukrainian and Russian posts about the same story even when they spell names and words differently.
- Channels you read without joining also count toward “Recommended by your channels” and no longer show up among a channel's similar channels.
- Opening a channel from a similar or recommended list no longer tells Telegram where you found it.
- Top stories gathers a short report and a long one about the same news into one story, takes its title from the post that best sums it up and prefers one in your language, keeps daily roundups and unrelated posts on the same topic out of a story, and “Also covered by” no longer pulls in posts from many hours apart.

### Fixed
- The Channels tab no longer lists channels you left or only previewed under “Other”.
- In guest mode, a forwarded post names the channel it came from even when Telegram's web preview leaves the source out, and a source nobody can see is called unknown instead of a bare “Forwarded”.
- In guest mode, GIFs play on their own in a silent loop with a “GIF” label, as when signed in, and photos and videos whose links expired load again instead of staying blank.
- The press highlight no longer stays on a post or comment while its long-press menu is open, or on the post after the menu closes.
- Saved keeps every post you bookmarked after the app restarts, including posts from channels you hid or left.
- Reopening the app no longer flashes the sign-in welcome screen before your feed.
- An empty feed says why it is empty — every channel hidden, the word filter, an empty tab, archived channels, or posts that failed to load — and offers the matching next step, and pull to refresh works on an empty or still-loading feed.
- Going back from a search result returns you to the search with your query and results, instead of the feed.
- With the post archive on, edits and deletions in private chats and groups are no longer saved — only channel posts and comments are.
- Android 12 and newer no longer copy the app's data to a new phone during a device-to-device transfer.
- Add channel no longer sends whatever word is on your clipboard to Telegram — only a copied channel link or @username is looked up automatically.
- While signed in, the app no longer fetches custom emoji from t.me that only guest mode needs.
- Searching inside a channel, or catching up on many albums after a lost connection, no longer triggers a Telegram rate limit.
- Signing out and tapping a Telegram link no longer wait for a Telegram rate limit to run out, and importing a channel list stops when the account is rate-limited.
- After jumping to a pinned post or a reply in a channel, the posts between it and the newest ones load as you scroll to them instead of being skipped.
- A channel opened offline or during a Telegram rate limit shows the posts already on the device right away instead of a long loading placeholder.
- Posts that reply to older messages no longer hold up the feed after a restart when you are offline or rate-limited.
- A photo or video download you cancelled no longer starts again by itself when the feed stops scrolling.
- In channels that forbid saving content, photos, videos, tables, formulas and code inside posts can no longer be saved, shared or copied.
- Email and phone-number links in posts open again.
- The in-app updater refuses an update whose signature it can't check, downloads only from this app's own releases, and stops a cancelled download right away.
- Background audio keeps its notification and lock-screen controls when you play again after it stopped while headphones or Bluetooth were connected.
- Custom emoji no longer occasionally stay blank while a post scrolls into view, and ones seen in guest mode switch to the full Telegram version after you sign in.
- Opening comments right after scrolling past the post no longer shows “Couldn't load comments” when nothing failed, and a long thread's header shows the post's full comment count.
- A public channel followed in guest mode through one of its extra usernames shows its posts instead of staying empty.
- Following a channel already shown in the app marks its next new posts as unread instead of read.
- An album that arrives in pieces no longer occasionally goes missing from the feed.
- Albums in the feed that loaded only some of their photos after a restart fill in when you scroll to them.
- Deleting the post archive always finishes, even if you leave the screen right away, and in guest mode its retention period and record limit now apply.
- Setting the device clock back no longer freezes guest-mode refreshes for hours.
- An invite link to a group you're already in offers to open it in Telegram instead of showing an empty channel screen.
- Closing the post search with the system Back gesture no longer stops it from opening again.
- In landscape, the feed and channel headers, posts and buttons no longer slide under the navigation bar or the camera cutout.
- In Arabic and Persian, the accent bar of quotes and link previews sits on the edge where the text starts.
- In guest mode, tapping a reply quote — in the feed, a channel or an opened post — lands on the post it answers with a brief highlight, loading it if needed, instead of opening the channel at its newest posts, leaving for t.me or doing nothing.
- Long poll answers are no longer cut off at large text sizes, and “Show more”, the translation line and “Forwarded from” are easier to tap.
- The selected tab's label, green bot buttons, paid-reaction counts and the Premium star in the light theme are easier to read.
- View counts just under a million show “1M” instead of “1000K”.
- The keyboard's Done key sends your phone number, code or password.
- The connection status pill no longer flashes for sub-second reconnects.
- Comments no longer flash and announce as buttons when tapped.
- Screen readers announce “4 comments”, “Forwarded 3 times” and “N views” instead of bare numbers, tell the two halves of the floating button apart, name custom-emoji reactions, read Settings section titles as headings, and announce sign-in errors, connection status and unread channels.
- After signing out, the next account sees the explanation of how reports work on its first report.

### Performance
- Smart grouping is several times faster and lighter on memory, keeps its saved work in a quarter of the space, works only on the last day's posts, newest first, spreads a long catch-up out instead of running the phone hot, pauses while the phone is hot or in battery saver, and keeps its work and Top stories across restarts and updates.
- The app opens faster: Telegram's engine loads in the background instead of holding up the first screen, and rarely used parts start only when first needed.
- Scrolling the feed and channels is smoother: view and reaction updates no longer rebuild whole posts, reaction chips and text with links take less work to draw, and feed filtering runs off the main thread.
- Animated stickers and custom emoji redraw only as often as their own frames change, which saves battery on high-refresh-rate screens.
- GIFs and short videos start playing only once they are on screen, and the first video in the feed starts without a stutter.
- The app frees memory held by stickers and emoji when it goes to the background.
- With no connection, guest mode stops checking channels after a few failed tries, and its background check does nothing while the app's notifications are turned off.
- Refreshing a guest feed with many channels no longer heats the phone or makes the app lag: the feed reads only the posts it shows instead of sorting every stored post, and each refresh downloads full channel pages for a few dozen channels at a time while the rest fetch only their new posts.

### Build
- The startup profile generator also profiles scrolling the feed and opening a channel, a post and the media viewer, with new cold-start and feed-scroll benchmarks to compare against.
- llama.cpp and tinyasr, the engines behind on-device smart grouping and speech recognition, are pinned git submodules built from source in CI and for F-Droid, and release and beta builds fail if either native library is missing.

## [0.15.3] — 2026-11-30

### Build
- TDLib is built from a git submodule and OpenSSL from a pinned commit, so F-Droid builds new versions without hand edits and nothing is downloaded during the native build.

## [0.15.2] — 2026-11-30

### Build
- The WebM sticker decoder library builds byte for byte the same on any machine, so F-Droid's build of the whole APK matches the release.

## [0.15.1] — 2026-11-30

### Fixed
- A malformed animated sticker or custom emoji can no longer make the app run out of memory.

### Build
- The native sticker decoder is fuzzed with ClusterFuzzLite on every change to it and weekly.
- TDLib, libvpx and FFmpeg build byte for byte the same on any machine, the groundwork for F-Droid shipping the developer-signed APK.

## [0.15.0] — 2026-11-29

### Added
- The APK from GitHub updates itself: a new version opens a sheet with its changelog in your language when the app starts (never over a post you came back to, and once more a week later if you chose Later), the download runs in the app with a progress ring, and the file is checked against the developer's signature before Android installs it. On Wi-Fi the update downloads ahead, so installing is one tap; a broken-off download resumes where it stopped. After the swap a quiet “Hortay updated — tap to open” notification brings you back. Settings shows an “Update Hortay” card until you install or skip it, and About can check on demand or stop checking.
- After an update, a short “What's new” sheet lists the changes once; About → What's new opens it again.
- In guest mode the Add channel sheet searches by name as you type — through the channels the app already knows, plus a live check of the text as a @username.
- Public channels can be read without joining them — their posts join the All feed, and the Channels tab lists them under “Not joined”.
- Audio tracks, voice messages and round videos keep playing with the screen off or the app in the background, with controls on the lock screen, in the notification and on your headset.
- When a voice message, round video or audio track in a channel ends, the channel's next one starts on its own, and a post with several audio files has a “Play all” button that plays the album in order.
- Drag or tap along a waveform, a progress bar or a round video to jump to any point.
- Audio tracks of 10 minutes or longer resume where you stopped, and the mini-player gets buttons to skip back 10 and forward 30 seconds.
- In guest mode voice messages play in the app.
- Voice messages and round videos you haven't played yet carry a dot, as in Telegram, and playing them marks them as listened.
- Long-pressing the speed button picks any speed from 0.5× to 2×, and speech and music each remember their own speed.
- Tapping the mini-player or swiping it up opens a full player with the cover, a seek bar, previous and next, repeat, speed, the list of what plays next and a button to open the post.
- Settings → Privacy can hide the track's title and cover from the lock screen.
- A post's long-press menu can share a screenshot of the post alone, without the menu or the feed around it.

### Changed
- The mini-player stays on screen when the navigation bar hides as you scroll, and it shows over search too.
- Long-pressing a post or a comment blurs the screen behind the menu and lifts the post at full size above it, with the reactions above and the actions below — a tall post scrolls together with the menu.
- After a long-press you can slide your finger onto a menu action and lift it to choose, and the menu's rows are larger and easier to hit.
- Tapping a round video message plays it with sound from the start, with a speed button, and while playing it grows slightly; scroll away or open another screen and it keeps playing in a small floating circle you can drag to either side, flick off the edge to stop, or long-press to return to the post, as in Telegram.
- A track that is downloading shows its progress as a ring around the play button.
- In guest mode round video messages show as circles and play with sound when tapped.
- Messages at the bottom of the screen are a compact one-line card with an icon and a small action button, and Undo shows a ring counting down the seconds left, as in Telegram.

### Fixed
- The full-screen post search no longer draws a stray line under the search field.
- A round video message that isn't downloaded yet now downloads and plays in the app instead of opening Telegram.
- A track that fails to download or play says so with a retry button instead of staying silent.
- Audio paused by a fullscreen video resumes when you close the video.
- The mini-player no longer clips its text at large font sizes, and its progress line runs right to left in Arabic and Persian.
- The speed button next to a voice message no longer shifts the waveform when it appears.
- Screen readers announce a track's position and can skip back and forward in it.
- A video or GIF playing in the feed no longer shows a sharp second copy of itself around the picture — the edges are a soft blurred backdrop instead.
- In guest mode, edits, reactions and deletions of the comments on screen now update while the post is open, not only new comments.
- Opening channels while the first fill-in after signing in is still running no longer risks a Telegram rate limit.
- Posts from channels you joined no longer go missing from the All feed, and such channels no longer show up under Other in the Channels tab.

### Build
- Ready for F-Droid: store listing, screenshots and per-version changelogs in 13 languages under `fastlane/`, a draft recipe, a Docker-free TDLib build, and no Google dependency blob in the APK.
- Releases publish one artifact per channel — Play AAB, self-updating GitHub APK, F-Droid-channel APK — plus `update.json` and `SHA256SUMS`.

## [0.14.0] — 2026-11-27

### Added
- In guest mode you can read the comments under a post, with new ones arriving while the post is open.
- After a week of regular use, the app asks once whether you want to rate it on Google Play.
- Reading without an account now goes through your SOCKS5 or HTTP proxy, photos and videos included.
- Posts you read in guest mode now count in the channels' view counters, as on the t.me website — Settings → Privacy can turn this off.
- The Channels tab can export your channel list as text or a file and import one back, and sharing channel links to Hortay offers to follow them.
- In guest mode the bell in a channel's header turns on notifications about its new posts, checked in the background about every 30 minutes — Settings → Notifications can limit the checks to Wi-Fi.
- Long reply branches in comments fold after the first two replies under a “Show N more replies” row that opens them in place, and jumping to a quoted reply opens its branch.

### Changed
- In guest mode, a t.me link to a channel you already follow opens the channel instead of the Add channel sheet.
- In guest mode, long quotes collapse to a few lines as they do when signed in, and “Show more” opens the post with its comments.
- A run of a channel's posts replying to the same post now reads as one thread joined by a thin line, instead of every post repeating the same reply quote.

### Fixed
- Guest-mode channels load older posts as you scroll back, instead of ending at the last few posts the app had fetched.
- In guest mode, Settings no longer says you need to sign in to see comments, and the Privacy row no longer mentions invisible reading.

## [0.13.0] — 2026-11-26

### Added
- A channel's info card has a Media button that opens a grid of the channel's photos and videos — tap one to view it fullscreen.
- A post's ⋯ menu and a public channel's info card can copy a link to the post or the channel.
- Fullscreen videos have a speed button: 0.5×, 1×, 1.5× or 2×.
- Buttons that channels and bots attach under a post now show up and work — links open, answers from the bot appear, and promo codes copy in one tap.
- A location post shows a map with a pin, and a live location says whether it is still being shared.
- Tapping a file in a post downloads it with a progress ring and opens it in a suitable app, instead of sending you to Telegram.
- A post or comment deleted while you are looking at it crumbles into particles, as in Telegram.
- Audio tracks show their album cover, live photos carry a LIVE badge, and a payment request shows its price.
- Tapping a quoted fragment in a post or a comment jumps to the original and briefly highlights the quoted words.
- Long posts that Telegram can summarize offer “Summarize” in their ⋯ menu, with the summary in your app language.
- The Channels tab has quick filters — Unread, Today and Hidden — with a count on each.
- A search button next to the logo searches posts across all your channels, including ones that never reached your feed — tap a result to open the channel at that post.
- A channel's info card lists similar channels Telegram recommends — subscribe in one tap or tap one to open it.
- When several of your channels forward the same post, the feed shows it once with "Also forwarded by …" instead of repeating it.
- Adding a channel now suggests channels that several of your own channels point to as similar, with "Recommended by N of your channels" under each.
- When three or more of your channels write about the same story in their own words, each of those posts shows "Also covered by …" with the other channels — tap it to see their posts.
- A channel's burst of posts folds under its first one with "N more posts in this series" and a preview of the latest, so one busy channel no longer floods the feed — Settings → Feed can turn this off.
- Posts carrying an official Telegram fact check now show it in a plate under the text.
- After jumping to a pinned post or a reply inside a channel, a corner button takes you back one jump at a time, and otherwise scrolls to the newest posts.
- Channels now show their pinned messages in a bar under the header — tap it to jump to the pinned post, tap again to step through older pins.
- The Channels tab can hide every channel from the feed or show them all again in one step, so keeping only a few channels in a long list no longer takes a tap per channel.
- Settings → Feed can now show archived channels in the “All” feed too, so channels you archive to tidy Telegram still reach your main feed.
- A Share button sits under every post, and a saved post shows a bookmark there that removes it from Saved in one tap.
- On a post without reactions, the comment count shows the faces of the latest commenters.
- Long-pressing a reaction on a comment shows who left it, and a reaction from up to three people shows their faces instead of a number.
- Double-tapping a post leaves a quick reaction — Settings → Feed picks which one or turns the gesture off.
- Settings → Feed has a word filter — posts containing the words or hashtags you list stay out of the feed.
- A post's ⋯ menu can hide its channel from the feed for 8 hours, a day, a week or until you show it again.
- The Channels tab can mark every channel as read in one step.
- A forwarded post's comments screen has an “Original post in …” row that opens the original with its own discussion, and tapping the forward's header there now works too.
- Settings → Appearance lets you pick a System, Light or Dark theme, with a Pure black option for dark mode.
- Settings → Reading lets you choose the text size of posts, comments and articles in four steps, with a live preview.
- Voice messages and audio tracks have a speed button that switches between 1×, 1.5× and 2×.
- When you scroll away from a playing voice message or audio track, a mini-player above the navigation bar lets you pause, change speed or stop it.
- The first time you open the app, it asks whether you want to read newest-first or like a chat.
- The Channels tab shows a one-time tip about the sideways swipe, and a hidden channel has a visible button to show it again.
- Reactions are drawn with Telegram's own emoji artwork, and Settings → Appearance can switch them back to your phone's emoji.
- Picking a reaction plays Telegram's animation for it, and the reactions in the long-press menu animate in as it opens.
- The app has a new icon: three cards fanned out on indigo.
- An empty feed has an “Add channel” button that opens channel suggestions right in the app.

### Changed
- The post archive lists one entry per post with its channel, time and a preview, grouped by day, with counts on the Deleted and Edited filters.
- Post archive settings follow the look of the rest of Settings, show how many posts were deleted and edited, and count saved photos and videos in the space used.
- Post archive settings can skip chosen channels.
- Past its record limit, the post archive removes whole posts — ones that never changed first — instead of cutting the oldest versions out of an edited post's history.
- A post's edit history notes when a change was found only after the app had been closed, since other edits may have happened in between.
- A post's edit history shows its versions as a row of time chips with a one-line note on what changed, keeps the post's formatting and links, and marks the changed words in place.
- Long-pressing a post or a comment opens a compact menu right next to it — reactions in a floating capsule, actions in a small card — instead of a sheet covering half the screen.
- A reply to another channel's post shows that channel's avatar and an arrow, so it no longer passes for a reply within the same channel.
- Posts in the feed and channels now use the full screen width — the channel photo and name sit in a header row above the post, so photos and text are noticeably larger.
- Reactions share one line with the post's buttons and view count and scroll sideways when there are many, instead of being cut off at the screen edge.
- The bottom navigation is now a frosted-glass bar with a label under every icon and a capsule that glides to the selected tab, and the Channels tab has a megaphone icon.
- The Channels tab shows each channel's real number of unread posts, has a search field, and hides a channel from the feed with a sideways swipe instead of an eye button on every row.
- "New posts" and "↓ N unread" now share one compact split button in the corner instead of two separate buttons over the text.
- Feed order in Settings is a two-option switch that explains the selected option underneath.
- The comments screen has a slim one-line header showing the number of comments.
- Each post has a visible "⋯" button for its actions, which used to be reachable only by long-pressing.
- Posts read cleaner: the channel name and time share one line, post text is a little larger, and comments and Share are thin outline icons under the post.
- A forwarded post is headed by its original channel or author, with “Forwarded by …” on a quiet line above, instead of the forwarding channel's name over someone else's post.
- The Share button under a post now carries the forward count, instead of a separate forward counter that looked tappable but wasn't.
- A post signed by its own author shows “Author in Channel” on one line with the channel's photo on the avatar corner, instead of a separate channel chip.
- The reply preview above a post is a compact single line, and skips the author's name when it is a reply to the same author.
- Swipeable photo albums in the feed show their position dots under the photos instead of in a dark pill that blended into them.
- Photos in a swipeable album travel to the screen edge as you swipe instead of being cut off at the text margin.
- A long formatted post ends with a plain “Read full post” link, like any other long post, instead of a wide button.
- Folder tabs above the feed are now plain labels with an underline that slides to the selected one.
- Inside a channel, its own posts show just the time instead of repeating the channel's photo and name above every post.
- A post's menu puts Save, Share and Link in one row of buttons at the top, so it is shorter.
- The view count keeps its place at the end of the line under a post instead of being cut off behind a long row of reactions.
- A channel's info card shows the channel's photo, makes links in the description tappable and puts Media, notifications and Copy link in a row of buttons.
- Fullscreen video has a slim seek bar, the quality and speed buttons sit at the bottom next to the sound button, and speed is picked from a small strip instead of a half-screen sheet.
- The "new posts" button shows "+N", so it no longer looks the same as the unread button next to it.
- Polls are lighter: each option is one full-width row, results fill the row with the percentage at its end, and your vote and quiz answers are marked with an icon.
- Voice messages have a clearer waveform that fills as it plays, and voice, audio and file cards share one look with the rest of a post.
- A file shows its type — PDF, XLSX, ZIP — on its badge, and a long file name keeps its ending.
- Spoilers in text and on media are a drifting cloud of particles that clears in a wave from where you tap, and one tap reveals every spoiler in the text.
- The pinned-message bar in a channel has its own background and a segmented marker showing which pin is on screen.
- The Channels tab has softer filter buttons and clearer rows.
- Settings are grouped into Appearance, Reading and Feed, and the app language moved into Appearance.
- Replies in a comments thread are linked to the comment they answer by a thin line, and new comments slide into place instead of jumping.
- Reaction chips are easier to tap without hitting a neighbouring one.
- Reaction, view, comment and forward counts roll to their new value, a new reaction eases in, and reactions glide to their new place when their order changes, instead of everything snapping.
- On tablets and wide windows, the bottom navigation bar, Channels and Settings keep a comfortable width instead of stretching across the screen.
- Error messages say what happened in plain words first, Telegram's rate limit is described the same way everywhere, and sign-in uses Telegram's own "two-step verification" wording.
- Tapping a photo, video or GIF grows it out of its place in the feed into the fullscreen viewer over a blurred backdrop, and closing shrinks it back — in an album, into the item you swiped to.
- The reaction panel shows the main reactions in one row and expands into a grid of all available ones.
- In guest mode the add-channel button stays on the Channels tab once you follow channels, so it no longer sits on top of the feed's unread button.
- Messages at the bottom of the screen have a lighter look and can be swiped away.
- Guest mode no longer keeps a “Guest mode” label in the header.
- Photos load over a placeholder in the picture's own colour instead of a grey block.
- The Channels tab has a compact header, and its "Find channels" button shrinks to an icon once you scroll.
- Post text breaks into lines more evenly.
- Settings rows sit in grouped blocks, each with a round icon tile that lights up when its switch is on.
- In channel suggestions and search results, Subscribe is a compact round button, so channel names and descriptions get the full row width.
- Sign-in starts with a welcome screen offering “Sign in with Telegram” or “Read without an account”, and asks for your number on the next step.
- The sign-in screens say up front that the code arrives in the Telegram app, not by SMS, and the code screen has an Open Telegram button.
- The first-run feed-order question shows a small sketch of each option and waits until the feed has its first post.
- Country names in the sign-in country list follow your app language.

### Fixed
- Signing in no longer overwrites the auto-download settings you set in other Telegram apps, and signing out no longer carries them over to the next account.
- Media that failed to load while offline retries on its own once the connection is back, and a voice message or audio track whose download fails no longer stays stuck loading.
- Cancelling a photo or video download shows a download button to start it again instead of a spinner that never finishes.
- A video whose file was cleared from the cache downloads again instead of staying stuck on its preview, and expired guest-mode videos fetch a fresh link.
- Scrolling no longer pre-downloads upcoming GIFs and videos on mobile data or roaming, and follows your auto-download settings for photos too.
- Photos and videos keep downloading, and the cancel button keeps working, while Telegram temporarily rate-limits the app.
- Comments that simply reply to the post no longer show a quote card, and a hand-picked quote in a comment shows up to four lines with a quote mark.
- The ❤ reaction shows as the red emoji instead of a black heart.
- The ❤️‍🔥 reaction shows as one emoji instead of a heart and a flame.
- The reaction panel no longer offers reactions that need Telegram Premium you don't have.
- In guest mode, posts that Telegram's web preview can't show say so instead of appearing as empty cards.
- Tapping a reaction in guest mode explains that reactions need signing in, instead of doing nothing.
- In guest mode, busy channels no longer lose the posts published between two refreshes.
- In guest mode, posts with a document or an audio file show its name, mixed albums keep their photos and videos in order, and “pinned a message” notices no longer appear as empty posts.
- In guest mode, single photos keep their real proportions instead of showing as squares, and posts forwarded from a private source are marked as forwarded.
- A guest-mode channel that has no posts yet no longer shows a load error.
- A connection that drops while a guest-mode channel is loading no longer crashes "Add channel".
- In guest mode, posts a channel deleted disappear from the feed, reaction counts keep updating on older posts, and a catch-up interrupted by a lost connection resumes on the next refresh.
- Guest mode stops checking channels as soon as you sign in or leave the app.
- In guest mode, posts show the author's signature, an edited mark and the post they reply to.
- In guest mode, tapping "Forwarded from" on a channel you don't follow opens that post instead of the Telegram home page, and a document's name opens its post.
- Scrolling to the newest posts no longer briefly shows an empty gap where posts should be.
- Tapping a paid ⭐ reaction on a comment no longer crashes the app.
- A poll vote change or retraction that fails now restores your previous vote.
- Save, Share, Copy and Open in a post's long-press menu now work on the comments screen.
- New comments and reactions arriving while a thread loads are no longer missed, and comments that fail to load offer Retry instead of an empty thread.
- Animated stickers no longer go blank while still on screen.
- Deleted posts no longer try to download their media, and opening a video fullscreen pauses a playing voice message.
- The profile's Message button shows a chat icon, and profile counts follow your app language.
- In guest mode, bookmarking a post inside a channel now shows as saved.
- The app no longer flashes wallpaper colours on launch, and the "archive in All" switch no longer flickers when Settings opens.
- Changing the device clock no longer cuts short or freezes a Telegram rate-limit wait.
- Folder tabs no longer carry over the previous account's channels after signing out.
- Signing in while offline no longer skips the first fill-in of recent posts.
- Live updates keep arriving while the app catches up on a newly loaded channel during a rate limit.
- The pinned-message bar counts every pin, and pins changed while a channel opens show up right away.
- Small photos no longer show a confusing "0 B / 41 KB" counter while loading.
- Posts you only scroll past, or that are half on screen when you leave the app, are no longer marked as read.
- Live reactions and view counts follow the post you're actually reading even when new posts arrive above it.
- A cold start in "Newest at the bottom" lands on the right unread post more reliably.
- Hiding every channel in the selected folder no longer leaves an empty feed under an invisible tab.
- A failed subscribe or unsubscribe no longer shows as done, and Discover shows the right Subscribe state after you join or leave.
- Channel suggestions load the full list once you're back online instead of keeping the offline set until restart.
- Pull-to-refresh inside a channel now actually refreshes, and double-tapping a channel no longer opens it twice.
- Links to deleted posts open the channel and say the post is gone instead of leaving the app, and t.me/s/ links open the right channel.
- Custom emoji after an overlapping one in a post no longer show as plain characters.
- Signing out clears any pending link prompt, and links with unsafe schemes no longer show a confirmation that does nothing.
- Turning the post archive off, or excluding a channel, no longer leaves copied media files piling up on disk.
- The post archive no longer loses the original version of older posts that are edited or deleted later.
- Archive search now finds text containing %, _ or \.
- Settings shows Portuguese (Brazil) as the selected language on Android 13 and newer.
- Automatic proxy switching works right after launch and keeps checking each proxy it switches to.
- Clearing the media cache now tells you when it fails.
- In guest mode, refreshes no longer re-download every channel on each sweep, an unsubscribe during a refresh sticks, channels with capital letters no longer show up twice, and search ignores letter case in Cyrillic and other non-Latin text.
- Channels moved from guest mode to your account during an interrupted move are no longer offered again.
- Saved posts from archived channels now show up in the Saved tab.
- The sign-in screen no longer offers to resend the login code when Telegram has no other way to deliver it, which only ever failed with an unclear error.
- Photo albums in the feed keep filling in after a stretch without connection, instead of staying incomplete until the app restarts.
- Opening a channel for the first time now loads its recent history instead of sometimes showing a single post.
- Scrolling back through a channel no longer stops early at a run of posts that can't be shown.
- A post deleted by the channel moments after it was published no longer reappears in the feed.
- Cached posts and channels keep opening while Telegram temporarily rate-limits the app.
- Guest-mode refresh and channel search no longer stutter the interface while pages load.
- The phone number and login code you typed survive rotating the screen or switching the theme.
- The edit-history sheet of a post no longer flickers empty while it's open.
- The edit history shows a sharp photo whenever the picture is already on the device, instead of a blurred preview.
- The post archive no longer records one edit twice when two edits arrive close together.
- The post archive catches edits made while the app was closed, the next time the post loads.
- The post archive no longer records a new version of a post whose text, formatting and media did not change.
- The post archive no longer fills up with empty "Deleted" entries for messages it never saved.
- The post archive's introduction no longer says photos and videos are never kept.
- A post archive that can't be opened no longer crashes the app or gets erased — it stays off until the next launch.
- The "edited" mark on a post no longer counts repeated copies of the same version.
- The post archive keeps the full photo or video of a post saved before its media finished downloading, instead of only a blurred preview.
- Videos and GIFs in a post's edit history show a frame instead of an empty grey box.
- A reaction emoji without Telegram artwork is drawn at the same size as the others, and artwork that failed to load is tried again.
- Signing out during the first feed fill-in no longer leaves the next account with a sparse feed.
- Rotating the phone no longer closes the fullscreen video, jumps back to the Feed tab or closes open sheets.
- Opening a t.me or tg:// link while Hortay is running reuses the open app instead of stacking a second copy, and the link is no longer replayed after rotating or returning from Recents.
- Telegram links Hortay can't open no longer relaunch the app in a loop when no Telegram app is installed.
- Messages with actions such as Retry or Open Telegram now sit above the system navigation bar, the keyboard and the bottom tab bar.
- Tapping a channel and then quickly opening comments no longer pushes the channel on top of the comments.
- A storage error while saving the post archive, or an unusual post from Telegram, no longer crashes the app.
- A corrupted settings file no longer crashes the app on every launch — the affected settings reset to their defaults.
- Signing out and switching proxies no longer hang while Telegram temporarily rate-limits the app.
- The app no longer stays stuck on "Waiting for network" when the connection returned while it was in the background.
- New posts from a channel that just changed its name or photo no longer go missing from the feed.
- A deleted post kept by the archive no longer disappears from the feed because another channel has a post with the same number.
- Accounts with very many channels now get every channel in the feed, and the first fill-in after signing in picks the channels you actually read most.
- After signing out and into another account, the feed no longer reuses the previous account's "new posts" state and scroll positions.
- View counts read "1K" instead of "1.0K" and no longer switch to a comma or native digits in some languages.
- In right-to-left languages the login code and phone number no longer appear reversed, Arabic and Persian digits are accepted there, and the unread strip, forward icon and expand arrows point the right way.
- Subscriber counts in a channel's info card follow your app language.
- Videos whose file names contain #, % or ? now play.
- Screen readers announce reactions as buttons with their selected state, say a channel's name once per avatar, and mention that long-pressing a post or comment opens more actions.
- The Subscribe button in Discover no longer clips its label at large font sizes.
- Saved posts in guest mode stay in the Saved tab after they get old, after you unsubscribe from their channel and after clearing the cache.
- In guest mode, expired photos on older posts reload instead of staying broken.
- Unsubscribing from a channel in guest mode takes effect immediately and is no longer lost if the app closes.
- A guest-mode channel whose page can no longer be read shows a load error instead of silently stopping updates, and posts keep their original time.
- Signed-in users no longer download guest-mode channel pages on every launch.
- The post archive no longer records guest-mode posts as edited when only their image links change, no longer stops loading over one unreadable entry, and skips copying very large files.
- Voice messages, audio tracks and videos with sound now pause other apps' music, pause for calls and stop when you unplug your headphones.
- A post that has comments no longer says "Comments are disabled" when they simply failed to load — it offers Retry instead.
- The archive retention period and a suggested channel's mention count now use the right word form for the number in every language.
- Saving a photo or video to the gallery works on Android 9 and older.
- A voice message or audio track that fails to play no longer leaves the player stuck.
- Scrolling up in a channel no longer stops loading older posts after the first page.
- A folder that fails to load no longer shows as empty until the app restarts.
- Choosing an app language no longer stops the app from following dark mode and screen rotation.
- Status and navigation bar icons stay readable after rotating the screen when the app theme differs from the system's.
- Reopening the app from Recents no longer reopens the link it was first launched from.
- Channel suggestions open right away when the suggestions server is unreachable.
- With both Hortay and Hortay beta installed, an unsupported Telegram link no longer bounces between the two apps.
- Deleting some files from a document or audio album no longer removes the whole post from the feed.
- A post with several files or several audio tracks shows all of them with its caption, instead of only the first one.
- Live locations no longer go missing from the feed, and an audio track keeps its caption.
- A quiz with several correct answers lets you pick several, a closed poll no longer looks tappable, and an audio track at 0:00 no longer looks finished.
- Ticking answers in a multi-answer poll no longer shifts the poll under your finger.
- A post deleted in a channel you excluded from the post archive disappears instead of lingering as a greyed-out copy the archive never saved.
- A contact post shows a person icon, coordinates read as two numbers in every language, and tapping a location opens your maps app.
- A message type Hortay can't show yet says so in your language instead of printing an internal name.
- Small controls in posts, media and the edit history are easier to tap, and screen readers announce them as buttons, tabs or switches.
- Sign-in code cells and "Read full post"-style action rows no longer clip their text at the largest font sizes.
- At large font sizes the bottom navigation labels are no longer cut off, the floating new-posts button no longer grows over the post, and Channels and Settings rows wrap instead of being cut off.
- A deleted post kept by the archive shows its channel's photo instead of a blurred placeholder.
- The "Pure black" switch appears only while the app is in a dark theme, instead of doing nothing in a light one.
- Buttons in the fullscreen viewer stay readable over bright photos.
- Channel suggestions no longer stall after the device clock is set back, and a slow suggestion lookup no longer holds up opening a suggested channel.
- The first fill-in of recent posts gives up after one timeout while offline instead of waiting on every channel in turn.
- Searching inside a channel no longer marks its older unread posts as read.
- The post archive keeps every photo of an album, not only the first one.
- A photo album no longer shows some of its photos twice after the app restarts.
- Tapping a deleted post kept by the archive opens its saved versions instead of an empty comments screen, and the "edited" mark inside a channel opens the edit history.
- "Open in Telegram" in the post archive opens the post, and is hidden where no link to it exists.
- Tapping the Feed tab a second time refreshes the feed in "Newest at the bottom" when there are unread posts.
- Inside a guest-mode channel, Share, Copy, Open in Telegram, Report and taps on a forwarded source or a quoted reply now work, and posts you read lose their unread strip.
- Guest-mode search opens again after you leave it with the system Back gesture.
- Swiping away the offer to move guest-mode channels to your account closes it for good instead of leaving the screen unresponsive.
- Signing in from a guest-mode post lands on your feed instead of a broken comments screen.
- Signing out while animated emoji are on screen no longer crashes the app.
- Exporting the post archive no longer freezes the screen, and tells you whether it worked.
- In a post's edit history, links inside changed text open the right address.
- A photo album keeps its remaining photos when its first photo is deleted.
- A partly deleted album in the post archive shows the photo that was deleted.
- Comments you only scroll past are no longer marked as read, and reading is tracked again after a Retry.
- A post's own album photos no longer show up as separate comments while its thread loads.
- The list of people who reacted keeps loading as you scroll.
- Hiding a channel, its Undo, a reaction or a poll vote still go through if you leave the screen right away.
- Guest-mode channels that couldn't be checked while moving them to your account are offered again instead of being skipped.
- Clearing the cache in guest mode during a refresh no longer brings the cleared posts back.
- A guest-mode channel page can no longer slip another channel's posts into your feed.
- A broken or oversized animated sticker shows as a still image instead of crashing the app or exhausting memory.
- A Telegram rate limit from a previous session no longer delays signing in again.
- The preview frame no longer stays over a playing video in the fullscreen viewer.
- Round video messages show the right play or pause state.
- Switching the app language back to the system default works on Android 12 and older.
- Sharing a photo or video no longer fails on phones that hide the list of installed apps.
- Channels that forbid saving their content no longer offer to save, share or copy their photos, videos and text — sharing a link to the post still works.
- Share, Copy link and Open in Telegram no longer wait while Telegram temporarily rate-limits the app.
- A fresh sign-in no longer flashes “subscribe to channels” while the first posts are still loading, and a guest-mode channel you just added shows a loading feed instead of an empty one.
- A sign-in that fails to start says the problem is in the app instead of sending you to Telegram.

### Performance
- Idle video players are released when the app goes to the background.
- The app no longer redraws every frame while idle — animated stickers and the pull-to-refresh indicator animate only when they are on screen and active.
- Guest mode does less work on launch and when opening "Add channel".
- Guest mode uses several times less data to check channels for new posts.
- The guest-mode feed no longer rebuilds every post each time a channel is checked.
- Photos and videos in the feed ask Telegram about each file once instead of twice.
- The first fill-in of recent posts after signing in finishes several times faster.

### Architecture
- The feed, folder tabs and translation cache now each handle Telegram's updates in one ordered stream instead of one listener per update type.

### Build
- CI resolves only the dependencies each job builds and reuses one Gradle process per job, so check runs start building sooner.
- Toolchain and dependencies updated: AGP 9.5, Gradle 9.8, Kotlin 2.4.21, Compose BOM 2026.09 with Material 3 1.5.0-rc01, Media3 1.11, Coil 3.6, OkHttp 5.5, SQLDelight 2.4, DataStore 1.3, JUnit 6.1.3 and refreshed CI actions.
- CI retries dependency downloads before building, so a brief Maven or Gradle outage no longer fails the build.
- Beta builds run only for commits pushed to the main branch, and releases must come from main, pass the unit tests and pass a 16 KB page-size check.
- App downloads no longer carry translations for languages the app doesn't ship.
- The app is about 2 MB smaller on disk, and beta builds about 9 MB smaller.
- Debug builds install next to the Play and beta builds under their own application id.

## [0.12.0] — 2026-07-16

### Added
- Richly formatted posts now render natively — headings, ordered and checklist lists, tables, collapsible sections, quotes, code blocks, photo collages and swipeable slideshows.
- Mathematical formulas in richly formatted posts now render as proper equations — tap a formula to enlarge it, long-press to copy its source.
- A long richly formatted post in the feed now fades into a "Read full post" button that opens the whole document.
- A wide table in the feed now shows a compact preview with a "View full table" button that opens it fullscreen to pan, pinch-zoom, and copy as tab-separated text.
- Audio tracks and voice messages now play inline in the feed — a play button, a progress bar, and a waveform for voice — instead of only opening in Telegram.
- A map location inside a richly formatted post now opens in your maps app when tapped.
- Footnotes and cross-references inside an opened article are now tappable — a cross-reference jumps to its spot, opening any collapsed section on the way, and a footnote opens a short preview with a jump to its source.
- The feed can now be refreshed through a screen-reader accessibility action.
- Screen readers announce the "new posts" alert as it appears.
- Password managers can now fill the phone number, login code and 2FA password on sign-in.

### Changed
- Opening a richly formatted post now reads as an article — tuned heading and paragraph spacing, a comfortable text column on wide screens, edge-to-edge images, wide tables that scroll under the screen edges, and full-length media captions.
- On tablets and in desktop windows, the feed, channels and the sign-in form keep a comfortable reading width instead of stretching edge to edge.
- Tapping the @username in a profile now has a comfortable touch target and tells screen readers it copies the username.
- Block quotes now share one cleaner style everywhere — a rounded, softly tinted panel with an accent bar, in regular and richly formatted posts alike.
- Code blocks now carry a copy button and a language label, scroll long lines sideways instead of wrapping them, and tuck a very long block behind a "Show more".
- Photo and video albums in the feed now show a position indicator as you swipe, so you can tell how many items are left.

### Fixed
- Video player controls now announce play, pause and mute to screen readers in your interface language instead of English.
- SCAM and FAKE badges on posts and profiles now follow the interface language.
- Screen readers now announce navigation tabs with their selected state.
- Photos, videos, GIFs and video messages in posts are now described to screen readers.
- The cancel button on downloading media is now labelled for screen readers.
- Proxy status colours are now readable in dark theme, and the "reachable" label meets contrast standards in light theme.
- Long-pressing a post no longer crashes the app when the quick-action labels don't fit the row — the extra actions tuck into a "…" menu instead.
- The rest of a truncated richly formatted post now loads in place with a brief placeholder and a Retry option if it can't be fetched, instead of appearing with no sign there was more.
- Tapping a footnote or reference link in a richly formatted post that leads outside Telegram now asks for confirmation first, like every other external link.
- A richly formatted post edited while you're opening it now keeps the newer version, instead of being replaced by the older copy it was still loading.

### Performance
- Long richly formatted posts are lighter to scroll past in the feed — a card now builds only the preview it shows, not the whole document with its tables, collapsible sections and media.

## [0.11.0] — 2026-07-15

### Changed
- The app now uses Hortay's own periwinkle colours by default — wallpaper-matched colours stay available in Appearance.
- Cleaner reading canvas — post cards lighten, an unread post shows a single edge strip instead of a full-card tint, and reaction chips rest as outlined ghosts that fill with lavender when you pick one.
- The "new posts" alert stays centred and the "↓ N" unread button keeps its corner, laid out so they can never overlap — instead of two badges colliding or one button changing meaning under your finger.
- The feed's wordmark, folder tabs and the status bar above them now tint as one surface when posts scroll under them, so the first post no longer collides with the tabs; channel screens tint their header and status bar the same way.
- Photos, videos and link previews carry a faint hairline frame so a light image no longer dissolves into the background.
- Comment replies indent with smaller reply avatars and a capped depth, reading as a conversation instead of a staircase running off the screen edge.
- Long-pressing a comment now highlights the whole row edge to edge, instead of a tight grey box pressed against the text.
- Settings use one consistent icon style, section headers are quieter, and the profile header gradient is softened to harmonise with the app's palette.
- Channel rows show when each channel last posted, mark unread channels, and flag channels you've hidden from the feed.
- In Discover and Add channel, the Subscribe button keeps a fixed size and shows a spinner then a checkmark as it works, and the search box now reads as a rounded search bar instead of a form field.
- Pull-to-refresh shows a custom indicator with a haptic tick at the release threshold — a clean disc while you pull, the app's morphing loading shape while it refreshes.
- The fullscreen media viewer rests its controls on a subtle gradient so they stay legible over any photo.

### Fixed
- Pull-to-refresh while offline now reports the failure instead of silently pretending the feed refreshed.
- Signing out now fully clears the previous account's session — a slow background fetch can no longer re-insert its posts, and the guest-migration prompt no longer offers the previous account's channels.
- In guest mode, images whose temporary links expired now reload automatically when they fail to display, instead of staying broken until the next background sweep.
- Guest-mode custom emoji now survive an app restart without re-downloading, and a temporary network failure no longer leaves them blank for the whole session.
- "Clear cache" in guest mode now also resets custom-emoji images instead of leaving broken ones until restart.
- Guest-mode search now finds text containing %, _ or \ characters.
- A video you swipe to in the fullscreen viewer now resumes correctly after leaving and returning to the app.
- Switching the app language now works on every Play Store install, including languages not present in the device's system settings.
- Guest mode now always opens on the Feed tab after a fresh launch, matching signed-in behaviour.
- Going back to the feed from a channel or comments now lands on the exact post you left, instead of a nearby spot when posts loaded in the background while you were away.
- Returning to a comments thread no longer loses your reading position when the thread takes a moment to reload.
- Photo albums that arrived while the app was closed now fill in all their photos when you scroll to them, instead of sometimes staying stuck on a single image.
- A fresh album landing in the feed no longer briefly shows with only part of its photos while the rest arrive.
- An album of documents or audio files no longer renders as a blank card.
- Reactions and view counts on the post you're reading now keep updating live even when the previous post you read was from the same channel.
- Brand typography now renders identically on every launch — including offline and on devices without Google Play Services — instead of briefly showing a fallback font and reflowing the whole screen.
- Videos in the fullscreen viewer no longer flash black before the first frame — the poster stays visible until the video is ready.

### Performance
- Live counters (views, reactions, unread) keep a fixed width so neighbouring elements don't shift when a number ticks, and reaction counts roll their digits in place.
- The feed gently staggers its cards into place on a cold start.

### Build
- Releases are now built, signed, and published by CI on a version tag, with an automated beta channel for testers on every green build of main — no release is built on a developer machine.
- Toolchain and dependencies updated across the stack: Kotlin 2.4, AGP 9.3 (Gradle 9.5), Compose BOM 2026.06 with Material 3 1.5.0-alpha23, OkHttp 5, JUnit 6, and the rest of the Dependabot backlog.
- StrictMode (main-thread disk/network I/O and leaked-resource detection) in debug builds.
- Automated dependency updates and vulnerability scanning via Dependabot and OSV-Scanner.
- Third-party dependencies consolidated into the Gradle version catalog; androidx.browser updated to 1.10.0.
- Inter and Plus Jakarta Sans are now bundled with the app instead of fetched at runtime, dropping the Google Fonts / Play Services font dependency.

## [0.10.5] — 2026-06-01

### Added
- Connect through a proxy — add SOCKS5, HTTP or MTProto servers by pasting a Telegram proxy link or entering the details by hand, pick the active one, and check each server's reachability and latency.
- Proxy can be set up on the sign-in screen too, so you can get online to sign in from a network that blocks Telegram.
- If the active proxy stops responding, the app automatically switches to the next working one in your list instead of getting stuck.

### Changed
- The login-code screen now tells you the code arrives in your Telegram on another signed-in device, not by SMS, so you're not left waiting for a text that never comes.

### Fixed
- In guest mode, typing a channel name or link by hand into "Add channel" now starts the search — tap the keyboard's search key or the "Find" button — instead of only working when a link was auto-filled from the clipboard.
- After restarting the app the feed again shows several recent posts per channel, instead of collapsing to just the single latest post from each channel.

## [0.10.4] — 2026-05-31

### Fixed
- Fixed a crash when an animated WebM sticker or custom emoji (transparent, animated) appeared in the feed on many arm64 phones — the transparent-sticker decoder now picks code paths that match the device's processor instead of assuming the newest instruction set.

## [0.10.3] — 2026-05-31

### Added
- Find and add channels without leaving Hortay — search public channels by name when signed in, and pick from curated suggestions grouped by topic (news, technology, culture, science, humour…) in both signed-in and guest modes.
- Channel suggestions now show each channel's avatar, real name and subscriber count, with the author's own channels highlighted at the top.

### Changed
- The suggested channels are a refreshed, verified set loaded from an online list — Ukrainian channels first for Ukrainian readers, an international set otherwise — so it stays current without an app update.

### Fixed
- Guest mode's empty feed no longer offers "Open Telegram to subscribe" — a Telegram account subscription never reaches the anonymous feed, so the empty state now points to adding a public channel with the + button.
- A long feed post with a block quote no longer cuts a line of text in half where it collapses — the "Показати більше" trim now lands on a clean line boundary, including inside the quote.
- Collapsible quotes now preview collapsed to a few lines in the feed too, instead of always showing in full, with a chevron marking there's more — tap the post to open it and expand them.

## [0.10.1] — 2026-05-31

### Changed
- The home feed's top bar and bottom navigation now slide away as you scroll without dragging on the gesture — the feed follows your finger 1:1 instead of stalling while the bar collapses.

### Fixed
- On a fresh launch the feed's folder tabs no longer cover the top of the first post and the brand bar now collapses fully on scroll, even when your folders or archive finish loading a moment after the feed appears.
- In guest mode the bottom navigation now slides away as you scroll the feed, and the add-channel button lowers to follow it instead of both staying fixed.

## [0.10.0] — 2026-05-30

### Added
- Collapsible quotes open collapsed to a few lines with a chevron to expand or collapse them everywhere — feed, channels, comments and the open post — instead of always showing whole.
- Tapping a link, @mention or hashtag now highlights it with a rounded, padded fill, giving the same clear press feedback across every link type.

### Changed
- Block quotes now look and collapse the same on every surface — a padded accent box sized to its text with a quote mark in the corner — instead of a cramped, always-open band in the feed and channels.
- Code blocks now render in a box with their language label, instead of a ragged inline highlight that broke across lines.
- Web link previews now sit in the same accent-bar-and-tint frame as block quotes, so a pulled-in link reads as the same kind of reference.
- Tapping a post or its "Show more" opens the full post and its comments scrolled to keep your reading position, instead of jumping to the top of a long post.

### Fixed
- The "next unread" button now marks the post you were on as read immediately and steps to the next one, instead of sometimes re-landing on the same post and leaving it unread until you scrolled.
- A tapped link, @mention or hashtag that wraps across lines now highlights as one connected shape, instead of a separate rounded pill on each line.
- Link highlights and entity styling (inline code background, underline, strikethrough, spoiler covers) now hug the actual text instead of spilling onto leading or trailing blank space.
- A post with a quote or code block now collapses as one with a single "Show more", instead of showing a separate "Show more" for each stretch of text between the blocks.
- A quote or code block at the very top or bottom of a post now keeps its padding instead of sitting flush against the text edge.
- Posts and quotes no longer render with stray empty lines hanging off the top or bottom, and the gap around quote and code blocks is now consistent.
- Switching between folder tabs (Archive ↔ All ↔ a folder) no longer flashes a row of skeleton bars over the see-through feed for a moment before the posts settle.
- Custom emoji now display inside poll questions, descriptions and options, instead of showing as an empty placeholder box.
- Photo and video albums now open complete on the first launch instead of occasionally showing a single item until you tapped the post.

### Architecture
- Navigation migrated to Jetpack Navigation 3 (`NavDisplay`), replacing the hand-rolled overlay stack across both authenticated and guest modes — predictive back, per-screen saved state and view-models are now framework-owned.

## [0.9.1] — 2026-05-29

### Fixed
- The "next unread" button now reliably marks the post it lands you on as read, so the counter ticks down and each tap steps to the next unread instead of occasionally sticking on the same post.
- A post's reactions, view count and reply count now keep updating live while you're reading its comments, instead of freezing at the values they had when you opened it.
- Custom-emoji reactions no longer briefly show the same emoji twice when a post's reactions re-order while loading — each reaction now keeps its own image instead of borrowing a neighbour's.

## [0.9.0] — 2026-05-29

### Added
- Video stickers and animated custom emoji now show their real transparency and animate inline, instead of appearing as a flat square or a frozen image.
- Guest mode's empty Channels screen now offers a few popular channels to add with one tap, instead of leaving you with a blank field.
- Screen readers now announce which posts are unread, matching the unread strip sighted users see.
- Screen readers now announce the "new posts" divider as a section heading, so the read/unread boundary is reachable by heading navigation.
- Reactions, bookmarks, poll votes and the main action buttons now answer with a subtle haptic tap.
- Long-press a post or a comment to react with any available reaction, not just the ones already on it — picked from a Telegram-style strip at the top of the menu.
- The post menu now has a "Select text" action that opens the text so you can select and copy any part of it; long-pressing a comment also offers "Copy text".
- Channel posts now show their forward count alongside views and comments.
- Settings → Appearance lets you keep Hortay's own colours instead of your wallpaper's palette (Android 12+).
- Your profile and other people's profiles now show their own Telegram colour — a matching gradient behind the photo and a coloured ring around the avatar.

### Changed
- Unread posts now carry a faint tint across the whole card, not just the edge strip, so the read/unread boundary reads at a glance and fades away as a post is marked read.
- The post long-press menu now leads with Comments, Share and Open as a single button group, with the remaining actions listed below.
- Spoiler reveals and the fullscreen photo viewer now honour the system "remove animations" setting, staying still for motion-sensitive users.
- "Next unread" and home-tap jumps now land your oldest still-unread post at the top of the screen with its header fully visible and a brief highlight, and step forward to the next unread as you read — instead of bouncing back onto a post you had already opened or landing it cut off under the bar.
- Tapping a post's channel name now opens that channel scrolled straight to the post you tapped, with a brief highlight, instead of landing at your last-read position.
- Revealing a spoiler now disintegrates the dot cloud as a left-to-right sweep that crumbles evenly and blows away, matching Telegram's dissolve, instead of the old uniform burst from the centre.
- Ukrainian interface now speaks in a consistent informal tone, with wording and grammar fixes throughout.
- The Profile tab is reorganised Telegram-style: quick Appearance and Feed switches stay up top, while Data & storage, Privacy and About each open as their own page.

### Fixed
- Posts now get marked as read as soon as 60% of the card is on screen for half a second, instead of staying unread until you scroll them further into view — including posts taller than the screen, which would previously stay unread forever and trap the "next unread" pill on the same row.
- Tapping a reply quote, a forwarded source, or a channel name now lands with the post's header at the top of the screen — tall posts no longer open with the header cut off above and the middle of the post in view.
- The "Newest at the bottom" feed now behaves like a real chat — the newest post sits at the bottom, new posts arrive there and the channel follows them as they come in, and switching feed direction no longer leaves the scroll in a strange spot.
- Opening a channel in "Newest at the bottom" now lands on your oldest unread post with the unread queue visible below it, instead of pinning it to the bottom edge with already-read posts filling the screen above.
- Signing out now warns that it will erase your local post archive — shown only when the archive is turned on.
- A post you're viewing no longer gets marked as read while the screen is off or the app is in the background.
- Media now dissolves into place as it loads instead of popping in — photos, channel and author avatars, stickers, custom emoji and GIFs no longer blink a grey placeholder before appearing.
- Switching to Channels or Settings and back to the feed no longer flashes a skeleton — the feed paints in place at the same scroll position instead of replaying a loading state.
- Channel avatar on a deleted-post tombstone no longer flickers between the initial letter and the photo when other channels in the archive update.
- Settings → Source code row and the long-press link sheet's Share action now show their proper icons instead of a generic `?` placeholder.
- Tapping the empty space between a post's channel name and its timestamp no longer drills into the channel — only the channel name, verification badge and chevron itself respond now.
- Scrolling past deleted posts no longer stalls the feed or slows neighbouring posts from loading — a deleted post shows its cached preview instead of endlessly retrying media Telegram has already removed.
- Photo albums now reopen with all their photos after relaunching the app, instead of showing a single photo until you scrolled to the post.
- The post archive no longer crashes the archive screen when a saved revision can't be read — the unreadable entry shows blank and the rest of the history still opens.
- Archive cleanup no longer leaves behind orphaned media files on disk when trimming old snapshots.
- Tapping Submit twice in quick succession on the phone-number screen no longer clears the number you typed.

## [0.8.0] — 2026-05-25

### Added
- Post archive: edited and deleted channel posts are saved locally with a visual diff between versions — disabled by default, configurable in Settings → Post archive.
- Archive now snapshots photo, video, animation, document, audio, voice and round-video media at capture time, so the revision sheet shows the deleted post's media instead of just its text. When the full file isn't in Telegram's cache the inline preview is shown blurred with an honest "preview only" label.
- App now reads in 11 more languages — Russian, Spanish, German, French, Italian, Portuguese (Brazil), Polish, Turkish, Indonesian, Persian and Arabic — pick yours in Settings → Language or via the system per-app picker.

### Changed
- Feed-order toggle in Settings is now positional — "Newest on top" / "Newest at the bottom" with one-line subtitles — and switching it pops a confirmation explaining where new posts will appear.
- The post's unread strip now collapses with a brief shrink-and-fade when dwell-ack marks the post read, instead of a passive opacity fade.
- Empty Timeline and Channels tabs now offer an "Open Telegram to subscribe" button — channels you join there flow back into Hortay via the existing update stream, no manual refresh needed.
- The "Action required" auth screen (banned number, premium required, email confirmation, etc.) now has a one-tap "Open Telegram" button next to Retry.
- Guest mode now offers a tappable "Sign in" — inside the post-detail screen when comments are gated, and as the action on the "sign in to open private channels" snackbar.
- Paid (⭐) reactions are visibly dimmed and tapping one offers to open *that specific post* in Telegram, not the Telegram root.
- Channel-drill author chips show a subtle "›" chevron when the tap leaves the current screen, separating navigation from in-place actions.
- Replies and inline quotes in posts and comments now sit inside a soft accent-tinted block with a small corner glyph, matching Telegram's modern reply and quote look.
- Swipe-to-dismiss in the fullscreen photo viewer now fades the dim away with the gesture and no longer carries a light-grey sheet around the photo's letterboxed edges — the feed underneath becomes visible as you pull the photo down.

### Fixed
- A rare custom emoji-status with a malformed animation no longer crashes the app on draw — the affected emoji falls back to its static thumbnail instead.
- First sign-in on a fresh install no longer leaves the feed with only one post per channel — the top channels you read most start populated with a few recent posts each, so the feed lands with real scroll headroom instead of two screens of single-post cards.
- TDLib operation errors no longer surface the internal numeric code to users ("Couldn't refresh feed (400)" → "Couldn't refresh feed").
- Hashtag tap no longer promises the feature in "the next update"; the snackbar now describes the actual limitation (search works inside a channel).
- The "X new posts" pill now stays visible at every scroll position, including at the very top of "Newest on top" and the very bottom of "Newest at the bottom" — previously it auto-hid at the freshness edge and the arrivals could end up off-screen with no way to see them short of a pull-to-refresh.
- The "Unread" divider in "Newest at the bottom" feed now reads "New posts" — same wording the floating arrival pill uses, since both surfaces mean "posts you haven't read yet" from the reader's point of view.
- Voting in a poll no longer creates a fake "edit" entry in the archive — only real admin edits are recorded.
- Live-location ticks, paid-media reveals, self-destruct timer expiries and other internal TDLib content updates no longer fill the archive with false revisions.
- The post-archive revision timeline now anchors the first dot at the post's publication time, so a freshly-edited post reads as "published → edited" rather than the first dot misleadingly carrying the edit timestamp.
- Archive purge and retention sweep no longer leak media files on disk — clearing snapshots also reclaims their image and video bytes.
- Deleted comments no longer appear as ghost cards in the channel feed — the tombstone reconstruction now scopes itself to channel posts and leaves comment deletions inside their discussion thread.
- The post-archive revision timeline keeps the publication-time anchor even on the rare cold-start race where an admin's edit reaches the app before the as-published snapshot — earlier the two dots could read out of order.
- Edits and deletions made while the app was closed are now archived on the next launch — previously only posts visible in the feed at the moment of the change were recorded, so a delete arriving via Telegram's catch-up stream for an older post slipped past the archive.
- Empty tombstone cards no longer appear at the bottom of the feed — deleted posts whose content was never captured (typically posts that were already edited the first time the app saw them) are now either archived on ingest with their first-observed state, or hidden from the feed if their content is genuinely unrecoverable.

## [0.7.0] — 2026-05-21

### Added
- Settings → Profile now opens with a Telegram-style header card: avatar, display name and @handle or phone number, with a premium star indicator if your account has it.
- Comment authors who have Telegram Premium now show a small gold star next to their name, matching the indicator in user profiles.
- Custom emoji-status renders in place of the gold star wherever a user identity is shown — settings hero, user-profile sheet, and comments — including NFT / collectible-gift statuses (rendered as the gift's model emoji), and respects the status's expiration date.
- Settings → Author now has a "Source code" row that opens the app's GitHub repository.

### Changed
- The Premium badge in your own and other users' profiles is now a gold filled star, matching Telegram's own indicator instead of the previous placeholder glyph.
- Settings has a single "Sign out" action again — the duplicate "Continue without account" row is gone. Sign out lands you on the auth screen where "Read anonymously" is already one tap away.

### Fixed
- Reactions, view counts and reply counts now refresh live on the post you're reading in the feed — previously the feed often opened a chat for a neighbouring partially-visible card and the post you were actually looking at stayed silent until you scrolled past it.
- Reactions on an opened channel update in real time instead of staying stuck on the values they had when the screen first painted.
- A reaction change that arrived in the same ~200 ms window as a view-count heartbeat is no longer swallowed by the heartbeat.
- Channels with no posts in the last few seconds before sign-in no longer go missing from the feed until you pull-to-refresh — every subscribed channel's latest post lands on first sign-in regardless of cold-start update timing.
- Archived channels show up in the "Архів" tab immediately after first sign-in instead of only after you toggle archive state in another client.

### Performance
- Cold-start feel: the daily storage sweep no longer runs alongside the chat-list load, so the first feed paint after launch lands sooner.

## [0.6.0] — 2026-05-19

### Added
- Round video messages play inline with progress ring, time chip, tap-to-pause and independent mute toggle.
- Hide channels from the home feed without unsubscribing (Channel info → "Hide from feed"; Settings → Hidden channels manages the list).
- Settings → Privacy → "Invisible reading" hides online status in Telegram while reading Hortay.

### Changed
- Posts now mark as read after 500 ms of viewport-stable dwell, down from 1 s.
- Opening a comments thread or user profile is instant — the destination enters its transition animation in the same frame as the tap, prefetch runs in parallel, and fast loads paint zero skeleton; only opens still loading past 120 ms surface a skeleton.
- Opening a channel from a feed post waits briefly (up to 400 ms) for the deeper history to land before mounting the screen, so the channel always opens with the full slice in place — no more "one post then 79 older posts visibly merge in above" on cold first opens.
- Skeleton anti-flicker grace tracks the system animator-duration-scale, so users who disabled animations see feedback immediately and users on x2 animation speed get a proportionally longer grace.
- Tapping the forwarded-from author on a forward chip drills into the source channel AT the original post, not just at its newest entry.
- Auto-download settings (Wi-Fi / Cellular / Roaming) now sync across Telegram clients via your account.
- Tapping an `@username` mention in a post opens the in-app user profile sheet instead of bouncing out to Telegram.
- The "↓ N unread" affordance in `OldestUnreadFirst` mode is now a circular scroll-to-bottom FAB with a count badge that softly bursts on press; tap returns you to the boundary where you left off reading, and the pill stops looking like a twin of the "X new posts" alert when both surface at once.
- Post timestamps and FLOOD_WAIT countdowns now space the number from its unit (`5 хв`, `45 с`) instead of gluing them together.

### Fixed
- Empty folders and folders without channel matches now auto-hide from the tab bar instead of staying visible until you tap them.
- Opening a channel from a feed post no longer shows a single post that suddenly grows into the full history mid-scroll; the screen waits for the deeper load and mounts the list in one frame at the right anchor.
- Returning from a channel to the feed no longer jumps to a different post when an album-tailed channel hydrates in the background.
- Channel scroll-up no longer hits an invisible "loading limit"; pagination now triggers near the older edge instead of running away on cold entry in OldestUnreadFirst mode.
- Scroll position is preserved on return from a channel and while scrolling inside a channel; reply chains no longer collapse into a Thread row, so LazyColumn's keyed anchor stays put through every ingest.
- Poll voting works — TDLib code 406 is treated as a silent no-op instead of surfacing as an error and reverting the vote.
- Channel cards paint on the first frame of entry; no white flash before the post appears.
- Channel entry no longer flashes a skeleton on fast resolves (now gated behind a 600 ms grace).
- Returning from Comments → ChannelScreen lands on the feed row you left, not at the top.
- Channel header subscriber count appears on the first frame instead of with a delay.
- Inline videos and GIFs render at correct aspect ratio on autoplay mount.
- Opening a cached channel from the feed no longer flashes a skeleton.
- Channel title no longer jumps upward when the subscriber count loads.
- Snap-scroll mode now lets you read tall posts and feels predictable on gentle flings (one fling = one logical step).
- Feed scroll position preserved across tab swaps even when read cursors advanced under the user.
- `OldestUnreadFirst` no longer lands on ancient or admin-owned posts on cold start.
- Albums render correctly in comments: no phantom comments from album mirrors, and albums posted as comments group as one card.
- "↓ N" unread pill no longer skips every second post; dwell-ack requires the row to be fully visible and the scroll idle.
- Deep-link to an old post no longer surfaces "link not found" on a busy feed; the merged-feed size cap is removed so the just-fetched anchor isn't evicted before the resolver sees it.
- Comments load in one chronological pass instead of revealing the newest first and then squeezing older comments in above.
- Long posts and media captions now collapse with "Показати більше" even when they contain a quote block.
- Tapping the channel chip from a post opened from the feed and swiping back now returns to the post instead of the feed; tapping a channel that's already one swipe-back away pops to it instead of stacking a duplicate.
- Cold-start feed now includes every subscribed channel's latest post, not only channels with an unread one — read context is back in Newest mode and `OldestUnreadFirst` no longer collapses to a tiny unread-only list.
- `OldestUnreadFirst` no longer lands on a weeks-old dormant unread when fresh unread exists; the cold-start anchor picks within a 7-day recency window and falls through to the newest post when nothing recent is unread.
- Never-opened / freshly-joined channels show the unread strip on their posts instead of silently appearing read until the user opens the chat.
- Cold-start anchor no longer lands on a self-authored post in an admin / outgoing-only channel — the `0 / 0` cursor shape (TDLib invariant for channels with no incoming reads) is no longer interpreted as "everything unread".
- Switching folder tabs no longer auto-scrolls onto a weeks-old dormant unread; the same 7-day recency floor that protects the cold-start landing now applies to every scope jump (folder switch, NavBar home re-tap, ↓N pill fallback).
- Returning to the feed from a deep drill (channel → comments → back-back) no longer lands on a post that loaded into the background while the overlay was up; the cold-start anchor is now pinned to the post identity instead of its row index, so ingested history above it can't shift the anchor onto a different row.
- Switching scope (Archive ↔ All, folder ↔ folder) no longer flashes the previous scope's row OR a skeleton for a frame before settling; the scope is now part of the scene identity, and the UI-state latcher initialises directly with the freshly-built Ready value, so LazyColumn mounts at the correct row on the very first paint.
- Video stickers loop cleanly from the start on every cycle instead of getting stuck replaying just the last fragment after the first pass.

## [0.5.0] — 2026-05-17

### Added
- Interactive polls: tap to vote, quiz reveal, multi-answer staging, live countdown, photo banners, explanation sheet.
- Tapping any author surface opens a user profile bottom sheet (avatar, name, presence, bio, personal channel).
- Settings → About → "App language" pins UI language independently of system locale (uk/en).

### Fixed
- Tapping a reply quote / channel chip / foreign-author header inside comments uses an atomic `replaceTop` push — no more flash-and-snap-back.
- Channel header avatar in `ChannelScreen` shows the channel photo, not the latest personal-author admin's avatar.
- Tapping a foreign-channel author header drills into that channel instead of being a dead surface.
- Tapping a reply quote on a comments anchor drills into the original and lands at the replied-to post.
- Icons across the app match their semantic role — Wi-Fi, Cellular, Roaming, Photos, GIFs, Report, etc.
- "Data Saver is on" banner uses the active-state glyph.
- Opening a channel issues `OpenChat` first, so cold-cache history loads instead of showing "No posts".
- In-app channel-opens for non-channel targets show a snackbar instead of an empty channel screen.
- Custom-emoji TGS no longer crashes on stickers with malformed gradients.
- Live comments overlay no longer splices in comments from sibling threads in the same discussion group.
- Feed no longer scrolls up onto the previous post after returning from a drill or comments overlay.

### Performance
- Comments, report sheet, and country picker switched to `ImmutableList` so Compose skips recompositions when state is unchanged.

### Build
- LeakCanary in debug builds.
- Compose Compiler stability reports now generated under `app/build/compose_compiler/`.
- `compose_stability.conf` marks `kotlinx.collections.immutable` types as stable.
- R8 `-repackageclasses ''` shrinks the DEX string pool.
- Cleaned a dead ProGuard rule and several K2 smart-cast leftovers.

## [0.4.0] — 2026-05-15

### Added
- Fullscreen photo viewer: double-tap zoom, pinch-pan with bounds clamp.
- Share button in fullscreen media viewer.
- Web link previews render every `LinkPreviewType*` TDLib ships.
- Telegram Stars paid posts show locked / unlocked state instead of being dropped.
- Paid (⭐) reactions render as star pills (read-only).
- Invoice / Giveaway / Game / Story / Gift posts render as "open in Telegram" cards instead of being filtered out.
- Document / Audio / Voice-note / Video-note cards route taps to Telegram.
- Feed mode `OldestUnreadFirst` with read/unread boundary anchor.
- Snap-scroll mode.
- Per-chat read state with unread strip on the card edge.
- Inline retry on failed guest-mode channel rows.
- Floating "↓ N" unread-remaining counter.
- Settings → Feed → "Autoplay videos in feed" toggle.
- Authenticated Settings → "Continue without account" routes to guest mode without reinstall.
- Guest-mode tap on a post body surfaces a snackbar explaining comments need sign-in.

### Changed
- Default feed order is now `OldestUnreadFirst` (chat-app idiom: read on top, unread queue below, lands at boundary).
- Spoilers reveal as a Telegram-style shimmering particle cloud with Thanos-disperse animation.
- Channels-row status folded into `@handle · status` subtitle.
- Channel-drill rendered as overlay above the always-mounted feed.
- Channel lists, channel-info sheet, and the country picker use Material 3 Expressive `SegmentedListItem` / `ListItem`.
- `OldestUnreadFirst` boundary rule rendered as a peripheral session anchor.
- Feed / channel / deep-link state unified into one declarative state machine; first paint lands at the correct anchor in one frame.
- "↓ N unread" / "↑ N new" / NavBar home-tap pills do an instant jump with brief highlight for far targets, smooth scroll for near ones.
- Deep-link landings show a skeleton, then snap to the target in one frame.
- Guest-mode "Clear cache" asks for confirmation and keeps bookmarks.
- Guest-mode retry available for `NotFound` / `Private` channels.
- Guest-mode polling runs only when in guest mode AND foreground.

### Fixed
- Guest fullscreen viewer Save / Copy / Share work via Coil's on-disk cache; web-mode videos share the CDN URL.
- Fullscreen photo: zoom-out via second double-tap now actually fires.
- Floating "↓ N" pill no longer obscured by the guest-mode FAB.
- Centre play button on an ended video restarts from the beginning.
- Short videos (≤ 60 s) loop in fullscreen too.
- "↑/↓ N new posts" pill lands at the first new post, not the one before.
- Inline reply quote tap scrolls and highlights in the destination, not under the feed.
- Cross-channel reply tap passes the target message id through to the new channel screen.
- Polls / checklists / audio / documents expose text in quote cards.
- Report action uses a moderation glyph instead of the `?` fallback.
- Reactions on the post-detail anchor and on comments actually toggle.
- Fresh posts reach `OldestUnreadFirst` feed without restart.
- Cold-start scroll-pin no longer fires on mid-session arrivals.
- Photo albums no longer ship with missing members on slow networks.
- Cold start waits for the fresh feed; falls back to the cached snapshot only on failure.
- `OldestUnreadFirst` doesn't auto-scroll to the bottom when cursors absent.
- `OldestUnreadFirst` doesn't flash a random ancient post as the first visible card on cold start.
- Editing an album caption no longer collapses the card to a single photo.
- 5-photo album restore on relaunch via targeted `GetMessage` upgrade.
- Snapshot preserves saved album siblings of currently-degraded albums.
- Album cards stay unread until the chat cursor crosses the highest member id.
- Album dwell-read advances the cursor past every member id.
- Share / Open-in-Telegram fallback URL fixed for real-channel ids in `[1, 2^32)`.
- Web-mode media URL rotation re-fetches when a CDN token expires.
- Feed ordering deterministic across refreshes on same-second timestamps.
- `OldestUnreadFirst` boundary divider latched on landing and PTR — no more migration under scroll.
- Deep-link to a pruned target surfaces "link not found" after a 1500 ms grace instead of hanging.
- Guest single-channel screen reads through the per-channel SQL DAO — no more truncated history.
- Guest single-channel screen no longer overlaps the status bar.
- Guest channel chip on a post opens that channel in-app.

### Performance
- Reactions flip optimistically across feed / channel / post detail / comments; server reconciles via `UpdateMessageInteractionInfo`.
- Feed scroll jank rework: snapshot-state cursors, per-item viewport-centre state, `contentType` per FeedItem, conditional autoplay probe, scroll-gated MediaCache resync, late-drop minithumb.
- `TdVideoPlayer` texture attach moved to `factory`.

### Architecture
- `TimelineUiState` / `ChannelUiState` sealed unions; pure `buildUiState` + latched `reduce` + `rememberLatched` replace ~110 lines of `LaunchedEffect` + `snapshotFlow` pinning.
- `LazyListState` constructed once per route via `rememberSaveable(saver)`.

### Build
- Removed three unused Gradle deps (`androidx-navigation-compose`, `compose-material-icons-extended`, `sqldelight-primitive-adapters`).

## [0.3.0] — 2026-05-12

### Added
- CSAE-compliant in-app reporting (`ReportChat`, guest-mode delegation, audit log).
- Safety section in Settings (Report, Child safety, Privacy).

### Changed
- `ChannelScreen` extracted; `TimelineScreen` is feed-only.
- Inline links no longer underlined.
- Reply pill hidden on zero-reply posts.

### Fixed
- Cold launch always lands on Home top-of-feed.
- `#hashtag` taps scope to current channel; `tg://search` URLs parsed.
- Deep-links to inaccessible posts no longer hang on skeleton.
- Link resolver hardening (scheme allowlist, logout invalidation).
- Auto-download skipped during boot; metered networks → photos only.

### Performance
- Cold-start RPC budget cut ~30×.
- Custom-emoji TGS: janky frames 28% → 14%.
- Comments prefetch debounce 700 → 1200 ms.

### Build
- `material3` 1.5.0-alpha19; `compileSdk` 37.
- Unstripped `libtdjni.so` debug symbols.

## [0.2.0] — 2026-05-06

### Added
- Anonymous (guest) mode: read `t.me/s/<channel>` without sign-in; subscriptions persisted across modes.
- Cross-channel local search in guest mode.
- Animated stickers (TGS / WebM / WEBP), emojis, custom-emoji reactions.
- Twitter-style "new posts" pill — feed frozen until accept.
- Predictive back for comments overlay.
- English localisation + plurals.
- Settings → Storage & Traffic.

### Changed
- AddChannelSheet auto-pastes valid clipboard links.
- Comments overlay re-opens instantly within 30 s.
- Cold launch reuses cached feed if < 60 s old.

### Fixed
- Inline-preview video black-square bug.
- Guest-mode text formatting rewritten.
- "Media too big" posts now offer "Open in Telegram".
- Crash on `UpdateMessageInteractionInfo` with null payload.

### Build
- Release/Beta fail at task-graph time without `keystore.properties`.
