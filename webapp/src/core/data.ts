// Chats, messages, contacts, call history, profiles, block/report and private media.
// Queries and write shapes match DatabaseManager.swift / ModerationManager.swift /
// SupabaseStorageService.swift so iPhone and web users see the same data.
import type { SupabaseClient } from "@supabase/supabase-js";
import type { AuthService } from "./auth";
import { mapProfile } from "./auth";
import type { Backend } from "./backend";
import type { Attachment, CallRecord, Chat, Contact, Message, MessageType, Profile, Unsubscribe } from "./types";
import { chatIdFor, parseJsonish, phoneCandidates, poll, ts, uuid, digits } from "./util";

const MEDIA_SCHEME = "lettalk-media://";

/** How long a name, photo and online dot are reused before asking again. */
const PROFILE_FRESH_MS = 30_000;

type Row = Record<string, unknown>;

/** Supabase reports problems in `error` instead of throwing. This makes them impossible to miss. */
async function must(q: PromiseLike<{ error: { message: string } | null }>): Promise<void> {
  const { error } = await q;
  if (error) throw error;
}

const mapMessage = (r: Row): Message => ({
  id: String(r.id),
  chatId: String(r.chat_id),
  senderId: String(r.sender_id).toLowerCase(),
  receiverId: String(r.receiver_id).toLowerCase(),
  content: String(r.content ?? ""),
  timestamp: String(r.timestamp),
  type: (r.type as MessageType) ?? "text",
  status: r.read_at ? "read" : ((r.status as Message["status"]) ?? "sent"),
  attachments: parseJsonish<Attachment[]>(r.attachments, []) ?? [],
  metadata: parseJsonish<Record<string, string>>(r.metadata, {}) ?? {},
  readAt: (r.read_at as string) ?? null,
});

const mapChat = (r: Row): Chat => {
  const lm = parseJsonish<Row | null>(r.last_message, null);
  return {
    id: String(r.id),
    participants: ((r.participants as string[]) ?? []).map((p) => p.toLowerCase()),
    lastUpdated: String(r.last_updated ?? r.created_at ?? ""),
    isPinned: Boolean(r.is_pinned),
    unread: 0,
    lastMessage: lm
      ? { content: String(lm.content ?? ""), senderId: String(lm.sender_id ?? "").toLowerCase(), timestamp: String(lm.timestamp ?? ""), type: (lm.type as MessageType) ?? "text", isRead: Boolean(lm.is_read) }
      : null,
  };
};

const mapContact = (r: Row): Contact => ({
  id: String(r.id), name: String(r.name ?? ""), phone: String(r.phone ?? ""), email: String(r.email ?? ""),
  userId: r.contact_user_id ? String(r.contact_user_id).toLowerCase() : null,
});

export class NotOnLetTalkError extends Error {
  constructor(who: string) { super(`${who || "This contact"} isn't on Let Talk yet.`); }
}

export class DataService {
  private profiles = new Map<string, { p: Profile; at: number }>();
  private profileRequests = new Map<string, Promise<Profile | null>>();
  private signed = new Map<string, { url: string; expires: number }>();
  blockedIds = new Set<string>();

  constructor(private supabase: SupabaseClient, private auth: AuthService, private backend: Backend) {}

  /** Someone else signed in: forget what was cached for the last person. */
  reset() { this.profiles.clear(); this.signed.clear(); this.blockedIds = new Set(); }

  private me(): string {
    const id = this.auth.userId;
    if (!id) throw new Error("Please sign in again.");
    return id;
  }

  // MARK: profiles

  async profile(id: string): Promise<Profile | null> {
    const key = id.toLowerCase();
    const hit = this.profiles.get(key);
    if (hit && Date.now() - hit.at < PROFILE_FRESH_MS) return hit.p;
    let req = this.profileRequests.get(key);
    if (!req) {
      req = (async () => {
        const { data, error } = await this.supabase.from("profiles").select("id,email,name,phone,photo_url,gender,voice_id,language,is_online,last_seen").eq("id", key).limit(1);
        if (error) return hit?.p ?? null; // no connection: keep the last name and photo
        const row = data?.[0] as (Row & { id: string }) | undefined;
        const p = row ? mapProfile(row) : null;
        if (p) this.profiles.set(key, { p, at: Date.now() });
        return p;
      })().finally(() => this.profileRequests.delete(key));
      this.profileRequests.set(key, req);
    }
    return req;
  }

