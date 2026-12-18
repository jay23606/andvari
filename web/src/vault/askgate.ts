import { browserStorage, type KeyValue, memoryStorage } from "../api/devicesecret";
import type { AskAnswer, AskGate, AskNotice, AskState, SecretField, SecretUse } from "./store";

/**
 * The ask before showing or copying a secret on the web vault, the same as the desktop app's: a yes opens a grace of
 * 30 seconds for this tab only, ended by whichever of performance.now and Date.now passes 30 seconds first (so a sleep
 * never stretches it), kept in memory and never stored. The setting
 * "ask again" is kept per account in this browser only (never synced or sent) and reads on unless it was turned off
 * here; turning it off is asked first. Wrong answers are counted per account in this browser, over every tab, reload
 * and restart, for every ask of the session (the export's included) and the Settings re-check; the fifth locks every open tab of the account in
 * this browser and leaves a notice for the lock screen. Only a way in where the typed master password opened the
 * account's keys on this device (an unlock, a sign-in with the password) clears count and notice. A kept count that
 * cannot be read or parsed counts as one short of the lock, and a kept notice that cannot be read counts as the lock,
 * as on the phones and the desktop; this page also holds the count and the lock in memory, so a write the browser loses
 * never sets them back. The password is checked on this device by the account's own check, never by the server.
 */

/** How long a yes lets shows and copies through without a new ask, in this tab. */
export const ASK_GRACE_MS = 30_000;
/** The wrong answers, counted per account in this browser, that lock every tab of the account. */
export const ASK_LOCK_AFTER = 5;

const NOTICE: AskNotice = "ask-locked-after-wrong-answers";
const WRONG_PREFIX = "andvari-ask-wrong:";
const NOTICE_PREFIX = "andvari-ask-notice:";
const SETTING_PREFIX = "andvari-ask-setting:";

/** The browser's key of the ask-again setting of [userId] (its value holds no secret). */
export function askSettingKey(userId: string): string {
  return SETTING_PREFIX + userId;
}

/** How the gate reads one value after a yes; the store's own reader, which asks nothing. */
export interface AskReader {
  /** The value of [field] of the item, or null when the item or the field is gone. */
  secret(itemId: string, field: SecretField): string | null;
  /** The password of the earlier version [rev] of the item, or null when it is not one of the item's versions. */
  versionPassword(itemId: string, vaultId: string, rev: number): string | null;
}

/** The account's own check of the master password, on this device: the one the export's ask runs (export/exportask.ts askCheckOf). */
export type AskCheck = (password: string) => Promise<"proven" | "wrong_password" | "unchecked">;

/**
 * What one browser keeps for the ask, shared by its tabs: the kept values (count, notice, setting) and the word that an
 * account's ask locked, heard by every gate of this browser (in this page at once; in other tabs by the storage event
 * of the notice, which the browser delivers to every other tab and never to the one that wrote it).
 */
export interface AskPlace {
  readonly kept: KeyValue;
  /** Tells every gate of this browser that the ask of [userId] locked. */
  tell(userId: string): void;
  /** Hears that word; returns the unsubscribe. */
  hear(listener: (userId: string) => void): () => void;
}

class Place implements AskPlace {
  private readonly listeners = new Set<(userId: string) => void>();

  constructor(readonly kept: KeyValue) {}

  tell(userId: string): void {
    for (const l of [...this.listeners]) l(userId);
  }

  hear(listener: (userId: string) => void): () => void {
    this.listeners.add(listener);
    return () => void this.listeners.delete(listener);
  }
}

const places = new WeakMap<KeyValue, AskPlace>();

/** The place of the browser whose kept values are [kept]: one per [kept], so every tab over it shares one. */
export function askPlaceOf(kept: KeyValue): AskPlace {
  let p = places.get(kept);
  if (p === undefined) {
    p = new Place(kept);
    places.set(kept, p);
  }
  return p;
}

/**
 * [kept], with what it refuses to keep held in this page's memory instead: a browser whose storage is unavailable
 * still counts wrong answers for as long as the page lives.
 */
