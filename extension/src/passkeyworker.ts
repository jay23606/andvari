/**
 * The worker's side of the passkey relay: every page request the relay hands it, from the first word to the end.
 * background.ts makes one and gives it what it needs of the worker ([PasskeyWorkerDeps]); nothing here reads chrome or
 * the vault directly.
 *
 * - The first word ([take]) is decided from the request, the browser-set sender and this worker's memory alone, never
 *   the vault, so a locked vault and an open one show the page the same thing up to the prompt: "not mine"
 *   (passkeysite.ts did not take it, or its page already handed it on), "taken", or NotAllowedError for a second
 *   request of a document whose first one waits (as the browser itself refuses it) and for a fourth waiting request
 *   of one tab.
 * - The end goes on the runtime port the relay opened for that request (its name carries the request's token, and its
 *   browser-set sender must be the request's): only the document that asked hears it, with documentIds or without,
 *   and that port closing is the page stopping to wait. No prompt opens for a request before its own port is there,
 *   and a request whose port closed before its message came is not taken.
 * - One prompt at a time: the requests of other documents wait, first in first out. The one prompt call per request
 *   ([PromptCall]); a locked vault first gets a locked call, the request's own call follows in the same window once
 *   the vault is open (the worker believes the vault, never the answer); a sign-in no passkey fits gets no call.
 * - The answers: deny hands the request on to the browser's own function, in every state; timeout (and a closed
 *   window) refuses it; allow is the consent only on a request's own call, and only under the session that call was
 *   made under. Where the site asks for verification the allow carries the master password, checked through the
 *   counted check of the ask before showing: a wrong one is counted and asked again in the same window, the fifth
 *   locks andvari and refuses the site. The master password typed in this request's own prompt to unlock andvari is
 *   its verification (a quick unlock is not, nor an unlock typed anywhere else).
 * - The ends: a request ends when its page stops waiting, when its own time runs out (the page is refused and the
 *   window says the site stopped waiting), and at a lock or a sign-out ([locked]: refused, the window closes with
 *   nothing said); the next request is then served, whatever the window of the one that ended does. Before every read
 *   of the vault, a session past its lock deadline is locked ([PasskeyWorkerDeps.due]).
 * - The server first: a create answers the site only once the server holds the new passkey; anything else refuses
 *   the site and keeps nothing on this device (where the answer to a put that replaces a held passkey was lost, the
 *   window says andvari cannot tell whether it was replaced). While the passkey is with the server nothing but the server's answer
 *   ends the request: its own time stops, and a page that leaves meanwhile is told of in the window.
 */
import type { SiteRequest, SenderLike } from "./passkeysite.ts";
import { clientDataJsonOf, promptLine, siteRequestOf } from "./passkeysite.ts";
import { REQUEST_PORT_PREFIX, type PasskeyRefusal } from "./passkeywire.ts";
import { isExtensionPageSender } from "./sendergate.ts";
import {
  authenticationResponseJson,
  clientDataHash,
  passkeyCandidates,
  passkeyCreate,
  passkeyCreatePrecheck,
  passkeyGet,
  registrationResponseJson,
  type PasskeyCreateOutcome,
  type PasskeyCreateRequest,
  type PasskeyGetRequest,
  type PasskeyKeyRecord,
} from "./passkey.ts";

/** The one prompt call the window is handed for a request. */
export type PromptCall = {
  site: string;
  rpId: string;
  kind: "create" | "signIn";
  accountName: string | null;
  candidates: { ref: unknown; accountName: string }[];
  excluded: boolean;
  verify: boolean;
  locked: boolean;
};

/** The window's answer to one call. */
export type PromptAnswer = { kind: "allow"; choice: unknown; masterPassword?: string } | { kind: "unlocked" } | { kind: "deny" } | { kind: "timeout" };

/**
 * The window's last state. savedSiteGone and replacedSiteGone: the page stopped waiting while the server took the new
 * passkey, which is kept (in a new login, or replacing the passkey the login held). cannotTell: the answer to the put
 * that replaces a held passkey was lost, so andvari cannot tell whether the server holds the new one; the site is
 * refused. locked: andvari locked or signed out while the question stood; the site is refused.
 */