  /** Finds the account that owns a Let Talk number (any stored format), or null. */
  async findUserByPhone(raw: string): Promise<string | null> {
    const candidates = phoneCandidates(raw);
    if (!candidates.length) return null;
    const last10 = digits(raw).slice(-10);
    const quoted = candidates.map((c) => `"${c}"`).join(",");
    const { data, error } = await this.supabase.from("profiles").select("id,phone").filter("phone", "in", `(${quoted})`).limit(5);
    if (error) throw error; // "couldn't look" is not the same as "isn't on Let Talk"
    const rows = (data ?? []) as { id: string; phone: string | null }[];
    const best = rows.find((r) => digits(r.phone ?? "").endsWith(last10)) ?? rows[0];
    return best ? best.id.toLowerCase() : null;
  }

  async findUserByEmail(raw: string): Promise<string | null> {
    const email = raw.trim().toLowerCase();
    if (!email.includes("@")) return null;
    // _ and % are wildcards in ilike: without the escape, a_b@x.com would also find acb@x.com.
    const { data, error } = await this.supabase.from("profiles").select("id").ilike("email", email.replace(/[\\%_]/g, "\\$&")).limit(1);
    if (error) throw error;
    return data?.[0] ? String(data[0].id).toLowerCase() : null;
  }

  async findUser(query: string): Promise<string | null> {
    return query.includes("@") ? this.findUserByEmail(query) : this.findUserByPhone(query);
  }

  // MARK: chats

  async listChats(): Promise<Chat[]> {
    const me = this.me();
    const { data, error } = await this.supabase.from("chats").select("*")
      .contains("participants", [me]).not("hidden_for", "cs", `{${me}}`);
    if (error) throw error;
    return (data ?? []).map(mapChat).sort((a, b) => Number(b.isPinned) - Number(a.isPinned) || ts(b.lastUpdated) - ts(a.lastUpdated));
  }

  /** Unread messages for me, per chat. Counted from the messages themselves: chats.last_message.is_read
   *  is never updated by the server, and chats.unread_count is shared by both people. */
  async unreadCounts(): Promise<Record<string, number>> {
    const { data, error } = await this.supabase.from("messages").select("chat_id").eq("receiver_id", this.me()).is("read_at", null).limit(1000);
    if (error) throw error;
    const out: Record<string, number> = {};
    for (const r of data ?? []) out[String(r.chat_id)] = (out[String(r.chat_id)] ?? 0) + 1;
    return out;
  }

  watchChats(cb: (chats: Chat[]) => void, everyMs = 3000, onError: (e: unknown) => void = () => {}): Unsubscribe {
    return poll(everyMs, async () => {
      try {
        const [chats, unread] = await Promise.all([this.listChats(), this.unreadCounts()]);
        cb(chats.map((c) => ({ ...c, unread: unread[c.id] ?? 0 })));
      } catch (e) { onError(e); }
    });
  }

  otherParticipant(chat: Chat): string {
    const me = this.auth.userId ?? "";
    return chat.participants.find((p) => p !== me) ?? chat.participants[0] ?? "";
  }

  /** Opens (creating if needed) the 1:1 chat with another Let Talk user. */
  async openChatWith(otherUserId: string): Promise<Chat> {
    const me = this.me();
    const other = otherUserId.toLowerCase();
    if (other === me) throw new Error("That's your own account. Pick someone else to chat with.");
    const id = chatIdFor(me, other);
    const now = new Date().toISOString();
    const { error } = await this.supabase.from("chats").upsert({ id, participants: [me, other], last_updated: now });
    if (error) throw error;
    return { id, participants: [me, other], lastUpdated: now, isPinned: false, unread: 0, lastMessage: null };
  }

  async openChatWithNumberOrEmail(query: string): Promise<Chat> {
    const other = await this.findUser(query.trim());
    if (!other) throw new NotOnLetTalkError(query.trim());
    return this.openChatWith(other);
  }

  /** Removes a chat from MY list only (hide_chat RPC). */
  hideChat(chatId: string) { return must(this.supabase.rpc("hide_chat", { p_chat_id: chatId })); }

  setPinned(chatId: string, pinned: boolean) { return must(this.supabase.from("chats").update({ is_pinned: pinned }).eq("id", chatId)); }

  // MARK: messages

