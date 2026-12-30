import { useEffect, useMemo, useRef, useState } from "react";
import type { Contact, GroupMember, GroupPeerView } from "../core";
import { GROUP_MAX, LANGUAGES } from "../core";
import { useCore, useProfile, useStore } from "./hooks";
import { Icon } from "./icons";
import { Avatar, Modal, Spinner, errText, toast } from "./components";
import { useIncomingNotification, useRing } from "./callAlerts";
import { t } from "../i18n";

/** Full-screen group call: 2×2 grid, speaker highlight, per-speaker subtitles (spec §8). */
export function GroupCallOverlay() {
  const core = useCore();
  const g = useStore(core.group.state);
  const live = useStore(core.groupLive.state);
  const prefs = useStore(core.prefs);
  const me = core.auth.profile;
  const [adding, setAdding] = useState(false);
  const [menu, setMenu] = useState(false);
  const waiting = (g.status === "active" || g.status === "joining") && !Object.keys(g.peers).length;
  useRing(waiting, false);
  if (g.status === "idle") return null;

  if (g.status === "incoming") return <IncomingGroup />;

  const peers = Object.values(g.peers);
  const pending = g.members.filter((m) => m.userId !== me?.id && (m.state === "invited" || m.state === "ringing") && !g.peers[m.userId]);
  const count = 1 + peers.length + pending.length;
  const cls = count <= 1 ? "g1" : count === 2 ? "g2" : count === 3 ? "g4 g3" : "g4";
  const canAdd = g.members.filter((m) => ["joined", "invited", "ringing"].includes(m.state)).length < GROUP_MAX;

  return (
    <div className="call group-call" role="dialog" aria-label={t("Call")}>
      <div className="call-bg" />
      <header className="group-head">
        <strong>{t("Group call")} · {Math.max(1 + peers.length, g.members.filter((m) => m.state === "joined").length)}/{GROUP_MAX}</strong>
        {g.status === "joining" && <span><Spinner size={12} /> {t("Connecting...")}</span>}
        {g.status === "ended" && !g.error && <span>{t("Call ended")}</span>}
        {g.autoAudioOnly && <span className="pill dark">{t("Video paused to keep audio clear")}</span>}
        {g.cameraUnavailable && <span className="pill dark">{t("Your camera isn't available, so this is a voice call.")}</span>}
        {live.active && live.error && <span className="pill dark">{t(live.error)}</span>}
        {g.error && <span className="call-error" role="alert">{t(g.error)}</span>}
      </header>
      <div className={"grid-tiles " + cls}>
        <LocalTile stream={g.localStream} cameraOn={g.cameraOn && !g.audioOnly} muted={g.muted} name={me?.name ?? ""} photo={me?.photoUrl} speech={live.mySpeech} />
        {peers.map((p) => (
          <PeerTile key={p.userId} peer={p} active={g.activeSpeaker === p.userId} speaking={live.speaking === p.userId} line={live.lines[p.userId]?.text} lang={live.peerLanguages[p.userId]} />
        ))}
        {pending.map((m) => <PendingTile key={m.userId} userId={m.userId} />)}
      </div>
      {g.status !== "ended" && (
        <div className="call-controls">
          <button className={"round small" + (g.muted ? " on" : "")} onClick={() => core.setGroupMuted(!g.muted)} aria-label={g.muted ? t("Unmute") : t("Mute")}><Icon name={g.muted ? "micOff" : "mic"} /></button>
          <button className={"round small" + (g.cameraOn ? " on" : "")} onClick={() => void core.group.setCamera(!g.cameraOn).catch((e) => toast(errText(e), "error"))} aria-label={g.cameraOn ? t("Turn camera off") : t("Switch to video")}><Icon name={g.cameraOn ? "video" : "videoOff"} /></button>
          <div className="menu-wrap up">
            <button className={"round small" + (live.active ? " on" : "")} onClick={() => setMenu((v) => !v)} aria-label={t("Live Translation")}><Icon name="captions" /></button>
            {menu && (
              <div className="menu call-menu" onMouseLeave={() => setMenu(false)}>
                <div className="menu-label">{t("I speak")}</div>
                <select value={prefs.language} onChange={(e) => void core.setPrefs({ language: e.target.value })}>
                  {LANGUAGES.map((l) => <option key={l.code} value={l.code}>{l.native}</option>)}
                </select>
                <label className="menu-check"><input type="checkbox" checked={live.speakAloud} onChange={(e) => void core.setPrefs({ speakTranslations: e.target.checked })} /> {t("Speak translations aloud")}</label>
                <label className="menu-check"><input type="checkbox" checked={g.audioOnly} onChange={(e) => void core.group.setAudioOnly(e.target.checked)} /> {t("Audio only")}</label>
                <button onClick={() => { setMenu(false); if (live.active) core.groupLive.stop(); else { void core.translator.giveConsent(true); core.groupLive.start(); } }}>
                  {live.active ? t("Turn translation off") : t("Turn translation on")}
                </button>
              </div>
            )}
          </div>
          <button className="round small" disabled={!canAdd} onClick={() => setAdding(true)} aria-label={t("Add person")} title={t("Add person")}><Icon name="plus" /></button>
          <button className="round end" onClick={() => void core.group.leave()} aria-label={t("End")}><Icon name="hangup" size={30} /></button>
        </div>
      )}
      {adding && <PickPeople max={1} title={t("Add person")} exclude={g.members.filter((m) => ["joined", "invited", "ringing"].includes(m.state)).map((m) => m.userId)}
        onClose={() => setAdding(false)} onPick={async (ids) => { setAdding(false); try { await core.group.invite(ids[0]); } catch (e) { toast(errText(e), "error"); } }} />}
    </div>
  );
}

