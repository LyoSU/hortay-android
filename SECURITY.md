# Security Policy

## Reporting a vulnerability

Please report security issues through one of these private channels:

1. **GitHub private vulnerability reporting** — [open a private report](https://github.com/LyoSU/hortay-android/security/advisories/new) (preferred). Only the maintainers see it, and the fix can be prepared in a private fork.
2. **Email** — `ua.lyo.su@gmail.com` with subject prefix `[hortay-security]`.

Do not file public issues for security reports.

## Scope

In scope:

- The app itself (`:app` and the `:libtdlib` integration).
- `:libwebm` — the vendored minimal ffmpeg/libvpx WebM decoder that parses untrusted media (report bugs in upstream ffmpeg/libvpx upstream, but misuse or build-config issues here are in scope).
- `:libembed` and `:libasr` — our JNI layers and build configuration around llama.cpp (tokenises post text when smart grouping is on) and tinyasr (reads audio the system codecs decoded when on-device transcription is used); bugs in llama.cpp or tinyasr themselves go upstream.
- The `t.me/s/` HTML parser in guest mode (untrusted input).
- The remote suggested-channels JSON parser (`suggestions.json`, fetched read-only from this repo via the jsDelivr CDN, `cdn.jsdelivr.net`).
- Local data persistence (DataStore, the `web.db` and `archive.db` SQLDelight databases).

Out of scope:

- Vulnerabilities in TDLib itself — report upstream at https://github.com/tdlib/td.
- Telegram MTProto server-side issues — report to Telegram via https://core.telegram.org.
- Issues requiring a rooted device, a custom OS image, or physical access past the lock screen.

## Verifying a download

Every APK and AAB on the Releases page (and the rolling beta) carries signed build provenance: a Sigstore attestation that it was built by this repository's release workflow from the tagged commit (the beta: by its beta workflow from a commit on `main`), not uploaded by hand.

```sh
gh attestation verify hortay-0.15.0.apk --repo LyoSU/hortay-android
```

The same attestation is attached to each release as `hortay-X.intoto.jsonl` (on the beta, `hortay-beta-N.intoto.jsonl`), so it can also be checked against the downloaded bundle:

```sh
gh attestation verify hortay-0.17.1.apk --repo LyoSU/hortay-android --bundle hortay-0.17.1.intoto.jsonl
```

Releases also list `SHA256SUMS`. The signing certificate's SHA-256 fingerprint is
`bd62059ee729702a910929a0e95f3aeef0b4e9f9eecbf4285cb3eaeabdc94b91`; check it with `apksigner verify --print-certs hortay-0.15.0.apk`. The in-app updater refuses any APK signed with another key.

## Supply chain

- Dependabot opens version updates weekly (after a 7-day cooldown) and security updates as soon as an advisory lands.
- GitHub Actions are pinned to commit SHAs; [zizmor](https://docs.zizmor.sh) checks the workflows on every change to `.github/`.
- Dependabot alerts cover the Gradle dependencies. [OSV-Scanner](https://google.github.io/osv-scanner/) scans the lockfiles in the repository and [OpenSSF Scorecard](https://scorecard.dev) scores it weekly; both report to Security → Code scanning.
- The native libraries (TDLib, OpenSSL, ffmpeg, libvpx, llama.cpp, tinyasr) are pinned to commits and moved by hand; no scanner watches them.
- [ClusterFuzzLite](https://google.github.io/clusterfuzzlite/) fuzzes the native WebM sticker decoder (`:libwebm`) under AddressSanitizer and UndefinedBehaviorSanitizer on every change to it and for an hour weekly. The other native code that reads content from channels — TDLib, llama.cpp's tokenizer in `:libembed` and tinyasr in `:libasr` — is not fuzzed here.
- `main` cannot be force-pushed or deleted, and release tags (`v*`) cannot be moved or deleted.

## Response

We aim to acknowledge reports within 7 days and ship a fix within 30 days for high-severity issues. Coordinated disclosure preferred. Reporters who request credit will be credited in the release notes.
