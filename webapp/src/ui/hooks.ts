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
    if (id) core.data.profile(id).then((r) => { if (live) setP(r); }).catch(() => {});
    return () => { live = false; };
  }, [core, id]);
  return p;
}

/** Resolves a private "lettalk-media://" reference to a signed URL. */
export function useMediaUrl(ref: string | null | undefined): string | null {
  const core = useCore();
  const [url, setUrl] = useState<string | null>(null);
  useEffect(() => {
    let live = true;
    setUrl(null);
    if (ref) core.data.mediaUrl(ref).then((u) => { if (live) setUrl(u); }).catch(() => {});
    return () => { live = false; };
  }, [core, ref]);
  return url;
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
