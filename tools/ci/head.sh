#!/bin/bash
# Prints the first 8 characters of main's latest commit, through the API (git ls-remote needs a login once the repository is private).
. /tmp/.gh_env
curl -s -m 30 -H "Authorization: Bearer $GH_TOKEN" "https://api.github.com/repos/KillswitchYT/sheer-browser/commits/main" | python3 -c "import sys,json; print(json.load(sys.stdin)['sha'][:8])"
