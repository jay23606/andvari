/**
 * The ask before a secret is shown or copied from the popup: the messages the popup sends the service worker (they
 * are in `Req`, and the worker routes them), and the worker's side of the ask ([AskWorker]). Fills from a page are not
 * asked.
 *
 * The rule: a yes opens a grace of 30 seconds counted from the yes, held in the worker's memory only, measured on the
 * monotonic clock, and uses inside it do not extend it. A lock, a sign-out, a new worker life or turning the setting on
 * ends it. Wrong answers are counted per account in this browser and survive a restart of the worker. The setting is
 * kept in this browser only, reads on when missing or unreadable, is never synced, and turning it off is asked first.
 *
 * The sender rule: every message here is accepted only from one of this extension's own pages (the popup or the
 * options page), judged by `sender.origin` being this extension's own origin where the browser sets one, and by
 * `sender.url` being a page of this extension (sendergate.ts). `sender.id` alone is NOT enough: a content script
 * carries the extension's own id too. A message from a content-script sender is refused.
 *
 * Chrome-free, so it is node-importable and tested directly.
 */
import type { Req, Res } from "./messages";

/**
 * What an ask is for: showing or copying a secret in the popup, or the popup's fill of a login into a page outside
 * the login's own sites, which the person confirmed ("fill"; a fill into one of its own sites is not asked).
 */
export type AskUse = "show" | "copy" | "fill";

/** The secret fields of an item that are opened only through the ask (as the shared code's own list). */
export type AskField = "password" | "notes" | "totp" | "cardNumber" | "cardCode";

/**
 * The ask on show in the popup, or before the setting is turned off ("setting-off", with `itemId` null), or null when
 * none is. `wrongTries` counts the wrong master-password answers of this account in this browser; `waitUntil`, when
 * set, is when the next answer may be given (unix milliseconds).
 */
export type AskState = { use: AskUse | "setting-off"; itemId: string | null; wrongTries: number; waitUntil: number | null } | null;

/** How an answer came out. */
export type AskAnswer = "ok" | "wrong" | "wait";

/** The lock screen's notice after five wrong answers to the ask (words: the approved lock line). */
export type AskNotice = "ask-locked-after-wrong-answers";

/**
 * The askState answer in full, as the wired worker sends it.
 * - `notice`: while locked, "ask-locked-after-wrong-answers" for the account the ask locked, until that account's
 *   correct master-password unlock; null otherwise and for every other account.
 * - `version`: the change signal. The worker raises it at every change of the ask, the setting, the notice or
 *   `masterPasswordOnly`; the popup polls askState while it is open and redraws when the version differs from the one
 *   it drew. Polled, not pushed: a message pushed to a popup that has just closed has nobody to receive it, and the
 *   worker then keeps no list of listeners.
 * - `masterPasswordOnly`: after the lock of five wrong answers, the account's next unlock is by master password only:
 *   the worker refuses its quick unlock (PIN and biometric, see [quickUnlockAllowedAfterAsk]) and the popup does not
 *   offer it, over a restart of the worker too, until a correct master-password unlock.
 */
export type AskStateAnswer = { ask: AskState; askAgainOn: boolean; notice: AskNotice | null; version: number; masterPasswordOnly: boolean };

/** The extension's own quick unlock: the PIN and the biometric unlock. */
export type QuickUnlockKind = "pin" | "biometric";

/**
 * The rule the worker's quick unlock calls before it unlocks (the PIN's and the biometric's): while the account is
 * master password only after the ask's lock, neither kind is allowed.
 */
export function quickUnlockAllowedAfterAsk(masterPasswordOnly: boolean, _kind: QuickUnlockKind): boolean {
  return !masterPasswordOnly;
}