export function keptWithFallback(kept: KeyValue): KeyValue {
  const memory = memoryStorage();
  return {
    get: (k) => kept.get(k) ?? memory.get(k),
    set: (k, v) => {
      kept.set(k, v);
      if (kept.get(k) === v) memory.remove(k);
      else memory.set(k, v);
    },
    remove: (k) => {
      kept.remove(k);
      memory.remove(k);
    },
  };
}

let browserPlace: AskPlace | null = null;

/** This browser's place: its localStorage (held in memory where it refuses), heard across tabs by the storage event. */
export function browserAskPlace(): AskPlace {
  if (browserPlace !== null) return browserPlace;
  const place = askPlaceOf(keptWithFallback(browserStorage));
  if (typeof window !== "undefined" && typeof window.addEventListener === "function") {
    window.addEventListener("storage", (e: StorageEvent) => {
      if (e.key !== null) askStorageHeard(place, e.key, e.newValue);
    });
  }
  browserPlace = place;
  return place;
}

/** What ends the grace of each gate over a place, by account: the gates register themselves. */
const graceEnders = new WeakMap<AskPlace, Set<(userId: string) => void>>();

function graceEndersOf(place: AskPlace): Set<(userId: string) => void> {
  let s = graceEnders.get(place);
  if (s === undefined) {
    s = new Set();
    graceEnders.set(place, s);
  }
  return s;
}

/**
 * Another tab of this browser changed the kept value [key] of the ask to [newValue] (the browser's storage event, which
 * never reaches the tab that wrote it): a notice kept is the account's lock; a notice or count taken away goes from this
 * page's memory too; the setting turned on (its kept "off" taken away) ends every grace of the account in this page.
 */
export function askStorageHeard(place: AskPlace, key: string, newValue: string | null): void {
  if (key.startsWith(NOTICE_PREFIX)) {
    const userId = key.slice(NOTICE_PREFIX.length);
    if (newValue !== null) place.tell(userId);
    // Another tab's master-password way in took the notice away: this page's held lock goes with it.
    else heldOf(place).locked.delete(userId);
  } else if (key.startsWith(WRONG_PREFIX) && newValue === null) {
    heldOf(place).tries.delete(key.slice(WRONG_PREFIX.length));
  } else if (key.startsWith(SETTING_PREFIX) && newValue === null) {
    const userId = key.slice(SETTING_PREFIX.length);
    for (const end of [...graceEndersOf(place)]) end(userId);
  }
}

/** What locks each gate over a place as the lock given in this page, by account: the gates register themselves. */
const pageLockers = new WeakMap<AskPlace, Set<(userId: string) => void>>();

function pageLockersOf(place: AskPlace): Set<(userId: string) => void> {
  let s = pageLockers.get(place);
  if (s === undefined) {
    s = new Set();
    pageLockers.set(place, s);
  }
  return s;
}

/**
 * One more wrong answer to a check of the master password of [userId] in the browser of [place]: the one count every
 * check of the account shares (every ask of the session, the export's included, and the Settings re-check). Read, add
 * one and write under the account's Web Lock, so tabs never count over each other; the count this page reached is held
 * in memory too, so a write the browser refuses never sets it back. At the fifth the account locks: the notice is kept
 * (held in memory where the browser refuses it) and every gate of the account over [place] hears the lock. [here] is the
 * gate the answer was given to, which hears it as given in this page; a check with no gate of its own (the Settings
 * re-check) passes none, and then every gate of this page over [place] hears it so. Answers the count reached.
 */
export async function countWrongAnswer(place: AskPlace, userId: string, here?: () => void): Promise<number> {
  const n = await underCountLock(userId, () => {
    const next = wrongCount(place, userId) + 1;
    heldOf(place).tries.set(userId, next);
    try {
      place.kept.set(WRONG_PREFIX + userId, String(next));
    } catch {
      // A write the browser refuses: the count stays held in this page's memory, so it is not set back.
    }
    return next;
  });
  if (n >= ASK_LOCK_AFTER) {
    heldOf(place).locked.add(userId);
    try {
      place.kept.set(NOTICE_PREFIX + userId, NOTICE);
    } catch {
      // A write the browser refuses: the lock stays held in this page's memory.
    }
    if (here !== undefined) here();
    else for (const lock of [...pageLockersOf(place)]) lock(userId);
    place.tell(userId);
  }
  return n;
}

