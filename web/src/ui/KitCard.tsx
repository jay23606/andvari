import { useEffect, useMemo, useRef, useState } from "react";
import { composeKitQr, CONFIRM_GROUPS, confirmGroups, confirmMatches, kitGroups } from "../crypto/trust/recoverykit";
import { decodeName } from "../crypto/trust/grammar";
import { qrModules } from "../vendor/qrcode-generator";
import type { WebPin } from "../vault/pinstore";
import { accountId, type OpenedAccount } from "../vault/accountopen";
import { confirmKit, type FreshKit, type KitWire } from "../vault/kitflow";
import { dropHeldKit, heldKitWaiting, holdKitAtCheck, type KitHolder, openHeldKit } from "../vault/kithold";
import { rotateKitFor, type SettingsSession } from "../vault/settingsflow";
import { Busy } from "./Busy";
import {
  fill,
  KIT_ACCOUNT_ID,
  KIT_CHECK_OPENING,
  KIT_CHECK_RESUMED,
  KIT_HOW_TO_RECOVER,
  KIT_IDLE_WARNING,
  KIT_KEEP_PRIVATE,
  KIT_MAKING_NEW,
  KIT_NEW_NOT_MADE,
  KIT_NEW_VOIDS_OLD,
  KIT_NEW_WRONG_PASSWORD,
  KIT_ROTATE_WRONG_PASSWORD,
  KIT_RETRY_IDLE_WARNING,
  KIT_ROTATE_ANSWER_LOST,
  KIT_ROTATE_TAKEN_ID_UNREAD,
  KIT_RECOVERY_STORED_KIT_GONE,
  KIT_RECOVERY_UNKNOWN_KIT_GONE,
  KIT_REPLACED,
  KIT_ROTATE_BODY,
  KIT_ROTATE_DONE,
  KIT_ROTATE_TITLE,
  KIT_SHOWN_AGAIN,
  KIT_THREE_WRONG_ENTER_PASSWORD,
  KIT_THREE_WRONG_RECOVERY_STORED,
  KIT_THREE_WRONG_RECOVERY_UNKNOWN,
  KIT_THREE_WRONG_SIGNUP_STORED,
  KIT_THREE_WRONG_SIGNUP_UNKNOWN,
  KIT_TITLE,
  KIT_TYPE_GROUPS,
  KIT_WRONG_ENTRY,
  SIGNUP_STORED_KIT_GONE,
  SIGNUP_UNKNOWN_KIT_GONE,
} from "./copy";
import { kitRotateText } from "./reauthtext";
import { Field } from "./Field";
import { Announcer, Msg } from "./Msg";
import { QrSvg } from "./QrSvg";
import { useAutoLock } from "./useAutoLock";

/** The kit's reveal and confirm screens hold a secret outside the vault: an idle cap bounds them (the old CR-02 rule). */
export const KIT_IDLE_SECONDS = 300;
/**
 * §10: after this many failed confirmations the kit is given up: a new kit replaces it on the server and is shown at its
 * own reveal step (decided on 7 December 2026); the given-up kit is never shown again.
 */
export const KIT_MAX_TRIES = 3;

/** The instance as the kit and every recovery screen name it: the card's name and its origin (§4.4, §10). */
export function instanceLabel(pin: WebPin): { name: string; origin: string } {
  return { name: decodeName(pin.name) ?? "", origin: pin.origin };
}

/**
 * The kit (design §10): shown, then typed back as three groups chosen by CSPRNG, before the vault opens. There is
 * no Copy button on either screen. The kit document is this card, printed from the browser: nothing is uploaded.
 */