/** The popup's messages for the ask (popup and options only). */
export type AskReq =
  /** Read the ask on show, the setting, the lock notice, the change version and master-password-only ([AskStateAnswer]). */
  | { type: "askState" }
  /**
   * The one road for a value: `field` of the item `itemId` for `use`. Inside the grace (or with the setting off) the
   * worker answers at once with the value; otherwise the ask goes on show and the answer comes after the yes. The
   * value is null after a cancel, a lock (the lock after five wrong answers included), when a later request takes its
   * place, and when the item or the field is gone.
   */
  | { type: "requestSecret"; itemId: string; field: AskField; use: Exclude<AskUse, "fill"> }
  /** Answer the ask with the master password, checked in the worker; the password is dropped after the check. */
  | { type: "answerAsk"; password: string }
  /** Turn the ask away: it goes and the waiting show or copy is dropped. */
  | { type: "cancelAsk" }
  /** Turn the setting on (at once, ending the grace) or off (asked first). */
  | { type: "setAskAgain"; on: boolean };

/**
 * The worker's answer to each of [AskReq]. The askState answer's `notice`, `version` and `masterPasswordOnly` (see
 * [AskStateAnswer]) are left out only by the stub, which is not wired; the wired worker always sends all three. A popup
 * that finds them missing reads no notice and version 0, and offers quick unlock only as the worker allows it.
 */
export type AskRes<T extends AskReq["type"]> = T extends "askState"
  ? { ask: AskState; askAgainOn: boolean } & Partial<Pick<AskStateAnswer, "notice" | "version" | "masterPasswordOnly">>
  : T extends "requestSecret"
    ? { value: string | null }
    : T extends "answerAsk"
    ? { answer: AskAnswer }
    : T extends "cancelAsk"
      ? { ok: boolean }
      : T extends "setAskAgain"
        ? { ok: boolean }
        : never;

/** The message types of [AskReq], in one list. */
export const ASK_REQ_TYPES: readonly AskReq["type"][] = ["askState", "requestSecret", "answerAsk", "cancelAsk", "setAskAgain"];

type SameShape<A, B> = [A] extends [B] ? ([B] extends [A] ? true : false) : false;
/** messages.ts writes these shapes out itself (the content bundle's import closure reaches it, and must not reach this
 *  file, which holds the popup's own send): `tsc` fails here the day the two part. */
export const ASK_SHAPES_MATCH: [
  SameShape<Extract<Req, { type: AskReq["type"] }>, AskReq>,
  SameShape<Res<"askState">, AskRes<"askState">>,
  SameShape<Res<"requestSecret">, AskRes<"requestSecret">>,
  SameShape<Res<"answerAsk">, AskRes<"answerAsk">>,
  SameShape<Res<"cancelAsk">, AskRes<"cancelAsk">>,
  SameShape<Res<"setAskAgain">, AskRes<"setAskAgain">>,
] = [true, true, true, true, true, true];

/**
 * The popup's side of the one road for a value: it sends [AskReq] `requestSecret` to the worker and resolves with the
 * value after the yes (at once inside the grace), or null. Where no extension runtime is there to send to, it sends
 * nothing and resolves null.
 */
export async function requestSecret(itemId: string, field: AskField, use: Exclude<AskUse, "fill">): Promise<string | null> {
  const runtime = (globalThis as { chrome?: { runtime?: { sendMessage?: (msg: AskReq) => Promise<unknown> } } }).chrome?.runtime;
  if (typeof runtime?.sendMessage !== "function") return null;
  try {
    const res = (await runtime.sendMessage({ type: "requestSecret", itemId, field, use })) as { value?: unknown } | undefined;
    return typeof res?.value === "string" ? res.value : null;
  } catch {
    return null;
  }
}

/**
 * A test stub of the handlers (the worker's own are in background.ts): no ask is ever on show, the setting reads on,
 * a request hands over no value (null), an answer opens nothing ("wrong"),
 * and a cancel or a change of the setting changes nothing.
 */
export function askStubAnswer(msg: AskReq): AskRes<AskReq["type"]> {
  switch (msg.type) {
    case "askState":
      return { ask: null, askAgainOn: true };
    case "requestSecret":
      return { value: null };
    case "answerAsk":
      return { answer: "wrong" };
    case "cancelAsk":
      return { ok: true };
    case "setAskAgain":
      return { ok: false };
  }
}

