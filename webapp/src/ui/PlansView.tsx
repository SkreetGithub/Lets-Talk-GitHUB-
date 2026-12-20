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
          {p.id === highlight && <span className="plan-badge">Recommended</span>}
          <h3>{p.name}</h3>
          <p className="muted small">{p.blurb}</p>
          <div className="plan-price">{p.price ? <strong>{p.price}</strong> : <strong className="custom">Custom pricing</strong>}<span>{p.period}</span></div>
          <ul>{p.features.map((f) => <li key={f}><Icon name="check" size={16} /> {f}</li>)}</ul>
          {current === p.id
            ? <button className="btn ghost block" disabled>Current plan</button>
            : !p.price
            ? <a className="btn ghost block" href={SALES_URL} target="_blank" rel="noreferrer">Talk to sales</a>
            : <button className={"btn block " + (p.id === highlight ? "primary" : "ghost")} onClick={() => onChoose(p.id)}>Start {p.name}</button>}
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
        <span className="soon-chip">Coming soon</span>
        <p>Paid plans aren't open yet, so nothing will be charged. Join the waitlist and we'll let you know when <strong>{p.name}</strong> ({p.price ?? "custom pricing"}{p.price ? p.period : ""}) is ready.</p>
        {on ? (
          <p className="form-notice"><Icon name="check" size={16} /> You're on the {p.name} waitlist on this device. If your email app didn't open, write to {SUPPORT}.</p>
        ) : (
          <a className="btn primary block" href={mail} onClick={() => join(plan)}>Join the waitlist</a>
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
        <h1>{business ? "Let Talk Business" : "Start Pro"}</h1>
        <p className="muted">{business
          ? "Company sign-in (Okta single sign-on) is part of Let Talk Business (custom pricing)."
          : "Let Talk on your computer is part of Pro. Your phone plan stays the same."}</p>
        <PlanCards highlight={business ? "business" : "pro"} onChoose={setChoice} />
        <p className="muted small">The iPhone app: free download, 7-day free trial, then $4.99/month or $29.99/year.</p>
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
      <div className="card">
        <div className="kv"><span>Current plan</span><strong>{current.id === "free" ? "Free" : current.name}</strong></div>
        {current.invitesPerMonth != null && <div className="kv"><span>Invites</span><strong>{current.invitesPerMonth} invites a month</strong></div>}
        {core.businessMode && <div className="kv"><span>Company sign-in</span><strong>{core.can("sso") ? "Included" : "Needs Business"}</strong></div>}
      </div>
      <PlanCards highlight={core.businessMode ? "business" : "pro"} onChoose={setChoice} />
      <p className="muted small">Billing isn't open yet. Upgrades join a waitlist; nothing is charged.</p>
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
        <span>Let Talk Desktop is part of Pro · $10/month</span>
        <strong>Start Pro</strong>
      </button>
      {choice && <ComingSoon plan={choice} onClose={() => setChoice(null)} />}
    </>
  );
}
