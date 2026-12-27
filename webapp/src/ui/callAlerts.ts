// The ring and the background notification, shared by one-to-one and group calls.
import { useEffect } from "react";
import { useCore } from "./hooks";
import { t } from "../i18n";

/** A soft two-tone ring made with Web Audio (no audio file needed). */
export function useRing(on: boolean, incoming: boolean) {
  useEffect(() => {
    if (!on) return;
    let ctx: AudioContext | null = null;
    try { ctx = new AudioContext(); } catch { return; }
    const beep = () => {
      if (!ctx) return;
      const t0 = ctx.currentTime;
      [0, 0.45].forEach((offset, i) => {
        const o = ctx!.createOscillator(); const g = ctx!.createGain();
        o.frequency.value = incoming ? (i ? 660 : 880) : 440;
        g.gain.setValueAtTime(0, t0 + offset); g.gain.linearRampToValueAtTime(incoming ? 0.12 : 0.05, t0 + offset + 0.03);
        g.gain.linearRampToValueAtTime(0, t0 + offset + 0.38);
        o.connect(g).connect(ctx!.destination); o.start(t0 + offset); o.stop(t0 + offset + 0.4);
      });
    };
    beep();
    const id = setInterval(beep, incoming ? 2000 : 3000);
    return () => { clearInterval(id); void ctx?.close(); };
  }, [on, incoming]);
}

/** While the tab is in the background, show a system notification for an incoming call. */
export function useIncomingNotification(callerName: string | null, video: boolean) {
  const core = useCore();
  useEffect(() => {
    if (!callerName || document.visibilityState === "visible" || !("Notification" in window) || Notification.permission !== "granted") return;
    if (!core.settings.state.get().notifications.calls) return;
    const n = new Notification(callerName, { body: video ? t("Video Call") : t("Incoming Call"), icon: "/icons/icon-192.png", tag: "lettalk-call", requireInteraction: true });
    n.onclick = () => { window.focus(); n.close(); };
    return () => n.close();
  }, [callerName, video]);
}
