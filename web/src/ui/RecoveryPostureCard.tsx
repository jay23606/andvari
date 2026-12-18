import { useEffect, useState } from "react";
import { browserStorage, type KeyValue } from "../api/devicesecret";
import type { AccountStateStore } from "../vault/accountdocstore";
import type { RecoveryMirror } from "../vault/recoverymirror";
import { type OperatorOffer, operatorOffer, type PostureChoice, type SettingsSession, setRecoveryPosture } from "../vault/settingsflow";
import type { SharedLogSession } from "../vault/sharedlogs";
import { Busy } from "./Busy";
import { ESCROW_NOT_NOW, POSTURE_SAVED, POSTURE_TITLE, POSTURE_UNAVAILABLE } from "./copy";
import { Field } from "./Field";
import { Announcer, Msg } from "./Msg";
import { ONLY_ME, RecoveryChoice, type RecoveryChoiceValue, recoveryChoiceReady } from "./RecoveryChoice";
import { passwordChangeText } from "./reauthtext";

/** The record in force as read from the account state: the record, null where it holds none, "unread" where it could not be read. */
type KnownRecord = RecoveryMirror | null | "unread";

async function readRecord(state: AccountStateStore): Promise<KnownRecord> {
  try {
    const r = await state.read();
    if (r.kind !== "ok") return "unread";
    const rec = r.document.recovery;
    return rec ? { posture: rec.posture, fp: rec.fp, at: rec.at } : null;
  } catch {
    return "unread";
  }
}

const isRecord = (r: KnownRecord | "loading"): r is RecoveryMirror => r !== null && typeof r === "object";

/** The answer the card shows for [r]: the record's own; none (the question) while no record is known. */
const answerFor = (r: KnownRecord): RecoveryChoiceValue | null => (isRecord(r) ? { ...ONLY_ME, posture: r.posture } : null);

/**
 * Settings → who can restore this account (design §7.7, §4.5), and the same question at unlock where the account state
 * holds no recovery record (EscrowPrompt, with [onLater]; a record this build cannot read is a record there, so the
 * unlock does not ask). The offer is made fresh when the card opens (the card chain is fetched and walked again) and the
 * account state is read for the record in force; the choice, its box and any unsigned-change keep are §7.7's
 * RecoveryChoice; saving asks the master password and writes the choice to the account state and this browser's mirror
 * with the escrow change (setRecoveryPosture, the one PUT /account/recovery).
 * The card shows the record's answer. While no record is known (none held, a record this build cannot read, which stays
 * as it came until a choice saved here replaces it, or the state unread) it shows the question with no answer chosen,
 * whatever the server serves about recovery: "Only me" is offered even where the card offers no operator recovery (its
 * PUT deletes any escrow the server holds), and the card says it only once that PUT has succeeded. A write that fails
 * leaves the question up, with no answer chosen while no record is known; a stale state (`409 stale_state`) is read
 * again and the card shows what it then holds, never sending the answer again unasked. Where no operator recovery is
 * offered, an Only me record draws nothing (after the card's own save its saved line stays), and an operator record is
 * drawn with Only me its one answer, since the escrow that may stand can only be removed here. Where the card chain or
 * the key cannot be checked now it says so, shows no answer and changes nothing.
 */
export function RecoveryPostureCard({ settings, shared, storage = browserStorage, onLater }: { settings: SettingsSession; shared: SharedLogSession; storage?: KeyValue; onLater?: () => void }) {
  const [offer, setOffer] = useState<OperatorOffer | null | "loading" | "none">("loading");
  const [record, setRecord] = useState<KnownRecord | "loading">("loading");
  const [value, setValue] = useState<RecoveryChoiceValue | null>(null);
  const [password, setPassword] = useState("");
  const [busy, setBusy] = useState(false);
  const [err, setErr] = useState("");
  const [msg, setMsg] = useState("");

  useEffect(() => {
    let live = true;
    void operatorOffer(settings).then(
      (r) => live && setOffer(r.kind === "offer" ? r.offer : r.reason === "not_offered" ? null : "none"),
      () => live && setOffer("none"),
    );
    void readRecord(shared.accountState).then((r) => {
      if (!live) return;
      setRecord(r);
      setValue(answerFor(r));
    });
    return () => {
      live = false;
    };
  }, [settings, shared]);

  if (offer === "loading" || record === "loading") return <div className="sheet"><h2>{POSTURE_TITLE}</h2><p className="muted"><Busy>Checking…</Busy></p></div>;
  // A card that offers no operator recovery over an Only me record has nothing to choose, until the card's own Save
  // wrote it (the saved line then stays). Over an operator record (written under an earlier private card) it is drawn,
  // with Only me its one answer: the escrow that may stand can only be removed here.
  if (isRecord(record) && offer === null && record.posture !== "operator" && msg === "") return null;
  // The card chain or the key could not be checked now: said as before, record or not; no answer is shown, Only me neither.
  if (offer === "none") return <div className="sheet"><h2>{POSTURE_TITLE}</h2><Msg kind="err">{POSTURE_UNAVAILABLE}</Msg></div>;
  const offered = offer;

  const save = async (e: React.FormEvent) => {
    e.preventDefault();
    if (value === null) return;
    if (value.posture === "operator" && offered === null) return;
    setBusy(true);
    setErr("");
    setMsg("");
    const choice: PostureChoice = value.posture === "operator" && offered !== null ? { posture: "operator", offer: offered, understood: value.understood, keepDespiteUnsignedChange: value.keepNewKey } : { posture: "private" };
    let stale = false;
    try {
      const r = await setRecoveryPosture(settings, shared.accountState, storage, choice, password, Date.now());
      if (r.kind === "done") {
        setRecord(r.value);
        setValue(answerFor(r.value));
        setMsg(POSTURE_SAVED);
        setBusy(false);
        return;
      }
      setErr(passwordChangeText(r));
      stale = r.kind === "refused" && r.code === "stale_state";
    } catch (e2) {
      setErr(passwordChangeText({ kind: "unknown", error: e2 }));
    } finally {
      setPassword("");
    }
    try {
      // Nothing written that this card knows of: a stale state is read again and its record shown (or the question
      // again); with no record known the question stays up, with no answer chosen.
      if (stale) {
        const again = await readRecord(shared.accountState);
        setRecord(again);
        setValue(answerFor(again));
      } else if (!isRecord(record)) setValue(null);
    } finally {
      setBusy(false);
    }
  };

  return (
    <form className="sheet" onSubmit={save}>
      <h2>{POSTURE_TITLE}</h2>
      {err && <Msg kind="err">{err}</Msg>}
      {msg && <Msg kind="info">{msg}</Msg>}
      {/* One speaker per line: a failed save is said by its error strip, an alert; the status region says the saved line. */}
      <Announcer text={msg} />
      <RecoveryChoice offer={offered} value={value} onChange={setValue} hasKit />
      <Field label="Master password">
        <input type="password" autoComplete="off" value={password} disabled={busy} onChange={(e) => setPassword(e.target.value)} />
      </Field>
      <div className="actions">
        <button className="primary" disabled={busy || password.length === 0 || !recoveryChoiceReady(value, offered)}>{busy ? <Busy>Saving…</Busy> : "Save"}</button>
        {onLater && <button type="button" className="ghost" disabled={busy} onClick={onLater}>{ESCROW_NOT_NOW}</button>}
      </div>
    </form>
  );
}
