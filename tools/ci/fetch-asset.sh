#!/bin/bash
# Downloads one file of the "latest" release through the GitHub API with the token, so it also works once the repository is private.
# Usage: tools/ci/fetch-asset.sh Sheer.apk /tmp/new.apk      (names: Sheer.apk, update.json, patch-<old>-to-<new>.bin, mapping.txt)
. /tmp/.gh_env
R=KillswitchYT/sheer-browser
ID=$(curl -s -m 30 -H "Authorization: Bearer $GH_TOKEN" -H "Accept: application/vnd.github+json" "https://api.github.com/repos/$R/releases/tags/latest" |
  python3 -c "import sys,json; n=sys.argv[1]; print(next((a['id'] for a in json.load(sys.stdin).get('assets',[]) if a['name']==n), ''))" "$1")
[ -n "$ID" ] || { echo "no such file in the release: $1"; exit 1; }
curl -s -m 280 -L -H "Authorization: Bearer $GH_TOKEN" -H "Accept: application/octet-stream" -o "$2" -w "$1: HTTP %{http_code}, %{size_download} bytes\n" "https://api.github.com/repos/$R/releases/assets/$ID"
