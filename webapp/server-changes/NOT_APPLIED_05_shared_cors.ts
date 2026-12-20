// NOT APPLIED. Optional hardening for supabase/functions/_shared_cors.ts (and the functions that
// inline their own corsHeaders). Today every function answers `Access-Control-Allow-Origin: *`,
// which already lets the web app call them — the user's JWT is still required. Restricting the
// origin stops other websites from calling the functions with a stolen token in a browser.
// Native iOS requests send no Origin header and are unaffected.

const ALLOWED = new Set([
  "https://app.lettalkapp.com",
  "http://localhost:5173",
  // "chrome-extension://<extension id>",   // when the Chrome extension ships
]);

export function corsHeadersFor(req: Request): Record<string, string> {
  const origin = req.headers.get("Origin") ?? "";
  return {
    "Access-Control-Allow-Origin": ALLOWED.has(origin) ? origin : "https://app.lettalkapp.com",
    "Access-Control-Allow-Headers": "authorization, x-client-info, apikey, content-type",
    "Access-Control-Allow-Methods": "POST, OPTIONS",
    "Vary": "Origin",
  };
}