export type PromptEnd = "saved" | "replaced" | "notSaved" | "siteGone" | "lockedAfterWrong" | "savedSiteGone" | "replacedSiteGone" | "cannotTell" | "locked";

/** One prompt window for one request (or the tests' stand-in for it). */
export interface PromptWindow {
  /** One call; resolves with the person's answer, timeout when the window closed. */
  ask(call: PromptCall): Promise<PromptAnswer>;
  /** The window's last state. */
  end(end: PromptEnd, site: string): void;
  /**
   * Done with the window. [handOn]: the request goes on to the browser, so the page's window gets the focus back.
   * [remove]: the request ended on the person's own press (an answer that came from the window, with no last state
   * told since), so the window this request opened is removed; otherwise it stays until the person's own press.
   */
  close(handOn: boolean, remove: boolean): Promise<void>;
  /** Whether an unlock typed in the page [by] ([PasskeyWorkerDeps.unlocks]) was typed in this window. */
  unlockedHere(by: unknown): boolean;
}

/** Where the master password that opened a session was typed: this extension's passkey prompt page (in the window
 *  [windowId]), or another page of ours. */
export type UnlockTypedIn = { promptPage: boolean; windowId: number | null };

/** Where the unlock [sender] sent was typed: the passkey prompt page when [sender] is one of this extension's pages
 *  ([extensionBase]) at [promptPageUrl], with the window the browser says the page is in. */
export function unlockTypedIn(sender: { url?: string; origin?: string; tab?: { windowId?: number } } | undefined, extensionBase: string, promptPageUrl: string): UnlockTypedIn {
  const promptPage = isExtensionPageSender(sender, extensionBase) && (sender?.url ?? "").startsWith(promptPageUrl);
  return { promptPage, windowId: typeof sender?.tab?.windowId === "number" ? sender.tab.windowId : null };
}

/**
 * Where the master password of a sign-in attempt was typed, for the session that very attempt opens. Each master
 * password sent is one attempt, numbered by the caller; a newer one replaces the note of the one before. The two-step
 * code adds no note: the session it opens takes the note of the attempt that sent the password.
 */
export class UnlockNotes {
  private last: { attempt: number; from: UnlockTypedIn } | null = null;
  /** The master password of attempt [attempt] was sent from [from]. */
  sent(attempt: number, from: UnlockTypedIn): void {
    this.last = { attempt, from: { ...from } };
  }
  /** Where the password of [attempt] was typed, for the session it opened (directly, or through its two-step code);
   *  null when another password was sent since. */
  opened(attempt: number): UnlockTypedIn | null {
    return this.last !== null && this.last.attempt === attempt ? { ...this.last.from } : null;
  }
}

/** The prompt window's [PromptWindow.unlockedHere]: [by] was typed in the passkey prompt page of the window [windowId]. */
export function typedInWindow(by: unknown, windowId: number | null): boolean {
  const n = by as { promptPage?: unknown; windowId?: unknown } | null;
  return n !== null && typeof n === "object" && n.promptPage === true && windowId !== null && n.windowId === windowId;
}

/** A passkey of the personal vault as the worker holds it, closed: its record carries no private key. */
export type HeldPasskey = { itemId: string; userName: string; record: PasskeyKeyRecord };

/** The open vault, as the relay uses it. */
export interface PasskeyVault {
  /** The account (the session's user id). */
  readonly account: string;
  /** The personal vault's passkeys, closed. */
  held(): HeldPasskey[];
  /** [itemId]'s passkey with its private key, opened for one signature (the caller wipes it), or null. */
  open(itemId: string): PasskeyKeyRecord | null;
  /** The server first: the new passkey sent, in a new login or in the login holding this account's passkey at this
   *  site; "saved" or "replaced" once the server holds it, "cannotTell" when the answer to a replacing put was lost,
   *  "notSaved" for anything else. Its private key is wiped. */
  save(made: Extract<PasskeyCreateOutcome, { kind: "created" }>, req: SiteRequest): Promise<"saved" | "replaced" | "notSaved" | "cannotTell">;
}

