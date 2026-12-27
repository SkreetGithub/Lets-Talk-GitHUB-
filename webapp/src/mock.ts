// Demo mode (?mock, ?mock=app, ?mock=call, or VITE_MOCK=1): runs the UI on in-memory data with
// NO network calls, for design review and automated smoke tests. Never used in production builds
// unless explicitly requested by the URL / env flag.
import type { LetTalkCore, Chat, Message, Profile, Contact, CallRecord } from "./core";

const me: Profile = { id: "me", email: "you@example.com", name: "Skye Rivers", phone: "(404) 555-0142", photoUrl: null, gender: "female", voiceId: "female-2", language: "en", plan: "free", isOnline: true, lastSeen: null };
const people: Profile[] = [
  { id: "u-lucia", email: "lucia@example.com", name: "Lucía Fernández", phone: "(305) 555-0191", photoUrl: null, gender: "female", voiceId: "female-1", language: "es", plan: "free", isOnline: true, lastSeen: null },
  { id: "u-kenji", email: "kenji@example.com", name: "Kenji Watanabe", phone: "(415) 555-0117", photoUrl: null, gender: "male", voiceId: "male-3", language: "ja", plan: "free", isOnline: false, lastSeen: null },
  { id: "u-amira", email: "amira@example.com", name: "Amira Haddad", phone: "(212) 555-0168", photoUrl: null, gender: "female", voiceId: "female-4", language: "ar", plan: "free", isOnline: true, lastSeen: null },
  { id: "u-marc", email: "marc@example.com", name: "Marc Dubois", phone: "(617) 555-0103", photoUrl: null, gender: "male", voiceId: "male-1", language: "fr", plan: "free", isOnline: false, lastSeen: null },
];
const ago = (min: number) => new Date(Date.now() - min * 60_000).toISOString();
const chatId = (id: string) => ["me", id].sort().join("_");

const msgs: Record<string, Message[]> = {
  [chatId("u-lucia")]: [
    m("u-lucia", "¡Hola! ¿Cómo estuvo tu día?", 42, "es"),
    m("me", "Long but good — just landed in Madrid!", 40, "en", true),
    m("u-lucia", "¡Qué bien! ¿Quieres cenar esta noche? Conozco un lugar increíble.", 38, "es"),
    m("me", "Yes please. Send me the address?", 36, "en", true),
    m("u-lucia", "Te llamo en cinco minutos y te explico cómo llegar.", 3, "es"),
  ],
  [chatId("u-kenji")]: [m("u-kenji", "明日の会議は10時からで大丈夫ですか？", 300, "ja"), m("me", "10 works. See you then!", 290, "en", true)],
  [chatId("u-amira")]: [m("u-amira", "شكرًا جزيلًا على المساعدة اليوم!", 1500, "ar")],
  [chatId("u-marc")]: [m("me", "Thanks for the intro, Marc.", 4000, "en", true)],
};
const fakeTr: Record<string, string> = {
  "¡Hola! ¿Cómo estuvo tu día?": "Hi! How was your day?",
  "¡Qué bien! ¿Quieres cenar esta noche? Conozco un lugar increíble.": "How great! Want to have dinner tonight? I know an amazing place.",
  "Te llamo en cinco minutos y te explico cómo llegar.": "I'll call you in five minutes and explain how to get there.",
  "明日の会議は10時からで大丈夫ですか？": "Is 10 o'clock OK for tomorrow's meeting?",
  "شكرًا جزيلًا على المساعدة اليوم!": "Thank you so much for the help today!",
};

function m(sender: string, content: string, minAgo: number, lang: string, read = false): Message {
  const other = sender === "me" ? "" : sender;
  return { id: Math.random().toString(36).slice(2), chatId: "", senderId: sender, receiverId: other ? "me" : "", content, timestamp: ago(minAgo), type: "text", status: read ? "read" : "sent", attachments: [], metadata: { lang }, readAt: read ? ago(minAgo - 1) : null };
}