/** The grace a yes opens: from the yes, on the worker's monotonic clock, never extended by a use inside it. */
export const ASK_GRACE_MS = 30_000;

/**
 * After an answer is told to wait (another answer is being checked, or the check could not run), no answer is taken
 * for this long, on the worker's monotonic clock; the ask's `waitUntil` says when the next one is.
 */
export const ASK_WAIT_MS = 1_000;

/** The wrong answer that locks the vault (counted per account in this browser). */
export const ASK_LOCK_AFTER = 5;

/** What the worker keeps per account in this browser's storage. No secret: a count, two flags and the setting. */
export type AskRecord = { wrongTries: number; notice: boolean; masterPasswordOnly: boolean; askAgainOn: boolean };

/** Where the worker keeps the records and the change version: storage that outlives the worker. */
export type AskStore = { read(key: string): Promise<unknown>; write(key: string, value: unknown): Promise<void> };

/** The worker's [AskStore]: an IndexedDB database of its own in the extension origin, apart from the trusted store. */
export const ASK_DB_NAME = "andvari-ask";

/** The keys the worker keeps in [AskStore]. */
export const ASK_VERSION_KEY = "askAgain.version";
export const ASK_LOCKED_ACCOUNT_KEY = "askAgain.lockedAccount";
export const askRecordKey = (account: string): string => `askAgain.account.${account}`;

/**
 * A record that cannot be read: master password only, one wrong answer short of the lock, the setting on (as the
 * engine reads a count or a lock mark that does not read).
 */
export function unreadableAskRecord(): AskRecord {
  return { wrongTries: ASK_LOCK_AFTER - 1, notice: false, masterPasswordOnly: true, askAgainOn: true };
}

/**
 * A kept record, read safely: a missing one reads as no wrong answers, no notice and the setting on; one that is not a
 * record at all reads as [unreadableAskRecord].
 */
export function readAskRecord(raw: unknown): AskRecord {
  if (raw === undefined || raw === null) return { wrongTries: 0, notice: false, masterPasswordOnly: false, askAgainOn: true };
  if (typeof raw !== "object" || Array.isArray(raw)) return unreadableAskRecord();
  const r = raw as Partial<Record<keyof AskRecord, unknown>>;
  const tries = typeof r.wrongTries === "number" && Number.isFinite(r.wrongTries) && r.wrongTries > 0 ? Math.floor(r.wrongTries) : 0;
  return { wrongTries: tries, notice: r.notice === true, masterPasswordOnly: r.masterPasswordOnly === true, askAgainOn: r.askAgainOn !== false };
}

/** How the worker's own check of the master password came out: "unavailable" when this session keeps nothing to check
 *  it against (never counted). */
export type AskCheck = "ok" | "wrong" | "unavailable";

/** What the worker's side of the ask needs from the worker around it. */
export type AskWorkerDeps = {
  store: AskStore;
  /** The monotonic clock (performance.now): the grace is measured on it, never on the wall clock. */
  monoNow(): number;
  /** The worker's own check of the master password of the signed-in account, on this device: no request is sent. */
  check(password: string): Promise<AskCheck>;
  /** Lock the vault (the fifth wrong answer). */
  lockVault(): Promise<void>;
};

type Waiting = { use: AskUse | "setting-off"; itemId: string | null; account: string; settle: (yes: boolean) => void };

/**
 * The worker's side of the ask: one ask on show at a time (a later one takes the place of an earlier one, which hears
 * no), the grace in this worker's memory only, and per account in [AskStore]: the wrong answers, the lock notice,
 * master-password-only and the setting. Accounts are named by the caller (the session's user id; null while locked).
 */
export class AskWorker {
  private graceUntil: number | null = null;
  private graceAccount: string | null = null;
  private waiting: Waiting | null = null;
  private checking = false;
  /** No answer is taken before this time on the monotonic clock (null: an answer is taken now). */
  private waitMono: number | null = null;
  private version = 0;
  /** The highest version written to [AskStore] (a version is written before it is handed out, never at a lock). */
  private kept = 0;
  private keeping: Promise<void> = Promise.resolve();
  private started: Promise<void> | null = null;
  private readonly deps: AskWorkerDeps;

