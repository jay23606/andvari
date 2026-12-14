import "fake-indexeddb/auto";
import { createElement } from "react";
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import { ApiClient, ApiError } from "../api/client";
import { memoryStorage } from "../api/devicesecret";
import type { AccountStateResponseV2 } from "../api/wire";
import type { WireApi } from "../api/wireclient";
import { initSodium } from "../crypto/sodium";
import { kitDisplayForm } from "../crypto/trust/recoverykit";
import type { PinStore } from "../vault/pinstore";
import { CREATE_ACCOUNT_HERE, KIT_TITLE, SIGN_IN, SIGN_IN_FORGOT } from "./copy";
import { buttonNamed, click, closePage, draw, type Drawn, openPage, pressEnter, settle, type } from "./dom.testkit";
import { browserStorages, KDF, ORIGIN, pinnedStore, RemakeServer } from "./forget-earlier.testkit";
import { enterVault, OperatorAccountError } from "./opensession";
import { FreshStart } from "./Welcome";

vi.mock("./opensession", async (importOriginal) => {
  const m = await importOriginal<typeof import("./opensession")>();
  return { ...m, enterVault: vi.fn() };
});

/**
 * The sign-up's kit step and the kit recovery's kit step rotate from the typed password held in React state, on two
 * conditions. 1: that state is cleared when the kit
 * step ends (done, cancel by the idle limit, failure, unmount). 2: the password is never written to session storage,
 * local storage, IndexedDB or a log, along each step's whole road, its failures included. Drawn, with the person's acts.
 */
const EMAIL = "alice@example.com";
const PASSWORD = "correct horse Battery 9 staple";
const OLD_PASSWORD = "an older Password 7 for alice";

class KitServer extends RemakeServer {
  sealedState: string | null = null;
  seq = 0;
  refuseCommit = false;
  async accountState(): Promise<AccountStateResponseV2> {
    return { sealedState: this.sealedState, seq: this.seq };
  }
  async putAccountState(sealedState: string): Promise<AccountStateResponseV2> {
    this.sealedState = sealedState;
    this.seq++;
    return { sealedState, seq: this.seq };
  }
  async recoverySelfConfirm(): Promise<void> {
    this.sent.push("confirm");
  }
  override async recoverySelfCommit(...a: Parameters<RemakeServer["recoverySelfCommit"]>) {
    if (this.refuseCommit) {
      a[2].fill(0);
      this.sent.push("commit");
      throw new ApiError(401, "invalid_credentials", "x");
    }
    return super.recoverySelfCommit(...a);
  }
}

// ---- What holds the password: the drawn tree's state, and every write to a store or a log --------------------------

type Hook = { memoizedState: unknown; baseState: unknown; queue: { lastRenderedState?: unknown } | null; next: Hook | null };
type Fiber = { type: unknown; memoizedState: unknown; memoizedProps: unknown; child: Fiber | null; sibling: Fiber | null; alternate: Fiber | null };

function liveTree(page: HTMLElement): Fiber | null {
  const key = Object.keys(page).find((k) => k.startsWith("__reactContainer$"));
  if (key === undefined) throw new Error("not a React root");
  const host = (page as unknown as Record<string, { stateNode: { current: Fiber } }>)[key]!;
  return host.stateNode.current;
}

function fibers(top: Fiber | null): Fiber[] {
  const out: Fiber[] = [];
  const walk = (f: Fiber | null) => {
    for (let n = f; n !== null; n = n.sibling) {
      out.push(n);
      walk(n.child);
    }
  };
  walk(top);
  return out;
}

/** The plain values a component's state hooks hold, and the string props of any element. */
function heldValues(f: Fiber): unknown[] {
  const out: unknown[] = [];
  if (typeof f.type === "function") {
    for (let h = f.memoizedState as Hook | null; h !== null && typeof h === "object" && "next" in h; h = h.next) out.push(h.memoizedState, h.baseState, h.queue?.lastRenderedState);
  }
  if (f.memoizedProps !== null && typeof f.memoizedProps === "object") out.push(...Object.values(f.memoizedProps as object).filter((v) => typeof v === "string"));
  return out;
}