export function KitCard({
  secret,
  email,
  pin,
  accountId,
  nowMs,
  onConfirmed,
  onTimeout,
  onTriesUsed,
  onCheck,
  firstNotice,
  atCheck,
  checkLine,
  serverLine,
}: {
  secret: Uint8Array;
  email: string;
  pin: WebPin;
  accountId: string;
  nowMs: number;
  onConfirmed: () => void;
  onTimeout: () => void;
  /**
   * The tries are used up: the caller gives this kit up (and puts a new one in its place where a session can). Without it
   * the check stays, with new groups to type and the tries counted afresh; the kit is not shown again.
   */
  onTriesUsed?: () => void;
  /** The person said the kit is saved: the check begins. */
  onCheck?: () => void;
  /** A line shown above the kit at its reveal step. */
  firstNotice?: string;
  /** Start at the check (a check brought back after an unlock): the kit itself is not shown. */
  atCheck?: boolean;
  /** A line shown above the groups to type. */
  checkLine?: string;
  /** How things stand at the server for this kit ({@link kitServerLine}), shown above it at its reveal step. */
  serverLine?: string;
}) {
  const [step, setStep] = useState<"show" | "confirm">(atCheck ? "confirm" : "show");
  const [notice, setNotice] = useState(firstNotice ?? "");
  const [tries, setTries] = useState(0);
  const [choice, setChoice] = useState<number[]>(() => confirmGroups());
  const [typed, setTyped] = useState<string[]>(() => Array(CONFIRM_GROUPS).fill(""));
  // The idle limit warns before it acts, as the vault's lock does: the kit is never taken off the screen unannounced.
  const idleWarning = useAutoLock(KIT_IDLE_SECONDS, onTimeout);
  const warning = <KitIdleWarning active={idleWarning} />;
  const groups = useMemo(() => kitGroups(secret), [secret]);
  const qr = useMemo(() => {
    try {
      return qrModules(composeKitQr(pin.origin, pin.card0Hash, email, secret), "M");
    } catch {
      return null;
    }
  }, [pin, email, secret]);
  const { name, origin } = instanceLabel(pin);

  if (step === "confirm") {
    const submit = (e: React.FormEvent) => {
      e.preventDefault();
      if (confirmMatches(secret, choice, typed)) {
        onConfirmed();
        return;
      }
      const n = tries + 1;
      setTyped(Array(CONFIRM_GROUPS).fill(""));
      if (n >= KIT_MAX_TRIES) {
        setTries(0);
        setChoice(confirmGroups());
        onTriesUsed?.();
        return;
      }
      setTries(n);
    };
    return (
      <form onSubmit={submit} autoComplete="off">
        {warning}
        {checkLine && <p>{checkLine}</p>}
        <p>{fill(KIT_TYPE_GROUPS, ...choice.map(String))}</p>
        {tries > 0 && <Msg kind="err">{`${KIT_WRONG_ENTRY} ${KIT_MAX_TRIES - tries} ${KIT_MAX_TRIES - tries === 1 ? "try" : "tries"} left.`}</Msg>}
        {choice.map((g, i) => (
          <Field key={g} label={`Group ${g}`}>
            <input
              value={typed[i]}
              autoFocus={i === 0}
              spellCheck={false}
              autoCorrect="off"
              autoCapitalize="off"
              onChange={(e) => setTyped((t) => t.map((x, j) => (j === i ? e.target.value : x)))}
            />
          </Field>
        ))}
        <button className="primary" disabled={typed.some((t) => t.trim() === "")}>Confirm</button>
      </form>
    );
  }

  return (
    <div className="kit">
      {warning}
      <Announcer text={notice} />
      {serverLine && <Msg kind="note">{serverLine}</Msg>}
      {notice && <Msg kind="note">{notice}</Msg>}
      {/* The kit document is meant to be printed: `.print-keep` keeps it (and its QR) visible on paper. */}
      <section className="kit-document print-keep" aria-label={KIT_TITLE}>
        <h2>{KIT_TITLE}</h2>
        <p><strong>{KIT_KEEP_PRIVATE}</strong></p>
        <p>
          {email}
          <br />
          {name} ({origin})
          <br />
          {new Date(nowMs).toISOString().slice(0, 10)}
        </p>
        <p className="kit-secret mono" style={{ fontSize: "1.25em", wordSpacing: "0.4em" }}>
          {groups.map((g, i) => (
            <span key={i}>{g}{i < groups.length - 1 ? " " : ""}</span>
          ))}
        </p>
        {qr && <QrSvg modules={qr} ariaLabel={KIT_TITLE} />}
        <p>{fill(KIT_ACCOUNT_ID, accountId)}</p>
        <p className="muted">{KIT_HOW_TO_RECOVER}</p>
      </section>
      <button type="button" className="secondary" onClick={() => window.print()}>Print</button>
      <button type="button" className="primary" onClick={() => { setNotice(""); setStep("confirm"); onCheck?.(); }}>I've saved it</button>
    </div>
  );
}

