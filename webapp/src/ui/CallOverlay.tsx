import { useEffect, useRef, useState } from "react";
import { LANGUAGES } from "../core";
import { useCore, useProfile, useStore } from "./hooks";
import { Icon } from "./icons";
import { Avatar, errText, toast } from "./components";
import { PickPeople } from "./GroupCall";
import { t } from "../i18n";

/** Full-screen call UI: incoming ring, outgoing ring, connected (voice or video) with subtitles. */
export function CallOverlay() {
  const core = useCore();
  const s = useStore(core.calls.state);
  const live = useStore(core.live.state);
  const prefs = useStore(core.prefs);
  const other = useProfile(s.otherUserId);
  const name = other?.name ?? t("Let Talk User");
  const localRef = useRef<HTMLVideoElement>(null);
  const remoteRef = useRef<HTMLVideoElement>(null);
  const [elapsed, setElapsed] = useState(0);
  const [langMenu, setLangMenu] = useState(false);
  const [adding, setAdding] = useState(false);

  useRing(s.status === "incoming" || s.status === "calling", s.status === "incoming");
  useIncomingNotification(s.status === "incoming" ? name : null, s.call?.isVideo ?? false);

  useEffect(() => { if (localRef.current) localRef.current.srcObject = s.localStream; }, [s.localStream, s.cameraOn]);
  useEffect(() => { if (remoteRef.current) remoteRef.current.srcObject = s.remoteStream; }, [s.remoteStream, s.remoteVideoOn]);
  useEffect(() => {
    if (!s.connectedAt) { setElapsed(0); return; }
    const tick = () => setElapsed(Math.floor((Date.now() - s.connectedAt!) / 1000));
    tick();
    const id = setInterval(tick, 1000);
    return () => clearInterval(id);
  }, [s.connectedAt]);

  if (s.status === "idle") return null;

  const statusText = {
    incoming: s.call?.isVideo ? t("Video Call") : t("Incoming Call"),
    calling: t("Calling..."), answering: t("Answering..."), connecting: t("Connecting..."),
    connected: `${Math.floor(elapsed / 60)}:${String(elapsed % 60).padStart(2, "0")}`,
    reconnecting: t("Connecting..."), ended: s.outcome === "declined" ? t("Call declined") : s.outcome === "noAnswer" ? t("No answer") : t("Call ended"), failed: t("Call Failed"), idle: "",
  }[s.status];
  const showRemoteVideo = s.remoteVideoOn && (s.status === "connected" || s.status === "reconnecting");

  return (
    <div className={"call" + (showRemoteVideo ? " has-video" : "")} role="dialog" aria-label={t("Call")}>
      <div className="call-bg" />
      <video ref={remoteRef} className={"remote-video" + (showRemoteVideo ? "" : " hidden")} autoPlay playsInline muted />

      <div className="call-top">
        {!showRemoteVideo && <Avatar name={name} photo={other?.photoUrl} size={120} />}
        <h2>{name}</h2>
        <p className="call-status">{statusText}</p>
        {s.error && <p className="call-error" role="alert">{errText({ message: s.error })}</p>}
        {s.notice === "cameraOff" && <p className="call-error soft">{t("Your camera isn't available, so this is a voice call.")}</p>}
      </div>

      {s.cameraOn && s.localStream && <video ref={localRef} className={"local-video" + (prefs.mirrorCamera ? "" : " plain")} autoPlay playsInline muted />}

      {(s.status === "connected" || s.status === "reconnecting") && (
        <div className="subtitles" aria-live="polite">
          {live.error && <span className="sub-error">{t(live.error)}</span>}
          {live.subtitle && <div className="sub-main">{live.subtitle}</div>}
          {live.mySpeech && <div className="sub-me">{t("You: %@", live.mySpeech)}</div>}
        </div>
      )}

      {s.status === "incoming" ? (
        <div className="call-controls incoming">
          <button className="round decline" onClick={() => void core.calls.decline()} aria-label={t("Decline")}><Icon name="hangup" size={30} /><span>{t("Decline")}</span></button>
          {s.call?.isVideo && <button className="round accept" onClick={() => void core.calls.answer(true)} aria-label={t("Video")}><Icon name="video" size={28} /><span>{t("Video")}</span></button>}
          <button className="round accept" onClick={() => void core.calls.answer(false)} aria-label={t("Answer")}><Icon name="phone" size={28} /><span>{t("Answer")}</span></button>
        </div>
      ) : s.status === "ended" || s.status === "failed" ? null : (
        <div className="call-controls">
          <button className={"round small" + (s.muted ? " on" : "")} onClick={() => core.setMuted(!s.muted)} aria-label={s.muted ? t("Unmute") : t("Mute")} title={s.muted ? t("Unmute") : t("Mute")}><Icon name={s.muted ? "micOff" : "mic"} /></button>
          <button className={"round small" + (s.cameraOn ? " on" : "")} onClick={() => void core.calls.setCamera(!s.cameraOn)} aria-label={s.cameraOn ? t("Turn camera off") : t("Switch to video")}><Icon name={s.cameraOn ? "video" : "videoOff"} /></button>
          <div className="menu-wrap up">
            <button className={"round small" + (live.active ? " on" : "")} onClick={() => setLangMenu((v) => !v)} aria-label={t("Live Translation")}>
              <Icon name="captions" />
            </button>
            {langMenu && (
              <div className="menu call-menu" onMouseLeave={() => setLangMenu(false)}>
                <div className="menu-label">{t("I speak")}</div>
                <select value={prefs.language} onChange={(e) => void core.setPrefs({ language: e.target.value })}>
                  {LANGUAGES.map((l) => <option key={l.code} value={l.code}>{l.native}</option>)}
                </select>
                <label className="menu-check"><input type="checkbox" checked={live.speakAloud} onChange={(e) => void core.setPrefs({ speakTranslations: e.target.checked })} /> {t("Speak translations aloud")}</label>
                <button onClick={() => { setLangMenu(false); if (live.active) core.live.stop(); else { void core.translator.giveConsent(true); core.live.setMyLanguage(prefs.language); core.live.start(); } }}>
                  {live.active ? t("Turn translation off") : t("Turn translation on")}
                </button>
              </div>
            )}
          </div>
          {core.groupCallsEnabled && s.status === "connected" && (
            <button className="round small" onClick={() => setAdding(true)} aria-label="Add person" title="Add person"><Icon name="plus" /></button>
          )}
          <button className="round end" onClick={() => void core.calls.hangUp()} aria-label={t("End")}><Icon name="hangup" size={30} /></button>
        </div>
      )}
      {adding && s.otherUserId && <PickPeople max={1} title="Add person" exclude={[s.otherUserId]} onClose={() => setAdding(false)}
        onPick={async (ids) => { setAdding(false); try { await core.addPersonToCall(ids[0]); } catch (e) { toast(errText(e), "error"); } }} />}
      {live.active && live.peerLanguage && <div className="hearing">{t("Hearing: %@", live.peerLanguage.native)}</div>}
    </div>
  );
}

/** A soft two-tone ring made with Web Audio (no audio file needed). */
function useRing(on: boolean, incoming: boolean) {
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
function useIncomingNotification(callerName: string | null, video: boolean) {
  const core = useCore();
  useEffect(() => {
    if (!callerName || document.visibilityState === "visible" || !("Notification" in window) || Notification.permission !== "granted") return;
    if (!core.settings.state.get().notifications.calls) return;
    const n = new Notification(callerName, { body: video ? t("Video Call") : t("Incoming Call"), icon: "/icons/icon-192.png", tag: "lettalk-call", requireInteraction: true });
    n.onclick = () => { window.focus(); n.close(); };
    return () => n.close();
  }, [callerName, video]);
}
