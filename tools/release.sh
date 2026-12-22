#!/usr/bin/env bash
# Publishes the committed version: clean build, tests, signed APK, a source snapshot without history in the
# public repo, and a GitHub release (which the app's update check reads).
#   tools/release.sh notes.md
# Needs: gh signed in, JAVA_HOME = JDK 17, ~/Modulo-signing. Raise versionCode and versionName first.
set -euo pipefail
cd "$(dirname "$0")/.."
PUBLIC=KYTZenrh/modulo-app
CERT=219a464d03d8cebf860e3f227ab82370e96609bde5e3eaee2d1b8dfc4046b1da   # another key could not update installed apps
NOTES=$(realpath "$1")
[ -z "$(git status --porcelain)" ] || { echo "Commit your changes first"; exit 1; }
V=$(sed -n 's/.*?: "\([0-9.]*\)"$/\1/p' app/build.gradle.kts)
[ -n "$V" ] || { echo "No versionName found"; exit 1; }
! gh release view "v$V" --repo "$PUBLIC" >/dev/null 2>&1 || { echo "v$V is already released"; exit 1; }

./gradlew clean test :app:assembleRelease --console=plain -q
SDK=${ANDROID_HOME:-$LOCALAPPDATA/Android/Sdk}
SIGNER=$(ls -d "$SDK"/build-tools/*/lib/apksigner.jar | tail -1)
"$JAVA_HOME/bin/java" -jar "$SIGNER" verify --print-certs app/build/outputs/apk/release/app-release.apk | grep -q "$CERT" || { echo "Wrong or missing signature"; exit 1; }

T=$(mktemp -d); trap 'rm -rf "$T"' EXIT
gh repo clone "$PUBLIC" "$T/pub" -- -q
git -C "$T/pub" rm -rqf --ignore-unmatch .
git archive HEAD | tar -x -C "$T/pub"
rm -rf "$T/pub/docs/soak" "$T"/pub/docs/research/*.json "$T/pub/docs/phase1-emulator-log.txt"   # raw test logs
git -C "$T/pub" add -A
ME=$(gh api user --jq '"\(.id)+\(.login)@users.noreply.github.com"')
git -C "$T/pub" -c user.name=KYTZenrh -c user.email="$ME" commit -q -m "Modulo $V"
git -C "$T/pub" push -q origin HEAD:main
cp app/build/outputs/apk/release/app-release.apk "$T/Modulo-$V.apk"
gh release create "v$V" "$T/Modulo-$V.apk" --repo "$PUBLIC" --target main --title "Modulo $V" --notes-file "$NOTES"
