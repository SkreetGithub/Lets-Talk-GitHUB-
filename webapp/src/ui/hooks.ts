import { createContext, useContext, useEffect, useState, useSyncExternalStore } from "react";
import type { LetTalkCore, Profile, Store } from "../core";

export const CoreContext = createContext<LetTalkCore | null>(null);

export function useCore(): LetTalkCore {
  const core = useContext(CoreContext);
  if (!core) throw new Error("CoreContext missing");
  return core;
}

export function useStore<T>(store: Store<T>): T {
  return useSyncExternalStore(store.subscribe, store.get, store.get);
}

/** Another user's profile (cached in the core). */
export function useProfile(id: string | null | undefined): Profile | null {
  const core = useCore();
  const [p, setP] = useState<Profile | null>(null);
  useEffect(() => {
    let live = true;
    setP(null);
    if (!id) return;
    const load = () => { core.data.profile(id).then((r) => { if (live) setP(r); }).catch(() => {}); };
    load();
    const timer = setInterval(load, 30_000); // keeps the online dot, name and photo current
    return () => { live = false; clearInterval(timer); };
  }, [core, id]);
  return p;
}

/** Resolves a private "lettalk-media://" reference to a signed URL. null = loading, "" = it couldn't be opened. */
export function useMediaUrl(ref: string | null | undefined): string | null {
  const core = useCore();
  const [url, setUrl] = useState<string | null>(null);
  useEffect(() => {
    let live = true;
    setUrl(null);
    if (ref) core.data.mediaUrl(ref).then((u) => { if (live) setUrl(u); }).catch(() => { if (live) setUrl(""); });
    return () => { live = false; };
  }, [core, ref]);
  return url;
}

/** Is this computer connected to the internet? */
export function useOnline(): boolean {
  return useSyncExternalStore((cb) => {
    window.addEventListener("online", cb); window.addEventListener("offline", cb);
    return () => { window.removeEventListener("online", cb); window.removeEventListener("offline", cb); };
  }, () => navigator.onLine);
}

export function useMedia(query: string): boolean {
  const [m, setM] = useState(() => window.matchMedia(query).matches);
  useEffect(() => {
    const mq = window.matchMedia(query);
    const on = () => setM(mq.matches);
    mq.addEventListener("change", on);
    return () => mq.removeEventListener("change", on);
  }, [query]);
  return m;
}
