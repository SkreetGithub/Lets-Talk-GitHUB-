# NOT APPLIED — hosting the web app at app.lettalkapp.com

Nothing has been deployed or purchased. When approved:

1. Build: `cd webapp && npm ci && npm run build` → static files in `webapp/dist/`.
2. Host `dist/` on any static host with HTTPS (Cloudflare Pages, Netlify, Vercel, S3+CloudFront…).
   HTTPS is mandatory: browsers only allow microphone/camera (calls) on secure origins.
3. Environment at build time (public values only):
   - `VITE_SUPABASE_URL=https://tbjsaubpwyloyjpiibbr.supabase.co`
   - `VITE_SUPABASE_ANON_KEY=<the same anon key the iPhone app ships>`
   - `VITE_AUTH_REDIRECT_URL=https://app.lettalkapp.com/`
4. DNS: CNAME `app` → the host's target.
5. SPA fallback: serve `index.html` for unknown paths (the app has a single route).
6. Headers (recommended):
   - `Permissions-Policy: camera=(self), microphone=(self), display-capture=()`
   - `Cache-Control: no-cache` for `/index.html` and `/sw.js`; long cache for `/assets/*`
     (needed: with a long cache on these two, people stay on an old version)
   - Upload all files of a build together. `index.html` and `sw.js` carry the same build number and must match.
   - A Content-Security-Policy allowing `connect-src https://tbjsaubpwyloyjpiibbr.supabase.co wss://tbjsaubpwyloyjpiibbr.supabase.co`
7. Website: add an "Open in your browser" link to lettalkapp.com once live (not done).
