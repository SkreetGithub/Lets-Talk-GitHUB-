import { useEffect, useMemo, useState } from "react";
import type { CallRecord, Chat, Contact, Profile } from "../core";
import { useCore, useMedia, useProfile, useStore } from "./hooks";
import { BrandMark, Icon } from "./icons";
import { Avatar, ConsentGate, Empty, Modal, Num, Spinner, errText, formatTime, toast } from "./components";
import { ChatView } from "./ChatView";
import { ContactsPane, ContactDetail } from "./ContactsView";
import { SettingsPane } from "./SettingsView";
import { ProBanner } from "./PlansView";
import { TranslatorView } from "./TranslatorView";
import { useMessageAlerts } from "./useMessageAlerts";
import { previewText } from "./ChatView";
import { askToInstall, installPrompt, installed } from "../pwa";
import { t } from "../i18n";

export type Section = "chats" | "calls" | "contacts" | "translator" | "settings";

export function Shell({ me }: { me: Profile }) {
  const core = useCore();
  const narrow = useMedia("(max-width: 760px)");
  const [section, setSection] = useState<Section>("chats");
  const [chatId, setChatId] = useState<string | null>(null);
  const [contact, setContact] = useState<Contact | null>(null);
  const [settingsPage, setSettingsPage] = useState<string>("profile");
  const [chats, setChats] = useState<Chat[] | null>(null);
  const [newChat, setNewChat] = useState(false);

  const [listError, setListError] = useState(false);

  useEffect(() => core.data.watchChats((c) => { setChats(c); setListError(false); }, 3000, () => setListError(true)), [core]);
  useEffect(() => {
    const vis = () => core.setVisible(document.visibilityState === "visible");
    const closing = () => core.closing();
    document.addEventListener("visibilitychange", vis);
    // beforeunload comes first, while the page can still send; pagehide covers the closings that skip it. Saying it twice is harmless.
    window.addEventListener("beforeunload", closing);
    window.addEventListener("pagehide", closing);
    return () => { document.removeEventListener("visibilitychange", vis); window.removeEventListener("beforeunload", closing); window.removeEventListener("pagehide", closing); };
  }, [core]);
  useMessageAlerts(chats, (id) => { setSection("chats"); setChatId(id); });

  const openChat = (c: Chat) => { setSection("chats"); setChatId(c.id); setChats((l) => (l && !l.some((x) => x.id === c.id) ? [c, ...l] : l)); };
  const startChatWith = async (userId: string) => {
    try { openChat(await core.data.openChatWith(userId)); } catch (e) { toast(errText(e), "error"); }
  };
  const call = async (userId: string, video: boolean) => {
    try { await core.calls.startCall(userId, video); } catch (e) { toast(errText(e), "error"); }
  };

  const selectedChat = chats?.find((c) => c.id === chatId) ?? null;
  const detailOpen = (section === "chats" && !!chatId) || (section === "contacts" && !!contact) || (section === "settings" && narrow && settingsPage !== "");
  const full = section === "translator"; // one wide page, no list
  const showList = !full && (!narrow || !detailOpen);
  const showDetail = full || !narrow || detailOpen;
  const unread = (chats ?? []).reduce((n, c) => n + c.unread, 0);

  const nav: { id: Section; icon: string; label: string }[] = [
    { id: "chats", icon: "chat", label: t("Chats") },
    { id: "calls", icon: "phone", label: t("Calls") },
    { id: "contacts", icon: "users", label: t("Contacts") },
    { id: "translator", icon: "translate", label: t("Translator") },
    { id: "settings", icon: "settings", label: t("Settings") },
  ];
  const go = (s: Section) => { setSection(s); if (s === "settings" && narrow) setSettingsPage(""); };

  return (
    <div className={"shell" + (narrow ? " narrow" : "")}>
      {!narrow && (
        <nav className="rail" aria-label="Main">
          <div className="rail-brand"><BrandMark size={40} /></div>
          {nav.map((n) => (
            <button key={n.id} data-tour={n.id} data-nav={n.id} className={"rail-btn" + (section === n.id ? " on" : "")} onClick={() => go(n.id)} aria-label={n.label} title={n.label}>
              <Icon name={n.icon} size={22} /><span>{n.label}</span>{n.id === "chats" && unread > 0 && <b className="nav-badge">{unread > 99 ? "99+" : unread}</b>}
            </button>
          ))}
          <div className="rail-spacer" />
          <button className="rail-me" onClick={() => { setSection("settings"); setSettingsPage("profile"); }} title={me.name}>
            <Avatar name={me.name} photo={me.photoUrl} size={38} />
          </button>
        </nav>
      )}

      {showList && (
        <aside className="list-pane">
          {section === "chats" && <ChatsList chats={chats} failed={listError} selected={chatId} onSelect={setChatId} onNew={() => setNewChat(true)} />}
          {section === "calls" && <CallsList onCall={call} />}
          {section === "contacts" && <ContactsPane selected={contact?.id ?? null} onSelect={setContact} />}
          {section === "settings" && <SettingsPane.Menu page={settingsPage} onPage={setSettingsPage} />}
        </aside>
      )}

      {showDetail && (
        <main className="detail-pane">
          {section === "translator" && <TranslatorView />}
          {section === "chats" && (selectedChat
            ? <ChatView key={selectedChat.id} chat={selectedChat} onBack={narrow ? () => setChatId(null) : undefined} onCall={call} onClosed={() => setChatId(null)} />
            : <Welcome me={me} onNew={() => setNewChat(true)} />)}
          {section === "calls" && <Welcome me={me} onNew={() => setNewChat(true)} />}
          {section === "contacts" && (contact
            ? <ContactDetail contact={contact} onBack={narrow ? () => setContact(null) : undefined} onMessage={(id) => void startChatWith(id)} onCall={call} onRemoved={() => setContact(null)} />
            : <Welcome me={me} onNew={() => setNewChat(true)} />)}
          {section === "settings" && <SettingsPane.Page page={settingsPage || "profile"} onBack={narrow ? () => setSettingsPage("") : undefined} />}
        </main>
      )}

      {narrow && !detailOpen && (
        <nav className="tabbar" aria-label="Main">
          {nav.map((n) => (
            <button key={n.id} data-tour={n.id} className={section === n.id ? "on" : ""} onClick={() => go(n.id)}>
              <Icon name={n.icon} size={22} /><span>{n.label}</span>{n.id === "chats" && unread > 0 && <b className="nav-badge">{unread > 99 ? "99+" : unread}</b>}
            </button>
          ))}
        </nav>
      )}

      {newChat && <NewChatModal onClose={() => setNewChat(false)} onOpen={(c) => { setNewChat(false); openChat(c); }} />}
    </div>
  );
}