export function applyMock(core: LetTalkCore, mode: string) {
  const ready = () => core.auth.session.set({ status: "ready", profile: me });
  const chats = (): Chat[] => people.map((p) => {
    const list = msgs[chatId(p.id)] ?? [];
    const last = list[list.length - 1];
    return { id: chatId(p.id), participants: ["me", p.id], lastUpdated: last?.timestamp ?? ago(9999), isPinned: p.id === "u-lucia", unread: p.id === "u-lucia" ? 1 : 0,
      lastMessage: last ? { content: last.content, senderId: last.senderId, timestamp: last.timestamp, type: "text", isRead: last.senderId === "me" || p.id !== "u-lucia" } : null };
  });
  const d = core.data as unknown as Record<string, unknown>;
  Object.assign(d, {
    profile: async (id: string) => (id === "me" ? me : people.find((p) => p.id === id) ?? null),
    listChats: async () => chats(),
    watchChats: (cb: (c: Chat[]) => void) => { cb(chats()); return () => {}; },
    listMessages: async (id: string) => msgs[id] ?? [],
    watchMessages: (id: string, cb: (l: Message[]) => void) => { cb([...(msgs[id] ?? [])]); const t = setInterval(() => cb([...(msgs[id] ?? [])]), 1000); return () => clearInterval(t); },
    sendMessage: async (o: { chatId: string; content: string; lang?: string; id?: string }) => {
      const msg = { ...m("me", o.content, 0, o.lang ?? "en"), id: o.id ?? Math.random().toString(36) };
      (msgs[o.chatId] ??= []).push(msg);
      return msg;
    },
    markRead: async () => {},
    listContacts: async (): Promise<Contact[]> => people.map((p) => ({ id: "c-" + p.id, name: p.name, phone: p.phone, email: p.email, userId: p.id })),
    listCalls: async (): Promise<CallRecord[]> => [
      { id: "1", otherUserId: "u-lucia", isVideo: true, outgoing: false, missed: false, timestamp: ago(60), durationSeconds: 754 },
      { id: "2", otherUserId: "u-kenji", isVideo: false, outgoing: true, missed: false, timestamp: ago(1440), durationSeconds: 182 },
      { id: "3", otherUserId: "u-amira", isVideo: false, outgoing: false, missed: true, timestamp: ago(2900), durationSeconds: 0 },
    ],
    mediaUrl: async (r: string) => r,
    refreshBlocks: async () => new Set<string>(),
    hideChat: async () => {}, setPinned: async () => {}, hideCall: async () => {},
    openChatWith: async (id: string) => chats().find((c) => c.participants.includes(id)),
  });
  const a = core.auth as unknown as Record<string, unknown>;
  Object.assign(a, {
    signIn: async () => ready(), signUp: async () => { ready(); return true; }, signInWithGoogle: async () => ready(),
    signOut: async () => core.auth.session.set({ status: "signedOut" }),
    setOnline: async () => {}, syncLanguage: async () => {},
    numberOptions: async (code: string) => ["212-4410", "348-9902", "561-2287", "703-1186", "915-6634"].map((n) => `(${code}) ${n}`),
    setNumber: async (n: string) => { me.phone = n; ready(); },
    updateProfile: async (f: { name?: string }) => { Object.assign(me, f); ready(); },
    setVoice: async (v: string) => { me.voiceId = v; ready(); },
  });
  core.settings.loaded = true;
  core.settings.load = async () => {};
  core.settings.update = async (p) => { core.settings.state.set((s) => ({ notifications: { ...s.notifications, ...p.notifications }, privacy: { ...s.privacy, ...p.privacy } })); };
  core.backend.translate = async (text, _from, target) => ({ translatedText: target === "es" && text === "Good morning" ? "Buenos días" : `${text} (${target})`, detectedLanguage: "en" });
  core.calls.listenForIncoming = () => {};
  core.group.listenForInvites = () => {};
  (core as unknown as { groupSupported: (ids: string[]) => Promise<string[]> }).groupSupported = async (ids) => ids.filter((i) => i !== "u-marc");
  void core.translator.giveConsent(true);
  core.translator.translateIncoming = async (list) => {
    core.translator.entries.set((e) => {
      const n = { ...e };
      for (const x of list) if (x.senderId !== "me" && fakeTr[x.content]) n[x.id] = { language: core.prefs.get().language, text: fakeTr[x.content], source: x.metadata.lang ?? null };
      return n;
    });
  };
  core.translator.translatePreview = async (text, target) => {
    if (fakeTr[text]) core.translator.entries.set((e) => ({ ...e, ["preview:" + text]: { language: target, text: fakeTr[text], source: null } }));
  };
  // Let the real (empty) Supabase session event land first, then show the requested screen.
  setTimeout(() => {
    if (mode === "group" || mode === "group-incoming") { ready(); mockGroup(core, mode === "group-incoming"); }
    else if (mode === "paywall") { (core.config as { plans?: { enforce?: boolean } }).plans = { enforce: true }; ready(); }
    else if (mode === "sso") { (core.config as { enterprise?: object }).enterprise = { ssoOnly: true }; core.auth.session.set({ status: "signedOut" }); }
    else if (mode === "app" || mode === "call") ready();
    else if (mode === "number") core.auth.session.set({ status: "needsNumber", profile: { ...me, phone: "" } });
    else core.auth.session.set({ status: "signedOut" });
    if (mode === "call") {
      core.calls.state.set((s) => ({ ...s, status: "connected", otherUserId: "u-lucia", direction: "outgoing", connectedAt: Date.now() - 83_000 }));
      core.live.state.set((s) => ({ ...s, active: true, peerLanguage: { code: "es", locale: "es-ES", name: "Spanish", native: "Español" }, subtitle: "I'll send you the address — it's right next to the Plaza Mayor.", mySpeech: "Perfect, see you at eight" }));
    }
  }, 150);
}

