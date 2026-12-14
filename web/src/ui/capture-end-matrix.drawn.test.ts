import { act, createElement, useState } from "react";
import { afterAll, afterEach, beforeAll, describe, expect, it, vi } from "vitest";
import { ApiClient } from "../api/client";
import { memoryStorage } from "../api/devicesecret";
import { initSodium } from "../crypto/sodium";
import { kitDisplayForm, kitGroups } from "../crypto/trust/recoverykit";
import type { OpenedAccount } from "../vault/accountopen";
import { endKitCaptures, KitCaptureHold } from "../vault/kitcapture";
import type { FreshKit, KitWire } from "../vault/kitflow";
import { wipeAtLock } from "../vault/lockwipe";
import type { WebPin } from "../vault/pinstore";
import { CREATE_ACCOUNT_HERE, KIT_TITLE, SIGN_IN, SIGN_IN_FORGOT } from "./copy";
import { KIT_IDLE_SECONDS } from "./KitCard";
import { buttonNamed, click, closePage, draw, openPage, pressEnter, settle, type } from "./dom.testkit";
import type { WebContext } from "./opensession";
import { webStorage } from "./restorestop.testkit";
import { clearSession, loadSession } from "./session";
import { type Capture, CaptureGate, FreshStart, useEnter } from "./Welcome";

/** The flow sessions a way out asked to end (each road's own end), counted. */
const flows = vi.hoisted(() => ({ ended: 0 }));
vi.mock("./tabsession", async (real) => ({
  ...(await real<typeof import("./tabsession")>()),
  abandonSignIn: () => {
    flows.ended += 1;
    return null;
  },
}));

/**
 * The account a sign-up registers or a kit recovery commits in the cell that runs: its opened keys and its first kit. The
 * registration and the commit count their sends and answer once [go] has settled (at once unless a cell holds it).
 */
const made = vi.hoisted(() => ({ opened: null as unknown, kit: null as unknown, go: Promise.resolve() as Promise<void>, sent: 0, stored: false, signupStored: null as null | "stored_unchecked" | "unknown" }));
vi.mock("../vault/onboardflow", async (real) => ({
  ...(await real<typeof import("../vault/onboardflow")>()),
  startSignup: async () => ({ kind: "sent", pin: SIGNUP_PIN }),
  completeSignup: async () => {
    made.sent += 1;
    await made.go;
    // A cell may have the server register the account while this browser refuses its answer (or cannot tell): the kit alone.
    if (made.signupStored === "stored_unchecked") return { kind: "stored_unchecked", kit: made.kit, accountId: "abcd-efgh" };
    if (made.signupStored === "unknown") return { kind: "unknown", error: new Error("no answer"), why: "no_answer", kit: made.kit, accountId: "abcd-efgh" };
    return { kind: "registered", session: { accountKeys: KEYS }, opened: made.opened, recoverySecret: (made.kit as FreshKit).secret, recoveryPieceId: (made.kit as FreshKit).pieceId, wrap: WRAP };
  },
}));
vi.mock("../vault/kitflow", async (real) => ({
  ...(await real<typeof import("../vault/kitflow")>()),
  verifyKit: async () => ({ kind: "verified", verified: { email: EMAIL, userId: "u-1", ticket: "t", uvk: new Uint8Array(32), pin: SIGNUP_PIN } }),
  commitKitRecovery: async () => {
    made.sent += 1;
    await made.go;
    // A cell may have the server store the recovery while this browser refuses its answer: the new kit is shown alone.
    if (made.stored) return { kind: "stored_unchecked", kit: made.kit, accountId: "abcd-efgh" };
    return { kind: "recovered", opened: made.opened, session: { accountKeys: KEYS }, wrap: WRAP, kit: made.kit };
  },
}));

/**
 * The sign-up's recovery record: each write answers the next kind queued, "written" when none is (a cell queues a refusal).
 * A write waits for [go] (at once unless a cell holds it), then counts itself and whether the opened keys were whole as it
 * ended.
 */
const record = vi.hoisted(() => ({ kinds: [] as string[], go: Promise.resolve() as Promise<void>, written: 0, keysWhole: [] as boolean[] }));

/** The vault's entry as the test runs it: the session record written first, then a wait for [go]. */
const entry = vi.hoisted(() => ({ go: Promise.resolve() as Promise<void>, closed: 0, wiped: 0 }));
vi.mock("./opensession", async (real) => ({
  ...(await real<typeof import("./opensession")>()),
  enterVault: async () => {
    (await import("./session")).saveSession({ baseUrl: "https://vault.example.org", userId: "u-1", personalVaultId: "v-1", email: "gil@example.org", tokens: { accessToken: "a", refreshToken: "r" } });
    await entry.go;
    return { account: { wipeVaultKeys: () => void (entry.wiped += 1) }, store: { close: () => void (entry.closed += 1), settled: async () => {} }, meta: {} };
  },
  writeSignupRecovery: async (_ctx: unknown, opened: OpenedAccount) => {
    await record.go;
    record.written += 1;
    record.keysWhole.push(!opened.uvk.every((x) => x === 0));
    return record.kinds.shift() ?? "written";
  },
}));