function Welcome({ me, onNew }: { me: Profile; onNew: () => void }) {
  const canInstall = useStore(installPrompt) !== null, isInstalled = useStore(installed);
  return (
    <div className="welcome">
      <div className="welcome-glow" />
      <BrandMark size={96} />
      <h2>{t("Your Voice, Their Language")}</h2>
      <p>{t("Start a conversation with someone.")}</p>
      <div className="welcome-number" data-tour="invite"><span>{t("My Let Talk Number")}</span><strong><Num>{me.phone}</Num></strong></div>
      <button className="btn primary" onClick={onNew}><Icon name="plus" /> {t("New Message")}</button>
      {canInstall && !isInstalled && <button className="link" data-testid="install-welcome" onClick={() => void askToInstall()}>{t("Install Let Talk on this computer")}</button>}
      <ProBanner />
    </div>
  );
}

// MARK: chats list

function ChatsList({ chats, failed, selected, onSelect, onNew }: { chats: Chat[] | null; failed: boolean; selected: string | null; onSelect: (id: string) => void; onNew: () => void }) {
  const [q, setQ] = useState("");
  return (
    <div className="pane">
      <header className="pane-head">
        <h1>{t("Chats")}</h1>
        <button className="icon-btn accent" onClick={onNew} aria-label={t("New Message")} title={t("New Message")}><Icon name="plus" /></button>
      </header>
      <div className="search"><Icon name="search" size={16} /><input value={q} onChange={(e) => setQ(e.target.value)} placeholder={t("Search conversations")} /></div>
      <ConsentGate />
      <div className="list" role="list">
        {chats === null ? (failed ? <Empty icon="chat" title={t("Connection Error")} text={t("Please check your connection and try again.")} /> : <div className="center pad"><Spinner /></div>)
          : chats.length === 0 ? <Empty icon="chat" title={t("No Conversations")} text={t("Start a conversation with someone.")} action={<button className="btn primary sm" onClick={onNew}>{t("Start New Chat")}</button>} />
          : chats.map((c) => <ChatRow key={c.id} chat={c} filter={q} on={c.id === selected} onClick={() => onSelect(c.id)} />)}
      </div>
    </div>
  );
}