/** How the counted check of a master password came out ("locked": it was the fifth wrong one). */
export type CheckVerdict = "ok" | "wrong" | "wait" | "locked";

/** A runtime port, as the worker uses it (chrome.runtime.Port's members). */
export type RequestPort = {
  name: string;
  sender?: SenderLike;
  postMessage(m: unknown): void;
  disconnect(): void;
  onDisconnect: { addListener(f: () => void): void };
};

export interface PasskeyWorkerDeps {
  /** The worker's load (the vault's state read), with a session past its lock deadline locked. */
  loaded(): Promise<void>;
  /** A session past its lock deadline is locked (the check every way into the worker makes before it serves). */
  due(): Promise<void>;
  /** The open vault, or null while locked. */
  vault(): PasskeyVault | null;
  /** The session now: a number that changes with every session (0 while locked), whether it was opened by the master
   *  password, and the page that typed it ([PromptWindow.unlockedHere] reads it), or null. */
  unlocks(): { seq: number; byPassword: boolean; by: unknown };
  /** Whether a locked call can be answered (an account andvari can unlock in the prompt). */
  canUnlock(): Promise<boolean>;
  /** The counted check of the master password of the open vault's account. */
  check(password: string): Promise<CheckVerdict>;
  /** A prompt window for [req]. */
  window(req: SiteRequest): PromptWindow;
  /** What andvari told the person about a passkey it made (the window's last state). */
  shown(credentialId: Uint8Array, end: "saved" | "replaced"): void;
  /** Runs [fn] after [ms]; returns its cancel. */
  timer(fn: () => void, ms: number): () => void;
  /** A fresh token (the candidates' refs). */
  token(): string;
}

/** The first word, the reply to the relay's message. */
export type FirstWord = { outcome: "notMine" } | { outcome: "taken" } | { outcome: "refused"; name: "NotAllowedError" };

/** How long one half of a request (its message, its port) waits for the other. */
export const PAIRING_WAIT_MS = 10_000;
/** How many requests of one tab may wait behind the one in the prompt. */
export const WAITING_PER_TAB = 3;
const TOKEN_RE = /^[0-9a-f]{32}$/;

type Final = { kind: "handOn" } | { kind: "refused"; name: PasskeyRefusal } | { kind: "credential"; credential: Record<string, unknown> } | { kind: "none" };

type Request = {
  site: SiteRequest;
  doc: string;
  port: RequestPort | null;
  gone: boolean;
  done: boolean;
  /** The passkey is with the server: only the server's answer ends the request. */
  saving: boolean;
  /** Called when the page stops waiting while a call is on show (the window says the site stopped waiting). */
  goneListeners: Set<() => void>;
  /** Called when a lock or a sign-out ends the request while a call is on show (the window says andvari locked). */
  lockListeners: Set<() => void>;
  /** The window's latest answer came from the person (not timeout), and no last state was told since. */
  pressed: boolean;
  /** Called at every change of the request's port, gone or done. */
  wakers: Set<() => void>;
  stopDeadline: () => void;
  stopPairing: () => void;
};

const NONE: Final = { kind: "none" };
const HAND_ON: Final = { kind: "handOn" };
const NOT_ALLOWED: Final = { kind: "refused", name: "NotAllowedError" };
const TIMEOUT: PromptAnswer = { kind: "timeout" };

function docKey(p: SiteRequest["place"]): string {
  return `${p.tabId}:${p.frameId}:${p.documentId ?? ""}`;
}

/** Whether a port's browser-set sender is the request's own document. */
function samePlace(sender: SenderLike | undefined, p: SiteRequest["place"]): boolean {
  if (sender?.tab?.id !== p.tabId || sender?.frameId !== p.frameId || sender?.origin !== p.origin) return false;
  const d = typeof sender.documentId === "string" && sender.documentId !== "" ? sender.documentId : null;
  return d === p.documentId;
}

