import { useEffect, useState } from "react";
import QRCode from "qrcode";
import type { Contact } from "../core";
import { useCore, useProfile } from "./hooks";
import { Icon } from "./icons";
import { Avatar, Empty, Modal, Num, Spinner, errText, toast } from "./components";
import { ReportModal } from "./ChatView";
import { PickPeople } from "./GroupCall";
import { QrScanner, readQr } from "./QrScanner";
import { t } from "../i18n";

const QR_PREFIX = "lettalk:add:"; // same payload as the iPhone app's LetTalkQR

export function ContactsPane({ selected, onSelect }: { selected: string | null; onSelect: (c: Contact) => void }) {
  const core = useCore();
  const [contacts, setContacts] = useState<Contact[] | null>(null);
  const [q, setQ] = useState("");
  const [adding, setAdding] = useState(false);
  const [qr, setQr] = useState(false);
  const [group, setGroup] = useState(false);
  const reload = () => core.data.listContacts().then(setContacts).catch(() => setContacts([]));
  useEffect(() => { void reload(); }, [core]); // eslint-disable-line react-hooks/exhaustive-deps
  useEffect(() => { if (selected === null) void reload(); }, [selected]); // eslint-disable-line react-hooks/exhaustive-deps -- a contact was just deleted
  const list = (contacts ?? []).filter((c) => (c.name + c.phone + c.email).toLowerCase().includes(q.toLowerCase()));
  return (
    <div className="pane">
      <header className="pane-head">
        <h1>{t("Contacts")}</h1>
        <div className="head-actions">
          {core.groupCallsEnabled && <button className="icon-btn" onClick={() => setGroup(true)} aria-label={t("New group call")} title={t("New group call")} data-tour="group"><Icon name="users" /></button>}
          <button className="icon-btn" onClick={() => setQr(true)} aria-label={t("My QR Code")} title={t("My QR Code")}><Icon name="qr" /></button>
          <button className="icon-btn accent" onClick={() => setAdding(true)} aria-label={t("Add Contact")} title={t("Add Contact")}><Icon name="plus" /></button>
        </div>
      </header>
      <div className="search"><Icon name="search" size={16} /><input value={q} onChange={(e) => setQ(e.target.value)} placeholder={t("Search contacts")} /></div>
      <div className="list" role="list">
        {contacts === null ? <div className="center pad"><Spinner /></div>
          : list.length === 0 ? <Empty icon="users" title={q ? t("No contacts match \"%@\"", q) : t("No contacts yet")} action={!q && <button className="btn primary sm" onClick={() => setAdding(true)}>{t("Add Contact")}</button>} />
          : list.map((c) => (
            <button key={c.id} role="listitem" className={"row" + (c.id === selected ? " on" : "")} onClick={() => onSelect(c)}>
              <ContactAvatar c={c} />
              <span className="row-main"><strong>{c.name}</strong><span className="row-sub"><Num>{c.phone || c.email}</Num></span></span>
              {!c.userId && <span className="pill">{t("Invite")}</span>}
            </button>
          ))}
      </div>
      {adding && <AddContactModal onClose={() => setAdding(false)} onAdded={(c) => { setAdding(false); void reload(); onSelect(c); }} />}
      {qr && <MyQrModal onClose={() => setQr(false)} />}
      {group && <PickPeople max={3} withKind title={t("New group call")} onClose={() => setGroup(false)}
        onPick={async (ids, video) => { setGroup(false); try { await core.group.start(ids, video); } catch (e) { toast(errText(e), "error"); } }} />}
    </div>
  );
}

function ContactAvatar({ c, size = 44 }: { c: Contact; size?: number }) {
  const p = useProfile(c.userId);
  return <Avatar name={c.name} photo={p?.photoUrl} size={size} online={p?.isOnline} />;
}

