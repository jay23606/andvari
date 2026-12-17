import "fake-indexeddb/auto";
import { act, createElement } from "react";
import { onTestFinished, vi } from "vitest";
import { ApiError, type ApiClient } from "../api/client";
import type { ItemDoc } from "../api/types";
import { browser, type Browser, FakeSyncServer, freshDb, person, type Person } from "../vault/fakesyncserver.testkit";
import { openVaultCache, type VaultCache } from "../vault/idbcache";
import type { UsageWire } from "../vault/usage";
import { buttonNamed, buttonsNamed, click, draw, type Drawn, drawnWhen, openPage, settle } from "./dom.testkit";
import { GENERATE_OFFER_LABEL, lockNoticeKind, lockNoticeMark, outcomeKind, outcomeMark, siteStepMark } from "./editorLockSeam.testkit";
import { webStorage } from "./restorestop.testkit";
import { Vault } from "./Vault";

/**
 * The rig of this set's web tests: a browser profile of its own for each test (its localStorage, its sessionStorage and
 * its IndexedDB), a fake sync server, an account in it with one login, and the vault screen drawn over the real store as
 * App draws it after an unlock. The screen's own server traffic is the store's; the events socket is replaced by a bell
 * that rings as the server's would, and the usage ledger answers "nothing stored". Every word the rig reads is a label
 * of a control it presses; what the tests check is read through the seam.
 */

/** The made-up stored password of the login below. */
const GATE_PW = "web-pw-fake";

/** The login every account here holds: each of its values can be looked for anywhere. */
export const GATE: ItemDoc = {
  type: "login",
  name: "Garden gate",
  login: { username: "gate-keeper-41", password: GATE_PW, uris: ["https://gate.example.org"] },
};
export const GATE_PASSWORD = GATE_PW;

/** One account in the rig's browser: the server, the account's latest session, and its login. */
export interface Rig {
  readonly server: FakeSyncServer;
  /** The account's session of the latest unlock (a new one at each {@link nextUnlock}). */
  who: Browser;
  readonly person: Person;
  /** Whether this browser keeps the account's offline copy. */
  readonly copy: boolean;
  /** The id of [GATE], or "" where the account holds no login. */
  readonly itemId: string;
}

/** A browser profile of its own: an empty localStorage, sessionStorage and IndexedDB. */
export function freshProfile(): void {
  openPage();
  freshDb();
  vi.stubGlobal("localStorage", webStorage());
  vi.stubGlobal("sessionStorage", webStorage());
}

/** The offline copy on for [userId] in this browser: its own yes, and lasting storage granted. */
function copyChosen(userId: string): void {
  localStorage.setItem(`andvari.cacheOptIn.${userId}`, "1");
  localStorage.setItem(`andvari.cacheChoice.${userId}`, "yes");
  localStorage.setItem("andvari.cacheConsentMigrated", "1");
  vi.stubGlobal("navigator", {
    userAgent: "andvari-test",
    language: "en-US",
    languages: ["en-US"],
    storage: { persisted: async () => true, persist: async () => true, estimate: async () => ({ usage: 0, quota: 1 << 30 }) },
  });
}

/**
 * The account [userId] signed in in this browser over [server] (a new server where none is given), with [GATE] saved
 * and sent unless [withLogin] is false; [copy]: the offline copy on.
 */
export async function signedIn(userId: string, opts: { copy: boolean; server?: FakeSyncServer; withLogin?: boolean }): Promise<Rig> {
  const server = opts.server ?? new FakeSyncServer();
  const p = person(userId);
  if (opts.copy) copyChosen(userId);
  const cache: VaultCache | undefined = opts.copy ? await openVaultCache(userId) : undefined;
  const who = await browser(server, p, [], { cache });
  let itemId = "";
  if (opts.withLogin !== false) {
    await who.store.save(null, GATE);
    itemId = who.store.list().find((i) => i.doc.name === GATE.name)!.itemId;
  }
  return { server, who, person: p, copy: opts.copy, itemId };
}

/** The account's next unlock in this browser: a new session over the same records at rest (its key ring made again). */
export async function nextUnlock(rig: Rig): Promise<Browser> {
  const cache = rig.copy ? await openVaultCache(rig.person.userId) : undefined;
  rig.who = await browser(rig.server, rig.person, [], { cache, again: rig.who.profile });
  return rig.who;
}

/** The vault screen as drawn, with the server's bell and the page's text and markup. */
export interface Screen extends Drawn {
  /** Rings the dirty bell, as the events socket does when the server's log moved: the screen syncs. */
  bell(): Promise<void>;
  text(): string;
  /** The page's markup, each field's typed value included. */
  html(): string;
}