function ChatRow({ chat, filter, on, onClick }: { chat: Chat; filter: string; on: boolean; onClick: () => void }) {
  const core = useCore();
  const other = core.data.otherParticipant(chat);
  const p = useProfile(other);
  const prefs = useStore(core.prefs);
  useStore(core.translator.entries);
  const lm0 = chat.lastMessage;
  const incomingText = lm0 && lm0.type === "text" && lm0.senderId === other ? lm0.content : null;
  useEffect(() => {
    if (incomingText && prefs.autoTranslate) void core.translator.translatePreview(incomingText, prefs.language);
  }, [core, incomingText, prefs.autoTranslate, prefs.language]);
  const name = p?.name ?? t("Let Talk User");
  if (filter && !name.toLowerCase().includes(filter.toLowerCase())) return null;
  const lm = chat.lastMessage;
  const unread = chat.unread > 0;
  const preview = !lm ? t("No messages yet") : lm.type !== "text" ? previewText(lm.type, lm.content) : (incomingText && prefs.autoTranslate && core.translator.previewFor(incomingText, prefs.language)) || lm.content;
  return (
    <button role="listitem" className={"row" + (on ? " on" : "") + (unread ? " unread" : "")} onClick={onClick}>
      <Avatar name={name} photo={p?.photoUrl} online={p?.isOnline} />
      <span className="row-main">
        <span className="row-top"><strong>{name}</strong>{lm && <time>{formatTime(lm.timestamp)}</time>}</span>
        <span className="row-sub"><span className="cut">{chat.isPinned && "📌 "}{preview}</span></span>
      </span>
      {unread && <b className="unread-badge">{chat.unread > 99 ? "99+" : chat.unread}</b>}
    </button>
  );
}

// MARK: calls list

function CallsList({ onCall }: { onCall: (userId: string, video: boolean) => void }) {
  const core = useCore();
  const callState = useStore(core.calls.state);
  const [calls, setCalls] = useState<CallRecord[] | null>(null);
  useEffect(() => { core.data.listCalls().then(setCalls).catch(() => setCalls([])); }, [core, callState.status === "idle"]); // refresh after each call
  return (
    <div className="pane">
      <header className="pane-head"><h1>{t("Calls")}</h1></header>
      <div className="list" role="list">
        {calls === null ? <div className="center pad"><Spinner /></div>
          : calls.length === 0 ? <Empty icon="phone" title={t("No Call History")} text={t("Your calls will appear here.")} />
          : calls.map((c) => <CallRow key={c.id} call={c} onCall={onCall} onHide={() => { core.data.hideCall(c.id).then(() => setCalls((l) => l?.filter((x) => x.id !== c.id) ?? null), (e) => toast(errText(e), "error")); }} />)}
      </div>
    </div>
  );
}