/**
 * Every end of a kit capture on the sign-in road, at every phase of its hold, as one table. Each end road is the call App
 * makes on that road: a lock here (lockLocal) and a lock announced by another tab (the channel's message runs lockLocal)
 * end the captures at "lock"; a sign-out here (signOut) ends them at "sign_out" and removes the session record; a
 * sign-out in another tab (the storage event) ends them at "sign_out"; the idle lock is lock(); the screen going is its
 * unmount; the timeout is the kit's own idle limit. Before the hand-over every cell finds the opened keys, the kit secret
 * and the held copy zero, the typed password dropped, no vault opened and no session record left. After the hand-over
 * the keys are the session's: the end leaves them to the vault's own wipe at the lock, and no capture state stays.
 */
const ORIGIN = "https://vault.example.org";
const pin = { origin: ORIGIN, card0Hash: "a".repeat(64), name: "RmFtaWx5", kind: "private" } as unknown as WebPin;
/** The sign-up's and the kit recovery's pin: no recovery key named, so no operator offer is fetched. */
const SIGNUP_PIN = { ...pin, kind: "public" } as unknown as WebPin;
const EMAIL = "gil@example.org";
const PASSWORD = "correct horse Battery 9 staple";
const KDF = { v: 1, alg: "argon2id13", ops: 3, memBytes: 67108864 };
const KEYS = { kdfSalt: "c2FsdA", kdfParams: KDF };
const WRAP = { kdfSalt: "c2FsdA", kdfParams: KDF, wrappedUvk: "d3JhcA" };

type Phase = "before enter" | "during enter" | "after hand-over" | "retry view" | "request in flight" | "record step";
type Road = "lock here" | "lock in another tab" | "sign-out here" | "sign-out in another tab" | "idle" | "unmount" | "timeout";

/** A cell that cannot exist, with why. */
const NOT_APPLICABLE: Partial<Record<Road, Partial<Record<Phase, string>>>> = {
  "lock here": {
    "before enter": "no Lock control outside the open vault",
    "during enter": "no Lock control outside the open vault",
    "retry view": "no Lock control outside the open vault",
  },
  idle: {
    "before enter": "App's idle timer is off with no vault open; on an unlock card holding a pair it is the lock row",
    "during enter": "App's idle timer is off with no vault open; on an unlock card holding a pair it is the lock row",
    "retry view": "App's idle timer is off with no vault open; the view's own limit is the timeout row",
  },
  timeout: {
    "during enter": "the kit's idle limit is off while the entry runs",
    "after hand-over": "the gate is gone once the vault opened: no kit idle limit stands",
  },
};

function anOpened(): OpenedAccount {
  return {
    userId: "u-1",
    uvk: new Uint8Array(32).fill(1),
    identity: { publicKey: new Uint8Array(32).fill(9), privateKey: new Uint8Array(32).fill(2) },
    signing: { publicKey: new Uint8Array(32).fill(9), privateKey: new Uint8Array(64).fill(3) },
    genesis: {},
    personalVaultId: "v-1",
    personalVk: new Uint8Array(32).fill(4),
    accountId: "abcd-efgh",
  } as unknown as OpenedAccount;
}

function aCapture(): Capture {
  const opened = anOpened();
  return {
    opened,
    keys: { kdfSalt: "c2FsdA", kdfParams: { v: 1, alg: "argon2id13", ops: 3, memBytes: 67108864 } } as Capture["keys"],
    wrap: { kdfSalt: "c2FsdA", kdfParams: { v: 1, alg: "argon2id13", ops: 3, memBytes: 67108864 }, wrappedUvk: "d3JhcA" } as Capture["wrap"],
    email: "gil@example.org",
    pin,
    cardNotice: null,
    kit: { secret: new Uint8Array(32).map((_, i) => i + 7), pieceId: "piece-1" },
    hold: new KitCaptureHold("pw-a1", new Uint8Array(64).fill(5), "u-1", ORIGIN),
    flow: { kind: "sign_in", installed: () => {}, given: () => null },
  };
}

const openedBytesOf = (o: OpenedAccount): Uint8Array[] => [o.uvk, o.identity.privateKey, o.signing.privateKey, o.personalVk!];
const openedBytes = (c: Capture): Uint8Array[] => openedBytesOf(c.opened);
const zeros = (a: Uint8Array) => a.every((x) => x === 0);

function drawHolder(start: Capture, gateWire: KitWire) {
  const seen = { ready: [] as { account: unknown; store: unknown }[], gone: 0 };
  const ctx = { wire: gateWire, client: {} } as unknown as WebContext;
  function Holder() {
    const [capture, setCapture] = useState<Capture | null>(start);
    const enter = useEnter(ctx, (account, store) => void seen.ready.push({ account, store }), () => {}, "password");
    if (!capture) return createElement("p", null, "sign in");
    return createElement(CaptureGate, {
      ctx,
      capture,
      enter,
      onForget: () => {},
      onGone: () => {
        seen.gone += 1;
        setCapture(null);
      },
    });
  }
  return { seen, holder: Holder };
}

