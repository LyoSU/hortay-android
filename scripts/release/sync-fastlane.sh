#!/usr/bin/env bash
#
# Rebuild the store-listing half of fastlane/metadata/android/ (what F-Droid, IzzyOnDroid and
# Obtainium read) from the Play listing in playstore/listing/, so both stores say the same thing.
#
#   ./scripts/release/sync-fastlane.sh
#
# Writes per locale: title.txt (always "Hortay"), short_description.txt, full_description.txt,
# images/icon.png, and images/phoneScreenshots/ where the README has screenshots for that
# language. Never touches changelogs/ — those are written by scripts/release/prepare.sh.
set -euo pipefail

ROOT="$(cd "$(dirname -- "${BASH_SOURCE[0]}")/../.." >/dev/null && pwd -P)"
LISTING="$ROOT/playstore/listing"
OUT="$ROOT/fastlane/metadata/android"

LOCALES=(en-US uk ru-RU es-ES de-DE fr-FR it-IT pt-BR pl-PL tr-TR id fa ar)

for loc in "${LOCALES[@]}"; do
  dir="$OUT/$loc"
  mkdir -p "$dir/images"
  printf 'Hortay\n' > "$dir/title.txt"
  short="$LISTING/$loc.short.txt"
  full="$LISTING/$loc.full.txt"
  [ -f "$short" ] || { echo "missing $short" >&2; exit 1; }
  [ -f "$full" ] || { echo "missing $full" >&2; exit 1; }
  # Trim trailing whitespace/newlines; F-Droid lint counts the short description strictly (≤ 80).
  printf '%s\n' "$(sed -e 's/[[:space:]]*$//' "$short")" > "$dir/short_description.txt"
  sed -e 's/[[:space:]]*$//' "$full" > "$dir/full_description.txt"
  len=$(python3 -c 'import sys; print(len(open(sys.argv[1], encoding="utf-8").read().strip()))' "$dir/short_description.txt")
  [ "$len" -le 80 ] || { echo "$loc short description is $len chars (> 80)" >&2; exit 1; }
done

# Icon: only the default locale needs it (F-Droid falls back to en-US for every language).
cp "$LISTING/icon-512.png" "$OUT/en-US/images/icon.png"

# Phone screenshots from the README set (real device captures, not the Play marketing frames).
for pair in "en-US:en" "uk:uk"; do
  loc="${pair%%:*}"; prefix="${pair##*:}"
  shots="$OUT/$loc/images/phoneScreenshots"
  rm -rf "$shots"; mkdir -p "$shots"
  i=1
  for f in "$ROOT/.github/readme/$prefix"-[0-9].jpg; do
    [ -f "$f" ] || continue
    cp "$f" "$shots/$i.jpg"
    i=$((i + 1))
  done
done

echo "fastlane listing synced for ${#LOCALES[@]} locales."