/**
 * The kit's idle limit on a view that shows no kit: [onTimeout] once nobody clicked, tapped or pressed a key for that
 * long. It warns before it acts, as the kit card does, and any input during the warning starts the limit afresh. Also the
 * sign-up's record step (Welcome.tsx), whose "Try again" view holds the registration's keys and kit.
 */
export function IdleLimit({ onTimeout }: { onTimeout: () => void }) {
  const idleWarning = useAutoLock(KIT_IDLE_SECONDS, onTimeout);
  return <KitIdleWarning active={idleWarning} line={KIT_RETRY_IDLE_WARNING} />;
}

/** The idle limit's warning on a kit screen: always mounted for the screen reader, shown while [active]. */
export function KitIdleWarning({ active, line = KIT_IDLE_WARNING }: { active: boolean; line?: string }) {
  return (
    <>
      <Announcer text={active ? line : ""} />
      {active && <Msg kind="info">{line}</Msg>}
    </>
  );
}

/**
 * A kit the server holds after a write this browser then refused: a registration or a kit recovery the server stored,
 * whose answer did not pass this browser's checks. No session is kept, so nothing is confirmed at the server; but the
 * person needs this kit not to be locked out (after a recovery the old kit no longer works), so it is shown with the
 * refusal [line] before anything is wiped, saved and typed back as at any kit, and its secret is wiped only on the way
 * out: typed back, or the idle cap after it was on screen (warned before it acts). [onSeen] then says the line that
 * stays: [line] after the kit was typed back, [gone] after the idle limit took it off the screen ([line] tells the person
 * to keep a kit that is then no longer shown; [gone] says it was taken away and what the next sign-in offers). Three
 * wrong entries at the check also wipe the kit and take it off the screen: the line that stays is the one that goes with
 * [gone] (same flow and outcome, same caution), since no session is kept here to make a new kit.
 */
export function StoredKitCard({ line, gone, kit, email, pin, accountId: id, onSeen }: { line: string; gone: string; kit: FreshKit; email: string; pin: WebPin; accountId: string; onSeen: (stays: string) => void }) {
  const done = (stays: string) => () => {
    kit.secret.fill(0);
    onSeen(stays);
  };
  return (
    <>
      <Msg kind="err">{line}</Msg>
      <KitCard secret={kit.secret} email={email} pin={pin} accountId={id} nowMs={Date.now()} onConfirmed={done(line)} onTimeout={done(gone)} onTriesUsed={done(threeWrongLine(gone))} />
    </>
  );
}

/** Each idle-limit line of a stored kit, with the line that stays after three wrong entries in the same flow and outcome. */
const THREE_WRONG_BY_GONE: ReadonlyMap<string, string> = new Map([
  [KIT_RECOVERY_STORED_KIT_GONE, KIT_THREE_WRONG_RECOVERY_STORED],
  [KIT_RECOVERY_UNKNOWN_KIT_GONE, KIT_THREE_WRONG_RECOVERY_UNKNOWN],
  [SIGNUP_STORED_KIT_GONE, KIT_THREE_WRONG_SIGNUP_STORED],
  [SIGNUP_UNKNOWN_KIT_GONE, KIT_THREE_WRONG_SIGNUP_UNKNOWN],
]);

/** The line after three wrong entries at a stored kit's check; a [gone] line without one keeps its own words. */
export function threeWrongLine(gone: string): string {
  return THREE_WRONG_BY_GONE.get(gone) ?? gone;
}

/**
 * The line a Settings kit whose check cannot be told to the server is shown with ({@link FreshKit.checkHere}): the server
 * took it but its id did not read (it is now the account's only kit), or its answer was lost (keep the old kit too).
 */
export function kitServerLine(kit: FreshKit): string | undefined {
  switch (kit.checkHere) {
    case "id_unread":
      return KIT_ROTATE_TAKEN_ID_UNREAD;
    case "lost":
      return KIT_ROTATE_ANSWER_LOST;
    default:
      return undefined;
  }
}

/**
 * Shows [kit] and waits for its confirmation (§10) before [onDone]. `409 recovery_piece_stale` (another device
 * replaced it) rotates a fresh one through [rotate]; any other failure is shown with a retry, never swallowed.
 * [describe] words a failure. The secret is wiped on each way out (confirmed, replaced, timed out), not in an effect
 * cleanup: StrictMode's rehearsal unmount would wipe a kit still on screen. A kit whose check cannot be told to the
 * server ({@link FreshKit.checkHere}) is shown with its line and checked here only: typed back, it is wiped and done,
 * and the server is never told.
 */