async function confirmTheKit(page: HTMLElement, secret: Uint8Array): Promise<void> {
  await click(buttonNamed(page, "I've saved it"));
  await settle();
  const all = kitGroups(secret);
  for (const label of [...page.querySelectorAll("label")]) {
    const m = /^Group (\d+)$/.exec(label.textContent ?? "");
    if (!m) continue;
    await type(page.querySelector(`#${CSS.escape(label.htmlFor)}`) as HTMLInputElement, all[Number(m[1]) - 1]!);
  }
  await click(buttonNamed(page, "Confirm"));
  await settle();
}

const ROADS: Road[] = ["lock here", "lock in another tab", "sign-out here", "sign-out in another tab", "idle", "unmount", "timeout"];
const PHASES: Phase[] = ["before enter", "during enter", "after hand-over", "retry view"];

describe("sign-in road: every end of a kit capture at every phase of its hold", () => {
  beforeAll(async () => {
    await initSodium();
    openPage();
  });
  afterEach(() => {
    vi.useRealTimers();
    vi.unstubAllGlobals();
    entry.go = Promise.resolve();
    entry.closed = 0;
    entry.wiped = 0;
  });
  afterAll(async () => {
    await closePage();
  });

  for (const road of ROADS) {
    for (const phase of PHASES) {
      const na = NOT_APPLICABLE[road]?.[phase];
      if (na !== undefined) {
        it.skip(`${road} x ${phase}: not applicable, ${na}`, () => {});
        continue;
      }
      it(`${road} x ${phase}`, async () => {
        vi.useFakeTimers({ toFake: ["setInterval", "clearInterval", "Date"], now: Date.now(), shouldAdvanceTime: true });
        vi.stubGlobal("localStorage", webStorage());
        vi.stubGlobal("sessionStorage", webStorage());
        const capture = aCapture();
        const secret = capture.kit.secret.slice();
        let go: () => void = () => {};
        if (phase === "during enter") entry.go = new Promise<void>((resolve) => (go = resolve));
        const noAnswer: KitWire = { recoverySelfSetup: async () => "unused", recoverySelfConfirm: async () => Promise.reject(new Error("no answer")) };
        const answers: KitWire = { recoverySelfSetup: async () => "unused", recoverySelfConfirm: async () => {} };
        const { seen, holder } = drawHolder(capture, phase === "retry view" ? noAnswer : answers);
        const d = await draw(createElement(holder));
        let unmounted = false;
        try {
          if (phase !== "before enter") await confirmTheKit(d.page, secret);
          if (phase === "after hand-over") {
            await settle(6);
            expect(seen.ready).toHaveLength(1);
          }
          if (phase === "retry view") expect([...d.page.querySelectorAll("button")].some((b) => b.textContent === "Try again")).toBe(true);
          // The end road, as App runs it.
          if (road === "lock here" || road === "lock in another tab" || road === "idle") await act(async () => endKitCaptures("lock"));
          else if (road === "sign-out here") {
            await act(async () => endKitCaptures("sign_out"));
            clearSession();
          } else if (road === "sign-out in another tab") await act(async () => endKitCaptures("sign_out"));
          else if (road === "unmount") {
            unmounted = true;
            await d.unmount();
          } else {
            await act(async () => {
              vi.advanceTimersByTime((KIT_IDLE_SECONDS + 2) * 1_000);
            });
          }
          if (phase === "during enter") await act(async () => go());
          await settle(6);
          if (phase === "after hand-over") {
            // No capture state stays; the keys are the session's until the vault's own path wipes them at the lock.
            expect(capture.hold.ended).toBe("used");
            expect(capture.hold.password).toBeNull();
            expect(seen.gone).toBe(0);
            openedBytes(capture).forEach((b, i) => expect(zeros(b), `array ${i} before the vault's wipe`).toBe(false));
            const { account, store } = seen.ready[0]! as { account: Parameters<typeof wipeAtLock>[1]; store: Parameters<typeof wipeAtLock>[0] };
            await wipeAtLock(store, account, capture.opened);
            expect({ closed: entry.closed, wiped: entry.wiped }).toEqual({ closed: 1, wiped: 1 });
            openedBytes(capture).forEach((b, i) => expect(zeros(b), `array ${i} after the vault's wipe`).toBe(true));
            return;
          }
          expect({
            ready: seen.ready.length,
            opened: openedBytes(capture).map(zeros),
            kit: zeros(capture.kit.secret),
            password: capture.hold.password,
            ended: capture.hold.ended !== null && capture.hold.ended !== "used",
            record: loadSession(),
          }).toEqual({ ready: 0, opened: [true, true, true, true], kit: true, password: null, ended: true, record: null });
        } finally {
          if (!unmounted) await d.unmount();
        }
      });
    }
  }
});