  async listMessages(chatId: string): Promise<Message[]> {
    const { data, error } = await this.supabase.from("messages").select("*").eq("chat_id", chatId)
      .order("timestamp", { ascending: false }).limit(50);
    if (error) throw error;
    return (data ?? []).map(mapMessage).reverse();
  }

  /** Polls like the iPhone app (2 s). Realtime would need the table in the realtime publication. */
  watchMessages(chatId: string, cb: (m: Message[]) => void, everyMs = 2000): Unsubscribe {
    return poll(everyMs, async () => cb(await this.listMessages(chatId)));
  }

  /** Sends a message exactly like ChatDetailViewModel.send: insert, chat summary, push. */
  async sendMessage(opts: { chatId: string; receiverId: string; content: string; type?: MessageType; attachments?: Attachment[]; lang?: string; id?: string }): Promise<Message> {
    const me = this.me();
    const now = new Date().toISOString();
    const message: Message = {
      id: opts.id ?? uuid().toUpperCase(), chatId: opts.chatId, senderId: me, receiverId: opts.receiverId.toLowerCase(),
      content: opts.content, timestamp: now, type: opts.type ?? "text", status: "sent",
      attachments: opts.attachments ?? [], metadata: opts.lang ? { lang: opts.lang } : {}, readAt: null,
    };
    await this.supabase.from("chats").upsert({ id: opts.chatId, participants: [me, message.receiverId], last_updated: now });
    const { error } = await this.supabase.from("messages").insert({
      id: message.id, chat_id: message.chatId, sender_id: me, receiver_id: message.receiverId, content: message.content,
      timestamp: now, type: message.type, status: "sent", is_encrypted: true, translation: null,
      // The iPhone app stores these JSON columns as JSON *strings*; keep the same shape.
      attachments: message.attachments.length ? JSON.stringify(message.attachments) : null,
      metadata: Object.keys(message.metadata).length ? JSON.stringify(message.metadata) : null,
    });
    if (error) throw error;
    await this.supabase.from("chats").update({
      last_message: { content: message.content, sender_id: me, timestamp: now, type: message.type, is_read: false },
      last_updated: now, hidden_for: [],
    }).eq("id", opts.chatId);
    this.backend.sendMessagePush(message.id).catch(() => { /* best effort */ });
    return message;
  }

  /** Read receipts: only the receiver can mark, enforced server-side by the RPC. */
  async markRead(ids: string[]) {
    if (!ids.length) return;
    if (ids.length === 1) await must(this.supabase.rpc("mark_message_read", { p_message_id: ids[0] }));
    else await must(this.supabase.rpc("mark_messages_read", { p_message_ids: ids }));
  }

  // MARK: private media

  /** Uploads a chat image/file to the private chat-files bucket (folder = chat id, enforced by RLS). */
  async uploadChatFile(chatId: string, file: Blob, name: string): Promise<Attachment> {
    const id = uuid().toUpperCase();
    const isImage = file.type.startsWith("image/");
    const ext = isImage ? (file.type === "image/png" ? "png" : "jpg") : (name.split(".").pop() ?? "bin");
    const path = isImage ? `${chatId}/${id}.${ext}` : `${chatId}/${id}-${name.replace(/[^\w.-]/g, "_")}`;
    const { error } = await this.supabase.storage.from("chat-files").upload(path, file, { contentType: file.type || "application/octet-stream", upsert: false });
    if (error) throw error;
    return { id, url: `${MEDIA_SCHEME}chat-files/${path}`, type: isImage ? "image" : "document", size: file.size, name: isImage ? "Image" : name };
  }

  /** Uploads a voice message to the private chat-audio bucket, like the iPhone app (<chatId>/<id>.m4a). */
  async uploadVoice(chatId: string, audio: Blob): Promise<Attachment> {
    const id = uuid().toUpperCase();
    const mp4 = audio.type.includes("mp4") || audio.type.includes("aac");
    const path = `${chatId}/${id}.${mp4 ? "m4a" : "webm"}`;
    const { error } = await this.supabase.storage.from("chat-audio").upload(path, audio, { contentType: mp4 ? "audio/mp4" : audio.type || "audio/webm", upsert: false });
    if (error) throw error;
    return { id, url: `${MEDIA_SCHEME}chat-audio/${path}`, type: "audio", size: audio.size, name: "Voice Message" };
  }