export function KitGate({ wire, kit, email, pin, opened, rotate, describe, onDone, onTimeout, onCannotRenew, onCheck, onGiveUp, firstNotice, atCheck, checkLine, retryIdle = false }: {
  wire: KitWire;
  kit: FreshKit;
  email: string;
  pin: WebPin;
  opened: OpenedAccount;
  rotate: () => Promise<FreshKit>;
  describe: (e: unknown) => string;
  /** The kit is confirmed ([done], its bytes already wiped). An entry it starts is handed back: the retry view's idle limit stays off until it has ended. */
  onDone: (done: FreshKit) => void | Promise<unknown>;
  onTimeout: () => void;
  /** Where no new kit can be made here (no password at hand), the given-up kit is handed back instead of rotated. */
  onCannotRenew?: (why: "tries" | "replaced") => void;
  /** The kit on show reached its check. */
  onCheck?: (kit: FreshKit) => void;
  /** The kit on show is given up (its tries used up, or replaced elsewhere); its bytes are already wiped. */
  onGiveUp?: () => void;
  /** For the first kit only: a line above it at its reveal step. */
  firstNotice?: string;
  /** For the first kit only: start at its check (brought back after an unlock), with checkLine above the groups. */
  atCheck?: boolean;
  checkLine?: string;
  /** The retry view after a confirm that failed leaves at the kit's idle limit too ([onTimeout]): for a gate no lock reaches. */
  retryIdle?: boolean;
}) {
  const [current, setCurrent] = useState(kit);
  const [err, setErr] = useState("");
  const [busy, setBusy] = useState(false);
  const [confirmed, setConfirmed] = useState(false);
  // True while the entry [onDone] started runs: the retry view's idle limit never acts on keys that entry is using.
  const [entering, setEntering] = useState(false);
  // The kit after three wrong entries or a replaced kit: "busy" while the new one is made, "failed" when it could not be (retry offered).
  const [renewing, setRenewing] = useState<"no" | "busy" | "failed">("no");
  // Why the kit on show was given up, kept so that a retry shows the new kit with the line of that same reason.
  const [givenUp, setGivenUp] = useState<"tries" | "replaced">("tries");
  const [notice, setNotice] = useState(firstNotice ?? "");
  const [round, setRound] = useState(0);
  const renew = async (why: "tries" | "replaced") => {
    setGivenUp(why);
    setRenewing("busy");
    setErr("");
    try {
      const next = await rotate();
      setCurrent(next);
      if (why === "tries") setNotice(KIT_SHOWN_AGAIN);
      else setErr(KIT_REPLACED);
      setRound((r) => r + 1);
      setRenewing("no");
    } catch (e) {
      setErr(describe(e));
      setRenewing("failed");
    }
  };
  // Three wrong entries: this kit is given up and wiped, and a new kit replaces it on the server (the server keeps one
  // piece per account, so the given-up kit opens nothing once the new one is stored).
  const triesUsed = () => {
    current.secret.fill(0);
    onGiveUp?.();
    if (onCannotRenew) {
      onCannotRenew("tries");
      return;
    }
    void renew("tries");
  };
  const send = async () => {
    setBusy(true);
    setErr("");
    try {
      const r = await confirmKit(wire, current.pieceId);
      if (r.kind === "confirmed") {
        current.secret.fill(0);
        const entry = onDone(current);
        if (entry instanceof Promise) {
          setEntering(true);
          const ended = () => setEntering(false);
          void entry.then(ended, ended);
        }
        return;
      }
      if (r.kind === "stale") {
        if (onCannotRenew) {
          current.secret.fill(0);
          onGiveUp?.();
          onCannotRenew("replaced");
          return;
        }
        // The replaced kit is void: wiped and never drawn again; the busy view stands until its successor arrives.
        current.secret.fill(0);
        onGiveUp?.();
        setConfirmed(false);
        setNotice("");
        await renew("replaced");
        return;
      }
      setErr(describe(r.error));
    } finally {
      setBusy(false);
    }
  };
  if (confirmed) {
    return (
      <div>
        {/* Off from the moment an entry starts until it has ended; armed afresh when "Try again" shows again. */}
        {retryIdle && !entering && (
          <IdleLimit
            onTimeout={() => {
              current.secret.fill(0);
              onTimeout();
            }}
          />
        )}
        {err && <Msg kind="err">{err}</Msg>}
        <button className="primary" disabled={busy || entering} onClick={() => void send()}>{busy || entering ? <Busy>Saving…</Busy> : "Try again"}</button>
      </div>
    );
  }
  if (renewing !== "no") {
    return (
      <div>
        {renewing === "failed" && (
          <Msg kind="err">
            {KIT_NEW_NOT_MADE}
            {err && ` ${err}`}
          </Msg>
        )}
        {renewing === "busy" ? (
          <div role="status">
            <Busy>{KIT_MAKING_NEW}</Busy>
          </div>
        ) : (
          <button className="primary" onClick={() => void renew(givenUp)}>Try again</button>
        )}
      </div>
    );
  }
  const first = current === kit;
  return (
    <>
      {err && <Msg kind="info">{err}</Msg>}
      <KitCard
        key={`${current.pieceId ?? "kit"}-${round}`}
        secret={current.secret}
        email={email}
        pin={pin}
        accountId={accountId(opened)}
        nowMs={Date.now()}
        firstNotice={notice}
        atCheck={first && atCheck}
        checkLine={first && atCheck ? checkLine : undefined}
        serverLine={kitServerLine(current)}
        onTriesUsed={triesUsed}
        onCheck={() => onCheck?.(current)}
        onConfirmed={() => {
          if (current.checkHere !== undefined) {
            // Its check cannot be told to the server: checked here only, then wiped.
            current.secret.fill(0);
            void onDone(current);
            return;
          }
          setConfirmed(true);
          void send();
        }}
        onTimeout={() => {
          current.secret.fill(0);
          onTimeout();
        }}
      />
    </>
  );
}

