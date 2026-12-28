// Test only. Starts the group ringing function exactly as it is in the repo, in Deno (what Supabase runs), with two swaps:
// it listens on this computer only, and calls to Apple go to the pretend Apple server (over HTTP/2, like the real one).
const apple = Deno.env.get("TEST_APPLE")!, client = Deno.createHttpClient({ caCerts: [Deno.env.get("TEST_CA")!] });
const realFetch = globalThis.fetch;
globalThis.fetch = (input: string | URL | Request, init?: RequestInit) => {
  const u = new URL(input instanceof Request ? input.url : String(input));
  if (!u.hostname.endsWith("push.apple.com")) return realFetch(input, init);
  const headers = new Headers(init?.headers); headers.set("x-test-host", u.hostname);
  return realFetch(apple + u.pathname, { ...init, headers, client } as RequestInit);
};
const realServe = Deno.serve;
// deno-lint-ignore no-explicit-any
(Deno as any).serve = (h: Deno.ServeHandler) => realServe({ port: 0, hostname: "127.0.0.1", onListen: (a) => console.log("READY " + a.port) }, h);
await import(Deno.env.get("TEST_FUNCTION")!);
