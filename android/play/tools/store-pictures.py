#!/usr/bin/env python3
"""Google Play phone pictures (1080 x 1920) from the real screens the emulator job prints.
Usage: store-pictures.py <job log of "Emulator tests (Android API 36)"> <out dir>
Get the log: gh api repos/SkreetGithub/Lets-Talk-GitHUB-/actions/jobs/<id>/logs > log.txt
Google refuses pictures more than twice as tall as wide, and the test phone is 1080 x 2400, so each screen is set in a frame.
The words above it must stay true for the store version (see LISTING_DRAFT.md)."""
import base64, os, re, sys, tempfile
from playwright.sync_api import sync_playwright
WORDS = {"1_chats": "Every chat in your language", "2_chat": "They write in Spanish. You read English.", "3_call": "Live subtitles while you talk",
         "4_contacts": "Your people, one tap away", "5_translator": "Type or speak, and get the answer", "6_languages": "12 languages"}
PAGE = """<!doctype html><meta charset="utf-8"><style>*{box-sizing:border-box;margin:0}
body{width:1080px;height:1920px;background:#1D0640;color:#fff;font-family:Poppins,sans-serif;overflow:hidden;position:relative}
h1{position:absolute;top:0;left:70px;right:70px;height:290px;display:flex;align-items:center;justify-content:center;text-align:center;font-size:66px;line-height:1.15;font-weight:700;letter-spacing:-1px;text-wrap:balance}
div{position:absolute;left:190px;top:300px;width:700px;height:1531px;border-radius:52px;border:10px solid #0B0218;overflow:hidden;background:#0B0218}
img{width:100%%;display:block}</style><h1>%s</h1><div><img src="data:image/jpeg;base64,%s"></div>"""
parts = {}
for line in open(sys.argv[1], errors="replace"):
    m = re.search(r"BIG\|s_([^|]+)\.png\|(\d+)\|(\d+)\|(\S+)", line)
    if m: parts.setdefault(m[1], {})[int(m[2])] = (int(m[3]), m[4])
os.makedirs(sys.argv[2], exist_ok=True)
with sync_playwright() as p:
    b = p.chromium.launch(); page = b.new_page(viewport={"width": 1080, "height": 1920})
    for name, words in WORDS.items():
        got = parts.get(name, {})
        if not got or len(got) != next(iter(got.values()))[0]: print("MISSING", name); continue
        page.set_content(PAGE % (words, "".join(got[i][1] for i in sorted(got)))); page.evaluate("document.fonts.ready")
        page.screenshot(path=os.path.join(sys.argv[2], f"phone-{name}.png")); print("made", name)
    b.close()