export class PasskeyWorker {
  private readonly deps: PasskeyWorkerDeps;
  private readonly queue: Request[] = [];
  private active: Request | null = null;
  /** Requests whose port has not come yet, and ports whose request has not, by token. */
  private readonly unpairedRequests = new Map<string, Request>();
  private readonly unpairedPorts = new Map<string, { port: RequestPort; stop: () => void }>();
  /** Ports that closed before their request came (its page handed it on), by token, for the pairing wait. */
  private readonly closedPorts = new Map<string, () => void>();

  constructor(deps: PasskeyWorkerDeps) {
    this.deps = deps;
  }

  private live(): Request[] {
    const out = this.queue.filter((r) => !r.gone && !r.done);
    if (this.active !== null && !this.active.gone && !this.active.done) out.push(this.active);
    return out;
  }

  /** The first word to the relay's message [msg] from [sender]: from memory only. */
  take(msg: { kind?: unknown; options?: unknown; token?: unknown }, sender: SenderLike | undefined): FirstWord {
    const site = siteRequestOf(msg.kind, msg.options, sender);
    const token = msg.token;
    if (site === null || typeof token !== "string" || !TOKEN_RE.test(token) || this.unpairedRequests.has(token)) return { outcome: "notMine" };
    const closed = this.closedPorts.get(token);
    if (closed !== undefined) {
      // Its port closed before it came: the page handed it on.
      this.closedPorts.delete(token);
      closed();
      return { outcome: "notMine" };
    }
    const doc = docKey(site.place);
    const live = this.live();
    if (live.some((r) => r.doc === doc)) return { outcome: "refused", name: "NotAllowedError" };
    if (this.queue.filter((r) => !r.gone && !r.done && r.site.place.tabId === site.place.tabId).length >= WAITING_PER_TAB) return { outcome: "refused", name: "NotAllowedError" };
    const req: Request = { site, doc, port: null, gone: false, done: false, saving: false, goneListeners: new Set(), lockListeners: new Set(), pressed: false, wakers: new Set(), stopDeadline: () => {}, stopPairing: () => {} };
    req.stopDeadline = this.deps.timer(() => this.deadline(req), site.timeoutMs);
    const waitingPort = this.unpairedPorts.get(token);
    if (waitingPort !== undefined) {
      this.unpairedPorts.delete(token);
      waitingPort.stop();
      this.pair(req, waitingPort.port);
    } else {
      this.unpairedRequests.set(token, req);
      req.stopPairing = this.deps.timer(() => {
        if (this.unpairedRequests.get(token) === req) {
          this.unpairedRequests.delete(token);
          this.leave(req);
        }
      }, PAIRING_WAIT_MS);
    }
    this.queue.push(req);
    void this.pump();
    return { outcome: "taken" };
  }

  /** A runtime port the relay opened for one request. Returns false when it is not one. */
  connected(port: RequestPort): boolean {
    if (typeof port?.name !== "string" || !port.name.startsWith(REQUEST_PORT_PREFIX)) return false;
    const token = port.name.slice(REQUEST_PORT_PREFIX.length);
    if (!TOKEN_RE.test(token) || this.unpairedPorts.has(token) || this.closedPorts.has(token)) {
      this.drop(port);
      return true;
    }
    const req = this.unpairedRequests.get(token);
    if (req !== undefined) {
      this.unpairedRequests.delete(token);
      req.stopPairing();
      this.pair(req, port);
      return true;
    }
    const stop = this.deps.timer(() => {
      if (this.unpairedPorts.get(token)?.port === port) {
        this.unpairedPorts.delete(token);
        this.drop(port);
      }
    }, PAIRING_WAIT_MS);
    this.unpairedPorts.set(token, { port, stop });
    port.onDisconnect.addListener(() => {
      const w = this.unpairedPorts.get(token);
      if (w?.port === port) {
        this.unpairedPorts.delete(token);
        w.stop();
        // The page handed its request on before the request came: it is not taken when it comes.
        this.closedPorts.set(
          token,
          this.deps.timer(() => this.closedPorts.delete(token), PAIRING_WAIT_MS),
        );
      }
    });
    return true;
  }