/**
 * Settings, "Make a new recovery kit" (design §10, §13; spec 03 §12): the master password goes through the one
 * re-authentication path ({@link rotateKitFor}: the password rule, then the local proof), the new piece replaces the
 * old one on the server, and the new kit is shown and typed back through {@link KitGate}. A replaced piece rotates
 * again, with the password the person typed (kept only while the kit is on screen).
 */
export function RotateKitCard({ settings }: { settings: SettingsSession }) {
  const [password, setPassword] = useState("");
  const [busy, setBusy] = useState(false);
  const [err, setErr] = useState("");
  const [done, setDone] = useState(false);
  const [kit, setKit] = useState<FreshKit | null>(null);
  const pin = settings.pins.pinFor(settings.origin);
  // A kit made here that reached its check is held, sealed, across a lock (vault/kithold.ts); the card then opens at
  // that check again. No password is kept across the lock: a new kit after that is made from this card's own form.
  const holder: KitHolder | null = settings.opened ? { userId: settings.opened.userId, origin: settings.origin } : null;
  const [resuming, setResuming] = useState(() => holder !== null && heldKitWaiting(holder, Date.now()));
  const [resumed, setResumed] = useState(false);
  const [afterTries, setAfterTries] = useState(false);
  const kitRef = useRef<FreshKit | null>(null);
  kitRef.current = kit;
  // Every kit made on this card, the ones its gate made in place of a given-up kit included.
  const madeKits = useRef<FreshKit[]>([]);
  // Set once the card has left the page: a kit made after that is wiped as soon as it arrives.
  const unmounted = useRef(false);
  // Leaving the page with a kit (a lock, another view) wipes its bytes; a held one stays sealed.
  useEffect(() => {
    unmounted.current = false;
    return () => {
      unmounted.current = true;
      kitRef.current?.secret.fill(0);
      for (const k of madeKits.current) k.secret.fill(0);
    };
  }, []);
  useEffect(() => {
    if (!resuming || holder === null) return;
    let live = true;
    void openHeldKit(holder, settings.opened, Date.now()).then((k) => {
      if (!live) {
        k?.secret.fill(0);
        return;
      }
      setResuming(false);
      if (k !== null) {
        setResumed(true);
        setKit(k);
      }
    });
    return () => {
      live = false;
    };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [resuming]);

  // When each kit on this card was made: a held check is timed from its kit's making, not from reaching the check.
  const madeAt = useRef(new WeakMap<FreshKit, number>());
  const rotate = async (): Promise<FreshKit> => {
    const r = await rotateKitFor(settings, password);
    if (r.kind === "done") {
      madeKits.current.push(r.value);
      if (unmounted.current) r.value.secret.fill(0);
      madeAt.current.set(r.value, Date.now());
      return r.value;
    }
    throw new KitRotateRefused(kitRotateText(r));
  };
  const start = async (e: React.FormEvent) => {
    e.preventDefault();
    setBusy(true);
    setErr("");
    setDone(false);
    try {
      setKit(await rotate());
    } catch (x) {
      // On the new kit's password step after three wrong entries, a wrong master password has that step's own line.
      const said = x instanceof KitRotateRefused ? x.message : kitRotateText({ kind: "unknown", error: x });
      setErr(afterTries && kit === null && said === KIT_ROTATE_WRONG_PASSWORD ? KIT_NEW_WRONG_PASSWORD : said);
      setPassword("");
    } finally {
      setBusy(false);
    }
  };
  const close = (confirmed: boolean) => {
    setKit(null);
    setPassword("");
    setDone(confirmed);
    setResumed(false);
    setAfterTries(false);
    if (confirmed) dropHeldKit();
    // The kit's own idle limit took it off the screen: a check still held comes straight back (the vault's lock bounds it).
    else if (holder !== null && heldKitWaiting(holder, Date.now())) setResuming(true);
  };

  if (pin === null) return null;
  if (resuming) {
    return (
      <div className="sheet">
        <h2>{KIT_ROTATE_TITLE}</h2>
        <div role="status">
          <Busy>{KIT_CHECK_OPENING}</Busy>
        </div>
      </div>
    );
  }
  // Three wrong entries at a check brought back after an unlock: the form says why it is shown, in place of its body.
  const missed = afterTries && kit === null;
  return (
    <div className="sheet">
      <h2>{KIT_ROTATE_TITLE}</h2>
      <Announcer text={done ? KIT_ROTATE_DONE : missed ? KIT_THREE_WRONG_ENTER_PASSWORD : ""} />
      {done && <Msg kind="info">{KIT_ROTATE_DONE}</Msg>}
      {kit !== null ? (
        <KitGate
          key={resumed ? "resumed" : "made"}
          wire={settings.wire}
          kit={kit}
          email={settings.account}
          pin={pin}
          opened={settings.opened}
          rotate={rotate}
          describe={(x) => (x instanceof KitRotateRefused ? x.message : kitRotateText({ kind: "unknown", error: x }))}
          // A kit whose answer was lost may not be the one that works: KIT_ROTATE_DONE (the old one no longer works) is not said.
          onDone={(k) => close(k.checkHere !== "lost")}
          onTimeout={() => close(false)}
          onCheck={(k) => {
            // A kit whose check cannot be told to the server is never held across a lock.
            if (k.checkHere !== undefined) return;
            const made = madeAt.current.get(k);
            if (holder !== null && made !== undefined) void holdKitAtCheck(holder, settings.opened, k, made);
          }}
          onGiveUp={dropHeldKit}
          onCannotRenew={
            password === ""
              ? (why) => {
                  setKit(null);
                  setResumed(false);
                  setAfterTries(why === "tries");
                  setErr(why === "replaced" ? KIT_REPLACED : "");
                }
              : undefined
          }
          firstNotice={afterTries ? KIT_SHOWN_AGAIN : undefined}
          atCheck={resumed}
          checkLine={resumed ? KIT_CHECK_RESUMED : undefined}
        />
      ) : (
        <form onSubmit={start}>
          {missed ? <Msg kind="note">{KIT_THREE_WRONG_ENTER_PASSWORD}</Msg> : <p className="muted" style={{ marginTop: 0 }}>{KIT_ROTATE_BODY}</p>}
          <p className="muted">{KIT_NEW_VOIDS_OLD}</p>
          {err && <Msg kind="err">{err}</Msg>}
          <Field label="Master password">
            <input type="password" autoComplete="off" value={password} onChange={(e) => setPassword(e.target.value)} disabled={busy} />
          </Field>
          <button className="primary" disabled={busy || !password}>{busy ? <Busy>Checking…</Busy> : "Make a new recovery kit"}</button>
        </form>
      )}
    </div>
  );
}

class KitRotateRefused extends Error {}
