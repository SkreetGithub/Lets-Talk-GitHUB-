// Small helpers shared by the core. No framework, no DOM.

export const uuid = (): string =>
  globalThis.crypto?.randomUUID?.() ??
  "xxxxxxxx-xxxx-4xxx-yxxx-xxxxxxxxxxxx".replace(/[xy]/g, (c) => {
    const r = (Math.random() * 16) | 0;
    return (c === "x" ? r : (r & 0x3) | 0x8).toString(16);
  });

/** 1:1 chat id, identical to the iPhone app: the two user ids sorted and joined with "_". */
export const chatIdFor = (a: string, b: string): string => [a.toLowerCase(), b.toLowerCase()].sort().join("_");

export const digits = (s: string): string => s.replace(/\D/g, "");

/** Every format a Let Talk number may be stored in ("4704588823", "(470) 458-8823", …). */
export function phoneCandidates(raw: string): string[] {
  const d = digits(raw);
  if (d.length < 7) return [];
  const last10 = d.slice(-10);
  const out = new Set([d, last10, "1" + last10]);
  if (last10.length === 10) {
    const a = last10.slice(0, 3), b = last10.slice(3, 6), c = last10.slice(6);
    out.add(`(${a}) ${b}-${c}`); out.add(`${a}-${b}-${c}`); out.add(`${a} ${b} ${c}`);
  }
  return [...out];
}

export const sleep = (ms: number) => new Promise((r) => setTimeout(r, ms));

/** Postgres timestamps -> ms. */
export const ts = (iso: string | null | undefined): number => (iso ? new Date(iso).getTime() : 0);

/** Runs `fn` now and every `ms` until stopped. Calls never overlap. */
export function poll(ms: number, fn: () => Promise<void> | void): () => void {
  let stopped = false;
  let timer: ReturnType<typeof setTimeout> | undefined;
  const tick = async () => {
    if (stopped) return;
    try { await fn(); } catch { /* transient; next tick retries */ }
    if (!stopped) timer = setTimeout(tick, ms);
  };
  void tick();
  return () => { stopped = true; if (timer) clearTimeout(timer); };
}

/** Minimal typed event emitter (keeps the core free of UI frameworks). */
export class Emitter<Events extends Record<string, unknown>> {
  private handlers: { [K in keyof Events]?: Set<(p: Events[K]) => void> } = {};
  on<K extends keyof Events>(event: K, fn: (p: Events[K]) => void): () => void {
    (this.handlers[event] ??= new Set()).add(fn);
    return () => this.handlers[event]?.delete(fn);
  }
  emit<K extends keyof Events>(event: K, payload: Events[K]) {
    this.handlers[event]?.forEach((fn) => fn(payload));
  }
}

/** A value that UIs can subscribe to (React uses it via useSyncExternalStore). */
export class Store<T> {
  private listeners = new Set<() => void>();
  constructor(private value: T) {}
  get = (): T => this.value;
  set = (next: T | ((prev: T) => T)) => {
    this.value = typeof next === "function" ? (next as (p: T) => T)(this.value) : next;
    this.listeners.forEach((l) => l());
  };
  subscribe = (l: () => void) => { this.listeners.add(l); return () => { this.listeners.delete(l); }; };
}

export function parseJsonish<T>(value: unknown, fallback: T): T {
  if (value == null) return fallback;
  if (typeof value === "string") {
    try { return JSON.parse(value) as T; } catch { return fallback; }
  }
  return value as T;
}