/** The vault screen [V] (the page's own, unless a reloaded page's is given) drawn for [who]'s session. */
export async function drawScreen(who: Browser, V: typeof Vault = Vault): Promise<Screen> {
  const page = openPage();
  page.history.replaceState(null, "", "/");
  let onRev: ((rev: number) => void) | null = null;
  const client = {
    events: (rev: (rev: number) => void) => {
      onRev = rev;
      return () => {
        onRev = null;
      };
    },
    hibpRange: async () => "",
  } as unknown as ApiClient;
  const usageWire: UsageWire = { usage: async () => ({ sealedUsage: null }), putUsage: async () => ({}) };
  const drawn = await draw(
    createElement(V, {
      account: who.account,
      store: who.store,
      client,
      usageWire,
      email: `${who.person.userId.slice(0, 8)}@example.org`,
      policy: null,
      isAdmin: false,
      mustChangePassword: false,
      offlineRecoveryReminder: false,
      onLock: () => {},
      onRevoked: () => {},
    }),
  );
  await settle();
  let mounted = true;
  onTestFinished(async () => {
    if (mounted) await drawn.unmount();
  });
  return {
    page: drawn.page,
    unmount: async () => {
      if (!mounted) return;
      mounted = false;
      await drawn.unmount();
    },
    bell: async () => {
      if (onRev === null) throw new Error("the screen holds no events socket");
      const ring = onRev;
      await act(async () => ring(0));
      await settle(40);
    },
    text: () => drawn.page.textContent ?? "",
    html: () => {
      const doc = drawn.page.ownerDocument;
      const values = [...doc.querySelectorAll("input, textarea")].map((f) => (f as HTMLInputElement).value).join("\n");
      return `${doc.body.outerHTML}\n${values}`;
    },
  };
}

/** How the server answers from now on. */
export type ServerIs = "up" | "unreachable" | "rate-limited" | "server-fault" | "refuses-the-login";

/**
 * The server answers as [mode] says: every request taken ("up"); no answer to a sync or a send ("unreachable"); a send
 * answered 429 or 503; or the send's row for the rig's login refused for good (rejected), every other row taken.
 * [atSend] runs as each send arrives, before it is answered.
 */
export function serverIs(rig: Rig, mode: ServerIs, atSend?: () => void): void {
  const s = rig.server;
  s.rejectRow = mode === "refuses-the-login" ? (m) => (m.itemId === rig.itemId ? "invalid_item" : null) : null;
  s.tamper =
    mode === "unreachable"
      ? () => {
          throw new TypeError("Failed to fetch");
        }
      : null;
  s.beforePush = async () => {
    atSend?.();
    if (mode === "unreachable") throw new TypeError("Failed to fetch");
    if (mode === "rate-limited") throw new ApiError(429, "rate_limited", "too many requests");
    if (mode === "server-fault") throw new ApiError(503, "unavailable", "the server failed");
  };
}

/** The password the server holds for the rig's login, opened with the account's key. */
export function serverPassword(rig: Rig): string | undefined {
  const row = rig.server.items.get(rig.itemId);
  return row === undefined ? undefined : rig.who.account.decryptItem(row).login?.password;
}

/** Waits until [done] holds or [ms] passed, drawing as it goes; says which. A bound for a broken case, never a pace. */
export async function within(done: () => boolean, ms = 3_000): Promise<boolean> {
  const end = performance.now() + ms;
  while (!done()) {
    if (performance.now() > end) return false;
    await act(async () => new Promise((r) => setTimeout(r, 10)));
  }
  return true;
}

// ---- the person's roads on the screen ----

/**
 * Health, its Staleness tab, a run over the never-checked logins, and the verdict "Wrong password" on the rig's login:
 * the screen then offers to open the login or to generate a new password for it. The server is up for the verdict.
 */
export async function toGenerateOffer(screen: Screen): Promise<void> {
  await click(buttonNamed(screen.page, "Health"));
  await click(buttonNamed(screen.page, "Staleness"));
  const start = [...screen.page.querySelectorAll("button")].find((b) => /^Check the \d+ never-checked$/.test(b.textContent ?? ""));
  if (start === undefined) throw new Error(`no run over the never-checked logins: ${screen.text()}`);
  await click(start);
  await click(buttonNamed(screen.page, "Wrong password"));
  await drawnWhen(() => buttonsNamed(screen.page, GENERATE_OFFER_LABEL).length === 1, "the offer after a wrong-password verdict");
}

/** The person presses the generate offer; the screen is given time to save and say what it says. */
export async function pressGenerateOffer(screen: Screen): Promise<void> {
  await click(buttonNamed(screen.page, GENERATE_OFFER_LABEL));
  await settle(40);
  await within(() => outcomeMark(screen.page) !== null);
  await settle();
}

