#!/usr/bin/env bash
#
# Cut a release commit + tag locally; pushing the tag runs release.yml.
#
#   ./scripts/release/prepare.sh 0.15.0
#   git push origin main v0.15.0
#
# What it does, in one commit "chore(release): X.Y.Z":
#   1. versionCode of that commit = `git rev-list --count HEAD` + 1 (the scheme in
#      app/build.gradle.kts), so the user changelog can be filed under it.
#   2. Moves every fastlane/changelog-next/<locale>.txt to
#      fastlane/metadata/android/<locale>/changelogs/<versionCode>.txt — the file F-Droid,
#      Play release notes, the update manifest and the in-app "What's new" all read.
#   3. Renames CHANGELOG.md's [Unreleased] to [X.Y.Z] — date, with a fresh [Unreleased] on top.
#   4. Sets the versionName fallback in app/build.gradle.kts to X.Y.Z.
#   5. Tags vX.Y.Z on that commit.
#
# The tag must be pushed before anything else lands on main, or the versionCode CI computes
# no longer matches the changelog file name (release.yml warns when that happens).
set -euo pipefail

VERSION="${1:-}"
re='^[0-9]+\.[0-9]+\.[0-9]+$'
[[ "$VERSION" =~ $re ]] || { echo "usage: $0 X.Y.Z" >&2; exit 1; }

ROOT="$(cd "$(dirname -- "${BASH_SOURCE[0]}")/../.." >/dev/null && pwd -P)"
cd "$ROOT"

[ "$(git rev-parse --abbrev-ref HEAD)" = "main" ] || { echo "release from main" >&2; exit 1; }
[ -z "$(git status --porcelain)" ] || { echo "working tree not clean" >&2; exit 1; }
git rev-parse -q --verify "refs/tags/v$VERSION" >/dev/null && { echo "tag v$VERSION exists" >&2; exit 1; }

DRAFTS="fastlane/changelog-next"
ls "$DRAFTS"/*.txt >/dev/null 2>&1 || { echo "no drafts in $DRAFTS — write the user changelog first" >&2; exit 1; }
[ -s "$DRAFTS/en-US.txt" ] || { echo "$DRAFTS/en-US.txt is missing or empty" >&2; exit 1; }

CODE=$(( $(git rev-list --count HEAD) + 1 ))
echo "==> v$VERSION → versionCode $CODE"

for draft in "$DRAFTS"/*.txt; do
  loc="$(basename "$draft" .txt)"
  dest="fastlane/metadata/android/$loc/changelogs/$CODE.txt"
  mkdir -p "$(dirname "$dest")"
  chars=$(python3 -c 'import sys; print(len(open(sys.argv[1], encoding="utf-8").read().strip()))' "$draft")
  [ "$chars" -le 500 ] || echo "warn: $loc changelog is $chars chars (Play cuts at 500)" >&2
  git mv "$draft" "$dest"
done

DATE="$(date -u +%Y-%m-%d)"
python3 - "$VERSION" "$DATE" <<'PY'
import pathlib, sys
version, date = sys.argv[1], sys.argv[2]
p = pathlib.Path("CHANGELOG.md")
s = p.read_text(encoding="utf-8")
head = "## [Unreleased]"
if head not in s:
    sys.exit("CHANGELOG.md has no [Unreleased] section")
s = s.replace(head, f"{head}\n\n## [{version}] — {date}", 1)
p.write_text(s, encoding="utf-8")
PY

python3 - "$VERSION" <<'PY'
import pathlib, re, sys
p = pathlib.Path("app/build.gradle.kts")
s = p.read_text(encoding="utf-8")
s, n = re.subn(r'(\?\.takeIf \{ it\.isNotBlank\(\) \} \?: ")[0-9]+\.[0-9]+\.[0-9]+(")', r"\g<1>" + sys.argv[1] + r"\g<2>", s)
if n != 1:
    sys.exit(f"expected one versionName fallback in app/build.gradle.kts, found {n}")
p.write_text(s, encoding="utf-8")
PY

git add CHANGELOG.md app/build.gradle.kts fastlane
git commit -q -m "chore(release): $VERSION"
[ "$(git rev-list --count HEAD)" -eq "$CODE" ] || { echo "versionCode drifted" >&2; exit 1; }
git tag -a "v$VERSION" -m "Hortay $VERSION"

echo "==> Done. Push with:  git push origin main v$VERSION"
