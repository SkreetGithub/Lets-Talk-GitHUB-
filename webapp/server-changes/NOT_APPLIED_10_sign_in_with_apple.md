# 10. Sign in with Apple on the desktop: NOT APPLIED

**Why it matters:** the iPhone app has a "Sign in with Apple" button. Someone who joined that way has no
password, so today they can't get into the desktop version at all (unless they use "Forgot password?" with
the email Apple gave us; with "Hide My Email" they may not know it).

**In the code:** the button is written (`AuthService.signInWithApple`) and hidden. It shows only when the
build has `VITE_APPLE_SIGNIN=1`. UNTESTED: it needs the real Apple service.

**What Skreet has to do (Apple Developer account + Supabase dashboard):**
1. Apple Developer › Identifiers › new **Services ID** (for example `com.upappllc.lettalk.web`), tied to the
   iPhone app's App ID, with Sign in with Apple switched on.
2. In that Services ID: domain `tbjsaubpwyloyjpiibbr.supabase.co`, return address
   `https://tbjsaubpwyloyjpiibbr.supabase.co/auth/v1/callback`.
3. Apple Developer › Keys › a key with Sign in with Apple. Supabase explains how to turn it into the
   "secret"; Apple makes that secret expire after at most 6 months, so set a reminder to renew it.
4. Supabase › Authentication › Providers › Apple: ADD the Services ID to the client IDs that are already
   there (don't replace the iPhone's bundle ID, or iPhone sign-in stops working) and paste the secret.
5. Build the desktop version with `VITE_APPLE_SIGNIN=1`.

**Undo:** build without the flag; remove the Services ID from the client IDs.
