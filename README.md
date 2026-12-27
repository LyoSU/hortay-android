<p align="center">
  <img src=".github/readme/icon.png" alt="Hortay icon" width="96">
</p>

<h1 align="center">Hortay</h1>

*Pronounced **hor-TYE** /ɦorˈtaj/. Ukrainian for "scroll!", the imperative of гортати (to leaf through).*

An Android app for reading Telegram channels. Every channel you follow lands in one feed, in order, with a marker where you stopped last time. The app talks to Telegram directly through TDLib, with no server of its own in between, and can also read public channels without an account.

<p align="center">
  <a href="https://play.google.com/store/apps/details?id=dev.lyo.hortay">
    <img alt="Get it on Google Play" src="https://play.google.com/intl/en_us/badges/static/images/badges/en_badge_web_generic.png" height="60">
  </a>
</p>

<p align="center">
  <a href="https://github.com/LyoSU/hortay-android/releases/latest"><img alt="Latest release" src="https://img.shields.io/github/v/release/LyoSU/hortay-android?label=release"></a>
  <a href="https://github.com/LyoSU/hortay-android/actions/workflows/ci.yml"><img alt="CI" src="https://github.com/LyoSU/hortay-android/actions/workflows/ci.yml/badge.svg?branch=main"></a>
  <a href="https://scorecard.dev/viewer/?uri=github.com/LyoSU/hortay-android"><img alt="OpenSSF Scorecard" src="https://api.scorecard.dev/projects/github.com/LyoSU/hortay-android/badge"></a>
  <a href="LICENSE"><img alt="License: GPL-3.0-or-later" src="https://img.shields.io/badge/license-GPL--3.0--or--later-blue"></a>
</p>

<p align="center">
  <img src=".github/readme/en-1.jpg" alt="One feed for all channels" width="19%">
  <img src=".github/readme/en-2.jpg" alt="Reposts and bursts of posts fold" width="19%">
  <img src=".github/readme/en-3.jpg" alt="Guest mode without an account" width="19%">
  <img src=".github/readme/en-4.jpg" alt="Comments with reply threads" width="19%">
  <img src=".github/readme/en-5.jpg" alt="Hide a channel for a while" width="19%">
</p>

## Why

Telegram shows channels as a chat list. With ten channels that is fine. With two hundred you open a chat, scroll, go back, open the next one, and still don't know what you missed.

