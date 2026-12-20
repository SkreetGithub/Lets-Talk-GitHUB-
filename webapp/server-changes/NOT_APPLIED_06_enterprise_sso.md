# NOT APPLIED — Enterprise sign-in with Okta (and other SAML / OIDC IdPs)

The web core already has the client side: `core.auth.signInWithSSO({ domain })` calls
`supabase.auth.signInWithSSO`, and `CoreConfig.enterprise` (`ssoDomain`, `ssoProviderId`,
`ssoOnly`) lets an enterprise build show only the company sign-in.

Server side (needs approval, and the Supabase plan that includes SAML SSO):

1. In Okta: create a SAML 2.0 app. ACS URL / audience come from Supabase
   (`https://tbjsaubpwyloyjpiibbr.supabase.co/auth/v1/sso/saml/acs`, entity id
   `https://tbjsaubpwyloyjpiibbr.supabase.co/auth/v1/sso/saml/metadata`). Map `email`.
2. Register it: `supabase sso add --type saml --project-ref tbjsaubpwyloyjpiibbr
   --metadata-url <Okta metadata URL> --domains customer.com`.
3. Add the enterprise app origin to Redirect URLs (see item 01).
4. First SSO sign-in creates the profile the same way Google does (insert-only in
   `AuthService.loadProfile`); the user then picks a Let Talk number (or, for companies, an
   admin could pre-assign numbers — a future `organizations` / `org_members` schema with RLS
   scoping contacts and directory search to the org).
5. Okta OIDC instead of SAML: Supabase custom OIDC providers are not generally available; SAML
   is the supported path for Okta today.
6. Okta Integration Network listing (so customers find "Let Talk" in Okta's catalog) is a
   separate submission once SSO works.
