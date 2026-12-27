import { useEffect, useLayoutEffect, useRef, useState, type FormEvent } from "react";
import type { Chat, Contact, Message } from "../core";
import { languageByCode } from "../core";
import { useCore, useMediaUrl, useProfile, useStore } from "./hooks";
import { Icon } from "./icons";
import { Avatar, Modal, Num, Spinner, errText, toast, clockTime, appLocale } from "./components";
import { t } from "../i18n";

/** One line for the chat list and notifications. */
export function previewText(type: Message["type"], content: string): string {
  switch (type) {
    case "image": return "📷 " + t("Photo");
    case "video": return "🎬 " + t("Video");
    case "file": return "📄 " + t("Document");
    case "audio": return "🎤 " + t("Voice Message");
    case "location": return "📍 " + t("My Location");
    case "contact": return "👤 " + (sharedContact(content)?.name || t("Contact"));
    default: return content;
  }
}

interface SharedContact { name: string; phone: string; email: string; userId?: string }
/** The iPhone app shares a contact as JSON (Contact.swift). */
export function sharedContact(content: string): SharedContact | null {
  try {
    const c = JSON.parse(content);
    return c && typeof c.name === "string" ? { name: c.name, phone: String(c.phone ?? ""), email: String(c.email ?? ""), userId: typeof c.userId === "string" ? c.userId : undefined } : null;
  } catch { return null; }
}

