// Runs without a window. It does two small things: a click on the Let Talk icon opens the side panel, and the
// icon shows how many messages are unread. It never talks to the server and never sees the sign-in.
// It can't ring: Chrome stops it after 30 seconds of quiet. Ringing while the panel is closed needs server-changes/04.
void chrome.sidePanel.setPanelBehavior({ openPanelOnActionClick: true });
void chrome.action.setBadgeBackgroundColor({ color: "#ffb700" });
void chrome.action.setBadgeTextColor({ color: "#1b0f3b" });

const counts = new Map<ChromePort, string>(); // one per open panel (each Chrome window can have its own)
const show = () => void chrome.action.setBadgeText({ text: [...counts.values()].at(-1) ?? "" });
show(); // nothing left over from last time

chrome.runtime.onConnect.addListener((port) => {
  if (port.name !== "unread") return;
  counts.set(port, "");
  port.onMessage.addListener((m) => { counts.set(port, typeof m === "string" ? m.slice(0, 4) : ""); show(); });
  port.onDisconnect.addListener(() => { counts.delete(port); show(); });
});