function LocalTile({ stream, cameraOn, muted, name, photo, speech }: { stream: MediaStream | null; cameraOn: boolean; muted: boolean; name: string; photo?: string | null; speech: string }) {
  const ref = useRef<HTMLVideoElement>(null);
  useEffect(() => { if (ref.current) ref.current.srcObject = stream; }, [stream, cameraOn]);
  return (
    <div className="tile me">
      {cameraOn && stream ? <video ref={ref} autoPlay playsInline muted className="mirror" /> : <div className="tile-avatar"><Avatar name={name} photo={photo} size={88} /></div>}
      <div className="tile-label">{t("You")}{muted && <Icon name="micOff" size={14} />}</div>
      {speech && <div className="tile-sub mine">{speech}</div>}
    </div>
  );
}

function PeerTile({ peer, active, speaking, line, lang }: { peer: GroupPeerView; active: boolean; speaking: boolean; line?: string; lang?: string }) {
  const p = useProfile(peer.userId);
  const ref = useRef<HTMLVideoElement>(null);
  const name = p?.name ?? t("Let Talk User");
  useEffect(() => { if (ref.current) ref.current.srcObject = peer.stream; }, [peer.stream, peer.videoOn]);
  const hasVideo = peer.videoOn && (peer.stream?.getVideoTracks().length ?? 0) > 0;
  return (
    <div className={"tile" + (active ? " active" : "") + (speaking ? " voiced" : "")} data-testid="peer-tile">
      {hasVideo ? <video ref={ref} autoPlay playsInline muted /> : <div className="tile-avatar"><Avatar name={name} photo={p?.photoUrl} size={88} /></div>}
      <div className="tile-label">
        {name}{lang && <span className="tile-lang">{lang.toUpperCase()}</span>}
        {peer.muted && <span data-testid="peer-muted" style={{ display: "inline-flex" }}><Icon name="micOff" size={14} /></span>}
        {peer.status !== "connected" && <span className="tile-status">{peer.status === "failed" ? t("Couldn't connect") : t("Connecting...")}</span>}
      </div>
      {line && <div className="tile-sub"><b>{name.split(" ")[0]}:</b> {line}</div>}
    </div>
  );
}

function PendingTile({ userId }: { userId: string }) {
  const p = useProfile(userId);
  return (
    <div className="tile pending">
      <div className="tile-avatar"><Avatar name={p?.name ?? "…"} photo={p?.photoUrl} size={72} /></div>
      <div className="tile-label">{p?.name ?? ""} <span className="tile-status">{t("Calling...")}</span></div>
    </div>
  );
}