/**
 * The same seven end roads at the same four phases on the sign-up's and the kit recovery's kit step, drawn from the first
 * screen with the person's acts (the registration and the commit answer at once), and at two phases before the kit step:
 * the registration or the commit in flight (its answer held back until the end has landed) and the sign-up's record step
 * (the recovery choice refused once). Before the hand-over every cell finds
 * the opened keys and the kit secret zero, the typed password in no state and no field, the first step back, the flow's own
 * session ended once, no vault opened and no session record left. After the hand-over the keys are the session's.
 */
type Screen = "sign-up" | "kit recovery";

const STEP_NOT_APPLICABLE: Partial<Record<Road, Partial<Record<Phase, string>>>> = {
  "lock here": {
    "before enter": "no Lock control outside the open vault",
    "during enter": "no Lock control outside the open vault",
    "retry view": "no Lock control outside the open vault",
  },
  idle: {
    "before enter": "App's idle timer is off with no vault open",
    "during enter": "App's idle timer is off with no vault open",
    "retry view": "App's idle timer is off with no vault open; the view's own limit is the timeout row",
  },
  timeout: {
    "during enter": "the kit's idle limit is off while the entry runs",
    "after hand-over": "the screen is gone once the vault opened: no kit idle limit stands",
    "request in flight": "no idle limit stands while the registration or the commit is sent: no kit is on the screen yet, and the request is not cancelled in this stage",
  },
};

/**
 * The two phases before the kit step: the registration or the commit sent and not answered yet (the hold is made before
 * the send), and the sign-up's record step (the recovery choice not saved; "Try again" shown). Cells that cannot exist:
 */
const BEFORE_KIT_NOT_APPLICABLE: Record<Screen, Partial<Record<Road, Partial<Record<Phase, string>>>>> = {
  "sign-up": {
    "lock here": { "request in flight": "no Lock control outside the open vault", "record step": "no Lock control outside the open vault" },
    idle: { "request in flight": "App's idle timer is off with no vault open", "record step": "App's idle timer is off with no vault open; the step's own limit is the timeout row" },
  },
  "kit recovery": {
    "lock here": { "request in flight": "no Lock control outside the open vault", "record step": "no Lock control outside the open vault" },
    idle: { "request in flight": "App's idle timer is off with no vault open", "record step": "App's idle timer is off with no vault open" },
    "lock in another tab": { "record step": "the kit recovery writes no recovery record: it has no record step" },
    "sign-out here": { "record step": "the kit recovery writes no recovery record: it has no record step" },
    "sign-out in another tab": { "record step": "the kit recovery writes no recovery record: it has no record step" },
    unmount: { "record step": "the kit recovery writes no recovery record: it has no record step" },
    timeout: { "record step": "the kit recovery writes no recovery record: it has no record step" },
  },
};

const stepNotApplicable = (screen: Screen, road: Road, phase: Phase): string | undefined => STEP_NOT_APPLICABLE[road]?.[phase] ?? BEFORE_KIT_NOT_APPLICABLE[screen][road]?.[phase];

type Fiber = { type: unknown; memoizedState: unknown; child: Fiber | null; sibling: Fiber | null };

/** The typed password in any state hook of the drawn tree or in a field. */
function passwordHeld(page: HTMLElement): boolean {
  // An unmounted tree holds no state: its container no longer names a root.
  const key = Object.keys(page).find((k) => k.startsWith("__reactContainer$"));
  const root = key === undefined ? null : (page as unknown as Record<string, { stateNode: { current: Fiber } } | null>)[key];
  const all: Fiber[] = [];
  const walk = (f: Fiber | null) => {
    for (let n = f; n !== null; n = n.sibling) {
      all.push(n);
      walk(n.child);
    }
  };
  if (root != null) walk(root.stateNode.current);
  type Hook = { memoizedState: unknown; next: Hook | null };
  for (const f of all) {
    if (typeof f.type !== "function") continue;
    for (let h = f.memoizedState as Hook | null; h !== null && typeof h === "object" && "next" in h; h = h.next) {
      if (typeof h.memoizedState === "string" && h.memoizedState.includes(PASSWORD)) return true;
    }
  }
  return [...page.querySelectorAll("input")].some((i) => (i as HTMLInputElement).value.includes(PASSWORD));
}

async function until(what: string, holds: () => boolean, ms = 20_000): Promise<void> {
  const end = Date.now() + ms;
  while (!holds()) {
    if (Date.now() > end) throw new Error(`never: ${what}`);
    await settle(1);
    await new Promise((r) => setTimeout(r, 10));
  }
}

const kitShown = (page: HTMLElement) => (page.textContent ?? "").includes(KIT_TITLE);
/** The screen's first step is back: the sign-up's address form, or the kit recovery's kit field. */
const firstStepShown = (screen: Screen, page: HTMLElement) =>
  screen === "sign-up" ? [...page.querySelectorAll("button")].some((b) => b.textContent === "Send me a code") : page.querySelector("textarea") !== null;