  /**
   * andvari locked or signed out: every request ends, refused with NotAllowedError, and a call on show in the window
   * open for one is told andvari locked; that window stays until the person's own press. A request whose passkey is
   * with the server is left to the server's answer.
   */
  locked(): void {
    const all = new Set<Request>([...this.queue, ...this.unpairedRequests.values()]);
    if (this.active !== null) all.add(this.active);
    for (const r of all) {
      if (r.saving || r.done || r.gone) continue;
      this.finish(r, NOT_ALLOWED);
      for (const f of [...r.lockListeners]) f();
    }
  }

  private drop(port: RequestPort): void {
    try {
      port.disconnect();
    } catch {
      /* already closed */
    }
  }

  private pair(req: Request, port: RequestPort): void {
    if (!samePlace(port.sender, req.site.place)) {
      // Another document's port under this request's token: neither is answered.
      this.drop(port);
      this.leave(req);
      return;
    }
    if (req.gone || req.done) {
      // The request ended before its port came: the port is closed, which the relay reads as a refusal.
      this.drop(port);
      return;
    }
    req.port = port;
    port.onDisconnect.addListener(() => this.leave(req));
    this.wake(req);
  }

  private wake(req: Request): void {
    for (const f of [...req.wakers]) f();
  }

  /** Resolves once [ready] holds for [req] (checked at each of its changes); stop() forgets it. */
  private until(req: Request, ready: () => boolean): { reached: Promise<void>; stop: () => void } {
    let check: () => void = () => {};
    const reached = new Promise<void>((resolve) => {
      check = () => {
        if (!ready()) return;
        req.wakers.delete(check);
        resolve();
      };
    });
    req.wakers.add(check);
    check();
    return { reached, stop: () => void req.wakers.delete(check) };
  }

  /** The page stopped waiting (its port closed, its page went, or no port came). */
  private leave(req: Request): void {
    if (req.gone) return;
    req.gone = true;
    req.stopDeadline();
    if (!req.done) for (const f of [...req.goneListeners]) f();
    this.wake(req);
  }

  /** The request's own time ran out: the page is refused, and a call on show says the site stopped waiting. */
  private deadline(req: Request): void {
    if (req.done || req.gone || req.saving) return;
    this.finish(req, NOT_ALLOWED);
    for (const f of [...req.goneListeners]) f();
  }

  /** The end, on the request's own port, once. */
  private finish(req: Request, f: Final): void {
    if (req.done || f.kind === "none") return;
    if (req.gone) return;
    req.done = true;
    req.stopDeadline();
    const port = req.port;
    if (port !== null) {
      const m = f.kind === "handOn" ? { outcome: "notMine" } : f.kind === "refused" ? { outcome: "refused", name: f.name } : { outcome: "credential", credential: f.credential };
      try {
        port.postMessage(m);
      } catch {
        /* the page went */
      }
    }
    this.wake(req);
  }

  private async pump(): Promise<void> {
    if (this.active !== null) return;
    let next: Request | undefined;
    while ((next = this.queue.shift()) !== undefined && (next.gone || next.done));
    if (next === undefined) return;
    this.active = next;
    try {
      await this.serve(next);
    } finally {
      this.active = null;
      void this.pump();
    }
  }

  private async serve(req: Request): Promise<void> {
    try {
      await this.deps.loaded();
    } catch {
      /* served as the vault reads now */
    }
    // No window before the request's own port is there to carry its end.
    await this.until(req, () => req.port !== null || req.gone || req.done).reached;
    if (req.gone || req.done) return;
    const opened = this.deps.window(req.site);
    // Every last state told to the window clears the person's press: the window then stays for the person to read.
    const w: PromptWindow = {
      ask: (call) => opened.ask(call),
      end: (end, site) => {
        req.pressed = false;
        opened.end(end, site);
      },
      close: (handOn, remove) => opened.close(handOn, remove),
      unlockedHere: (by) => opened.unlockedHere(by),
    };
    let f: Final = NOT_ALLOWED;
    try {
      f = await this.run(req, w);
    } catch {
      f = NOT_ALLOWED;
    }
    try {
      await w.close(f.kind === "handOn" && !req.gone && !req.done, req.pressed);
    } catch {
      /* the window is gone */
    }
    this.finish(req, f);
  }

