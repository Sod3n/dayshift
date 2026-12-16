#!/bin/sh
# Builds the signed release APK and, with --publish, uploads it to GitHub Releases as v<appVersion>.
# The release keystore lives outside the repo: ~/.dayshift/dayshift-release.jks,
# its password in macOS Keychain as "dayshift-release-key".
# Usage: tools/release.sh [--publish] [release notes]
set -eu
cd "$(dirname "$0")/.."

export JAVA_HOME=${JAVA_HOME:-/Library/Java/JavaVirtualMachines/temurin-17.jdk/Contents/Home}
export DAYSHIFT_RELEASE_STORE=${DAYSHIFT_RELEASE_STORE:-$HOME/.dayshift/dayshift-release.jks}
DAYSHIFT_RELEASE_PASSWORD=$(security find-generic-password -a "$USER" -s dayshift-release-key -w)
export DAYSHIFT_RELEASE_PASSWORD

VERSION=$(sed -n 's/^appVersion=//p' gradle.properties)
REPO="Sod3n/dayshift"

python3 -m unittest discover -s server -v
./gradlew -q testDebugUnitTest assembleRelease

APK="app/build/outputs/apk/release/dayshift-$VERSION-release.apk"
SIGNER=$(ls -d "${ANDROID_HOME:-/nonexistent}"/build-tools/*/apksigner "$HOME"/Library/Android/sdk/build-tools/*/apksigner 2>/dev/null | tail -1)
if [ -f "$HOME/.dayshift/cert.sha256" ]; then
    CERT=$(tr -d ':\n ' < "$HOME/.dayshift/cert.sha256" | tr 'A-F' 'a-f')
    "$SIGNER" verify --print-certs "$APK" | grep -q "SHA-256 digest: $CERT" || {
        echo "$APK isn't signed with the expected release key; aborting"
        exit 1
    }
fi
echo "$APK: v$VERSION, signed and verified"

[ "${1:-}" = "--publish" ] || exit 0
NOTES="${2:-Install: download DayShift-$VERSION.apk on your phone and open it. Later versions install from inside the app via Update.}"
mkdir -p build
OUT="build/DayShift-$VERSION.apk"
cp "$APK" "$OUT"

gh release create "v$VERSION" "$OUT" -R "$REPO" --title "DayShift $VERSION" --notes "$NOTES"
echo "Published v$VERSION to https://github.com/$REPO/releases/tag/v$VERSION"
