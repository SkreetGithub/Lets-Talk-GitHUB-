#!/usr/bin/env python3
"""Usage: no-samples-check.py <store bundle .aab> <store-check.apk>
The store file must talk to the real server and hold none of the sample people or pretend servers used for tests.
The second file is the same code built WITH the sample mode: if the samples are not found in there, this check itself is broken and fails."""
import sys, zipfile

SAMPLES = ["Maria Lopez", "Kenji Sato", "Amira Haddad", "maria@example.com", "demo@lettalk.app", "Hi, can you hear me well?"]
PRETEND = ["pretend.lettalk.invalid", "10.0.2.2", "test-key"]
REAL = "https://tbjsaubpwyloyjpiibbr.supabase.co"


def code(path):
    with zipfile.ZipFile(path) as z:
        parts = [z.read(n) for n in z.namelist() if n.endswith(".dex")]
    if not parts:
        sys.exit(f"::error::no program code found in {path}")
    return b"".join(parts)


def found(where, words):
    return [w for w in words if w.encode() in where]


def main(store, sample):
    s = code(store)
    missing = [w for w in SAMPLES if w not in found(code(sample), SAMPLES)]
    if missing:
        sys.exit(f"::error::this check can't be trusted, samples not found in the sample build: {missing}")
    bad = found(s, SAMPLES + PRETEND)
    if bad:
        sys.exit(f"::error::the store file holds sample or test data: {bad}")
    if REAL.encode() not in s:
        sys.exit("::error::the store file does not have the real server's address")
    print("NO SAMPLES IN THE STORE FILE: PASS (real server address in it, no sample people, no pretend server)")


if __name__ == "__main__":
    main(*sys.argv[1:3])