/** What the page says of the generate offer's save, read through the seam. */
export interface GenerateSaid {
  /** The outcome's kind, or null where none is said. */
  outcome: string | null;
  /** Whether the site step is shown. */
  siteStep: boolean;
  /** Whether both are shown, as two elements, the outcome first in the page's order. */
  outcomeThenStep: boolean;
}
export function generateSaid(page: ParentNode): GenerateSaid {
  const mark = outcomeMark(page);
  const step = siteStepMark(page);
  // Node.DOCUMENT_POSITION_FOLLOWING: [step] comes after [mark] in the page (inside it, or after it).
  const following = 4;
  return {
    outcome: mark === null ? null : outcomeKind(mark),
    siteStep: step !== null,
    outcomeThenStep: mark !== null && step !== null && mark !== step && (mark.compareDocumentPosition(step) & following) !== 0,
  };
}

/** What the vault screen says at an unlock of an editor a lock closed, read through the seam; null where it says none. */
export function saidAtUnlock(page: ParentNode, itemName: string): { kind: string | null; namesTheItem: boolean } | null {
  const mark = lockNoticeMark(page);
  if (mark === null) return null;
  return { kind: lockNoticeKind(mark), namesTheItem: (mark.textContent ?? "").includes(itemName) };
}

/** Opens the login named [name] from the list, then its editor. */
export async function openEditor(screen: Screen, name: string): Promise<void> {
  const row = [...screen.page.querySelectorAll("button.item")].find((b) => b.querySelector(".name")?.textContent === name);
  if (row === undefined) throw new Error(`no row ${name}: ${screen.text()}`);
  await click(row);
  await click(buttonNamed(screen.page, "Edit"));
  if (screen.page.querySelector("form.sheet") === null) throw new Error("the editor did not open");
}

/** Opens the editor of a new login. */
export async function openNewLogin(screen: Screen): Promise<void> {
  await click(buttonNamed(screen.page, "+ Login"));
  if (screen.page.querySelector("form.sheet") === null) throw new Error("the editor did not open");
}

/** The editor's field labelled [label] (its input or text area follows the label inside the field). */
export function editorField(screen: Screen, label: string): HTMLInputElement {
  const lab = [...screen.page.querySelectorAll("form.sheet label")].find((l) => (l.textContent ?? "").startsWith(label));
  const input = lab?.parentElement?.querySelector("input, textarea");
  if (!input) throw new Error(`no field ${label}`);
  return input as HTMLInputElement;
}

/** The editor's password field. */
export function passwordField(screen: Screen): HTMLInputElement {
  const f = screen.page.querySelector('form.sheet input[aria-label="Password"]');
  if (f === null) throw new Error("no password field");
  return f as HTMLInputElement;
}

/** The editor's form submitted, as its Save button does. */
export async function pressSave(screen: Screen): Promise<void> {
  const form = screen.page.querySelector("form.sheet");
  if (form === null) throw new Error("no editor");
  await act(async () => {
    form.dispatchEvent(new (form.ownerDocument.defaultView as unknown as { Event: typeof Event }).Event("submit", { bubbles: true, cancelable: true }));
  });
  await settle(40);
}

// ---- what this browser keeps at rest ----

/** Every key and value of the browser's storages, of [who]'s records of its vaults' logs, and of every IndexedDB store. */
export async function keptAtRest(who: Browser): Promise<string[]> {
  const out: string[] = [];
  const pageWindow = (globalThis as { window?: { localStorage?: Storage; sessionStorage?: Storage } }).window;
  const storages = new Set<Storage>([localStorage, sessionStorage]);
  for (const s of [pageWindow?.localStorage, pageWindow?.sessionStorage]) if (s !== undefined) storages.add(s);
  for (const s of storages) {
    for (let i = 0; i < s.length; i++) {
      const k = s.key(i);
      if (k !== null) out.push(`${k}=${s.getItem(k) ?? ""}`);
    }
  }
  for (const [k, v] of who.profile.storage.map) out.push(`${k}=${v}`);
  for (const d of await indexedDB.databases()) {
    if (!d.name) continue;
    const db = await answer(indexedDB.open(d.name));
    try {
      const names = Array.from({ length: db.objectStoreNames.length }, (_, i) => db.objectStoreNames.item(i)!);
      for (const name of names) {
        const os = db.transaction(name, "readonly").objectStore(name);
        const [keys, values] = await Promise.all([answer(os.getAllKeys()), answer(os.getAll())]);
        out.push(`${d.name}/${name}: ${readable(keys)} ${readable(values)}`);
      }
    } finally {
      db.close();
    }
  }
  return out;
}

function answer<T>(req: IDBRequest<T>): Promise<T> {
  return new Promise((resolve, reject) => {
    req.onsuccess = () => resolve(req.result);
    req.onerror = () => reject(req.error);
  });
}

/** [v] as text, its bytes read one character each, so that any text they hold reads as itself. */
function readable(v: unknown): string {
  return JSON.stringify(v, (_k, x: unknown) => {
    const bytes = x instanceof ArrayBuffer ? new Uint8Array(x) : ArrayBuffer.isView(x) ? new Uint8Array(x.buffer, x.byteOffset, x.byteLength) : null;
    if (bytes === null) return x;
    let s = "";
    for (const b of bytes) s += String.fromCharCode(b);
    return s;
  });
}