  /** Resolves a "lettalk-media://bucket/path" reference to a 1-hour signed URL (cached 55 min). */
  async mediaUrl(reference: string): Promise<string> {
    if (!reference.startsWith(MEDIA_SCHEME)) return reference;
    const hit = this.signed.get(reference);
    if (hit && hit.expires > Date.now()) return hit.url;
    const loc = reference.slice(MEDIA_SCHEME.length);
    const slash = loc.indexOf("/");
    const { data, error } = await this.supabase.storage.from(loc.slice(0, slash)).createSignedUrl(loc.slice(slash + 1), 3600);
    if (error || !data) throw error ?? new Error("No URL");
    this.signed.set(reference, { url: data.signedUrl, expires: Date.now() + 55 * 60_000 });
    return data.signedUrl;
  }

  // MARK: contacts

  async listContacts(): Promise<Contact[]> {
    const me = this.me();
    const { data, error } = await this.supabase.from("contacts").select("*").eq("owner_id", me).order("name");
    if (error) throw error;
    return (data ?? []).map(mapContact);
  }

  /** Adds a Let Talk user (by id, e.g. from a QR code) with their profile details. Idempotent. */
  async addContactByUserId(userId: string): Promise<Contact> {
    const me = this.me();
    if (userId.toLowerCase() === me) throw new Error("That's your own account.");
    const p = await this.profile(userId);
    if (!p) throw new Error("That Let Talk account wasn't found.");
    const row = { id: uuid().toUpperCase(), owner_id: me, name: p.name, phone: p.phone, email: p.email, created_at: new Date().toISOString(), contact_user_id: p.id };
    const { error } = await this.supabase.from("contacts").upsert(row, { onConflict: "owner_id,contact_user_id", ignoreDuplicates: true });
    if (error) throw error;
    return mapContact(row);
  }

  /** Add by Let Talk number or email. */
  async addContact(query: string): Promise<Contact> {
    const userId = await this.findUser(query.trim());
    if (!userId) throw new NotOnLetTalkError(query.trim());
    return this.addContactByUserId(userId);
  }

  deleteContact(id: string) { return must(this.supabase.from("contacts").delete().eq("id", id)); }

  // MARK: call history

  async listCalls(): Promise<CallRecord[]> {
    const me = this.me();
    const { data, error } = await this.supabase.from("calls")
      .select("id,caller_id,callee_id,is_video,status,created_at,answered_at,ended_at")
      .contains("participants", [me]).not("hidden_for", "cs", `{${me}}`)
      .order("created_at", { ascending: false }).limit(100);
    if (error) throw error;
    return (data ?? []).map((r: Row) => {
      const outgoing = String(r.caller_id).toLowerCase() === me;
      const answered = r.answered_at as string | null;
      const status = String(r.status);
      const neverAnswered = !answered && status !== "initiated" && status !== "ringing";
      return {
        id: String(r.id),
        otherUserId: String(outgoing ? r.callee_id : r.caller_id).toLowerCase(),
        isVideo: Boolean(r.is_video), outgoing,
        missed: !outgoing && (status === "missed" || neverAnswered),
        timestamp: String(r.created_at),
        durationSeconds: answered && r.ended_at ? Math.max(0, Math.round((ts(r.ended_at as string) - ts(answered)) / 1000)) : 0,
      };
    });
  }

  hideCall(id: string) { return must(this.supabase.rpc("hide_call", { p_call_id: id })); }

  // MARK: block / report (App Store 1.2 parity)

  async refreshBlocks() {
    const me = this.me();
    const { data } = await this.supabase.from("blocks").select("blocked_id").eq("blocker_id", me);
    this.blockedIds = new Set((data ?? []).map((r: Row) => String(r.blocked_id).toLowerCase()));
    return this.blockedIds;
  }

  async block(userId: string) {
    const me = this.me();
    const { error } = await this.supabase.from("blocks").upsert({ blocker_id: me, blocked_id: userId.toLowerCase() });
    if (error) throw error;
    this.blockedIds.add(userId.toLowerCase());
  }

  async unblock(userId: string) {
    const me = this.me();
    const { error } = await this.supabase.from("blocks").delete().eq("blocker_id", me).eq("blocked_id", userId.toLowerCase());
    if (error) throw error;
    this.blockedIds.delete(userId.toLowerCase());
  }

  async report(userId: string, reason: string, details?: string, messageId?: string) {
    const me = this.me();
    const { error } = await this.supabase.from("reports").insert({ reporter_id: me, reported_id: userId.toLowerCase(), message_id: messageId ?? null, reason, details: details || null });
    if (error) throw error;
  }
}
