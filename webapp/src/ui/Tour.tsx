// First-run product tour (coach marks). Spec: docs/ONBOARDING_TOUR_SPEC.md.
// Spotlights the real button under a dimmed overlay, with a tooltip (Back / Next / Skip).
// Keyboard: Esc skips, ←/→ move (mirrored in RTL), Tab stays inside the tooltip.
import { useCallback, useEffect, useLayoutEffect, useMemo, useRef, useState, type CSSProperties, type KeyboardEvent } from "react";
import { Store } from "../core";
import { useCore, useStore } from "./hooks";
import { tourStrings, type TourKey } from "../i18n/tour";
import { currentLanguage } from "../i18n";

export const tourOpen = new Store<boolean>(false);
const seenKey = (uid: string) => `lettalk.tourSeen.v1.${uid}`;

export function hasSeenTour(uid: string) { try { return localStorage.getItem(seenKey(uid)) === "1"; } catch { return true; } }
export function markTourSeen(uid: string) { try { localStorage.setItem(seenKey(uid), "1"); } catch { /* private mode */ } }

interface Step { key: TourKey; target: string | null; fallback?: string }

export function tourSteps(groupCalls: boolean): Step[] {
  const steps: Step[] = [
    { key: "chats", target: "chats" },
    { key: "call", target: "calls" },
    { key: "subtitles", target: null },
    { key: "contacts", target: "contacts" },
    { key: "invite", target: "invite", fallback: "contacts" },
    { key: "settings", target: "settings" },
  ];
  if (groupCalls) steps.push({ key: "group", target: "group", fallback: "contacts" });
  return steps;
}

/** The first visible element with data-tour=name (rail on desktop, tab bar on phones). */
function findTarget(name: string | null | undefined): HTMLElement | null {
  if (!name) return null;
  for (const el of Array.from(document.querySelectorAll<HTMLElement>(`[data-tour="${name}"]`))) {
    const r = el.getBoundingClientRect();
    if (r.width > 0 && r.height > 0) return el;
  }
  return null;
}

export function Tour() {
  const core = useCore();
  const open = useStore(tourOpen);
  const [i, setI] = useState(0);
  const [rect, setRect] = useState<DOMRect | null>(null);
  const box = useRef<HTMLDivElement>(null);
  const nextBtn = useRef<HTMLButtonElement>(null);
  const steps = useMemo(() => tourSteps(core.groupCallsEnabled), [core]);
  const s = tourStrings(currentLanguage());
  const rtl = document.documentElement.dir === "rtl";
  const step = steps[Math.min(i, steps.length - 1)];

  const close = useCallback(() => {
    tourOpen.set(false);
    setI(0);
    if (core.auth.userId) markTourSeen(core.auth.userId);
  }, [core]);

  const measure = useCallback(() => {
    const el = findTarget(step?.target) ?? findTarget(step?.fallback);
    const r = el ? el.getBoundingClientRect() : null;
    setRect((prev) => (prev && r && prev.left === r.left && prev.top === r.top && prev.width === r.width && prev.height === r.height) || (!prev && !r) ? prev : r);
  }, [step]);

  useLayoutEffect(() => { if (open) measure(); }, [open, i, measure]);
  useEffect(() => {
    if (!open) return;
    window.addEventListener("resize", measure);
    nextBtn.current?.focus();
    return () => window.removeEventListener("resize", measure);
  }, [open, i, measure]);

  if (!open || !step) return null;
  const last = i === steps.length - 1;
  const go = (d: number) => { const n = i + d; if (n >= steps.length) close(); else if (n >= 0) setI(n); };
  const [title, body] = s.steps[step.key];

  // Tooltip position: next to the target on the side with the most room; centered if no target.
  const W = Math.min(340, window.innerWidth - 32);
  let style: CSSProperties = { width: W, left: (window.innerWidth - W) / 2, top: window.innerHeight / 2 - 110 };
  let arrow: "left" | "right" | "top" | "bottom" | null = null;
  if (rect) {
    const pad = 14;
    const room = { right: window.innerWidth - rect.right, left: rect.left, bottom: window.innerHeight - rect.bottom, top: rect.top };
    const clampTop = (y: number) => Math.max(16, Math.min(y, window.innerHeight - 260));
    const clampLeft = (x: number) => Math.max(16, Math.min(x, window.innerWidth - W - 16));
    if (room.right > W + 40 && room.right >= room.left) { style = { width: W, left: rect.right + pad, top: clampTop(rect.top - 8) }; arrow = "left"; }
    else if (room.left > W + 40) { style = { width: W, left: rect.left - pad - W, top: clampTop(rect.top - 8) }; arrow = "right"; }
    else if (room.top > room.bottom) { style = { width: W, left: clampLeft(rect.left + rect.width / 2 - W / 2), bottom: window.innerHeight - rect.top + pad }; arrow = "bottom"; }
    else { style = { width: W, left: clampLeft(rect.left + rect.width / 2 - W / 2), top: rect.bottom + pad }; arrow = "top"; }
  }

  const onKey = (e: KeyboardEvent) => {
    if (e.key === "Escape") { e.preventDefault(); close(); }
    else if (e.key === "ArrowRight") go(rtl ? -1 : 1);
    else if (e.key === "ArrowLeft") go(rtl ? 1 : -1);
    else if (e.key === "Tab") {
      const f = Array.from(box.current?.querySelectorAll<HTMLElement>("button") ?? []);
      if (!f.length) return;
      const idx = f.indexOf(document.activeElement as HTMLElement);
      e.preventDefault();
      f[(idx + (e.shiftKey ? -1 : 1) + f.length) % f.length].focus();
    }
  };

  return (
    <div className="tour" onKeyDown={onKey}>
      {rect ? (
        <div className="tour-spot" style={{ left: rect.left - 6, top: rect.top - 6, width: rect.width + 12, height: rect.height + 12 }} aria-hidden="true" />
      ) : <div className="tour-dim" aria-hidden="true" />}
      <div ref={box} className={"tour-tip" + (arrow ? " arrow-" + arrow : "")} style={style} role="dialog" aria-modal="true" aria-labelledby="tour-title" aria-describedby="tour-body">
        <div className="tour-count">{s.of.replace("{0}", String(i + 1)).replace("{1}", String(steps.length))}</div>
        {step.key === "subtitles" && <div className="tour-demo" aria-hidden="true" dir="ltr"><span>¿Dónde nos vemos?</span><b>Where should we meet?</b></div>}
        <h3 id="tour-title">{title}</h3>
        <p id="tour-body">{body}</p>
        <div className="tour-dots" aria-hidden="true">{steps.map((_, k) => <i key={k} className={k === i ? "on" : ""} />)}</div>
        <div className="tour-actions">
          <button className="link subtle-link" onClick={close}>{s.skip}</button>
          <span className="tour-spacer" />
          {i > 0 && <button className="btn ghost sm" onClick={() => go(-1)}>{s.back}</button>}
          <button ref={nextBtn} className="btn primary sm" onClick={() => go(1)}>{last ? s.done : s.next}</button>
        </div>
      </div>
    </div>
  );
}