  constructor(deps: AskWorkerDeps) {
    this.deps = deps;
  }

  private async read(key: string): Promise<unknown> {
    try {
      return await this.deps.store.read(key);
    } catch {
      return undefined;
    }
  }

  private async write(key: string, value: unknown): Promise<void> {
    try {
      await this.deps.store.write(key, value);
    } catch {
      /* not kept in the store: the wrong answers, the notice, master-password-only and the locked account are held in
         this worker's memory too ([held], [lockedHeld]), so a failed write never sets them back */
    }
  }

  /** Per account, what a wrong answer or the ask's lock set in this worker life, whatever the store kept. */
  private readonly held = new Map<string, { wrongTries: number; notice: boolean; masterPasswordOnly: boolean }>();

  /** The account the ask locked in this worker life, whatever the store kept. */
  private lockedHeld: string | null = null;

  private hold(account: string, rec: AskRecord): void {
    this.held.set(account, { wrongTries: rec.wrongTries, notice: rec.notice, masterPasswordOnly: rec.masterPasswordOnly });
  }

  /**
   * A new worker life starts its version above every version an earlier one handed out: each is written before it is
   * handed out ([keep]). Reading it writes nothing, so a life that never answers askState leaves nothing behind.
   */
  private start(): Promise<void> {
    this.started ??= (async () => {
      const kept = await this.read(ASK_VERSION_KEY);
      const floor = typeof kept === "number" && Number.isFinite(kept) && kept > 0 ? Math.floor(kept) : 0;
      this.kept = Math.max(this.kept, floor);
      this.version = Math.max(this.version, floor) + 1;
    })();
    return this.started;
  }

  /** A change: the version rises in memory; it is written once it is handed out. */
  private async changed(): Promise<void> {
    await this.start();
    this.version += 1;
  }

  /** Write the version before [v] is handed out, one write at a time, so the kept version never goes back. */
  private keep(v: number): Promise<void> {
    this.keeping = this.keeping.then(async () => {
      if (this.kept >= v) return;
      const top = this.version;
      await this.write(ASK_VERSION_KEY, top);
      this.kept = Math.max(this.kept, top);
    });
    return this.keeping;
  }

  /**
   * [account]'s record: the stored one (one that cannot be read is [unreadableAskRecord]), with the larger count and
   * either flag of what this worker life holds in memory.
   */
  private async record(account: string): Promise<AskRecord> {
    let rec: AskRecord;
    try {
      rec = readAskRecord(await this.deps.store.read(askRecordKey(account)));
    } catch {
      rec = unreadableAskRecord();
    }
    const h = this.held.get(account);
    if (h !== undefined) {
      rec.wrongTries = Math.max(rec.wrongTries, h.wrongTries);
      rec.notice = rec.notice || h.notice;
      rec.masterPasswordOnly = rec.masterPasswordOnly || h.masterPasswordOnly;
    }
    return rec;
  }

  private async lockedAccount(): Promise<string | null> {
    const v = await this.read(ASK_LOCKED_ACCOUNT_KEY);
    return typeof v === "string" && v !== "" ? v : this.lockedHeld;
  }

  private graceOpen(account: string): boolean {
    return this.graceUntil !== null && this.graceAccount === account && this.deps.monoNow() < this.graceUntil;
  }

  private endGrace(): void {
    this.graceUntil = null;
    this.graceAccount = null;
  }

  /** Drop the ask on show, if any: its waiting action hears no. */
  private drop(): boolean {
    const w = this.waiting;
    if (w === null) return false;
    this.waiting = null;
    w.settle(false);
    return true;
  }