const holdsIn = (values: unknown[], pw: string) => values.some((v) => typeof v === "string" && v.includes(pw));
/** The typed password anywhere in the drawn tree's state, a field's value or a string prop. */
const inTree = (page: HTMLElement, pw: string) => fibers(liveTree(page)).some((f) => holdsIn(heldValues(f), pw)) || [...page.querySelectorAll("input")].some((i) => (i as HTMLInputElement).value.includes(pw));
const named = (page: HTMLElement, name: string) => fibers(liveTree(page)).find((f) => typeof f.type === "function" && (f.type as { name?: string }).name === name);

const utf8 = (s: string) => new TextEncoder().encode(s);
function hasBytes(hay: Uint8Array, needle: Uint8Array): boolean {
  outer: for (let i = 0; i + needle.length <= hay.length; i++) {
    for (let j = 0; j < needle.length; j++) if (hay[i + j] !== needle[j]) continue outer;
    return true;
  }
  return false;
}
/** The password in [v] as text or as its UTF-8 bytes, looked for through arrays and objects. */
function holdsDeep(v: unknown, pw: string, depth = 8, seen = new Set<unknown>()): boolean {
  if (typeof v === "string") return v.includes(pw);
  if (v === null || typeof v !== "object" || depth === 0 || seen.has(v)) return false;
  seen.add(v);
  if (ArrayBuffer.isView(v)) return hasBytes(new Uint8Array(v.buffer, v.byteOffset, v.byteLength), utf8(pw));
  if (v instanceof ArrayBuffer) return hasBytes(new Uint8Array(v), utf8(pw));
  return Object.values(v as object).some((x) => holdsDeep(x, pw, depth - 1, seen));
}

/** Every write to the two Web Storages, the context's own store, IndexedDB and the console, kept for the end's look. */
function watchWrites(st: ReturnType<typeof browserStorages>, kept: ReturnType<typeof memoryStorage>) {
  const writes: unknown[] = [];
  for (const s of [st.local, st.tab]) {
    const set = s.setItem;
    s.setItem = (k: string, v: string) => {
      writes.push(k, v);
      set(k, v);
    };
  }
  const keep = kept.set;
  kept.set = (k: string, v: string) => {
    writes.push(k, v);
    return keep(k, v);
  };
  for (const m of ["put", "add"] as const) {
    const orig = IDBObjectStore.prototype[m];
    vi.spyOn(IDBObjectStore.prototype, m).mockImplementation(function (this: IDBObjectStore, value: unknown, key?: IDBValidKey) {
      writes.push(value, key);
      return orig.call(this, value, key);
    });
  }
  const logs = ["log", "info", "warn", "error", "debug", "trace"] as const;
  for (const m of logs) {
    vi.spyOn(console, m).mockImplementation((...args: unknown[]) => {
      writes.push(args);
    });
  }
  /**
   * True when every watched road still records at the look: a mark written through each Web Storage, the context's own
   * store and each console method is counted, and IndexedDB's two writes are still the watching ones. A road may write
   * nothing before the look (the kit recovery's, with the entry mocked), so a count of its own writes says nothing of the
   * watch: the only writes it ever had were React's act warnings, which come or not with timing.
   */
  const live = (): boolean => {
    const before = writes.length;
    st.local.setItem("watch-mark", "1");
    st.tab.setItem("watch-mark", "1");
    kept.set("watch-mark", "1");
    for (const m of logs) console[m]("watch-mark");
    return writes.length - before === 6 + logs.length && vi.isMockFunction(IDBObjectStore.prototype.put) && vi.isMockFunction(IDBObjectStore.prototype.add);
  };
  return { holds: (pw: string) => writes.some((w) => holdsDeep(w, pw)), count: () => writes.length, live };
}

async function until(what: string, holds: () => boolean, ms = 120_000): Promise<void> {
  const end = Date.now() + ms;
  while (!holds()) {
    if (Date.now() > end) throw new Error(`never: ${what}`);
    await settle(1);
    await new Promise((r) => setTimeout(r, 20));
  }
}

async function turns(): Promise<void> {
  for (let i = 0; i < 10; i++) {
    await settle(1);
    await new Promise((r) => setTimeout(r, 20));
  }
}

