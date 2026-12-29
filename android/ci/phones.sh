#!/usr/bin/env bash
# Which test phones does this run need? Prints "full=..." and "matrix=..." for the workflow (.github/workflows/android.yml).
#   an ordinary push                        -> one phone: Android 16, the version Google Play asks for, with every test there is
#   "[all phones]" in the commit message,
#   "Re-run all jobs", or started by hand   -> all three phones: needed before a release, and only such a run may sign the store file
# Usage: EVENT=push ATTEMPT=1 MESSAGE="..." phones.sh       Check it: phones.sh --test
set -euo pipefail
# The 16 KB one is a phone with 16 KB memory pages: the real thing, not only the check of the file. Android 16, because the
# Android 15 image crashed inside Android's own runtime in runs 52254882191, 52260080245 and 52313831190.
A16='{"api":36,"target":"google_apis","profile":"pixel_6","store":"true","pages":""}'
A11='{"api":30,"target":"google_apis","profile":"","store":"false","pages":""}'
A16_16K='{"api":36,"target":"google_apis_ps16k","profile":"pixel_6","store":"true","pages":", 16 KB pages"}'
pick() { # event, attempt, message
  if [ "$1" != push ] || [ "$2" -gt 1 ] || [[ "$3" == *"[all phones]"* ]]; then
    echo "full=true"; echo "matrix={\"include\":[$A11,$A16,$A16_16K]}"
  else
    echo "full=false"; echo "matrix={\"include\":[$A16]}"
  fi
}
if [ "${1:-}" = --test ]; then
  want() { # expected full, expected number of phones, then pick's arguments
    local out f n; out=$(pick "$3" "$4" "$5"); f=$(sed -n 's/^full=//p' <<<"$out")
    n=$(sed -n 's/^matrix=//p' <<<"$out" | python3 -c 'import json,sys; m=json.load(sys.stdin)["include"]; assert any(p["api"]==36 and p["store"]=="true" for p in m); print(len({(p["api"],p["target"]) for p in m}))')
    [ "$f/$n" = "$1/$2" ] || { echo "WRONG: '$3' '$4' '$5' gave $f/$n, not $1/$2"; exit 1; }
  }
  want false 1 push 1 "Fix a button"
  want false 1 push 1 "Tested on all phones"              # only the exact mark counts
  want true  3 push 1 $'Version 4\n\n[all phones]'
  want true  3 push 2 "Fix a button"                      # Re-run all jobs: how the owner signs (SIGNING.md)
  want true  3 workflow_dispatch 1 ""
  want false 1 push 1 '$(touch /tmp/x) "; full=true'      # a message is only text
  echo "PHONES CHECK: PASS"; exit 0
fi
pick "${EVENT:?}" "${ATTEMPT:?}" "${MESSAGE:-}"