  /**
   * Put an ask on show in the place of any earlier one; resolves true at the yes, false when it ends otherwise. While
   * an answer to the ask on show is being checked, nothing takes its place: the later request hears no at once.
   */
  private place(use: AskUse | "setting-off", itemId: string | null, account: string): Promise<boolean> {
    if (this.checking && this.waiting !== null) return Promise.resolve(false);
    return new Promise<boolean>((resolve) => {
      this.drop();
      this.waiting = { use, itemId, account, settle: resolve };
      this.waitMono = null;
      void this.changed();
    });
  }

  /** Whether an answer must wait now. */
  private mustWait(): boolean {
    return this.waitMono !== null && this.deps.monoNow() < this.waitMono;
  }

  /** Take no answer for [ASK_WAIT_MS] from now. */
  private holdAnswers(): void {
    this.waitMono = this.deps.monoNow() + ASK_WAIT_MS;
    void this.changed();
  }

  /** The wall-clock time (unix milliseconds) when the next answer is taken, or null when one is taken now. */
  private waitUntil(): number | null {
    if (this.waitMono === null) return null;
    const left = this.waitMono - this.deps.monoNow();
    return left > 0 ? Date.now() + Math.ceil(left) : null;
  }

  /**
   * True when a show or copy of [account] goes on with no ask: inside the grace or with the setting off. It never puts
   * an ask on show (the one-time code chips' ticker reads this; only a press asks).
   */
  async passesWithoutAsk(account: string): Promise<boolean> {
    if (!(await this.record(account)).askAgainOn) return true;
    return this.graceOpen(account);
  }

  /**
   * The gate before a show or copy of [itemId] for [account]: true at once inside the grace or with the setting off;
   * otherwise the ask goes on show and the answer is the yes (true), or false after a cancel, a lock, a sign-out, the
   * lock of five wrong answers, or a later ask in its place.
   */
  async pass(account: string, use: AskUse, itemId: string | null): Promise<boolean> {
    if (!(await this.record(account)).askAgainOn) return true;
    if (this.graceOpen(account)) return true;
    return this.place(use, itemId, account);
  }

  /** The askState answer. [account] is the signed-in account, null while locked (then the account the ask locked). */
  async state(account: string | null): Promise<AskStateAnswer> {
    await this.start();
    // The version is taken before what it stands for is read: a change while it is read only makes the next poll redraw.
    const version = this.version;
    await this.keep(version);
    const named = account ?? (await this.lockedAccount());
    const rec = named === null ? readAskRecord(undefined) : await this.record(named);
    const w = this.waiting;
    return {
      ask: w !== null && account !== null && w.account === account ? { use: w.use, itemId: w.itemId, wrongTries: rec.wrongTries, waitUntil: this.waitUntil() } : null,
      askAgainOn: rec.askAgainOn,
      notice: rec.notice ? "ask-locked-after-wrong-answers" : null,
      version,
      masterPasswordOnly: rec.masterPasswordOnly,
    };
  }

  /**
   * An answer with the master password from [account]'s popup. With no ask of that account on show nothing is checked
   * or counted ("wrong"). A yes opens the grace and lets the waiting action go on; a wrong answer is counted, and the
   * fifth locks the vault with the notice and master-password-only. "wait": it could not be checked now (not counted).
   */
  async answer(account: string | null, password: string): Promise<AskAnswer> {
    const w = this.waiting;
    if (w === null || account === null || w.account !== account) return "wrong";
    if (this.mustWait()) return "wait";
    if (this.checking) {
      this.holdAnswers();
      return "wait";
    }
    this.checking = true;
    let verdict: AskCheck;
    try {
      verdict = await this.deps.check(password);
    } catch {
      verdict = "unavailable";
    } finally {
      this.checking = false;
    }
    if (this.waiting !== w) return "wrong"; // ended while it was checked: nothing opens, nothing is counted
    if (verdict === "unavailable") {
      this.holdAnswers();
      return "wait";
    }
    if (verdict === "ok") {
      this.waiting = null;
      this.graceUntil = this.deps.monoNow() + ASK_GRACE_MS;
      this.graceAccount = account;
      w.settle(true);
      await this.changed();
      return "ok";
    }
    await this.countWrong(account);
    return "wrong";
  }