/** The sign-up walked as a person does, up to the registration's send (the account form submitted). */
async function signUpToSend(page: HTMLElement): Promise<void> {
  await click(buttonNamed(page, CREATE_ACCOUNT_HERE));
  const email = page.querySelector("input[type=email]") as HTMLInputElement;
  await type(email, EMAIL);
  await pressEnter(email);
  await until("the code step", () => page.querySelector("input[autocomplete=one-time-code]") !== null);
  const code = page.querySelector("input[autocomplete=one-time-code]") as HTMLInputElement;
  await type(code, "123456");
  await pressEnter(code);
  await until("the account step", () => page.querySelectorAll("input[type=password]").length === 2);
  await type(page.querySelector("input[autocomplete=name]") as HTMLInputElement, "Gil");
  const [pw, again] = [...page.querySelectorAll("input[type=password]")] as HTMLInputElement[];
  await type(pw!, PASSWORD);
  await type(again!, PASSWORD);
  await pressEnter(again);
}

async function signUpToKit(page: HTMLElement): Promise<void> {
  await signUpToSend(page);
  await until("the kit step", () => kitShown(page));
}

/** The kit recovery walked as a person does, up to the commit's send (the new password's form submitted). */
async function recoverToSend(page: HTMLElement): Promise<void> {
  await click(buttonNamed(page, SIGN_IN));
  await click(buttonNamed(page, SIGN_IN_FORGOT));
  await type(page.querySelector("textarea") as unknown as HTMLInputElement, kitDisplayForm(new Uint8Array(32).map((_, i) => i + 40)));
  await type(page.querySelector("input[type=email]") as HTMLInputElement, EMAIL);
  await click(buttonNamed(page, "Continue"));
  await click(buttonNamed(page, "Continue"));
  await until("the new password's form", () => page.querySelectorAll("input[type=password]").length === 2);
  const [pw, again] = [...page.querySelectorAll("input[type=password]")] as HTMLInputElement[];
  await type(pw!, PASSWORD);
  await type(again!, PASSWORD);
  await pressEnter(again);
}

async function recoverToKit(page: HTMLElement): Promise<void> {
  await recoverToSend(page);
  await until("the kit step", () => kitShown(page));
}

const SCREENS: [Screen, (page: HTMLElement) => Promise<void>, (page: HTMLElement) => Promise<void>][] = [
  ["sign-up", signUpToKit, signUpToSend],
  ["kit recovery", recoverToKit, recoverToSend],
];
const STEP_PHASES: Phase[] = [...PHASES, "request in flight", "record step"];
const tryAgainShown = (page: HTMLElement) => [...page.querySelectorAll("button")].some((b) => b.textContent === "Try again");

