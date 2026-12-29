# Let Talk for Chrome (side panel)

First version, 0.1.0. **Not published, not in any store.** It is the website's app (`webapp/src`) in Chrome's side panel, with a few parts of its own.

| File | What it does |
|---|---|
| `src/host.ts` | Sign-in kept in the extension, the microphone question, the number on the icon |
| `src/main.tsx` | Starts the app |
| `src/permission.tsx` | A normal tab that asks for the microphone. Chrome can't ask inside a side panel |
| `src/signin.ts` | Where email links and Google sign-in come back. Passes on the one-time code and nothing else |
| `src/background.ts` | A click on the icon opens the panel; unread number |
| `src/strings.ts` | Its own texts in 12 languages. Not read by native speakers yet |

It asks Chrome for: side panel, storage, notifications. No websites, tabs or history.

## Build and try
From `webapp/`:
```
VITE_SUPABASE_ANON_KEY=<public key> npx vite build --config extension/vite.config.ts
```
Then in Chrome: `chrome://extensions` > Developer mode > Load unpacked > `webapp/extension/dist`.

## Test
`node extension/test.mjs` (from `webapp/`): real Chrome, its real side panel, a throwaway database, made-up people. `npx tsc --noEmit -p extension` checks the types.

## What it can't do
- **Calls ring only while the panel is open.** The panel says so until the microphone is allowed. Ringing while it is closed needs web push (`server-changes/04`).
- Closing the panel, or clicking the icon again, ends a call.
- Each Chrome window can have its own panel; with two open, both ring.

## Before real use
1. Supabase must allow the address `chrome-extension://<id>/signin.html` for sign-in. Without it, Google sign-in and "Forgot password" don't work here. Email and password do. The id is only final once the extension has a store entry. NOT APPLIED.
2. Never tested: real Google, real Supabase, real speech recognition in the panel, Chrome on Mac and Windows, Edge.
3. A Chrome Web Store account, its fee, the privacy answers and the pictures: only the owner.