function AddContactModal({ onClose, onAdded }: { onClose: () => void; onAdded: (c: Contact) => void }) {
  const core = useCore();
  const [q, setQ] = useState("");
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState("");
  const [scan, setScan] = useState(false);

  async function add(query: string) {
    setBusy(true); setError("");
    try {
      const value = query.trim();
      const c = value.startsWith(QR_PREFIX) ? await core.data.addContactByUserId(value.slice(QR_PREFIX.length).toLowerCase()) : await core.data.addContact(value);
      toast(t("Added")); onAdded(c);
    } catch (e) { setError(errText(e)); }
    setBusy(false);
  }

  async function scanImage(file: File) {
    try {
      const bmp = await createImageBitmap(file);
      const text = readQr(bmp, bmp.width, bmp.height);
      if (!text?.startsWith(QR_PREFIX)) { setError(t("That image has no Let Talk QR code.")); return; }
      await add(text);
    } catch { setError(t("Couldn't read that image.")); }
  }

  return (
    <Modal title={t("Add Contact")} onClose={onClose}>
      <p className="muted">{t("Adds their photo, Let Talk number and email in one step")}</p>
      <form onSubmit={(e) => { e.preventDefault(); void add(q); }}>
        <label className="field"><span>{t("Let Talk Number")} / {t("Email")}</span>
          <input autoFocus value={q} onChange={(e) => setQ(e.target.value)} placeholder="(404) 555-0123 · name@example.com" />
        </label>
        {error && <p className="form-error">{error}</p>}
        <button className="btn primary block" disabled={busy || !q.trim()}>{busy ? <Spinner /> : t("Add")}</button>
      </form>
      {scan ? <QrScanner accept={(x) => x.startsWith(QR_PREFIX)} onCode={(x) => { setScan(false); void add(x); }} />
        : <button className="btn ghost block file-btn" onClick={() => { setError(""); setScan(true); }}><Icon name="qr" /> {t("Scan QR Code")}</button>}
      <label className="btn ghost block file-btn">
        <Icon name="image" /> {t("Scan from Photo")}
        <input type="file" accept="image/*" hidden onChange={(e) => { const f = e.target.files?.[0]; e.target.value = ""; if (f) void scanImage(f); }} />
      </label>
    </Modal>
  );
}

export function MyQrModal({ onClose }: { onClose: () => void }) {
  const core = useCore();
  const me = core.auth.profile!;
  const [svg, setSvg] = useState("");
  useEffect(() => {
    QRCode.toString(QR_PREFIX + me.id, { type: "svg", margin: 1, errorCorrectionLevel: "M", color: { dark: "#1b0f3b", light: "#ffffff" } }).then(setSvg);
  }, [me.id]);
  return (
    <Modal title={t("My QR Code")} onClose={onClose}>
      <div className="qr-card">
        <Avatar name={me.name} photo={me.photoUrl} size={64} />
        <strong>{me.name}</strong>
        <span className="muted"><Num>{me.phone}</Num></span>
        <div className="qr" dangerouslySetInnerHTML={{ __html: svg }} />
        <p className="muted small">{t("Point the camera at a Let Talk QR code.")}</p>
        <button className="btn ghost" onClick={() => { void navigator.clipboard.writeText(me.phone); toast(t("Number Copied")); }}><Icon name="copy" size={16} /> {t("Copy Number")}</button>
      </div>
    </Modal>
  );
}

export function ContactDetail({ contact, onBack, onMessage, onCall, onRemoved }: {
  contact: Contact; onBack?: () => void; onMessage: (userId: string) => void; onCall: (userId: string, video: boolean) => void; onRemoved: () => void;
}) {
  const core = useCore();
  const p = useProfile(contact.userId);
  const [blocked, setBlocked] = useState(contact.userId ? core.data.blockedIds.has(contact.userId) : false);
  const [report, setReport] = useState(false);
  const id = contact.userId;
  return (
    <section className="contact-detail">
      {onBack && <button className="icon-btn back-float" onClick={onBack} aria-label={t("Back")}><Icon name="back" className="flip-rtl" /></button>}
      <div className="contact-hero">
        <Avatar name={contact.name} photo={p?.photoUrl} size={112} online={p?.isOnline} />
        <h2>{contact.name}</h2>
        <span className="muted"><Num>{contact.phone}</Num></span>
      </div>
      {id ? (
        <div className="action-row">
          <button className="action" onClick={() => onMessage(id)} disabled={blocked}><Icon name="chat" /><span>{t("Message")}</span></button>
          <button className="action" onClick={() => onCall(id, false)} disabled={blocked}><Icon name="phone" /><span>{t("Call")}</span></button>
          <button className="action" onClick={() => onCall(id, true)} disabled={blocked}><Icon name="video" /><span>{t("Video")}</span></button>
        </div>
      ) : <p className="muted center">{t("Invite to Let Talk")}</p>}
      <div className="card-list">
        <div className="kv"><span>{t("Let Talk Number")}</span><strong><Num>{contact.phone || "—"}</Num></strong></div>
        <div className="kv"><span>{t("Email")}</span><strong>{contact.email || t("No email")}</strong></div>
      </div>
      <div className="card-list">
        {id && <button className="kv-btn" onClick={async () => {
          try { if (blocked) await core.data.unblock(id); else await core.data.block(id); setBlocked(!blocked); } catch (e) { toast(errText(e), "error"); }
        }}>{blocked ? t("Unblock") : t("Block %@", contact.name)}</button>}
        {id && <button className="kv-btn" onClick={() => setReport(true)}>{t("Report")}</button>}
        <button className="kv-btn danger" onClick={async () => { try { await core.data.deleteContact(contact.id); onRemoved(); } catch (e) { toast(errText(e), "error"); } }}>{t("Delete")}</button>
      </div>
      {report && id && <ReportModal userId={id} name={contact.name} onClose={() => setReport(false)} />}
    </section>
  );
}