describe("sign-up and kit recovery: every end of the kit step's hold at every phase", () => {
  beforeAll(async () => {
    await initSodium();
    openPage();
  });
  afterEach(() => {
    vi.useRealTimers();
    vi.unstubAllGlobals();
    entry.go = Promise.resolve();
    entry.closed = 0;
    entry.wiped = 0;
    made.go = Promise.resolve();
    made.sent = 0;
    record.kinds = [];
    record.go = Promise.resolve();
    record.written = 0;
    record.keysWhole = [];
  });
  afterAll(async () => {
    await closePage();
  });

  for (const [screen, toKit, toSend] of SCREENS) {
    for (const road of ROADS) {
      for (const phase of STEP_PHASES) {
        const na = stepNotApplicable(screen, road, phase);
        if (na !== undefined) {
          it.skip(`${screen}: ${road} x ${phase}: not applicable, ${na}`, () => {});
          continue;
        }
        it(`${screen}: ${road} x ${phase}`, async () => {
          vi.useFakeTimers({ toFake: ["setInterval", "clearInterval", "Date"], now: Date.now(), shouldAdvanceTime: true });
          vi.stubGlobal("localStorage", webStorage());
          vi.stubGlobal("sessionStorage", webStorage());
          vi.stubGlobal("fetch", () => Promise.reject(new Error("nothing may be sent")));
          const opened = anOpened();
          const kit: FreshKit = { secret: new Uint8Array(32).map((_, i) => i + 7), pieceId: "piece-1" };
          made.opened = opened;
          made.kit = kit;
          flows.ended = 0;
          let go: () => void = () => {};
          if (phase === "during enter") entry.go = new Promise<void>((resolve) => (go = resolve));
          const confirm = phase === "retry view" ? async () => Promise.reject(new Error("no answer")) : async () => {};
          const wire = { recoverySelfSetup: async () => "unused", recoverySelfConfirm: confirm, signupVerify: async () => ({ signupTicket: "t" }) };
          const ctx = { client: new ApiClient(ORIGIN), wire, pins: {}, origin: ORIGIN, storage: memoryStorage() } as unknown as WebContext;
          const policy = { signup: { mode: "open", full: false, ageConfirmRequired: false, powBits: 0 }, kdfParams: KDF } as never;
          const ready: { account: unknown; store: unknown }[] = [];
          const d = await draw(
            createElement(FreshStart, { ctx, policy, policyError: false, onRetryPolicy: async () => {}, mode: { fresh: true }, onReady: (account, store) => void ready.push({ account, store }), onForget: () => {}, pin: SIGNUP_PIN, cardNotice: null }),
          );
          let unmounted = false;
          // The registration's or the commit's answer, held back by a request-in-flight cell until its end has landed.
          let answer: () => void = () => {};
          try {
            if (phase === "request in flight") {
              made.go = new Promise<void>((resolve) => (answer = resolve));
              await toSend(d.page);
              await until("the request sent", () => made.sent === 1);
            } else if (phase === "record step") {
              record.kinds = ["not_written"];
              await toSend(d.page);
              await until("the record step", () => tryAgainShown(d.page));
            } else await toKit(d.page);
            const secret = kit.secret.slice();
            expect({ password: passwordHeld(d.page), opened: openedBytesOf(opened).some(zeros) }).toEqual({ password: true, opened: false });
            if (phase !== "before enter" && phase !== "request in flight" && phase !== "record step") await confirmTheKit(d.page, secret);
            if (phase === "after hand-over") {
              await settle(6);
              expect(ready).toHaveLength(1);
            }
            if (phase === "retry view") expect([...d.page.querySelectorAll("button")].some((b) => b.textContent === "Try again")).toBe(true);
            // The end road, as App runs it.
            if (road === "lock here" || road === "lock in another tab" || road === "idle") await act(async () => endKitCaptures("lock"));
            else if (road === "sign-out here") {
              await act(async () => endKitCaptures("sign_out"));
              clearSession();
            } else if (road === "sign-out in another tab") await act(async () => endKitCaptures("sign_out"));
            else if (road === "unmount") {
              unmounted = true;
              await d.unmount();
            } else {
              await act(async () => {
                vi.advanceTimersByTime((KIT_IDLE_SECONDS + 2) * 1_000);
              });
            }
            if (phase === "during enter") await act(async () => go());
            if (phase === "request in flight") await act(async () => answer());
            await settle(6);
            if (phase === "after hand-over") {
              expect({ flows: flows.ended, password: passwordHeld(d.page) }).toEqual({ flows: 0, password: false });
              openedBytesOf(opened).forEach((b, i) => expect(zeros(b), `array ${i} before the vault's wipe`).toBe(false));
              const { account, store } = ready[0]! as { account: Parameters<typeof wipeAtLock>[1]; store: Parameters<typeof wipeAtLock>[0] };
              await wipeAtLock(store, account, opened);
              openedBytesOf(opened).forEach((b, i) => expect(zeros(b), `array ${i} after the vault's wipe`).toBe(true));
              return;
            }
            expect({
              ready: ready.length,
              opened: openedBytesOf(opened).map(zeros),
              kit: zeros(kit.secret),
              password: passwordHeld(d.page),
              firstStep: unmounted || firstStepShown(screen, d.page),
              flows: flows.ended,
              record: loadSession(),
            }).toEqual({ ready: 0, opened: [true, true, true, true], kit: true, password: false, firstStep: true, flows: 1, record: null });
            // Before the kit step: after the end no kit shows and no "Try again" can make a fresh hold.
            if (phase === "request in flight" || phase === "record step") expect({ kitShown: kitShown(d.page), tryAgain: tryAgainShown(d.page) }).toEqual({ kitShown: false, tryAgain: false });
          } finally {
            if (!unmounted) await d.unmount();
          }
        });
      }
    }
  }
});

/**
 * Abort right after the server accepted, on the kit recovery: the commit is a send the server takes and keeps (a recovery
 * it stored stays stored), so a lock that lands while it is in flight never cancels it. Where the server stored the
 * recovery and this browser refused its answer, the new kit is the only way back into the account: it stays shown on the
 * step that asked for it (never copied by itself), and it is zeroed as soon as that step closes, or at once where the step
 * has gone already. The next sign-in finds the new kit and the new master password in force at the server.
 */
