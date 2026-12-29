// A normal tab where Chrome can ask for the microphone and camera, once.
import { useEffect, useState } from "react";
import { createRoot } from "react-dom/client";
import { detectBrowserLanguage } from "../../src/core";
import "../../src/styles.css";
import "./panel.css";
import { extensionStorage, permission } from "./host";
import { text } from "./strings";

const camera = location.search === "?camera";

function Ask({ lang }: { lang: string }) {
  const [state, setState] = useState<"ask" | "done" | "refused" | "none">("ask");
  async function ask() {
    const media = navigator.mediaDevices;
    const done = (s: MediaStream) => { s.getTracks().forEach((t) => t.stop()); setState("done"); };
    try { done(await media.getUserMedia({ audio: true, video: camera })); return; } catch { /* maybe only the camera is missing */ }
    if (camera) try { done(await media.getUserMedia({ audio: true })); return; } catch { /* the microphone is the problem */ }
    setState((await permission("microphone"))?.state === "granted" ? "none" : "refused");
  }
  useEffect(() => { void permission("microphone").then(async (m) => { if (m?.state === "granted" && (!camera || (await permission("camera"))?.state === "granted")) setState("done"); }); }, []);
  return (
    <main className="ask">
      <img src="/icons/icon-192.png" alt="" />
      <h1>{text(lang, "title")}</h1>
      <p role="status" data-state={state}>{text(lang, state === "ask" ? "explain" : state)}</p>
      {state !== "done" && <button className="btn primary" onClick={() => void ask()}>{text(lang, "allow")}</button>}
    </main>
  );
}

async function boot() {
  let lang = detectBrowserLanguage();
  try { lang = JSON.parse((await extensionStorage.getItem("lettalk.prefs.v1")) ?? "{}").language || lang; } catch { /* the browser's language */ }
  document.documentElement.lang = lang === "zh" ? "zh-Hans" : lang; document.documentElement.dir = lang === "ar" ? "rtl" : "ltr";
  document.title = "Let Talk";
  createRoot(document.getElementById("root")!).render(<Ask lang={lang} />);
}
void boot();