  /** One call to the window. A page that stops waiting meanwhile is told in it (the site stopped waiting), and so is a
   *  lock or a sign-out (andvari locked). The call ends with the request: a later answer from the window is dropped.
   *  Null when the request ended. An answer it returns, other than timeout, is the person's press. */
  private async ask(req: Request, w: PromptWindow, call: PromptCall): Promise<PromptAnswer | null> {
    req.pressed = false;
    if (req.gone || req.done) return null;
    const told = (): void => w.end("siteGone", req.site.site);
    const toldLocked = (): void => w.end("locked", req.site.site);
    req.goneListeners.add(told);
    req.lockListeners.add(toldLocked);
    const ended = this.until(req, () => req.gone || req.done);
    try {
      let answered: Promise<PromptAnswer>;
      try {
        answered = Promise.resolve(w.ask({ ...call, candidates: call.candidates.map((c) => ({ ...c })) })).catch(() => TIMEOUT);
      } catch {
        answered = Promise.resolve(TIMEOUT);
      }
      const a = await Promise.race([answered, ended.reached.then(() => null)]);
      if (a === null || req.gone || req.done) return null;
      req.pressed = a.kind !== "timeout";
      return a;
    } finally {
      ended.stop();
      req.goneListeners.delete(told);
      req.lockListeners.delete(toldLocked);
    }
  }