describe("kit recovery: a stored answer that lands after a lock", () => {
  beforeAll(async () => {
    await initSodium();
    openPage();
  });
  afterEach(() => {
    vi.useRealTimers();
    vi.unstubAllGlobals();
    made.go = Promise.resolve();
    made.sent = 0;
    made.stored = false;
  });
  afterAll(async () => {
    await closePage();
  });

  for (const close of ["the step goes (unmount)", "the step's own idle limit", "the screen went before the answer"] as const) {
    it(`shown on its own step after the lock, zeroed when ${close}`, async () => {
      vi.useFakeTimers({ toFake: ["setInterval", "clearInterval", "Date"], now: Date.now(), shouldAdvanceTime: true });
      vi.stubGlobal("localStorage", webStorage());
      vi.stubGlobal("sessionStorage", webStorage());
      vi.stubGlobal("fetch", () => Promise.reject(new Error("nothing may be sent")));
      const kit: FreshKit = { secret: new Uint8Array(32).map((_, i) => i + 7), pieceId: "piece-1" };
      made.opened = anOpened();
      made.kit = kit;
      made.stored = true;
      let answer: () => void = () => {};
      made.go = new Promise<void>((resolve) => (answer = resolve));
      const wire = { recoverySelfSetup: async () => "unused", recoverySelfConfirm: async () => {}, signupVerify: async () => ({ signupTicket: "t" }) };
      const ctx = { client: new ApiClient(ORIGIN), wire, pins: {}, origin: ORIGIN, storage: memoryStorage() } as unknown as WebContext;
      const policy = { signup: { mode: "open", full: false, ageConfirmRequired: false, powBits: 0 }, kdfParams: KDF } as never;
      const d = await draw(createElement(FreshStart, { ctx, policy, policyError: false, onRetryPolicy: async () => {}, mode: { fresh: true }, onReady: () => {}, onForget: () => {}, pin: SIGNUP_PIN, cardNotice: null }));
      let unmounted = false;
      try {
        await recoverToSend(d.page);
        await until("the commit sent", () => made.sent === 1);
        await act(async () => endKitCaptures("lock"));
        if (close === "the screen went before the answer") {
          unmounted = true;
          await d.unmount();
          await act(async () => answer());
          await settle(6);
          expect(zeros(kit.secret)).toBe(true);
          return;
        }
        await act(async () => answer());
        await until("the stored kit shown", () => kitShown(d.page));
        expect({ kit: zeros(kit.secret), password: passwordHeld(d.page) }).toEqual({ kit: false, password: false });
        if (close === "the step goes (unmount)") {
          unmounted = true;
          await d.unmount();
        } else {
          await act(async () => {
            vi.advanceTimersByTime((KIT_IDLE_SECONDS + 2) * 1_000);
          });
          await settle(6);
          expect(kitShown(d.page)).toBe(false);
        }
        expect(zeros(kit.secret)).toBe(true);
      } finally {
        if (!unmounted) await d.unmount();
      }
    });
  }
});

/**
 * The sign-up's recovery record after the server accepted the registration: its write is a span no end interrupts. An
 * end that lands while the registration or the record's write is in flight lets the write run to its end with the opened
 * keys whole (it holds no password: the typed one is dropped at the end), and only then are the answer's keys and kit
 * zeroed, the flow ended once and the first step back. No kit step and no record step follow the end.
 */
describe("sign-up: the recovery record's write after the accepted registration runs to its end", () => {
  beforeAll(async () => {
    await initSodium();
    openPage();
  });
  afterEach(() => {
    vi.useRealTimers();
    vi.unstubAllGlobals();
    made.go = Promise.resolve();
    made.sent = 0;
    record.kinds = [];
    record.go = Promise.resolve();
    record.written = 0;
    record.keysWhole = [];
  });
  afterAll(async () => {
    await closePage();
  });

  for (const held of ["the registration in flight", "the record's write in flight"] as const) {
    for (const road of ["lock", "sign-out", "unmount"] as const) {
      it(`${road} with ${held}: the record is written with the keys whole, then they are zeroed`, async () => {
        vi.useFakeTimers({ toFake: ["setInterval", "clearInterval", "Date"], now: Date.now(), shouldAdvanceTime: true });
        vi.stubGlobal("localStorage", webStorage());
        vi.stubGlobal("sessionStorage", webStorage());
        vi.stubGlobal("fetch", () => Promise.reject(new Error("nothing may be sent")));
        const opened = anOpened();
        const kit: FreshKit = { secret: new Uint8Array(32).map((_, i) => i + 7), pieceId: "piece-1" };
        made.opened = opened;
        made.kit = kit;
        flows.ended = 0;
        let release: () => void = () => {};
        if (held === "the registration in flight") made.go = new Promise<void>((resolve) => (release = resolve));
        else record.go = new Promise<void>((resolve) => (release = resolve));
        const wire = { recoverySelfSetup: async () => "unused", recoverySelfConfirm: async () => {}, signupVerify: async () => ({ signupTicket: "t" }) };
        const ctx = { client: new ApiClient(ORIGIN), wire, pins: {}, origin: ORIGIN, storage: memoryStorage() } as unknown as WebContext;
        const policy = { signup: { mode: "open", full: false, ageConfirmRequired: false, powBits: 0 }, kdfParams: KDF } as never;
        const d = await draw(createElement(FreshStart, { ctx, policy, policyError: false, onRetryPolicy: async () => {}, mode: { fresh: true }, onReady: () => {}, onForget: () => {}, pin: SIGNUP_PIN, cardNotice: null }));
        let unmounted = false;
        try {
          await signUpToSend(d.page);
          await until("the registration sent", () => made.sent === 1);
          if (held === "the record's write in flight") await settle(6);
          if (road === "lock") await act(async () => endKitCaptures("lock"));
          else if (road === "sign-out") {
            await act(async () => endKitCaptures("sign_out"));
            clearSession();
          } else {
            unmounted = true;
            await d.unmount();
          }
          expect({ password: passwordHeld(d.page), opened: openedBytesOf(opened).map(zeros), written: record.written }).toEqual({ password: false, opened: [false, false, false, false], written: 0 });
          await act(async () => release());
          await settle(6);
          expect({
            written: record.written,
            keysWhole: record.keysWhole,
            opened: openedBytesOf(opened).map(zeros),
            kit: zeros(kit.secret),
            flows: flows.ended,
            firstStep: unmounted || firstStepShown("sign-up", d.page),
          }).toEqual({ written: 1, keysWhole: [true], opened: [true, true, true, true], kit: true, flows: 1, firstStep: true });
          if (!unmounted) expect({ kitShown: kitShown(d.page), tryAgain: tryAgainShown(d.page) }).toEqual({ kitShown: false, tryAgain: false });
        } finally {
          if (!unmounted) await d.unmount();
        }
      });
    }
  }
});