/** Types the kit back as the person does: reads its groups, says it is saved, types the three groups asked for. */
async function typeBack(page: HTMLElement): Promise<void> {
  const groups = [...page.querySelectorAll(".kit-secret span")].map((s) => (s.textContent ?? "").trim());
  await click(buttonNamed(page, "I've saved it"));
  const ask = [...page.querySelectorAll("p")].map((p) => p.textContent ?? "").find((t) => t.startsWith("Type groups")) ?? "";
  const asked = (ask.match(/\d+/g) ?? []).map(Number);
  const inputs = [...page.querySelectorAll("form input")] as HTMLInputElement[];
  for (let i = 0; i < asked.length; i++) await type(inputs[i]!, groups[asked[i]! - 1]!);
  await click(buttonNamed(page, "Confirm"));
  await turns();
}

describe("the typed password at the two kit steps that rotate from it, cleared when each step ends", () => {
  let st: ReturnType<typeof browserStorages>;
  let drawn: Drawn | null = null;
  let forgot: ReturnType<typeof vi.fn<(notice?: string) => void>>;
  beforeAll(async () => {
    await initSodium();
    openPage();
  });
  afterAll(async () => {
    await closePage();
  });
  beforeEach(() => {
    st = browserStorages();
    forgot = vi.fn<(notice?: string) => void>();
    vi.stubGlobal(
      "fetch",
      vi.fn(() => Promise.reject(new Error("nothing may be sent"))),
    );
    vi.mocked(enterVault).mockReset();
    vi.mocked(enterVault).mockResolvedValue({ account: {}, store: {}, meta: {} } as never);
  });
  afterEach(async () => {
    await drawn?.unmount();
    drawn = null;
    vi.useRealTimers();
    vi.restoreAllMocks();
    vi.unstubAllGlobals();
    st.restore();
  });

  async function start(server: KitServer) {
    const pins = await pinnedStore();
    const pin = pins.pinFor(ORIGIN);
    if (pin === null) throw new Error("no pin");
    const kept = memoryStorage();
    const writes = watchWrites(st, kept);
    const ctx = { client: new ApiClient(ORIGIN), wire: server as unknown as WireApi, pins: pins as PinStore, origin: ORIGIN, storage: kept };
    const policy = { signup: { mode: "open", full: false, ageConfirmRequired: false, powBits: 0 }, kdfParams: KDF } as never;
    drawn = await draw(createElement(FreshStart, { ctx, policy, policyError: false, onRetryPolicy: async () => {}, mode: { fresh: true }, onReady: () => {}, onForget: forgot, pin, cardNotice: null }));
    return { page: drawn.page, pins, writes };
  }

  /** The sign-up walked as a person does, up to its kit step. */
  async function signUpToKit(server: KitServer) {
    const s = await start(server);
    const page = s.page;
    await click(buttonNamed(page, CREATE_ACCOUNT_HERE));
    const email = page.querySelector("input[type=email]") as HTMLInputElement;
    await type(email, EMAIL);
    await pressEnter(email);
    await until("the code step", () => page.querySelector("input[autocomplete=one-time-code]") !== null);
    const code = page.querySelector("input[autocomplete=one-time-code]") as HTMLInputElement;
    await type(code, "123456");
    await pressEnter(code);
    await until("the account step", () => page.querySelectorAll("input[type=password]").length === 2);
    await type(page.querySelector("input[autocomplete=name]") as HTMLInputElement, "Alice");
    const [pw, again] = [...page.querySelectorAll("input[type=password]")] as HTMLInputElement[];
    await type(pw!, PASSWORD);
    await type(again!, PASSWORD);
    await pressEnter(again);
    await until("the kit step", () => (page.textContent ?? "").includes(KIT_TITLE));
    return s;
  }

  /** The kit recovery walked as a person does, up to the new password's form. */
  async function recoverToPassword(server: KitServer) {
    const s = await start(server);
    const page = s.page;
    const made = await server.remake(s.pins, EMAIL, OLD_PASSWORD);
    await click(buttonNamed(page, SIGN_IN));
    await click(buttonNamed(page, SIGN_IN_FORGOT));
    await type(page.querySelector("textarea") as HTMLTextAreaElement as unknown as HTMLInputElement, kitDisplayForm(made.recoverySecret));
    await type(page.querySelector("input[type=email]") as HTMLInputElement, EMAIL);
    await click(buttonNamed(page, "Continue"));
    await click(buttonNamed(page, "Continue"));
    await until("the new password's form", () => page.querySelectorAll("input[type=password]").length === 2);
    const [pw, again] = [...page.querySelectorAll("input[type=password]")] as HTMLInputElement[];
    await type(pw!, PASSWORD);
    await type(again!, PASSWORD);
    await pressEnter(again);
    return s;
  }

  async function recoverToKit(server: KitServer) {
    const s = await recoverToPassword(server);
    await until("the kit step", () => (s.page.textContent ?? "").includes(KIT_TITLE));
    return s;
  }

  const roads = [
    ["sign-up", signUpToKit],
    ["kit recovery", recoverToKit],
  ] as const;

  for (const [where, toKit] of roads) {
    it(`${where}: the kit step holds the typed password for its rotation; done (the kit typed back) clears it, and nothing wrote it to a store or a log`, async () => {
      const server = new KitServer();
      const { page, writes } = await toKit(server);
      const onKit = inTree(page, PASSWORD);
      await typeBack(page);
      await until("the vault's entry", () => vi.mocked(enterVault).mock.calls.length > 0, 10_000).catch(() => {});
      await turns();
      expect({ onKit, confirmed: server.sent.includes("confirm"), entered: vi.mocked(enterVault).mock.calls.length, after: inTree(page, PASSWORD), written: writes.holds(PASSWORD), watched: writes.live() }).toEqual({
        onKit: true,
        confirmed: true,
        entered: 1,
        after: false,
        written: false,
        watched: true,
      });
    }, 300_000);

    it(`${where}: a failed entry after the kit (the account is an operator's) clears it, and nothing wrote it to a store or a log`, async () => {
      vi.mocked(enterVault).mockRejectedValue(new OperatorAccountError());
      const server = new KitServer();
      const { page, writes } = await toKit(server);
      const onKit = inTree(page, PASSWORD);
      await typeBack(page);
      await until("the refusal", () => forgot.mock.calls.length > 0, 10_000).catch(() => {});
      await turns();
      expect({ onKit, refused: forgot.mock.calls.length, after: inTree(page, PASSWORD), written: writes.holds(PASSWORD) }).toEqual({ onKit: true, refused: 1, after: false, written: false });
    }, 300_000);

    it(`${where}: the idle limit ending the kit step (its cancel) clears it, and nothing wrote it to a store or a log`, async () => {
      const server = new KitServer();
      // The kit card arms its idle check (an interval reading the clock) when React runs its effect, which may happen
      // before or after the step's text shows. The faked interval and clock go in before the walk, moving with real time,
      // so the check is armed on them whichever turn runs that effect.
      vi.useFakeTimers({ toFake: ["setInterval", "clearInterval", "Date"], now: Date.now(), shouldAdvanceTime: true });
      const { page, writes } = await toKit(server);
      const onKit = inTree(page, PASSWORD);
      vi.setSystemTime(Date.now() + 301_000);
      await settle(1);
      vi.advanceTimersByTime(301_000);
      vi.useRealTimers();
      await turns();
      expect({ onKit, timedOut: forgot.mock.calls.length, after: inTree(page, PASSWORD), written: writes.holds(PASSWORD) }).toEqual({ onKit: true, timedOut: 1, after: false, written: false });
    }, 300_000);

    it(`${where}: when the kit step is unmounted no part of its screen holds the typed password, and nothing wrote it to a store or a log`, async () => {
      const server = new KitServer();
      const { page, writes } = await toKit(server);
      const owner = named(page, where === "sign-up" ? "SignUp" : "KitRecover");
      const pair = [owner, owner?.alternate ?? null].filter((f): f is Fiber => f !== undefined && f !== null);
      const onKit = pair.some((f) => holdsIn(heldValues(f), PASSWORD));
      await drawn!.unmount();
      drawn = null;
      expect({ onKit, after: pair.some((f) => holdsIn(heldValues(f), PASSWORD)), written: writes.holds(PASSWORD) }).toEqual({ onKit: true, after: false, written: false });
    }, 300_000);
  }

  it("kit recovery: a refused commit takes the form away and clears the typed password, and nothing wrote it to a store or a log", async () => {
    const server = new KitServer();
    server.refuseCommit = true;
    const { page, writes } = await recoverToPassword(server);
    await until("the refusal", () => server.sent.includes("commit") && page.querySelector("textarea") !== null);
    await turns();
    expect({ form: page.querySelectorAll("input[type=password]").length, after: inTree(page, PASSWORD), written: writes.holds(PASSWORD) }).toEqual({ form: 0, after: false, written: false });
  }, 300_000);
});