  private async run(req: Request, w: PromptWindow): Promise<Final> {
    const site = req.site;
    const kind = site.kind === "create" ? "create" : "signIn";
    const accountName = site.create !== null ? promptLine(site.create.userName) : null;
    await this.deps.due();
    if (req.gone || req.done) return NONE;
    let vault = this.deps.vault();
    let sessionSeq = this.deps.unlocks().seq;
    let verifiedByUnlock = false;
    if (vault === null) {
      if (!(await this.deps.canUnlock())) return HAND_ON;
      const before = this.deps.unlocks();
      const a = await this.ask(req, w, { site: site.site, rpId: site.rpId, kind, accountName, candidates: [], excluded: false, verify: false, locked: true });
      if (a === null) return NONE;
      if (a.kind === "deny") return HAND_ON;
      if (a.kind !== "unlocked") return NOT_ALLOWED;
      await this.deps.due();
      if (req.gone || req.done) return NONE;
      vault = this.deps.vault();
      if (vault === null) return NOT_ALLOWED;
      const after = this.deps.unlocks();
      sessionSeq = after.seq;
      // This request's verification only: a session opened since its locked call, by the master password, typed in
      // this request's own window.
      verifiedByUnlock = after.seq !== before.seq && after.byPassword && w.unlockedHere(after.by);
    }
    const account = vault.account;
    /** The open vault, while it is still the session this request's call was made under; else null. */
    const sameSession = (): PasskeyVault | null => {
      const v = this.deps.vault();
      return v !== null && v.account === account && this.deps.unlocks().seq === sessionSeq ? v : null;
    };
    const clientDataJson = clientDataJsonOf(site);
    const hash = await clientDataHash(clientDataJson);
    let getReq: PasskeyGetRequest | null = null;
    let createReq: PasskeyCreateRequest | null = null;
    let offered: { ref: string; accountName: string; held: HeldPasskey }[] = [];
    let excluded = false;
    if (site.get !== null) {
      getReq = { rpId: site.rpId, allowCredentials: site.get.allowCredentials, clientDataHash: hash, userVerified: false };
      const held = vault.held();
      const fit = passkeyCandidates(getReq, held.map((h) => h.record));
      offered = held.filter((h) => fit.includes(h.record)).map((h) => ({ ref: this.deps.token(), accountName: promptLine(h.userName), held: h }));
      if (offered.length === 0) return HAND_ON;
    } else if (site.create !== null) {
      const c = site.create;
      createReq = { rpId: site.rpId, rpName: c.rpName, userHandle: c.userHandle, userName: c.userName, userDisplayName: c.userDisplayName, pubKeyCredParams: c.pubKeyCredParams, excludeCredentials: c.excludeCredentials, clientDataHash: hash, userVerified: false };
      const declined = passkeyCreatePrecheck(createReq, vault.held().map((h) => h.record));
      if (declined !== null && declined.kind !== "excluded") return HAND_ON;
      excluded = declined?.kind === "excluded";
    } else {
      return HAND_ON;
    }
    const verify = site.uvWanted && !verifiedByUnlock;
    const call: PromptCall = { site: site.site, rpId: site.rpId, kind, accountName, candidates: offered.map((o) => ({ ref: o.ref, accountName: o.accountName })), excluded, verify, locked: false };
    for (;;) {
      const a = await this.ask(req, w, call);
      if (a === null) return NONE;
      if (a.kind === "deny") return HAND_ON;
      if (a.kind !== "allow") return NOT_ALLOWED;
      await this.deps.due();
      if (req.gone || req.done) return NONE;
      if (sameSession() === null) return NOT_ALLOWED;
      // An exclude list naming one of ours: the allow is the person's yes to being told, never a passkey.
      if (excluded) return { kind: "refused", name: "InvalidStateError" };
      let uv = false;
      if (verify) {
        const typed = a.masterPassword;
        if (typeof typed !== "string" || typed === "") continue;
        const verdict = await this.deps.check(typed);
        if (verdict === "locked") {
          w.end("lockedAfterWrong", site.site);
          return NOT_ALLOWED;
        }
        if (req.gone || req.done) return NONE;
        if (verdict !== "ok") continue;
        uv = true;
        await this.deps.due();
        if (req.gone || req.done) return NONE;
      } else {
        uv = verifiedByUnlock && site.uvWanted;
      }
      const v = sameSession();
      if (v === null) return NOT_ALLOWED;
      if (getReq !== null) {
        const chosen = offered.find((o) => o.ref === a.choice);
        if (chosen === undefined) return NOT_ALLOWED;
        const record = v.open(chosen.held.itemId);
        if (record === null) return NOT_ALLOWED;
        let signed;
        try {
          signed = await passkeyGet({ ...getReq, userVerified: uv }, record);
        } finally {
          record.privateKeyPkcs8.fill(0);
        }
        if (signed.kind !== "signed") return NOT_ALLOWED;
        if (req.gone || req.done) return NONE;
        return { kind: "credential", credential: JSON.parse(authenticationResponseJson(signed, clientDataJson)) as Record<string, unknown> };
      }
      // A page that stopped waiting before the send: nothing is made.
      if (req.gone || req.done) return NONE;
      const made = await passkeyCreate({ ...createReq!, userVerified: uv }, v.held().map((h) => h.record));
      if (made.kind === "excluded") return { kind: "refused", name: "InvalidStateError" };
      if (made.kind !== "created") return NOT_ALLOWED;
      // The last point where the page going, a lock or a changed session means nothing is made. Past it the passkey
      // is with the server and only the server's answer ends the request: its own time stops here.
      if (req.gone || req.done || sameSession() === null) {
        made.record.privateKeyPkcs8.fill(0);
        return req.gone || req.done ? NONE : NOT_ALLOWED;
      }
      req.stopDeadline();
      req.saving = true;
      let saved: "saved" | "replaced" | "notSaved" | "cannotTell";
      try {
        saved = await v.save(made, site);
      } catch {
        saved = "notSaved";
      } finally {
        req.saving = false;
        made.record.privateKeyPkcs8.fill(0);
      }
      // Not held by the server, or not known to be: the site is refused, and the window says which.
      if (saved === "notSaved" || saved === "cannotTell") {
        w.end(saved, site.site);
        return NOT_ALLOWED;
      }
      // Kept once the server holds it, whether or not the page still waits (a later create replaces it). A page that
      // left while the server took it: the window says so, and whether the new passkey replaced one.
      if (req.gone || req.done) {
        w.end(saved === "replaced" ? "replacedSiteGone" : "savedSiteGone", site.site);
        return NONE;
      }
      this.deps.shown(made.record.credentialId, saved);
      w.end(saved, site.site);
      return { kind: "credential", credential: JSON.parse(registrationResponseJson(made, clientDataJson)) as Record<string, unknown> };
    }
  }
}
