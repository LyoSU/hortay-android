#!/usr/bin/env python3
"""Write update.json — the manifest the in-app updater (data/update/AppUpdater.kt) reads.

    make-update-manifest.py --apk out/hortay-0.15.0.apk --version-name 0.15.0 \
        --version-code 1130 --tag v0.15.0 --out out/update.json

The APK must already be uploaded (or about to be) to the release named --tag under the same
file name. Notes come from fastlane/metadata/android/<locale>/changelogs/<version-code>.txt;
with --allow-draft, a locale without one falls back to fastlane/changelog-next/<locale>.txt
(the beta, which ships between releases). Standard library only, so it runs on any runner.
"""
import argparse
import datetime
import hashlib
import json
import pathlib
import sys

ROOT = pathlib.Path(__file__).resolve().parents[2]
SCHEMA = 1


def sha256(path: pathlib.Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def collect_notes(version_code: int, allow_draft: bool) -> dict:
    notes = {}
    metadata = ROOT / "fastlane" / "metadata" / "android"
    drafts = ROOT / "fastlane" / "changelog-next"
    locales = sorted({p.name for p in metadata.iterdir() if p.is_dir()} if metadata.is_dir() else set())
    if allow_draft and drafts.is_dir():
        locales = sorted(set(locales) | {p.stem for p in drafts.glob("*.txt")})
    for loc in locales:
        released = metadata / loc / "changelogs" / f"{version_code}.txt"
        draft = drafts / f"{loc}.txt"
        src = released if released.is_file() else (draft if allow_draft and draft.is_file() else None)
        if src is not None:
            text = src.read_text(encoding="utf-8").strip()
            if text:
                notes[loc] = text
    return notes


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--apk", required=True, type=pathlib.Path)
    ap.add_argument("--version-name", required=True)
    ap.add_argument("--version-code", required=True, type=int)
    ap.add_argument("--tag", required=True, help="release tag the APK is attached to (vX.Y.Z or beta)")
    ap.add_argument("--repo", default="LyoSU/hortay-android")
    ap.add_argument("--out", required=True, type=pathlib.Path)
    ap.add_argument("--allow-draft", action="store_true")
    ap.add_argument("--min-sdk", required=True, type=int, help="the APK's minSdk (aapt2 dump badging: minSdkVersion, sdkVersion in older aapt2)")
    args = ap.parse_args()

    if not args.apk.is_file():
        print(f"no such APK: {args.apk}", file=sys.stderr)
        return 1
    notes = collect_notes(args.version_code, args.allow_draft)
    if "en-US" not in notes:
        print(f"::warning::no en-US changelog for versionCode {args.version_code}", file=sys.stderr)

    base = f"https://github.com/{args.repo}/releases"
    manifest = {
        "schema": SCHEMA,
        "versionCode": args.version_code,
        "versionName": args.version_name,
        "publishedAt": datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
        "minSdk": args.min_sdk,
        "apk": {
            "url": f"{base}/download/{args.tag}/{args.apk.name}",
            "size": args.apk.stat().st_size,
            "sha256": sha256(args.apk),
        },
        "notes": notes,
        "releaseUrl": f"{base}/tag/{args.tag}",
    }
    args.out.parent.mkdir(parents=True, exist_ok=True)
    args.out.write_text(json.dumps(manifest, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(f"wrote {args.out}: {args.version_name} ({args.version_code}), {len(notes)} locales")
    return 0


if __name__ == "__main__":
    sys.exit(main())
