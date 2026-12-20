# Setting up the optional Google push wake-up (about 15 minutes)

Firebase is used **only as the push pipe** — a tiny "wake up, you have a call" signal to Android
phones that are asleep or have Let Talk closed. Supabase stays the one backend: no data, users,
messages or calls are stored in Firebase. Without this, Android still works through the
"Always ready for calls" service (Supabase Realtime), just with more battery use.

## 1. Create the Firebase project (free, "Spark" plan)
1. Go to https://console.firebase.google.com → **Add project** → name it e.g. `let-talk-push`.
2. Turn **off** Google Analytics (not needed) → Create.

## 2. Add the Android app
1. In the project: **Add app → Android**.
2. Package name: `com.upappllc.lettalk` (exactly). App nickname: Let Talk Android. Skip SHA-1.
3. **Download `google-services.json`.**
4. Put it at `android/app/google-services.json` in the repo **on an android/* branch** (it holds
   public client identifiers, not a secret, but keep it out of iOS/website branches). The build
   detects the file and switches push on by itself; nothing else to change in the app.
   Skip the "add the SDK" steps in the wizard — the app already has them.

## 3. Make the server key for Supabase
1. Firebase console → ⚙ **Project settings → Service accounts → Generate new private key**.
   This downloads a JSON file. **This one IS a secret**: never commit it or paste it in chat.
2. Check **Project settings → Cloud Messaging**: "Firebase Cloud Messaging API (V1)" is **Enabled**.

## 4. Give the key to Supabase
1. Supabase dashboard → project `tbjsaubpwyloyjpiibbr` → **Edge Functions → Secrets → Add**.
2. Name: `FCM_SERVICE_ACCOUNT_JSON`, value: the whole contents of the JSON file from step 3.

## 5. Approve and apply the server changes (in this folder)
1. Run `supabase_migration_v12_android_fcm_tokens.sql` in the SQL editor (allows `kind = 'fcm'`).
2. Copy `fcm_sender.ts` to `supabase/functions/_fcm.ts` and apply `FCM_PUSH_FUNCTION_CHANGES.md` to
   `send-voip-push` and `send-message-push`, then deploy those two functions.
   (Optional but recommended: `supabase_migration_v11_realtime_calls_messages.sql`, which makes the
   always-ready service instant instead of polling.)

## 6. Check
Install the new Android build, sign in, close Let Talk, lock the phone, call it from an iPhone:
it should ring with the full-screen call screen. In Supabase, `push_tokens` shows a row with
`kind = fcm` for that account.

When push is active the "Always ready for calls" service defaults to **off** (Settings → Audio &
Video can turn it back on, e.g. for phones that block pushes).