Hortay signs in to the same account through [TDLib](https://github.com/tdlib/td) and lays the posts out as a timeline. It is a reader: you can react, vote in polls and read comments, but there is no message composer.

## What it does

**Reading**

- One feed for all channels. Newest first, or chat-style: read posts above, unread below, and you land on the first unread one.
- A post counts as read after it has stayed on screen for a moment, not when you scroll past it, and the read state goes back to Telegram.
- Tabs for your Telegram folders and the archive.
- Read a public channel without joining it: its posts come into the feed like any other.
- A burst of posts from one channel can fold under the first one, and a post forwarded by several of your channels can show once (Settings → Feed → Grouping).
- Search across all channels, and a Saved tab for bookmarks.

**Keeping the feed quiet**

- Hide a channel from the feed without unsubscribing: for 8 hours, a day, a week, or until you bring it back.
- Word filter: posts containing the words or hashtags you list stay out.
- Mark every channel as read in one step.

**Posts the way Telegram shows them**

- Polls and quizzes, reactions with Telegram's own artwork, custom emoji, animated stickers (TGS, WebM, WEBP).
- Albums, inline video, round video messages, voice and audio with a speed control and a mini-player.
- Richly formatted posts: headings, tables, code blocks, formulas.
- Comments with reply threads, pinned messages, fact checks, translation.

**Guest mode**

No account needed, public channels only. The app reads the `t.me/s/<channel>` previews and keeps your follows, bookmarks and read positions on the device. You can read a post's comments too; reacting needs signing in.

**And also**

- An optional local archive of edited and deleted posts, with a diff between versions. Off by default.
- SOCKS5, HTTP and MTProto proxies, with automatic switching when one stops responding.
- Material 3 Expressive, wallpaper or brand colours, light, dark and pure black themes, four text sizes.
- Tablets, foldables and wide windows: a navigation rail, and the list and the open post side by side.
- 13 languages: English, Ukrainian, Russian, Spanish, German, French, Italian, Portuguese (Brazil), Polish, Turkish, Indonesian, Persian, Arabic.

## Privacy

No analytics, no crash reporting, no ads, no third-party push. The app makes network requests only to these places:

- Telegram, through TDLib. When you are signed in it carries your account; without an account TDLib still runs, because the proxy settings and sign-in depend on it, and introduces the app to Telegram's servers with its app id, the phone's model, the Android and app versions and the language, with no phone number or name.
- When TDLib can't reach Telegram's servers directly, it looks for backup addresses the way Telegram's own apps do: through Google and Cloudflare DNS (`dns.google`, `mozilla.cloudflare-dns.com`), Google Firebase and Microsoft Azure. That code belongs to TDLib. The requests carry nothing about you, but those services see your IP address, and they can go out past a proxy that has stopped passing Telegram traffic.
- `t.me` in guest mode, anonymously: the `t.me/s/` channel previews, and a post's comments through Telegram's public comments widget when you open the post. A search inside a channel sends the words you type there to t.me. Like the t.me web page itself, guest mode also tells Telegram which posts you read, so they count in the channels' view counters; Settings → Privacy turns this off. With notifications turned on for some channels, the app also checks those channels' previews in the background about every 30 minutes. Photos, videos and stickers in those pages load from Telegram's own media servers, and a link preview's picture loads from the server the page names for it, usually the linked website, as soon as the post is on screen.
- `cdn.jsdelivr.net`, to fetch the public [list of suggested channels](suggestions.json) from this repository. No user data is sent, though the CDN sees the request's IP address.
- `github.com`, only in the APK from the Releases page and the beta: about every six hours while the app is open, it reads the latest release's `update.json` to offer an update; on Wi-Fi or another unmetered network it downloads the new APK ahead so installing takes one tap, otherwise it downloads when you tap Update. About → Check automatically turns both the check and the download ahead off. The Google Play and F-Droid builds never contact GitHub; their store handles updates.
- `huggingface.co` (and the CDN it redirects to), only when you tap Download under smart grouping in Settings → Feed: it fetches one pinned model file and checks it against its SHA-256 before use.
- `raw.githubusercontent.com`, only when you tap Download for an on-device speech pack in Settings → Data and storage → Voice transcription: it fetches the pinned files from the tinyasr repository and checks them before use.

Neither download sends anything about you, and neither ever runs in the background.

The post archive, bookmarks and settings never leave the device.

## Install

- **Google Play**: [dev.lyo.hortay](https://play.google.com/store/apps/details?id=dev.lyo.hortay).
- **APK**: the latest signed build is on the [Releases](https://github.com/LyoSU/hortay-android/releases/latest) page. It updates itself: a new version shows up as a sheet with its changelog, the download runs in the app, and the APK is checked against the developer's signature before Android installs it.
- **F-Droid**: the store listing, changelogs and build recipe are ready in this repository (`fastlane/metadata/android/`, `scripts/fdroid/dev.lyo.hortay.yml`). The F-Droid build has no self-updater.
- **Beta**: the rolling [`beta`](https://github.com/LyoSU/hortay-android/releases/tag/beta) pre-release is rebuilt after every green CI run on `main`. It has its own application id, so it installs next to the Play build, and it updates itself to each new beta.

Android 8.0 or newer, arm64 devices.

## Building

Requirements: JDK 17, the Android SDK with NDK `27.2.12479018`, `gperf`, `cmake` and `ninja` for the TDLib build, and [rustup](https://rustup.rs) for the speech recognizer. Linux x86_64 or macOS: the NDK ships no other host toolchains.

1. Get an `api_id` and `api_hash` at <https://my.telegram.org> → API development tools.
2. Copy `local.properties.example` to `local.properties` and fill them in.
3. Build TDLib from the `third_party/td` submodule, with the OpenSSL pinned in `scripts/tdlib-version.txt` (30 to 60 minutes; F-Droid builds it the same way). The script fetches the submodule if it is empty:

   ```bash
   ./scripts/build-tdlib-host.sh
   ```

   To move to a newer TDLib first, run `./scripts/bump-tdlib.sh` (upstream master) or `./scripts/bump-tdlib.sh <commit>`.

4. Build the WebM sticker decoder (host NDK, 10 to 15 minutes):

   ```bash
   ./scripts/build-ffmpeg.sh
   ```

5. Fetch llama.cpp, which the on-device embeddings module (`:libembed`) compiles during the Gradle build (about 4 minutes the first time):

   ```bash
   git submodule update --init --depth 1 third_party/llama.cpp
   ```

6. Build the on-device speech recognizer, tinyasr, with the Rust version pinned in `scripts/tinyasr-version.txt` (about a minute). The script fetches the `third_party/tinyasr` submodule without its speech packs if it is empty; `git submodule update --init third_party/tinyasr` works too. Without this step the app builds and offers only Telegram's transcription:

   ```bash
   rustup toolchain install 1.100.1 --profile minimal --target aarch64-linux-android
   ./scripts/build-tinyasr.sh
   ```

7. Install a debug build:

   ```bash
   ./gradlew :app:installDebug
   ```

The Gradle wrapper is checked in. The native builds are gitignored and only need repeating when their pinned versions change.

## Releases and CI

Release artifacts are built by GitHub Actions, never on a developer machine.

- **Release**: `./scripts/release/prepare.sh X.Y.Z` makes the release commit and the `vX.Y.Z` tag; pushing the tag builds one artifact per channel — the Play AAB, the self-updating GitHub APK and an F-Droid-channel APK — and publishes a GitHub Release with the matching `CHANGELOG.md` section as notes, plus `update.json` for the in-app updater and `SHA256SUMS`. Each artifact gets signed build provenance (`gh attestation verify <file> --repo LyoSU/hortay-android`; see [SECURITY.md](SECURITY.md)). The tag sets `versionName`; `versionCode` is the commit count.
- **User changelog**: short notes for readers, one file per language, live in `fastlane/changelog-next/` until a release; `prepare.sh` files them under the release's versionCode in `fastlane/metadata/android/<locale>/changelogs/`. That one text is what F-Droid, Google Play's release notes, the update sheet and the in-app “What's new” show. `CHANGELOG.md` stays the detailed log.
- **Store listing**: `./scripts/release/sync-fastlane.sh` copies the Play texts in `playstore/listing/` into the fastlane layout F-Droid reads.
- **Beta**: after CI passes on `main`, a signed `dev.lyo.hortay.beta` APK replaces the rolling `beta` pre-release.
- **Native code**: release and beta builds compile TDLib, the WebM decoder, llama.cpp and tinyasr from their pinned sources (cached between runs) and fail if any of the four libraries is missing from an artifact.
- **TDLib bump**: the *TDLib bump* workflow builds TDLib on a native x86_64 runner and opens a PR that changes only the `third_party/td` submodule and `scripts/tdlib-version.txt`.
- **Gate**: detekt, unit tests and `lintRelease` (which checks that every string exists in all 13 languages) on every push and PR.

Signing keys and Telegram credentials live in repository secrets (`KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`, `TELEGRAM_API_ID`, `TELEGRAM_API_HASH`). Adding a Play Console service account as `PLAY_SERVICE_ACCOUNT_JSON` makes the release workflow upload to the internal track as well; without it releases go to GitHub only.

## Stack

AGP 9.5.3 · Gradle 9.9.4 · Kotlin 2.5.0 (K2) · Compose BOM 2026.12.00 · Material 3 1.5.0 · minSdk 26 / targetSdk 36 · TDLib as the `third_party/td` submodule · Coroutines 1.11.0 · Coil 3.7.0 · Navigation 3 1.2.2 · SQLDelight 2.4.1 · DataStore 1.3.0

Single Activity, Compose only, six modules: `:app`, `:libtdlib` (vendored TDLib JNI), `:libwebm` (a minimal ffmpeg build that decodes transparent WebM stickers), `:libembed` (on-device text embeddings with llama.cpp), `:libasr` (optional on-device speech recognition with tinyasr), `:baselineprofile`. Dependency injection is done by hand in `AppGraph`. No Hilt, no Retrofit, no Firebase.

[ARCHITECTURE.md](ARCHITECTURE.md) has the module layout, the decisions that must not be undone without reading why they were made, and the rules for talking to TDLib.

## Contributing

Issues and pull requests are welcome. Read [ARCHITECTURE.md](ARCHITECTURE.md) before anything non-trivial. Commits follow Conventional Commits with the package as scope: `feat(timeline):`, `fix(media):`, `build(beta):`.

User-facing strings go into all 13 `strings.xml` files in the same commit; the lint gate fails otherwise.

## Security

See [SECURITY.md](SECURITY.md) for how to report a vulnerability.

## License

[GPL-3.0-or-later](LICENSE)

---

Made in Ukraine 🇺🇦 · [Українською](README.uk.md)
