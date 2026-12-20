# website-v8.zip

Ready-to-drop copy of `website/` (Netlify drag-and-drop or any static host). Rebuild with:

```bash
python3 website/_build_guides.py          # regenerates guide pages, /business/ and sitemap.xml
cd website && zip -qr ../website-build/website-v8.zip . -x "_build_guides.py" "_business_body.html" ".*"
```

v8 (pricing update): Pro $10/month (30 invites a month), Teams $49/month flat for up to 20, Business & Enterprise custom pricing (Talk to sales); sales form team sizes 1, 2–20, 21–50, 51–200, 201–1,000, 1,000+.

v7 added: "Desktop · Soon" button in headers and "Use on your computer · Coming soon" in heroes
(→ https://app.lettalkapp.com), the /business/ page (use cases, features, Pro/Teams/Business
pricing, Netlify "sales" form), Business in nav/footer, /business/ in sitemap.xml.

When the desktop app is live: set `DESKTOP_LIVE = True` in `website/_build_guides.py`, remove the
two "Soon"/"Coming soon" chips and the "(coming soon)" footer text in `website/index.html`,
rebuild and re-zip. After the first deploy, turn on email notifications for the "sales" form
in Netlify → Forms.
