#!/bin/bash
# Uploads the Play Store bundle to a testing track (internal by default) through the Play
# Developer API, as the service account whose key ~/.gradle/gradle.properties names:
#
#   ninozaurPlayKey=/path/to/service-account.json
#
# The account may release to testing tracks only; production stays a step in Play Console.
#
#   scripts/play-upload.sh [track] [release notes]
#
# Build first: ./gradlew bundleStoreRelease (with a new versionCode).
set -euo pipefail
cd "$(dirname "$0")/.."

TRACK="${1:-internal}"
NOTES="${2:-}"
PACKAGE=pl.ninozaur.audiobooks
AAB=app/build/outputs/bundle/storeRelease/app-store-release.aab
API=https://androidpublisher.googleapis.com/androidpublisher/v3/applications/$PACKAGE
UPLOAD=https://androidpublisher.googleapis.com/upload/androidpublisher/v3/applications/$PACKAGE

KEY=$(sed -n 's/^ninozaurPlayKey=//p' ~/.gradle/gradle.properties | tail -1)
[ -n "$KEY" ] && [ -f "$KEY" ] || { echo "No ninozaurPlayKey in ~/.gradle/gradle.properties, or its file is missing" >&2; exit 1; }
[ -f "$AAB" ] || { echo "No bundle at $AAB: run ./gradlew bundleStoreRelease" >&2; exit 1; }

# The account signs in with its own gcloud settings, leaving the everyday ones alone.
export CLOUDSDK_CONFIG="$HOME/.config/play/gcloud"
mkdir -p "$CLOUDSDK_CONFIG"
gcloud auth activate-service-account --key-file "$KEY" --quiet 2>/dev/null
TOKEN=$(gcloud auth print-access-token --scopes=https://www.googleapis.com/auth/androidpublisher)

call() { # method url [curl args...]: the answer, or the error and a stop
  local method=$1 url=$2; shift 2
  local out code
  out=$(curl -sS -X "$method" -H "Authorization: Bearer $TOKEN" -w '\n%{http_code}' "$@" "$url")
  code=${out##*$'\n'}; out=${out%$'\n'*}
  if [ "${code:0:1}" != 2 ]; then echo "$method ${url#https://androidpublisher.googleapis.com} → HTTP $code" >&2; echo "$out" >&2; return 1; fi
  echo "$out"
}
field() { python3 -I -c 'import json,sys; print(json.load(sys.stdin)[sys.argv[1]])' "$1"; }

EDIT=$(call POST "$API/edits" -H "Content-Length: 0" | field id)
echo "Uploading $(du -h "$AAB" | cut -f1) bundle…"
VERSION=$(call POST "$UPLOAD/edits/$EDIT/bundles?uploadType=media" -H "Content-Type: application/octet-stream" --data-binary "@$AAB" | field versionCode)
echo "Version code $VERSION uploaded; releasing to the $TRACK track"

release() { # status
  python3 -I -c '
import json, sys
track, version, status, notes = sys.argv[1:5]
r = {"versionCodes": [version], "status": status}
if notes: r["releaseNotes"] = [{"language": "en-US", "text": notes}]
print(json.dumps({"track": track, "releases": [r]}))' "$TRACK" "$VERSION" "$1" "$NOTES"
}
ERR=$(mktemp); trap 'rm -f "$ERR"' EXIT
# An app never yet published takes draft releases only.
if ! call PUT "$API/edits/$EDIT/tracks/$TRACK" -H "Content-Type: application/json" --data "$(release completed)" >/dev/null 2>"$ERR"; then
  if grep -q "draft" "$ERR"; then
    echo "The app takes draft releases only: saved as a draft, to roll out in Play Console"
    call PUT "$API/edits/$EDIT/tracks/$TRACK" -H "Content-Type: application/json" --data "$(release draft)" >/dev/null
  else cat "$ERR" >&2; exit 1; fi
fi
call POST "$API/edits/$EDIT:commit" -H "Content-Length: 0" >/dev/null
echo "Done: version code $VERSION is on the $TRACK track"