/** The name of the browser's Web Lock under which the wrong answers of [userId] are counted. */
function countLockName(userId: string): string {
  return "andvari-ask-count:" + userId;
}

/** Runs [count] under the account's Web Lock where the browser has one, so two tabs never count over each other. */
function underCountLock(userId: string, count: () => number): Promise<number> {
  const locks = typeof navigator !== "undefined" ? (navigator as { locks?: Pick<LockManager, "request"> }).locks : undefined;
  if (locks === undefined || typeof locks.request !== "function") return Promise.resolve(count());
  return locks.request(countLockName(userId), async () => count()) as unknown as Promise<number>;
}

/** What this page holds in memory for the ask, by account: the count it last reached and the lock it heard. */
interface Held {
  readonly tries: Map<string, number>;
  readonly locked: Set<string>;
}

const held = new WeakMap<AskPlace, Held>();

function heldOf(place: AskPlace): Held {
  let h = held.get(place);
  if (h === undefined) {
    h = { tries: new Map(), locked: new Set() };
    held.set(place, h);
  }
  return h;
}

/** The kept text of [key]; null when nothing is kept, undefined when it cannot be read. */
function readKept(place: AskPlace, key: string): string | null | undefined {
  try {
    return place.kept.get(key);
  } catch {
    return undefined;
  }
}

/**
 * The wrong answers counted for [userId]: the kept count, or one short of the lock when it cannot be read or parsed,
 * and never less than the count this page reached.
 */
function wrongCount(place: AskPlace, userId: string): number {
  const text = readKept(place, WRONG_PREFIX + userId);
  let stored: number;
  if (text === null) stored = 0;
  else if (text !== undefined && /^\d+$/.test(text) && Number.isSafeInteger(Number(text))) stored = Number(text);
  else stored = ASK_LOCK_AFTER - 1;
  return Math.max(stored, heldOf(place).tries.get(userId) ?? 0);
}

/**
 * The lock screen's notice for [userId] in the browser of [place], readable before any unlock; null when none. Any
 * kept value, or one that cannot be read, is the notice, and so is a lock this page heard.
 */
export function askNoticeFor(place: AskPlace, userId: string): AskNotice | null {
  if (heldOf(place).locked.has(userId)) return NOTICE;
  return readKept(place, NOTICE_PREFIX + userId) === null ? null : NOTICE;
}

/**
 * A way in where the typed master password of [userId] opened the account's keys on this device: the count of wrong
 * answers and the notice go, the ones this page holds included.
 */
export function askPasswordUnlocked(place: AskPlace, userId: string): void {
  const h = heldOf(place);
  h.tries.delete(userId);
  h.locked.delete(userId);
  place.kept.remove(WRONG_PREFIX + userId);
  place.kept.remove(NOTICE_PREFIX + userId);
}

function settingOn(place: AskPlace, userId: string): boolean {
  const text = place.kept.get(askSettingKey(userId));
  if (text === null) return true;
  try {
    const v: unknown = JSON.parse(text);
    // Anything but the kept "off" reads on: an unreadable setting never turns the ask off.
    return !(typeof v === "object" && v !== null && (v as { on?: unknown }).on === false);
  } catch {
    return true;
  }
}

interface Waiting {
  readonly give: () => string | null;
  readonly resolve: (value: string | null) => void;
}

const gates = new WeakMap<object, WebAskGate>();

/** Binds [session] (the unlocked session's store) to its gate, so the export's ask counts with the gate. */
export function registerAskSession(session: object, gate: WebAskGate): void {
  gates.set(session, gate);
}

/** The gate of [session], or null for a session that has none (then the export counts on its own). */
export function askGateOfSession(session: object): WebAskGate | null {
  return gates.get(session) ?? null;
}

export class WebAskGate implements AskGate {
  private shown: AskState = null;
  private waiting: Waiting | null = null;
  /** When the grace ends, on performance.now; null when none is open. */
  private graceEnds: number | null = null;
  /** When the grace ends on the wall clock (Date.now), which keeps counting while the device sleeps. */
  private graceEndsWall = 0;
  private ended = false;
  private locked: boolean;
  private checking: Promise<unknown> = Promise.resolve();
  private readonly listeners = new Set<() => void>();
  private readonly lockListeners = new Set<(fromHere: boolean) => void>();
  private readonly unhear: () => void;
  private readonly endGraceOf = (userId: string): void => {
    if (userId === this.userId) this.graceEnds = null;
  };
  private readonly lockFromPage = (userId: string): void => {
    if (userId === this.userId) this.lockHere(true);
  };

