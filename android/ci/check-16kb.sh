#!/usr/bin/env bash
# Every 64-bit native library in the bundle must be aligned to 16 KB (0x4000) or more.
set -euo pipefail
D=$(mktemp -d); unzip -q "$1" -d "$D"; BAD=0; N=0
while read -r f; do
  N=$((N+1))
  for a in $(readelf -lW "$f" | awk '$1=="LOAD"{print $NF}'); do
    if [ $((a)) -lt 16384 ]; then echo "NOT 16 KB ready: ${f#$D/} ($a)"; BAD=1; break; fi
  done
done < <(find "$D" -name '*.so' \( -path '*arm64-v8a*' -o -path '*x86_64*' \))
echo "Checked $N native libraries"
[ $N -gt 0 ] || { echo "::error::No 64-bit native libraries found (WebRTC should be here)"; exit 1; }
[ $BAD = 0 ] || { echo "::error::Some native libraries are not 16 KB ready"; exit 1; }
