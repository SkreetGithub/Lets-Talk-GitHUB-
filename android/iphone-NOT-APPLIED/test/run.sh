#!/bin/bash
# Runs the iPhone's own LiveTranslationSession (cut out of "Let Talk 3.0/LiveTranslation.swift", nothing else changed) with stand-ins
# for the phone, first as it is and then with LiveTranslation.patch on a copy. Needs only Swift (Linux or Mac). Changes no iPhone file.
# Good when: today's code shows the LT-11 problem, and the patched code passes everything.
set -euo pipefail
cd "$(dirname "$0")/../../.."
W=$(mktemp -d); mkdir -p "$W/now" "$W/fixed/Let Talk 3.0"
F="Let Talk 3.0/LiveTranslation.swift"
cp "$F" "$W/fixed/$F"
(cd "$W/fixed" && patch -p1 < "$OLDPWD/android/iphone-NOT-APPLIED/LiveTranslation.patch")
go() {   # <name> <swift file>
  mkdir -p "$W/$1"
  { echo "import Foundation"; sed '/^\/\/ MARK: - UI/,$d' "$2" | grep -vE '^import (SwiftUI|AVFoundation)$'; } > "$W/$1/LiveTranslation.swift"
  swiftc -swift-version 5 -o "$W/$1/test" "$W/$1/LiveTranslation.swift" android/iphone-NOT-APPLIED/test/Stubs.swift android/iphone-NOT-APPLIED/test/main.swift
  echo "=== $1"; "$W/$1/test" | tee "$W/$1.txt" || true
}
go now "$F"
go fixed "$W/fixed/$F"
grep -q "^PASS 0" "$W/now.txt"            # the test itself works
grep -q "^FAIL 1" "$W/now.txt" || { echo "Today's iPhone code no longer has the problem: this folder can go"; exit 1; }
grep -q "^RESULT: 0 wrong" "$W/fixed.txt"
echo "PROVED: the problem is there today, and gone with the patch"