function CallRow({ call, onCall, onHide }: { call: CallRecord; onCall: (id: string, video: boolean) => void; onHide: () => void }) {
  const p = useProfile(call.otherUserId);
  const name = p?.name ?? t("Let Talk User");
  const dur = call.durationSeconds ? `${Math.floor(call.durationSeconds / 60)}:${String(call.durationSeconds % 60).padStart(2, "0")}` : "";
  return (
    <div role="listitem" className={"row static" + (call.missed ? " missed" : "")}>
      <Avatar name={name} photo={p?.photoUrl} />
      <span className="row-main">
        <span className="row-top"><strong>{name}</strong><time>{formatTime(call.timestamp)}</time></span>
        <span className="row-sub"><Icon name={call.outgoing ? "arrowOut" : "arrowIn"} size={14} /> {call.missed ? t("Missed") : call.isVideo ? t("Video Call") : t("Voice Call")} {dur && `· ${dur}`}</span>
      </span>
      <span className="row-actions">
        <button className="icon-btn" onClick={() => onCall(call.otherUserId, false)} aria-label={t("Voice Call")}><Icon name="phone" size={18} /></button>
        <button className="icon-btn" onClick={() => onCall(call.otherUserId, true)} aria-label={t("Video Call")}><Icon name="video" size={18} /></button>
        <button className="icon-btn subtle" onClick={onHide} aria-label={t("Delete")}><Icon name="trash" size={16} /></button>
      </span>
    </div>
  );
}

// MARK: new message

function NewChatModal({ onClose, onOpen }: { onClose: () => void; onOpen: (c: Chat) => void }) {
  const core = useCore();
  const [q, setQ] = useState("");
  const [contacts, setContacts] = useState<Contact[]>([]);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState("");
  useEffect(() => { core.data.listContacts().then(setContacts).catch(() => {}); }, [core]);
  const filtered = useMemo(() => contacts.filter((c) => c.userId && (c.name + c.phone + c.email).toLowerCase().includes(q.toLowerCase())), [contacts, q]);
  const looksLikeTarget = q.includes("@") || q.replace(/\D/g, "").length >= 10;

  async function go(target: () => Promise<Chat>) {
    setBusy(true); setError("");
    try { onOpen(await target()); } catch (e) { setError(errText(e)); }
    setBusy(false);
  }

  return (
    <Modal title={t("New Message")} onClose={onClose}>
      <div className="search big"><Icon name="search" size={16} />
        <input autoFocus value={q} onChange={(e) => setQ(e.target.value)} placeholder={t("Name, Let Talk number or email")}
          onKeyDown={(e) => { if (e.key === "Enter" && looksLikeTarget) void go(() => core.data.openChatWithNumberOrEmail(q)); }} />
      </div>
      {looksLikeTarget && (
        <button className="row" disabled={busy} onClick={() => void go(() => core.data.openChatWithNumberOrEmail(q))}>
          <span className="avatar plain"><Icon name="chat" /></span>
          <span className="row-main"><strong>{t("Message %@", q)}</strong><span className="row-sub">{t("Start a chat with this Let Talk user")}</span></span>
          {busy && <Spinner />}
        </button>
      )}
      {error && <p className="form-error">{error}</p>}
      <div className="list compact">
        {filtered.map((c) => (
          <button key={c.id} className="row" onClick={() => void go(() => core.data.openChatWith(c.userId!))}>
            <Avatar name={c.name} size={36} />
            <span className="row-main"><strong>{c.name}</strong><span className="row-sub"><Num>{c.phone}</Num></span></span>
          </button>
        ))}
        {!filtered.length && !looksLikeTarget && <p className="muted pad">{t("Add contacts to start messaging.")}</p>}
      </div>
    </Modal>
  );
}