  /**
   * The counted check of a master password [account]'s person typed for one request outside the popup (a site's
   * passkey request, in andvari's passkey prompt): the same check as [answer] and the same count, with no ask on show,
   * no grace opened or read, and
   * the setting not read. "ok": the right one (nothing else changes). "wrong": counted. "locked": counted, and it was
   * the fifth, which locked the vault as [answer]'s fifth does. "wait": not checked now (another answer is being
   * checked, answers are held, or the check could not run); never counted.
   */
  async checkCounted(account: string, password: string): Promise<"ok" | "wrong" | "wait" | "locked"> {
    if (this.mustWait() || this.checking) return "wait";
    this.checking = true;
    let verdict: AskCheck;
    try {
      verdict = await this.deps.check(password);
    } catch {
      verdict = "unavailable";
    } finally {
      this.checking = false;
    }
    if (verdict === "unavailable") return "wait";
    if (verdict === "ok") return "ok";
    return (await this.countWrong(account)) ? "locked" : "wrong";
  }

  /** One wrong answer of [account] counted; the fifth locks the vault with the notice and master-password-only (true). */
  private async countWrong(account: string): Promise<boolean> {
    const rec = await this.record(account);
    rec.wrongTries += 1;
    if (rec.wrongTries < ASK_LOCK_AFTER) {
      this.hold(account, rec);
      await this.write(askRecordKey(account), rec);
      await this.changed();
      return false;
    }
    rec.notice = true;
    rec.masterPasswordOnly = true;
    this.hold(account, rec);
    this.lockedHeld = account;
    await this.write(askRecordKey(account), rec);
    await this.write(ASK_LOCKED_ACCOUNT_KEY, account);
    this.endGrace();
    this.drop();
    await this.changed();
    await this.deps.lockVault();
    return true;
  }

  /** Turn the ask away: it goes, and its waiting action hears no. */
  cancel(): boolean {
    if (this.drop()) void this.changed();
    return true;
  }

  /**
   * The setting of [account]: on at once (the grace ends, and only a waiting setting-off ask is dropped); off only
   * after a yes to its own ask, asked even inside the grace (false after a cancel, the setting stays on).
   */
  async setAskAgain(account: string | null, on: boolean): Promise<boolean> {
    if (account === null) return false;
    if (on) {
      const rec = await this.record(account);
      if (!rec.askAgainOn) {
        rec.askAgainOn = true;
        await this.write(askRecordKey(account), rec);
      }
      this.endGrace();
      if (this.waiting?.use === "setting-off") this.drop();
      await this.changed();
      return true;
    }
    if (!(await this.record(account)).askAgainOn) return true;
    if (!(await this.place("setting-off", null, account))) return false;
    const rec = await this.record(account);
    rec.askAgainOn = false;
    await this.write(askRecordKey(account), rec);
    await this.changed();
    return true;
  }

  /** A lock, a sign-out or a switch: the grace ends and an ask on show is dropped for good (not resumed at an unlock). */
  endLife(): void {
    this.endGrace();
    this.drop();
    void this.changed();
  }

  /** A correct master-password unlock of [account]: its count, its notice and master-password-only are cleared. */
  async clearAfterPasswordUnlock(account: string): Promise<void> {
    this.held.delete(account);
    if (this.lockedHeld === account) this.lockedHeld = null;
    const rec = await this.record(account);
    const lockedHere = (await this.lockedAccount()) === account;
    if (rec.wrongTries === 0 && !rec.notice && !rec.masterPasswordOnly && !lockedHere) return;
    rec.wrongTries = 0;
    rec.notice = false;
    rec.masterPasswordOnly = false;
    await this.write(askRecordKey(account), rec);
    if (lockedHere) await this.write(ASK_LOCKED_ACCOUNT_KEY, null);
    await this.changed();
  }

  /** Whether [account]'s next unlock is by master password only (its quick unlock is refused, [quickUnlockAllowedAfterAsk]). */
  async masterPasswordOnly(account: string): Promise<boolean> {
    return (await this.record(account)).masterPasswordOnly;
  }
}