  constructor(
    private readonly place: AskPlace,
    private readonly userId: string,
    private readonly check: AskCheck,
    private readonly read: AskReader,
  ) {
    // A tab opened while the notice is kept (a reload after the lock) hands nothing over until a master-password unlock.
    this.locked = askNoticeFor(place, userId) !== null;
    this.unhear = place.hear((u) => {
      if (u === this.userId) this.lockHere(false);
    });
    graceEndersOf(place).add(this.endGraceOf);
    pageLockersOf(place).add(this.lockFromPage);
  }

  get ask(): AskState {
    return this.shown;
  }

  get notice(): AskNotice | null {
    return askNoticeFor(this.place, this.userId);
  }

  get askAgainOn(): boolean {
    return settingOn(this.place, this.userId);
  }

  /** Whether this tab heard the lock of its account after the fifth wrong answer (here or in another tab). */
  get lockHeard(): boolean {
    return this.locked;
  }

  /** Whether nothing may be asked or handed over: the store is closed, or the account's ask locked. */
  get refusing(): boolean {
    return this.ended || this.locked;
  }

  subscribe(listener: () => void): () => void {
    this.listeners.add(listener);
    return () => void this.listeners.delete(listener);
  }

  /**
   * Calls [listener] once when this tab hears the lock of its account; returns the unsubscribe. [fromHere] is true when
   * the fifth wrong answer was given to this gate (this tab then locks the vault and brings the other tabs along), false
   * when the lock was heard from another tab or another gate.
   */
  onAskLock(listener: (fromHere: boolean) => void): () => void {
    this.lockListeners.add(listener);
    return () => void this.lockListeners.delete(listener);
  }

  requestSecret(itemId: string, field: SecretField, use: SecretUse): Promise<string | null> {
    return this.request(use, itemId, () => this.read.secret(itemId, field));
  }

  /**
   * The history's Show of one earlier version: asked as {@link requestSecret} is; the password of version [rev] once
   * after the yes, null after a cancel, a lock, a later request, or when [rev] is not one of the item's versions.
   */
  requestVersionPassword(itemId: string, vaultId: string, rev: number, use: SecretUse): Promise<string | null> {
    return this.request(use, itemId, () => this.read.versionPassword(itemId, vaultId, rev));
  }

  /**
   * The ask before a road that hands out a whole file of [itemId] (a download): asked as {@link requestSecret} is, but
   * it hands out no value itself. True once the gate opens now (after the yes, or with no ask due); false after a
   * cancel, a lock, a later request, or while the gate refuses. The caller then takes the file through the store's own
   * gated road, which checks the gate again.
   */
  requestOpen(itemId: string, use: SecretUse): Promise<boolean> {
    return this.request(use, itemId, () => "").then((v) => v !== null && this.opensNow());
  }

  answerAsk(password: string): Promise<AskAnswer> {
    const run = this.checking.then(() => this.answerNow(password));
    this.checking = run.catch(() => undefined);
    return run;
  }

  cancelAsk(): void {
    this.endWaiting();
    this.changed();
  }

  async setAskAgain(on: boolean): Promise<void> {
    if (this.refusing) return;
    if (on) {
      this.place.kept.remove(askSettingKey(this.userId));
      this.graceEnds = null;
      if (this.shown?.use === "setting-off") this.endWaiting();
      this.changed();
      return;
    }
    if (!this.askAgainOn) return;
    await new Promise<void>((resolve) => {
      this.put({ use: "setting-off", itemId: null }, () => {
        this.place.kept.set(askSettingKey(this.userId), JSON.stringify({ on: false }));
        return null;
      }, () => resolve());
    });
  }

  /** The export's wrong answer, counted with every other ask's: "locked" when it was the fifth. */
  async countExportWrong(): Promise<"wrong" | "locked"> {
    if ((await this.countWrong()) >= ASK_LOCK_AFTER) return "locked";
    this.changed();
    return "wrong";
  }

