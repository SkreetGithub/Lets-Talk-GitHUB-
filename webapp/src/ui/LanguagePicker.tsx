import { LANGUAGES } from "../core";
import { Icon } from "./icons";
import { t } from "../i18n";

export function LanguagePicker({ value, onChange, compact }: { value: string; onChange: (code: string) => void; compact?: boolean }) {
  return (
    <label className={"lang-picker" + (compact ? " compact" : "")}>
      <Icon name="globe" size={16} />
      <span className="sr-only">{t("App Language")}</span>
      <select value={value} onChange={(e) => onChange(e.target.value)}>
        {LANGUAGES.map((l) => <option key={l.code} value={l.code}>{l.native}{l.native !== l.name ? ` · ${l.name}` : ""}</option>)}
      </select>
    </label>
  );
}
