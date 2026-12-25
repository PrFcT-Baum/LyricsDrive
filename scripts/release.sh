#!/bin/bash
# Legt eine fertige Datei im Release "build-N" ab, hier und im öffentlichen Download-Repo.
# IPA und APK rufen das unabhängig voneinander auf; wer zuerst fertig ist, legt das Release an.
# Aufruf: scripts/release.sh <Datei> <Build-Nummer>   (braucht GH_TOKEN, für öffentlich DOWNLOADS_TOKEN)
set -euo pipefail
FILE="$1"
TAG="build-$2"
TITLE="LyricsDrive 1.0.$2"

upload() {   # <Repo> <weitere Angaben für "gh release create" ...>
  local repo="$1"; shift
  # Schlägt das Anlegen fehl, war der andere Job schneller. Echte Fehler zeigt dann das Hochladen.
  gh release view "$TAG" --repo "$repo" >/dev/null 2>&1 ||
    gh release create "$TAG" --repo "$repo" --title "$TITLE" "$@" || true
  gh release upload "$TAG" "$FILE" --repo "$repo" --clobber
}

upload "$GITHUB_REPOSITORY" --target "$GITHUB_SHA" --generate-notes

if [ -z "${DOWNLOADS_TOKEN:-}" ]; then
  echo "::warning::Secret DOWNLOADS_TOKEN fehlt, die Apps finden dieses Update nicht."
  exit 0
fi
GH_TOKEN="$DOWNLOADS_TOKEN" upload PrFcT-Baum/LyricsDrive-Downloads \
  --latest --notes "IPA für iPhone (SideStore), APK für Android."