export function ChatView({ chat, onBack, onCall, onClosed }: {
  chat: Chat; onBack?: () => void; onCall: (userId: string, video: boolean) => void; onClosed: () => void;
}) {
  const core = useCore();
  const me = core.auth.userId!;
  const prefs = useStore(core.prefs);
  const entries = useStore(core.translator.entries);
  const consent = useStore(core.translator.consent);
  const otherId = core.data.otherParticipant(chat);
  const other = useProfile(otherId);
  const [messages, setMessages] = useState<Message[] | null>(null);
  const [pending, setPending] = useState<Message[]>([]);
  const [text, setText] = useState("");
  const [original, setOriginal] = useState<Set<string>>(new Set());
  const [menu, setMenu] = useState(false);
  const [report, setReport] = useState(false);
  const [blocked, setBlocked] = useState(core.data.blockedIds.has(otherId));
  const scroller = useRef<HTMLDivElement>(null);
  const readSent = useRef(new Set<string>());
  const fileInput = useRef<HTMLInputElement>(null);

  useEffect(() => core.data.watchMessages(chat.id, (list) => {
    setMessages(list);
    setPending((p) => p.filter((m) => !list.some((x) => x.id === m.id)));
  }), [core, chat.id]);

  // Translate incoming messages into my language, and send read receipts.
  useEffect(() => {
    if (!messages) return;
    if (prefs.autoTranslate) void core.translator.translateIncoming(messages, me, prefs.language);
    const unread = messages.filter((m) => m.receiverId === me && !m.readAt && !readSent.current.has(m.id)).map((m) => m.id);
    if (unread.length && document.visibilityState === "visible") {
      unread.forEach((id) => readSent.current.add(id));
      core.data.markRead(unread).catch(() => unread.forEach((id) => readSent.current.delete(id)));
    }
  }, [core, messages, me, prefs.autoTranslate, prefs.language, consent]);

  const all = [...(messages ?? []), ...pending];
  useLayoutEffect(() => { scroller.current?.scrollTo({ top: scroller.current.scrollHeight }); }, [all.length, all.filter((m) => m.status === "failed").length]);

  function send(e?: FormEvent) {
    e?.preventDefault();
    const content = text.trim();
    if (!content) return;
    setText("");
    void post("text", content);
  }

  async function post(type: "text" | "location" | "contact", content: string) {
    const temp: Message = {
      id: crypto.randomUUID().toUpperCase(), chatId: chat.id, senderId: me, receiverId: otherId, content, timestamp: new Date().toISOString(),
      type, status: "sending", attachments: [], metadata: type === "text" ? { lang: prefs.language } : {}, readAt: null,
    };
    setPending((p) => [...p, temp]);
    await deliver(temp);
  }

  /** Sends, or sends again after a failure. The same id is used, so a message can never arrive twice. */
  async function deliver(temp: Message) {
    setPending((p) => p.map((m) => (m.id === temp.id ? { ...m, status: "sending" } : m)));
    try {
      await core.data.sendMessage({ id: temp.id, chatId: chat.id, receiverId: otherId, content: temp.content, type: temp.type, lang: temp.metadata.lang });
    } catch (err) {
      setPending((p) => p.map((m) => (m.id === temp.id ? { ...m, status: "failed" } : m)));
      toast(errText(err), "error");
    }
  }

  // Voice messages: record with MediaRecorder. AAC/MP4 when the browser can (Safari, recent
  // Chrome/Edge) so iPhones play it; otherwise WebM/Opus, which older iPhones may not play.
  const [attach, setAttach] = useState(false);
  const [pickContact, setPickContact] = useState(false);
  function shareLocation() {
    setAttach(false);
    if (!navigator.geolocation) { toast(t("Couldn't find your location. Move somewhere with a clearer view of the sky and try again."), "error"); return; }
    navigator.geolocation.getCurrentPosition(
      (p) => void post("location", `${p.coords.latitude},${p.coords.longitude}`),
      (e) => toast(e.code === 1 ? t("Allow location access in your browser to share where you are.") : t("Your location couldn't be found. Try again."), "error"),
      { enableHighAccuracy: true, timeout: 15_000 });
  }

  const [rec, setRec] = useState<{ r: MediaRecorder; started: number } | null>(null);
  async function toggleRecording() {
    if (rec) { rec.r.stop(); setRec(null); return; }
    try {
      const stream = await navigator.mediaDevices.getUserMedia({ audio: true });
      const mime = ["audio/mp4", "audio/aac", "audio/webm;codecs=opus", "audio/webm"].find((m) => MediaRecorder.isTypeSupported(m));
      const r = new MediaRecorder(stream, mime ? { mimeType: mime } : undefined);
      const chunks: Blob[] = [];
      const started = Date.now();
      r.ondataavailable = (e) => { if (e.data.size) chunks.push(e.data); };
      r.onstop = async () => {
        stream.getTracks().forEach((tr) => tr.stop());
        if (Date.now() - started < 500) return; // a tap-tap isn't a message
        try {
          const att = await core.data.uploadVoice(chat.id, new Blob(chunks, { type: r.mimeType }));
          await core.data.sendMessage({ chatId: chat.id, receiverId: otherId, content: "Sent a voice message", type: "audio", attachments: [att], id: att.id });
        } catch (err) { toast(errText(err), "error"); }
      };
      r.start();
      setRec({ r, started });
    } catch (err) { toast(errText(err), "error"); }
  }

  async function sendFile(file: File) {
    if (file.size > 25 * 1024 * 1024) { toast(t("Files up to 25 MB."), "error"); return; }
    try {
      const att = await core.data.uploadChatFile(chat.id, file, file.name);
      const isImage = att.type === "image";
      await core.data.sendMessage({ chatId: chat.id, receiverId: otherId, content: isImage ? "Sent an image" : "Sent a document", type: isImage ? "image" : "file", attachments: [att], id: att.id });
    } catch (err) { toast(errText(err), "error"); }
  }

  const name = other?.name ?? t("Let Talk User");
  const lastOutgoingRead = [...all].reverse().find((m) => m.senderId === me && m.readAt);

  return (
    <section className="chat" onDragOver={(e) => e.preventDefault()} onDrop={(e) => { e.preventDefault(); const f = e.dataTransfer.files[0]; if (f) void sendFile(f); }}>
      <header className="chat-head">
        {onBack && <button className="icon-btn" onClick={onBack} aria-label={t("Back")}><Icon name="back" className="flip-rtl" /></button>}
        <Avatar name={name} photo={other?.photoUrl} size={40} online={other?.isOnline} />
        <div className="chat-title">
          <strong>{name}</strong>
          <span>{other?.isOnline ? t("Online") : <Num>{other?.phone ?? ""}</Num>}</span>
        </div>
        <div className="chat-actions">
          <button className="icon-btn" onClick={() => onCall(otherId, false)} aria-label={t("Voice Call")} title={t("Voice Call")} disabled={blocked}><Icon name="phone" /></button>
          <button className="icon-btn" onClick={() => onCall(otherId, true)} aria-label={t("Video Call")} title={t("Video Call")} disabled={blocked}><Icon name="video" /></button>
          <div className="menu-wrap">
            <button className="icon-btn" onClick={() => setMenu((v) => !v)} aria-label={t("More")}><Icon name="more" /></button>
            {menu && (
              <div className="menu" onMouseLeave={() => setMenu(false)}>
                <button onClick={async () => { setMenu(false); try { await core.data.setPinned(chat.id, !chat.isPinned); } catch (err) { toast(errText(err), "error"); } }}>{chat.isPinned ? t("Unpin") : t("Pin")}</button>
                <button onClick={async () => {
                  setMenu(false);
                  try { if (blocked) await core.data.unblock(otherId); else await core.data.block(otherId); setBlocked(!blocked); } catch (err) { toast(errText(err), "error"); }
                }}>{blocked ? t("Unblock") : t("Block %@", name)}</button>
                <button onClick={() => { setMenu(false); setReport(true); }}>{t("Report")}</button>
                <button className="danger" onClick={async () => { setMenu(false); try { await core.data.hideChat(chat.id); onClosed(); } catch (err) { toast(errText(err), "error"); } }}>{t("Delete Chat")}</button>
              </div>
            )}
          </div>
        </div>
      </header>

      <div className="messages" ref={scroller}>
        {messages === null ? <div className="center pad"><Spinner /></div> : all.length === 0 ? (
          <div className="chat-empty"><Avatar name={name} photo={other?.photoUrl} size={72} /><strong>{name}</strong><span>{t("No messages yet")}</span></div>
        ) : all.map((m, i) => {
          const mine = m.senderId === me;
          const prev = all[i - 1];
          const newDay = !prev || new Date(prev.timestamp).toDateString() !== new Date(m.timestamp).toDateString();
          const tr = entries[m.id]?.language === prefs.language ? entries[m.id] : null;
          const showingOriginal = original.has(m.id);
          const translated = !mine && tr?.text && !showingOriginal ? tr.text : null;
          const srcName = languageByCode(tr?.source ?? m.metadata.lang)?.name;
          return (
            <div key={m.id}>
              {newDay && <div className="day">{new Date(m.timestamp).toLocaleDateString(appLocale(), { weekday: "long", month: "short", day: "numeric" })}</div>}
              <div className={"msg " + (mine ? "out" : "in") + (m.status === "failed" ? " failed" : "")}>
                <div className="bubble">
                  {m.type === "image" ? <ImageAttachment refUrl={m.attachments[0]?.url} />
                    : m.type === "file" || m.type === "audio" || m.type === "video" ? <FileAttachment att={m.attachments[0]} kind={m.type} />
                    : m.type === "location" ? <a href={`https://maps.google.com/?q=${encodeURIComponent(m.content)}`} target="_blank" rel="noreferrer">📍 {t("Location · Tap to Open")}</a>
                    : m.type === "contact" ? <ContactCard content={m.content} mine={mine} />
                    : <span className="text" dir="auto">{translated ?? m.content}</span>}
                  {!mine && tr?.text && (
                    <button className="tr-toggle" onClick={() => setOriginal((s) => { const n = new Set(s); if (n.has(m.id)) n.delete(m.id); else n.add(m.id); return n; })}>
                      {showingOriginal ? t("Show Translation") : srcName ? t("Translated from %@ · Show Original", srcName) : t("Translated · Show Original")}
                    </button>
                  )}
                  <span className="meta">
                    {clockTime(m.timestamp)}
                    {mine && (m.status === "sending" ? <Spinner size={10} /> : m.status === "failed" ? " !" : <Icon name={m.readAt ? "checks" : "check"} size={14} className={m.readAt ? "read" : ""} />)}
                  </span>
                </div>
                {m.type === "text" && <button className="msg-copy" onClick={() => void navigator.clipboard.writeText(translated ?? m.content).then(() => toast(t("Copied")), () => {})} aria-label={t("Copy")} title={t("Copy")}><Icon name="copy" size={14} /></button>}
              </div>
              {m.status === "failed" && <button className="link retry" onClick={() => void deliver(m)}>{t("Send Again")}</button>}
              {lastOutgoingRead?.id === m.id && <div className="receipt">{t("Read %@", clockTime(m.readAt!))}</div>}
            </div>
          );
        })}
      </div>

      {blocked ? (
        <div className="composer blocked">{t("Blocked Users")} · <button className="link" onClick={async () => { try { await core.data.unblock(otherId); setBlocked(false); } catch (err) { toast(errText(err), "error"); } }}>{t("Unblock")}</button></div>
      ) : (
        <form className="composer" onSubmit={send}>
          <input ref={fileInput} type="file" hidden onChange={(e) => { const f = e.target.files?.[0]; if (f) void sendFile(f); e.target.value = ""; }} />
          <div className="menu-wrap up">
            <button type="button" className="icon-btn" onClick={() => setAttach((v) => !v)} aria-label={t("Add")} aria-expanded={attach} title={t("Add")}><Icon name="clip" /></button>
            {attach && (
              <div className="menu start" onMouseLeave={() => setAttach(false)}>
                <button type="button" onClick={() => { setAttach(false); fileInput.current?.click(); }}>{t("Photo")} / {t("Document")}</button>
                <button type="button" onClick={shareLocation}>{t("My Location")}</button>
                <button type="button" onClick={() => { setAttach(false); setPickContact(true); }}>{t("Contact")}</button>
              </div>
            )}
          </div>
          {rec ? <span className="rec-dot" aria-live="polite">{t("Recording… tap ■ to send")}</span> : <textarea rows={1} value={text} onChange={(e) => setText(e.target.value)} placeholder={t("Type a message...")}
            onKeyDown={(e) => { if (e.key === "Enter" && !e.shiftKey) { e.preventDefault(); void send(); } }} />}
          <span className="composer-lang" title={t("My Language")}>{prefs.language.toUpperCase()}</span>
          {text.trim() && !rec
            ? <button className="send" aria-label={t("Send")}><Icon name="send" className="flip-rtl" /></button>
            : <button type="button" className={"send" + (rec ? " recording" : "")} onClick={() => void toggleRecording()} aria-label={t("Voice Message")} title={t("Voice Message")}>
                {rec ? <span className="stop-square" /> : <Icon name="mic" />}
              </button>}
        </form>
      )}

      {report && <ReportModal userId={otherId} name={name} onClose={() => setReport(false)} />}
      {pickContact && <ShareContactModal onClose={() => setPickContact(false)} onPick={(c) => {
        setPickContact(false);
        // Exactly the fields the iPhone's Contact decoder needs.
        void post("contact", JSON.stringify({ id: c.id, name: c.name, phone: c.phone, email: c.email, isOnline: false, ...(c.userId ? { userId: c.userId } : {}) }));
      }} />}
    </section>
  );
}

