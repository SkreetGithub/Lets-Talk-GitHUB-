# NOT APPLIED — web push (ring / notify when the tab is closed)

Today the web app rings only while a Let Talk tab (or the installed app window) is open, and
shows a system notification if that tab is in the background. To ring when it's closed:

1. Generate a VAPID key pair; store the private key as an Edge Function secret
   (`WEB_PUSH_VAPID_PRIVATE_KEY`, `WEB_PUSH_VAPID_PUBLIC_KEY`, `WEB_PUSH_SUBJECT=mailto:…`).
   The public key goes in the web app as `VITE_WEB_PUSH_PUBLIC_KEY` (public by design).
2. Run `NOT_APPLIED_04_web_push.sql` (subscriptions table).
3. Web app: after sign-in, `registration.pushManager.subscribe({ userVisibleOnly: true,
   applicationServerKey })` and upsert the subscription row (small addition in `src/pwa.ts`).
   `public/sw.js` already handles `push` and `notificationclick`.
4. Edge Functions `send-voip-push` and `send-message-push`: in addition to APNs, look up the
   callee's `web_push_subscriptions` and send an encrypted Web Push (e.g. `npm:web-push` in Deno)
   with `{ kind: "call", title, body, call_id }`; delete subscriptions that return 404/410.
   Keep the existing block / mute checks.
5. Limits: Safari on macOS supports web push for installed web apps (macOS 13+); Firefox and
   Chromium everywhere. A web push can't show a full-screen ringing UI like CallKit; it is a
   notification that opens the app, which then shows the incoming call (the row is still
   `initiated` for 45 s).
