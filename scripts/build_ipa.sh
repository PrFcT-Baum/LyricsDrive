#!/bin/bash
# Baut eine unsignierte IPA (build/LyricsDrive.ipa). SideStore signiert sie beim Installieren.
# Aufruf: scripts/build_ipa.sh [Build-Nummer]
set -euo pipefail
cd "$(dirname "$0")/.."
NUMBER="${1:-1}"
rm -rf build
mkdir -p build/Payload
xcodebuild -project Carplay_Lyrics.xcodeproj -scheme Carplay_Lyrics -configuration Release \
  -sdk iphoneos -destination 'generic/platform=iOS' -derivedDataPath build/DerivedData \
  MARKETING_VERSION="1.0.$NUMBER" CURRENT_PROJECT_VERSION="$NUMBER" \
  CODE_SIGNING_ALLOWED=NO build -quiet
cp -R build/DerivedData/Build/Products/Release-iphoneos/Carplay_Lyrics.app build/Payload/
(cd build && zip -qry LyricsDrive.ipa Payload)
echo "Fertig: build/LyricsDrive.ipa"