function ShareContactModal({ onClose, onPick }: { onClose: () => void; onPick: (c: Contact) => void }) {
  const core = useCore();
  const [list, setList] = useState<Contact[] | null>(null);
  useEffect(() => { core.data.listContacts().then(setList).catch((e) => { toast(errText(e), "error"); setList([]); }); }, [core]);
  return (
    <Modal title={t("Share Contact")} onClose={onClose}>
      {list === null ? <Spinner /> : list.length === 0 ? <p className="muted">{t("Add contacts in the Contacts tab first.")}</p> : (
        <div className="list compact">{list.map((c) => (
          <button key={c.id} className="row" onClick={() => onPick(c)}><Avatar name={c.name} size={36} /><span className="row-main"><strong>{c.name}</strong><span className="row-sub"><Num>{c.phone || c.email}</Num></span></span></button>
        ))}</div>
      )}
    </Modal>
  );
}

function ContactCard({ content, mine }: { content: string; mine: boolean }) {
  const core = useCore();
  const c = sharedContact(content);
  if (!c) return <span className="text">👤 {t("Contact")}</span>;
  return (
    <span className="contact-card">
      <Avatar name={c.name} size={36} />
      <span><strong>{c.name}</strong><small><Num>{c.phone || c.email}</Num></small></span>
      {!mine && c.userId && c.userId !== core.auth.userId && <button className="btn ghost sm" onClick={() => core.data.addContactByUserId(c.userId!).then(() => toast(t("Added")), (e) => toast(errText(e), "error"))}>{t("Add")}</button>}
    </span>
  );
}