/**
 * The sign-up's stored or untold answer that lands after an end, as the kit recovery's above: the server registered the
 * account (or may have), so its kit is the only way in. It stays shown on the step that asked for it alone, and it is
 * zeroed as soon as that step closes, or at once where the step has gone already.
 */
describe("sign-up: a stored or untold answer that lands after an end", () => {
  beforeAll(async () => {
    await initSodium();
    openPage();
  });
  afterEach(() => {
    vi.useRealTimers();
    vi.unstubAllGlobals();
    made.go = Promise.resolve();
    made.sent = 0;
    made.signupStored = null;
  });
  afterAll(async () => {
    await closePage();
  });

  for (const answerKind of ["stored_unchecked", "unknown"] as const) {
    for (const road of ["lock", "sign-out"] as const) {
      for (const close of ["the step goes (unmount)", "the step's own idle limit", "the screen went before the answer"] as const) {
        it(`${answerKind} after a ${road}: shown on its own step, zeroed when ${close}`, async () => {
          vi.useFakeTimers({ toFake: ["setInterval", "clearInterval", "Date"], now: Date.now(), shouldAdvanceTime: true });
          vi.stubGlobal("localStorage", webStorage());
          vi.stubGlobal("sessionStorage", webStorage());
          vi.stubGlobal("fetch", () => Promise.reject(new Error("nothing may be sent")));
          const kit: FreshKit = { secret: new Uint8Array(32).map((_, i) => i + 7), pieceId: "piece-1" };
          made.opened = anOpened();
          made.kit = kit;
          made.signupStored = answerKind;
          let answer: () => void = () => {};
          made.go = new Promise<void>((resolve) => (answer = resolve));
          const wire = { recoverySelfSetup: async () => "unused", recoverySelfConfirm: async () => {}, signupVerify: async () => ({ signupTicket: "t" }) };
          const ctx = { client: new ApiClient(ORIGIN), wire, pins: {}, origin: ORIGIN, storage: memoryStorage() } as unknown as WebContext;
          const policy = { signup: { mode: "open", full: false, ageConfirmRequired: false, powBits: 0 }, kdfParams: KDF } as never;
          const d = await draw(createElement(FreshStart, { ctx, policy, policyError: false, onRetryPolicy: async () => {}, mode: { fresh: true }, onReady: () => {}, onForget: () => {}, pin: SIGNUP_PIN, cardNotice: null }));
          let unmounted = false;
          try {
            await signUpToSend(d.page);
            await until("the registration sent", () => made.sent === 1);
            if (road === "lock") await act(async () => endKitCaptures("lock"));
            else {
              await act(async () => endKitCaptures("sign_out"));
              clearSession();
            }
            if (close === "the screen went before the answer") {
              unmounted = true;
              await d.unmount();
              await act(async () => answer());
              await settle(6);
              expect(zeros(kit.secret)).toBe(true);
              return;
            }
            await act(async () => answer());
            await until("the stored kit shown", () => kitShown(d.page));
            // Its own step alone: no form of the sign-up stands beside it, and the typed password is gone.
            expect({ kit: zeros(kit.secret), password: passwordHeld(d.page), fields: d.page.querySelectorAll("input[type=password], input[type=email]").length }).toEqual({ kit: false, password: false, fields: 0 });
            if (close === "the step goes (unmount)") {
              unmounted = true;
              await d.unmount();
            } else {
              await act(async () => {
                vi.advanceTimersByTime((KIT_IDLE_SECONDS + 2) * 1_000);
              });
              await settle(6);
              expect(kitShown(d.page)).toBe(false);
            }
            expect(zeros(kit.secret)).toBe(true);
          } finally {
            if (!unmounted) await d.unmount();
          }
        });
      }
    }
  }
});
