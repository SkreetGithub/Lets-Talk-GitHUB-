import { useEffect, useState } from "react";
import { PLANS, SALES_URL, planById, type Feature, type PlanId } from "../core";
import { useCore } from "./hooks";
import { BrandMark, Icon } from "./icons";
import { Modal } from "./components";
import { t } from "../i18n";

const WAITLIST_KEY = "lettalk.waitlist.v1";
const SUPPORT = "lettalksupport@gmail.com";

/** Billing isn't open yet: every upgrade button ends here. No payment is taken. */
function useWaitlist() {
  const core = useCore();
  const [joined, setJoined] = useState<string[]>([]);
  useEffect(() => {
    void Promise.resolve(core.config.storage.getItem(WAITLIST_KEY)).then((v) => setJoined(v ? JSON.parse(v) : [])).catch(() => {});
  }, [core]);
  const join = (plan: PlanId) => {
    const next = [...new Set([...joined, plan])];
    setJoined(next);
    void core.config.storage.setItem(WAITLIST_KEY, JSON.stringify(next));
  };
  return { joined, join };
}

export function PlanCards({ highlight = "pro", onChoose }: { highlight?: PlanId; onChoose: (p: PlanId) => void }) {
  const core = useCore();
  const current = core.plan;
  return (
    <div className="plans">
      {PLANS.filter((p) => p.id !== "free").map((p) => (
        <div key={p.id} className={"plan" + (p.id === highlight ? " featured" : "")}>
          {p.id === highlight && <span className="plan-badge">{t("Recommended")}</span>}
          <h3>{p.name}</h3>
          <p className="muted small">{t(p.blurb)}</p>
          <div className="plan-price">{p.price ? <strong>{p.price}</strong> : <strong className="custom">{t("Custom pricing")}</strong>}<span>{t(p.period)}</span></div>
          <ul>{[...p.features.map((f) => t(f)), ...(p.invitesPerMonth != null ? [t("{0} invites a month", p.invitesPerMonth)] : []), ...(p.soon ?? []).map((f) => t("{0} (coming soon)", t(f)))]
            .map((f) => <li key={f}><Icon name="check" size={16} /> {f}</li>)}</ul>
          {current === p.id
            ? <button className="btn ghost block" disabled>{t("Current plan")}</button>
            : !p.price
            ? <a className="btn ghost block" href={SALES_URL} target="_blank" rel="noreferrer">{t("Talk to sales")}</a>
            : <button className={"btn block " + (p.id === highlight ? "primary" : "ghost")} onClick={() => onChoose(p.id)}>{t("Start {0}", p.name)}</button>}
        </div>
      ))}
    </div>
  );
}

export function ComingSoon({ plan, onClose }: { plan: PlanId; onClose: () => void }) {
  const { joined, join } = useWaitlist();
  const p = planById(plan);
  const on = joined.includes(plan);
  const mail = `mailto:${SUPPORT}?subject=${encodeURIComponent(`Let Talk ${p.name} waitlist`)}&body=${encodeURIComponent(`Please add me to the Let Talk ${p.name} waitlist.`)}`;
  return (
    <Modal title={`Let Talk ${p.name}`} onClose={onClose}>
      <div className="soon">
        <span className="soon-chip">{t("Coming soon")}</span>
        <p>{t("Paid plans aren't open yet, so nothing will be charged. Join the waitlist and we'll let you know when {0} is ready.", `${p.name} (${p.price ? p.price + t("/month") : t("Custom pricing")})`)}</p>
        {on ? (
          <p className="form-notice"><Icon name="check" size={16} /> <span>{t("Send the email that just opened to join the {0} waitlist. If it didn't open, write to {1}.", p.name, SUPPORT)}</span></p>
        ) : (
          <a className="btn primary block" href={mail} onClick={() => join(plan)}>{t("Join the waitlist")}</a>
        )}
        <button className="btn ghost block" onClick={onClose}>{t("Close")}</button>
      </div>
    </Modal>
  );
}

/** Full-screen "Start Pro" paywall, shown when plans are enforced and a feature is locked. */
export function Paywall({ feature }: { feature: Feature }) {
  const core = useCore();
  const [choice, setChoice] = useState<PlanId | null>(null);
  const business = feature === "sso";
  return (
    <div className="paywall">
      <div className="paywall-inner">
        <BrandMark size={72} />
        <h1>{business ? "Let Talk Business" : t("Start {0}", "Pro")}</h1>
        <p className="muted">{business
          ? t("Company sign-in is part of Let Talk Business (custom pricing).")
          : t("Let Talk on your computer is part of Pro. Your phone app stays the same.")}</p>
        <PlanCards highlight={business ? "business" : "pro"} onChoose={setChoice} />
        <button className="link" onClick={() => void core.auth.signOut()}>{t("Sign Out")}</button>
      </div>
      {choice && <ComingSoon plan={choice} onClose={() => setChoice(null)} />}
    </div>
  );
}

/** Settings › Plan */
export function PlanPage() {
  const core = useCore();
  const [choice, setChoice] = useState<PlanId | null>(null);
  const current = planById(core.plan);
  return (
    <>
      <div className="card tight">
        <div className="kv"><span>{t("Current plan")}</span><strong>{current.id === "free" ? t("Free") : current.name}</strong></div>
        {current.invitesPerMonth != null && <div className="kv"><span>{t("Invites")}</span><strong>{t("{0} invites a month", current.invitesPerMonth)}</strong></div>}
        {core.businessMode && <div className="kv"><span>{t("Company sign-in")}</span><strong>{core.can("sso") ? t("Included") : t("Needs Business")}</strong></div>}
      </div>
      <PlanCards highlight={core.businessMode ? "business" : "pro"} onChoose={setChoice} />
      <p className="muted small">{t("Billing isn't open yet. Upgrades join a waitlist; nothing is charged.")}</p>
      {choice && <ComingSoon plan={choice} onClose={() => setChoice(null)} />}
    </>
  );
}

/** Soft upsell while plans aren't enforced. */
export function ProBanner() {
  const core = useCore();
  const [choice, setChoice] = useState<PlanId | null>(null);
  if (core.can("desktop")) return null;
  return (
    <>
      <button className="pro-banner" onClick={() => setChoice("pro")}>
        <span className="soon-chip">Pro</span>
        <span>{t("Let Talk Desktop is part of Pro · {0}/month", planById("pro").price!)}</span>
        <strong>{t("Start {0}", "Pro")}</strong>
      </button>
      {choice && <ComingSoon plan={choice} onClose={() => setChoice(null)} />}
    </>
  );
}
