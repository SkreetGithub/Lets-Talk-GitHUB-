# NOT APPLIED — Supabase Auth redirect URLs for the web app

Project: `tbjsaubpwyloyjpiibbr` → Dashboard → Authentication → URL Configuration.

**Leave "Site URL" as it is.** Only ADD these to "Redirect URLs" (the iPhone app's
`lettalk://auth-callback` stays):

```
https://app.lettalkapp.com/
https://app.lettalkapp.com/**
http://localhost:5173/
```

Why: the web app signs in with Google using Supabase OAuth + PKCE and asks Supabase to send the
browser back to `VITE_AUTH_REDIRECT_URL`. Email-confirmation and password-reset links use the
same URL. Supabase refuses redirects that aren't on this list (it falls back to the Site URL).

No change is needed in Google Cloud Console: Google redirects to Supabase's own callback
(`https://tbjsaubpwyloyjpiibbr.supabase.co/auth/v1/callback`), which is already set up for iOS.

Password-reset links open the web app, which asks for the new password.