function ImageAttachment({ refUrl }: { refUrl?: string }) {
  const url = useMediaUrl(refUrl);
  const [broken, setBroken] = useState(false);
  if (!refUrl || broken || url === "") return <span className="text">🖼 {t("Photo unavailable")}</span>;
  if (!url) return <div className="img-ph"><Spinner /></div>;
  return <a href={url} target="_blank" rel="noreferrer"><img className="att-img" src={url} alt={t("Photo")} onError={() => setBroken(true)} /></a>;
}

function FileAttachment({ att, kind }: { att?: Message["attachments"][number]; kind: string }) {
  const url = useMediaUrl(att?.url);
  if (!att || url === "") return <span className="text">{t("Document")} · {t("Failed")}</span>;
  if (kind === "video") return url ? <video className="att-img" controls src={url} /> : <Spinner />;
  if (kind === "audio") return url ? <audio controls src={url} /> : <Spinner />;
  return (
    <a className="att-file" href={url ?? undefined} target="_blank" rel="noreferrer" download={att?.name}>
      <Icon name="file" /> <span>{att?.name ?? t("Document")}</span>
    </a>
  );
}

export function ReportModal({ userId, name, onClose }: { userId: string; name: string; onClose: () => void }) {
  const core = useCore();
  // English values are stored for the review team; people see them in their language.
  const reasons = ["Spam", "Harassment or bullying", "Inappropriate content", "Impersonation", "Threats or violence", "Other"];
  const [reason, setReason] = useState(reasons[0]);
  const [details, setDetails] = useState("");
  const [busy, setBusy] = useState(false);
  return (
    <Modal title={t("Report")} onClose={onClose}>
      <p className="muted">{`${t("Report")} ${name}`}</p>
      <label className="field"><span>{t("Reason")}</span>
        <select value={reason} onChange={(e) => setReason(e.target.value)}>{reasons.map((r) => <option key={r} value={r}>{t(r)}</option>)}</select>
      </label>
      <label className="field"><span>{t("Details (optional)")}</span><textarea rows={3} value={details} onChange={(e) => setDetails(e.target.value)} /></label>
      <p className="muted small">{t("Our team reviews reports within 24 hours. You can also block this user.")}</p>
      <button className="btn primary block" disabled={busy} onClick={async () => {
        setBusy(true);
        try { await core.data.report(userId, reason, details); toast(t("Report sent")); onClose(); }
        catch { toast(t("Couldn't send report"), "error"); }
        setBusy(false);
      }}>{busy ? <Spinner /> : t("Submit Report")}</button>
    </Modal>
  );
}
