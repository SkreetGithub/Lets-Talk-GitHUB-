// Everything the core needs from its host, passed in once at start-up.
// The PWA passes browser defaults; the Chrome extension will pass chrome.storage and
// chrome.identity; the enterprise build will pass its SSO settings. Nothing else in
// src/core touches window, localStorage or import.meta.env directly.

/** Async key-value storage (localStorage in the PWA, chrome.storage.local in the extension). */
export interface KeyValueStore {
  getItem(key: string): Promise<string | null> | string | null;
  setItem(key: string, value: string): Promise<void> | void;
  removeItem(key: string): Promise<void> | void;
}

export interface EnterpriseOptions {
  /** Company email domain registered as a Supabase SSO provider (SAML), e.g. "acme.com". */
  ssoDomain?: string;
  /** Or the Supabase SSO provider id. */
  ssoProviderId?: string;
  /** Hide consumer sign-in (email/password, Google) when the company requires SSO. */
  ssoOnly?: boolean;
}

export interface PlanOptions {
  /** When true, features outside the user's plan are locked behind the paywall.
   *  Off until billing is live (otherwise every desktop user would hit a paywall with no way to pay). */
  enforce?: boolean;
}

export interface CoreConfig {
  supabaseUrl: string;
  supabaseAnonKey: string;
  /** Where OAuth / SSO sends the browser back (must be in Supabase's redirect allow-list). */
  authRedirectUrl: string;
  storage: KeyValueStore;
  /** Optional: how to open the OAuth page. Default: navigate this tab. The extension uses chrome.identity. */
  openAuthUrl?: (url: string) => Promise<void> | void;
  enterprise?: EnterpriseOptions;
  /** Show "Sign in with Apple" (needs server-changes/NOT_APPLIED_10_sign_in_with_apple.md). */
  appleSignIn?: boolean;
  plans?: PlanOptions;
  /** Group calls (needs server-changes/NOT_APPLIED_09_group_calls.sql). Off by default. */
  groupCalls?: boolean;
}

export const browserStorage: KeyValueStore = {
  getItem: (k) => {
    try { return globalThis.localStorage?.getItem(k) ?? null; } catch { return null; }
  },
  setItem: (k, v) => {
    try { globalThis.localStorage?.setItem(k, v); } catch { /* private mode */ }
  },
  removeItem: (k) => {
    try { globalThis.localStorage?.removeItem(k); } catch { /* private mode */ }
  },
};