  /** The wrong answers counted for the account in this browser. */
  wrongAnswers(): number {
    return wrongCount(this.place, this.userId);
  }

  /** The store's session ended (a lock or a sign-out): the grace and any waiting ask end, and nothing opens again. */
  endAtLock(): void {
    this.ended = true;
    this.graceEnds = null;
    this.unhear();
    graceEndersOf(this.place).delete(this.endGraceOf);
    pageLockersOf(this.place).delete(this.lockFromPage);
    this.endWaiting();
    this.changed();
  }

  /**
   * Whether a road of the store that hands out a whole item, a version or a file may hand it out now, with no ask: the
   * setting is off or this tab's grace is open, and the gate neither ended nor locked. Such a road asks nothing itself.
   */
  opensNow(): boolean {
    return !this.refusing && (!this.askAgainOn || this.inGrace());
  }

  private inGrace(): boolean {
    // Whichever clock passes the end first ends it: a sleep that holds the monotonic clock still never stretches a yes.
    return this.graceEnds !== null && performance.now() < this.graceEnds && Date.now() < this.graceEndsWall;
  }

  private openGrace(): void {
    this.graceEnds = performance.now() + ASK_GRACE_MS;
    this.graceEndsWall = Date.now() + ASK_GRACE_MS;
  }

  private request(use: SecretUse, itemId: string, give: () => string | null): Promise<string | null> {
    if (this.refusing) return Promise.resolve(null);
    if (!this.askAgainOn || this.inGrace()) return Promise.resolve(give());
    return new Promise<string | null>((resolve) => this.put({ use, itemId }, give, resolve));
  }

  /** Puts an ask on show; a later request takes the place of an earlier one, which hears null. */
  private put(what: { use: SecretUse | "setting-off"; itemId: string | null }, give: () => string | null, resolve: (value: string | null) => void): void {
    this.endWaiting();
    this.waiting = { give, resolve };
    this.shown = { use: what.use, itemId: what.itemId, wrongTries: this.wrongAnswers(), waitUntil: null };
    this.changed();
  }

  private async answerNow(password: string): Promise<AskAnswer> {
    const w = this.waiting;
    if (this.refusing || w === null) return "wrong";
    const checked = await this.check(password);
    // A session that cannot check the password lets nothing through, and the answer is not counted: its own answer,
    // never a wrong one, since the password was not judged.
    if (checked === "unchecked") return "unchecked";
    if (checked === "wrong_password") {
      // The fifth wrong answer locked the account inside the count (countWrongAnswer).
      if ((await this.countWrong()) < ASK_LOCK_AFTER && this.waiting === w && this.shown !== null) this.shown = { ...this.shown, wrongTries: this.wrongAnswers() };
      this.changed();
      return "wrong";
    }
    if (this.refusing || this.waiting !== w || this.shown === null) return "ok";
    const forSetting = this.shown.use === "setting-off";
    this.waiting = null;
    this.shown = null;
    // The grace covers shows and copies, never the setting.
    if (!forSetting) this.openGrace();
    let value: string | null = null;
    try {
      value = w.give();
    } finally {
      w.resolve(value);
      this.changed();
    }
    return "ok";
  }

  /**
   * One more wrong answer given to this gate, in the account's one count ({@link countWrongAnswer}); at the fifth this
   * gate hears the lock as given here, and every other gate of the account as not.
   */
  private countWrong(): Promise<number> {
    return countWrongAnswer(this.place, this.userId, () => this.lockHere(true));
  }

  private lockHere(fromHere: boolean): void {
    if (this.locked) return;
    this.locked = true;
    this.graceEnds = null;
    this.endWaiting();
    for (const l of [...this.lockListeners]) l(fromHere);
    this.changed();
  }

  private endWaiting(): void {
    const w = this.waiting;
    this.waiting = null;
    this.shown = null;
    w?.resolve(null);
  }

  private changed(): void {
    for (const l of [...this.listeners]) l();
  }
}

/** The real gate of [store], or null where it has the stub or none. */
export function webAskGateOf(store: { readonly askGate?: AskGate } | null | undefined): WebAskGate | null {
  const g = store?.askGate;
  return g instanceof WebAskGate ? g : null;
}
