#!/usr/bin/env bash
# Builds a signed release APK and publishes it as a GitHub Release.
# Installed apps find it within ~12 hours and update themselves.
#
# Usage:  scripts/release.sh "What changed (shown to users)"
# Before: raise versionCode and versionName in app/build.gradle.kts.
set -euo pipefail
cd "$(dirname "$0")/.."

notes="${1:-}"
version=$(sed -n 's/.*versionName = "\(.*\)".*/\1/p' app/build.gradle.kts | head -1)
[ -n "$version" ] || { echo "versionName not found"; exit 1; }
[ -f secrets.properties ] || { echo "secrets.properties missing (see secrets.properties.example)"; exit 1; }
[ -f keystore/gallerysync.jks ] || { echo "keystore/gallerysync.jks missing: updates must be signed with the same key"; exit 1; }
if gh release view "v$version" >/dev/null 2>&1; then
  echo "Release v$version already exists. Raise versionName/versionCode first."; exit 1
fi

./gradlew assembleRelease
apk="dist/GallerySync-v$version.apk"
mkdir -p dist
cp app/build/outputs/apk/release/app-release.apk "$apk"

git tag -a "v$version" -m "Gallery Sync $version"
git push origin "v$version"
gh release create "v$version" "$apk" --title "Gallery Sync $version" --notes "${notes:-Gallery Sync $version}"
echo "Published v$version"
