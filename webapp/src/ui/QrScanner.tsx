import { useEffect, useRef, useState } from "react";
import jsQR from "jsqr";
import { useCore } from "./hooks";
import { Spinner } from "./components";
import { t } from "../i18n";

/** Reads a QR code from pixels. Works in every browser (BarcodeDetector is missing on Windows and in Firefox). */
export function readQr(source: CanvasImageSource, width: number, height: number): string | null {
  const scale = Math.min(1, 1000 / Math.max(width, height));
  const c = document.createElement("canvas");
  c.width = Math.max(1, Math.round(width * scale)); c.height = Math.max(1, Math.round(height * scale));
  const g = c.getContext("2d", { willReadFrequently: true });
  if (!g) return null;
  g.fillStyle = "#fff"; g.fillRect(0, 0, c.width, c.height); // see-through pictures would read as black
  g.drawImage(source, 0, 0, c.width, c.height);
  return jsQR(g.getImageData(0, 0, c.width, c.height).data, c.width, c.height)?.data ?? null;
}

/** Live camera view that calls onCode once, for the first code `accept` says yes to. */
export function QrScanner({ accept, onCode }: { accept: (text: string) => boolean; onCode: (text: string) => void }) {
  const core = useCore();
  const video = useRef<HTMLVideoElement>(null);
  const [state, setState] = useState<"starting" | "on" | "refused">("starting");
  const handlers = useRef({ accept, onCode });
  handlers.current = { accept, onCode };
  useEffect(() => {
    let stream: MediaStream | null = null, timer = 0, done = false;
    const { cameraId } = core.prefs.get();
    (navigator.mediaDevices?.getUserMedia({ video: cameraId ? { deviceId: { ideal: cameraId } } : true }) ?? Promise.reject(new Error("no camera"))).then((s) => {
      if (done) { s.getTracks().forEach((x) => x.stop()); return; }
      stream = s;
      const v = video.current!;
      v.srcObject = s; void v.play().catch(() => {});
      setState("on");
      timer = window.setInterval(() => {
        if (!v.videoWidth) return;
        const text = readQr(v, v.videoWidth, v.videoHeight);
        if (text && !done && handlers.current.accept(text)) { done = true; clearInterval(timer); handlers.current.onCode(text); }
      }, 200);
    }, () => setState("refused"));
    return () => { done = true; clearInterval(timer); stream?.getTracks().forEach((x) => x.stop()); };
  }, [core]);
  if (state === "refused") return <p className="form-error" role="alert">{t("Let Talk can't use the camera. Allow it in your browser, or add a picture of the code instead.")}</p>;
  return (
    <div className="qr-scan">
      <video ref={video} playsInline muted />
      {state === "starting" ? <Spinner /> : <p className="muted small">{t("Point the camera at a Let Talk QR code.")}</p>}
    </div>
  );
}