/** A fake camera: a colored canvas with the person's initials, animated. */
function fakeCamera(label: string, hue: number, selfView = false): MediaStream {
  const c = document.createElement("canvas");
  c.width = 640; c.height = 360;
  const g = c.getContext("2d")!;
  let t = 0;
  const draw = () => {
    t += 0.03;
    const grd = g.createLinearGradient(0, 0, 640, 360);
    grd.addColorStop(0, `hsl(${hue} 60% ${30 + Math.sin(t) * 5}%)`);
    grd.addColorStop(1, `hsl(${hue + 40} 70% 18%)`);
    g.fillStyle = grd; g.fillRect(0, 0, 640, 360);
    g.fillStyle = "rgba(255,255,255,.9)"; g.beginPath(); g.arc(320, 170 + Math.sin(t * 2) * 4, 70, 0, Math.PI * 2); g.fill();
    g.fillStyle = `hsl(${hue} 50% 30%)`; g.font = "bold 56px system-ui"; g.textAlign = "center"; g.textBaseline = "middle";
    // The self view is shown mirrored (like a selfie camera), so draw the label pre-flipped to read correctly.
    if (selfView) { g.save(); g.translate(640, 0); g.scale(-1, 1); }
    g.fillText(label, 320, 172 + Math.sin(t * 2) * 4);
    if (selfView) g.restore();
    requestAnimationFrame(draw);
  };
  draw();
  return c.captureStream(15);
}

function mockGroup(core: LetTalkCore, incoming: boolean) {
  const ids = ["u-lucia", "u-kenji", "u-amira"];
  const members = [
    { userId: "me", state: "joined" as const, language: "en", invitedAt: ago(2), joinedAt: ago(2) },
    ...ids.map((id) => ({ userId: id, state: "joined" as const, language: null, invitedAt: ago(2), joinedAt: ago(1) })),
  ];
  if (incoming) {
    core.group.state.set((s) => ({ ...s, status: "incoming", callId: "G1", kind: "video", hostId: "u-lucia", members: members.map((m) => m.userId === "me" ? { ...m, state: "ringing" } : m) }));
    return;
  }
  const peers = Object.fromEntries(ids.map((id, i) => [id, { userId: id, status: "connected" as const, stream: fakeCamera(["LF", "KW", "AH"][i], [280, 200, 20][i]), videoOn: i !== 2, level: 0 }]));
  core.group.state.set((s) => ({ ...s, status: "active", callId: "G1", kind: "video", hostId: "me", members, peers, localStream: fakeCamera("SR", 45, true), cameraOn: true, activeSpeaker: "u-lucia" }));
  core.groupLive.state.set((s) => ({ ...s, active: true, speaking: "u-lucia",
    peerLanguages: { "u-lucia": "es", "u-kenji": "ja", "u-amira": "ar" },
    lines: { "u-lucia": { text: "Let's meet at the station at eight.", original: "Nos vemos en la estación a las ocho.", at: Date.now() },
             "u-kenji": { text: "I'll bring the tickets.", original: "チケットを持っていきます。", at: Date.now() } },
    mySpeech: "Perfect, see you all there" }));
}
