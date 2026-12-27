# Let Talk — desktop & web app

Let Talk in the browser, installable as a desktop app (PWA) on Mac and Windows through Chrome
or Edge ("Install Let Talk" in the address bar, or Settings › About). Same accounts, chats,
contacts, numbers and calls as the iPhone app.

![Chats](docs/screenshots/chats-1440.jpg)

See `STATUS.md` for what is done and next, and `FEATURES.md` for the feature list and how each part was tested.

## Run it

```bash
cd webapp
cp .env.example .env      # paste the public anon key (same one the iPhone app uses)
npm install
npm run dev               # http://localhost:5173
```

- `http://localhost:5173/?mock=app` — demo data, no account or network needed
  (`?mock`, `?mock=number`, `?mock=call`, `?mock=paywall`, `?mock=sso` show other screens).
- `npm run build` — type-check + production build into `dist/`.
- `node scripts/smoke.mjs` — screenshots of the main screens at 1440 px and 390 px (needs
  Playwright and the dev server running).
- `node scripts/loopback.mjs` — real WebRTC call between two engines in one browser.
- `node scripts/group-loopback.mjs` — 4-person mesh group call in one browser (fake signaling).
- `npm run i18n` — regenerate UI strings from the iOS `Localizable.strings`.

## What works

- Sign in (email/password, Google), sign up with voice choice, password reset, pick a Let Talk
  number (state → area code → 5 free numbers → hold to lock in), change number.
- Profile: name, photo (private bucket), translated voice (8 per gender, preview), app language
  (12 languages, whole UI; Arabic right-to-left), translation switches, AI-consent.
- Chats: list (translated previews), messages translated into your language with "Show
  Original", read receipts, photos/files via private signed URLs, pin, delete for me, block,
  report.
- Contacts: add by Let Talk number or email (or a `lettalk:add:` code, a QR picture, or the camera), show my QR code, block/report, delete.
- Calls: 1:1 voice and video with the iPhone signaling protocol, TURN via `turn-credentials`,
  ring while the app is open (+ background notification), mute, camera on/off mid-call,
  call history.
- Live translation in calls: Web Speech → `translate` → data-channel packets identical to
  iOS; subtitles; translated voice via `speak`; other voice ducked while it plays.
- Voice messages (recorded in the browser, AAC when supported so iPhones play them).
- Plans: Pro $10/mo (personal desktop, 30 invites a month), Teams $49/mo flat for up to 20 people,
  Business & Enterprise (20+, Okta SSO) custom pricing via sales. "Start Pro"
  paywall + Settings › Plan; billing isn't built, so upgrades join a waitlist (nothing charged).
  Business mode: company sign-in (SSO) link on the sign-in screen, or `VITE_SSO_ONLY=1`.
- Group calls up to 4 (behind `VITE_GROUP_CALLS=1`, needs migration 09): "Add person" in a call,
  "New group call" in Contacts, 2×2 grid, speaker highlight, per-speaker translated subtitles.
- First-run product tour (coach marks), replay from Settings › Help › "Show me around".
- Delete account (server-side `delete-account`).

See `ARCHITECTURE.md` for the core/UI split, iOS compatibility table and browser limits, and
`server-changes/` for the backend changes needed to go live (none applied).