function IncomingGroup() {
  const core = useCore();
  const g = useStore(core.group.state);
  const host = useProfile(g.hostId);
  useRing(true, true);
  useIncomingNotification(host?.name ?? null, g.kind === "video");
  const others = g.members.filter((m) => m.userId !== core.auth.userId && m.userId !== g.hostId);
  return (
    <div className="call" role="dialog" aria-label={t("Incoming Call")}>
      <div className="call-bg" />
      <div className="call-top">
        <div className="avatar-stack">
          <Avatar name={host?.name ?? "?"} photo={host?.photoUrl} size={110} />
        </div>
        <h2>{host?.name ?? t("Let Talk User")}</h2>
        <p className="call-status">{t("Group call")} · {g.kind === "video" ? t("Video Call") : t("Voice Call")}</p>
        <p className="call-status">{others.length ? <OtherNames members={others} /> : null}</p>
      </div>
      <div className="call-controls incoming">
        <button className="round decline" onClick={() => void core.group.decline()} aria-label={t("Decline")}><Icon name="hangup" size={30} /><span>{t("Decline")}</span></button>
        {g.kind === "video" && <button className="round accept" onClick={() => void core.group.accept(true)} aria-label={t("Video")}><Icon name="video" size={28} /><span>{t("Video")}</span></button>}
        <button className="round accept" onClick={() => void core.group.accept(false)} aria-label={t("Answer")}><Icon name="phone" size={28} /><span>{t("Answer")}</span></button>
      </div>
    </div>
  );
}

/** Up to two others besides the caller and me. */
function OtherNames({ members }: { members: GroupMember[] }) {
  const a = useProfile(members[0]?.userId ?? null), b = useProfile(members[1]?.userId ?? null);
  const names = [a?.name, b?.name].filter(Boolean).join(", ");
  return names ? <>{t("With {0}", names)}</> : null;
}

/** Pick 1–3 contacts who are on Let Talk. Marks people whose app can't do group calls yet. */
export function PickPeople({ max, title, exclude = [], onPick, onClose, withKind }: {
  max: number; title: string; exclude?: string[]; onPick: (ids: string[], video: boolean) => void; onClose: () => void; withKind?: boolean;
}) {
  const core = useCore();
  const [contacts, setContacts] = useState<Contact[] | null>(null);
  const [supported, setSupported] = useState<string[] | null>(null);
  const [picked, setPicked] = useState<string[]>([]);
  useEffect(() => {
    core.data.listContacts().then((list) => {
      const on = list.filter((c) => c.userId && !exclude.includes(c.userId));
      setContacts(on);
      core.groupSupported(on.map((c) => c.userId!)).then(setSupported).catch(() => setSupported([]));
    }).catch(() => setContacts([]));
  }, [core]); // eslint-disable-line react-hooks/exhaustive-deps
  const list = useMemo(() => contacts ?? [], [contacts]);
  const toggle = (id: string) => setPicked((p) => (p.includes(id) ? p.filter((x) => x !== id) : p.length < max ? [...p, id] : p));
  return (
    <Modal title={title} onClose={onClose}>
      <p className="muted small">{t("Up to {0} people in a call.", GROUP_MAX)} {max === 1 ? t("Pick one person.") : t("Pick up to {0} people.", max)}</p>
      <div className="list compact pick-list">
        {contacts === null ? <Spinner /> : list.length === 0 ? <p className="muted">{t("Add contacts in the Contacts tab first.")}</p> : list.map((c) => {
          const ok = supported === null || supported.includes(c.userId!);
          const on = picked.includes(c.userId!);
          return (
            <button key={c.id} className={"row" + (on ? " on" : "")} disabled={!ok} onClick={() => toggle(c.userId!)} aria-pressed={on}>
              <Avatar name={c.name} size={36} />
              <span className="row-main"><strong>{c.name}</strong><span className="row-sub">{ok ? c.phone : t("Needs the latest Let Talk for group calls")}</span></span>
              <span className={"check" + (on ? " on" : "")}>{on && <Icon name="check" size={14} />}</span>
            </button>
          );
        })}
      </div>
      <div className="btn-row pick-actions">
        {withKind && <button className="btn ghost" disabled={!picked.length} onClick={() => onPick(picked, false)}><Icon name="phone" size={16} /> {t("Voice Call")}</button>}
        <button className="btn primary" disabled={!picked.length} onClick={() => onPick(picked, true)}>
          {withKind ? <><Icon name="video" size={16} /> {t("Video Call")}</> : t("Add")}
        </button>
      </div>
    </Modal>
  );
}
