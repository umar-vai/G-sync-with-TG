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

code=$(sed -n 's/.*versionCode = \([0-9]*\).*/\1/p' app/build.gradle.kts | head -1)

./gradlew assembleRelease
rm -rf dist && mkdir -p dist
apk="dist/GallerySync.apk"   # same name every release: the app downloads it by this name
cp app/build/outputs/apk/release/app-release.apk "$apk"
size=$(wc -c < "$apk" | tr -d ' ')
# The app reads this file to learn about the new version (no GitHub API rate limit).
PYTHONIOENCODING=utf-8 python -c 'import json,sys; v,c,s,n=sys.argv[1:]; print(json.dumps({"version":v,"versionCode":int(c),"size":int(s),"notes":n,"apk":"https://github.com/umar-vai/G-sync-with-TG/releases/download/v%s/GallerySync.apk"%v},ensure_ascii=False))' \
  "$version" "$code" "$size" "$notes" > dist/version.json

git tag -a "v$version" -m "Gallery Sync $version"
git push origin "v$version"
gh release create "v$version" "$apk" dist/version.json --title "Gallery Sync $version" --notes "${notes:-Gallery Sync $version}"
echo "Published v$version"
