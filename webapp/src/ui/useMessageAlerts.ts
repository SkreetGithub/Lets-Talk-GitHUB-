import { useEffect, useRef } from "react";
import type { Chat } from "../core";
import { useCore } from "./hooks";
import { t } from "../i18n";

/** Unread count in the window title, and a system notification for a new message while Let Talk is in the background. */
export function useMessageAlerts(chats: Chat[] | null, open: (chatId: string) => void) {
  const core = useCore();
  const seen = useRef<Map<string, string> | null>(null);
  const openRef = useRef(open);
  openRef.current = open;

  useEffect(() => {
    if (!chats) return;
    const total = chats.reduce((n, c) => n + c.unread, 0);
    document.title = total ? `(${total > 99 ? "99+" : total}) Let Talk` : "Let Talk";
    const first = seen.current === null;
    const map = (seen.current ??= new Map());
    for (const c of chats) {
      const stamp = c.lastMessage?.timestamp ?? "";
      const isNew = !first && Boolean(stamp) && map.get(c.id) !== stamp;
      map.set(c.id, stamp);
      if (!isNew || !c.unread || c.lastMessage!.senderId === core.auth.userId) continue;
      if (document.visibilityState === "visible" && document.hasFocus()) continue;
      if (!core.settings.state.get().notifications.messages) continue;
      if (!("Notification" in window) || Notification.permission !== "granted") continue;
      void notify(c);
    }
  }, [chats]); // eslint-disable-line react-hooks/exhaustive-deps

  async function notify(c: Chat) {
    const from = c.lastMessage!.senderId;
    if (core.data.blockedIds.has(from)) return;
    const p = await core.data.profile(from);
    let body = c.lastMessage!.content;
    const { autoTranslate, language } = core.prefs.get();
    if (c.lastMessage!.type === "text") {
      if (autoTranslate) { await core.translator.translatePreview(body, language); body = core.translator.previewFor(body, language) ?? body; }
    } else body = { image: t("Photo"), audio: t("Voice Message"), location: t("My Location"), contact: t("Contact") }[c.lastMessage!.type as string] ?? t("Document");
    const n = new Notification(p?.name ?? t("Let Talk User"), { body, icon: "/icons/icon-192.png", tag: "chat-" + c.id });
    n.onclick = () => { window.focus(); openRef.current(c.id); n.close(); };
  }

  useEffect(() => () => { document.title = "Let Talk"; }, []);
}
