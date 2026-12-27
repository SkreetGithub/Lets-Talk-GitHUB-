import { useEffect, useRef, useState } from "react";
import { STATE_AREA_CODES, numberErrorMessage } from "../core";
import { useCore } from "./hooks";
import { BrandMark } from "./icons";
import { Num, Spinner, appLocale, errText, toast } from "./components";
import { t } from "../i18n";

/** The yearly-limit message ends with the date of the next allowed change. */
function numberText(text: string): string {
  const m = text.match(/^You can change your number once a year\. .*(\d{4}-\d{2}-\d{2})\.$/);
  return m ? `${t("You can change your number once a year.")} (${new Date(m[1] + "T12:00:00").toLocaleDateString(appLocale())})` : t(text);
}

/** "Get Your Let Talk Number": state -> area code -> one of 5 free numbers -> hold to lock in. */
export function NumberPicker({ changing, onDone }: { changing?: boolean; onDone?: () => void }) {
  const core = useCore();
  const [state, setState] = useState("");
  const [area, setArea] = useState("");
  const [options, setOptions] = useState<string[]>([]);
  const [loading, setLoading] = useState(false);
  const [picked, setPicked] = useState("");
  const [progress, setProgress] = useState(0);
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState("");
  const timer = useRef<number | null>(null);

  async function generate(code: string) {
    setLoading(true); setPicked(""); setProgress(0);
    try { setOptions(await core.auth.numberOptions(code)); } catch (e) { toast(errText(e), "error"); }
    setLoading(false);
  }

  useEffect(() => { if (area) void generate(area); }, [area]); // eslint-disable-line react-hooks/exhaustive-deps

  const locked = progress >= 100;
  function holdStart() {
    if (!picked || locked) return;
    stopHold();
    timer.current = window.setInterval(() => setProgress((p) => {
      const n = Math.min(100, p + 4); // ~2.5 s hold
      if (n >= 100) stopHold();
      return n;
    }), 100);
  }
  function stopHold() { if (timer.current) { clearInterval(timer.current); timer.current = null; } }
  function holdEnd() { stopHold(); setProgress((p) => (p >= 100 ? p : 0)); }

  async function save() {
    setSaving(true); setError("");
    try {
      await core.auth.setNumber(picked);
      onDone?.();
    } catch (e) {
      const m = numberErrorMessage(e);
      setError(numberText(m.text));
      if (m.taken && area) void generate(area);
      setProgress(0);
    }
    setSaving(false);
  }

  return (
    <div className={changing ? "number-picker inline" : "number-screen"}>
      <div className="number-card">
        {!changing && <BrandMark size={64} />}
        <h1>{changing ? t("Change Your Number") : t("Get Your Let Talk Number")}</h1>
        <p className="muted">{changing ? t("You can change your number once a year.") : t("Pick a number people can use to find, message and call you on Let Talk.")}</p>

        <div className="row2">
          <label className="field">
            <span>{t("Select State")}</span>
            <select value={state} onChange={(e) => { setState(e.target.value); setArea(""); setOptions([]); setPicked(""); }}>
              <option value="">—</option>
              {Object.keys(STATE_AREA_CODES).sort().map((s) => <option key={s}>{s}</option>)}
            </select>
          </label>
          <label className="field">
            <span>{t("Area Code")}</span>
            <select value={area} disabled={!state} onChange={(e) => setArea(e.target.value)}>
              <option value="">—</option>
              {(STATE_AREA_CODES[state] ?? []).map((c) => <option key={c}>{c}</option>)}
            </select>
          </label>
        </div>

        {area && (
          <div className="numbers">
            <div className="numbers-head">
              <span>{t("Select 1 Number from 5 Options:")}</span>
              <button className="link" onClick={() => void generate(area)} disabled={loading}>{t("Generate Numbers")}</button>
            </div>
            {loading ? <div className="center pad"><Spinner /></div> : (
              <div className="number-grid">
                {options.map((n) => (
                  <button key={n} className={"number-option" + (picked === n ? " on" : "")} onClick={() => { setPicked(n); setProgress(0); }}><Num>{n}</Num></button>
                ))}
              </div>
            )}
          </div>
        )}

        <div className="selected-number">{picked || area ? <Num>{picked || `(${area}) ···-····`}</Num> : t("Select state and area code")}</div>

        {error && <p className="form-error" role="alert">{error}</p>}

        {!locked ? (
          <button className="hold-btn" disabled={!picked}
            onPointerDown={holdStart} onPointerUp={holdEnd} onPointerLeave={holdEnd}
            onKeyDown={(e) => { if ((e.key === " " || e.key === "Enter") && !e.repeat) holdStart(); }} onKeyUp={holdEnd}>
            <span className="hold-fill" style={{ width: `${progress}%` }} />
            <span className="hold-label">{t("Hold to Lock In")}</span>
          </button>
        ) : (
          <button className="btn primary block" onClick={save} disabled={saving}>
            {saving ? <Spinner /> : changing ? t("Save New Number") : t("Continue to App")}
          </button>
        )}
        {!changing && <button className="link center-link" onClick={() => void core.auth.signOut()}>{t("Sign Out")}</button>}
      </div>
    </div>
  );
}
