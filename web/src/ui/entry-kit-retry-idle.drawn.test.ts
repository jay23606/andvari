import "fake-indexeddb/auto";
import { act, createElement } from "react";
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import { ApiClient } from "../api/client";
import { memoryStorage } from "../api/devicesecret";
import type { AccountStateResponseV2 } from "../api/wire";
import type { WireApi } from "../api/wireclient";
import { initSodium } from "../crypto/sodium";
import { kitDisplayForm } from "../crypto/trust/recoverykit";
import type { OpenedAccount } from "../vault/accountopen";
import type { FreshKit } from "../vault/kitflow";
import type { PinStore } from "../vault/pinstore";
import { CREATE_ACCOUNT_HERE, KIT_RETRY_IDLE_WARNING, KIT_TITLE, SIGN_IN, SIGN_IN_FORGOT } from "./copy";
import { KIT_IDLE_SECONDS } from "./KitCard";
import { buttonNamed, click, closePage, draw, type Drawn, openPage, pressEnter, settle, type } from "./dom.testkit";
import { browserStorages, KDF, ORIGIN, pinnedStore, RemakeServer } from "./forget-earlier.testkit";
import { enterVault } from "./opensession";
import { FreshStart } from "./Welcome";

vi.mock("./opensession", async (importOriginal) => {
  const m = await importOriginal<typeof import("./opensession")>();
  return { ...m, enterVault: vi.fn() };
});

/**
 * The sign-up's and the kit recovery's kit gates: a confirm that got no answer leaves the "Try again" view, which holds
 * the opened keys, the kit and the typed password as the kit card did. Left there past the kit's idle limit, it wipes
 * the opened keys and the kit secret, clears the typed password, ends the flow's server session and brings the form
 * back with the time limit's notice, as the sign-in's gate does. Drawn, with the person's acts.
 */
const EMAIL = "alice@example.com";
const PASSWORD = "correct horse Battery 9 staple";
const OLD_PASSWORD = "an older Password 7 for alice";

class NoAnswerServer extends RemakeServer {
  sealedState: string | null = null;
  seq = 0;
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
    throw new Error("no answer");
  }
}

type Fiber = { type: unknown; memoizedState: unknown; memoizedProps: unknown; child: Fiber | null; sibling: Fiber | null };

function fibers(page: HTMLElement): Fiber[] {
  const key = Object.keys(page).find((k) => k.startsWith("__reactContainer$"));
  if (key === undefined) throw new Error("not a React root");
  const out: Fiber[] = [];
  const walk = (f: Fiber | null) => {
    for (let n = f; n !== null; n = n.sibling) {
      out.push(n);
      walk(n.child);
    }
  };
  walk((page as unknown as Record<string, { stateNode: { current: Fiber } }>)[key]!.stateNode.current);
  return out;
}

/** The typed password in any state hook of the drawn tree or in a field. */
function passwordHeld(page: HTMLElement): boolean {
  type Hook = { memoizedState: unknown; next: Hook | null };
  for (const f of fibers(page)) {
    if (typeof f.type !== "function") continue;
    for (let h = f.memoizedState as Hook | null; h !== null && typeof h === "object" && "next" in h; h = h.next) {
      if (typeof h.memoizedState === "string" && h.memoizedState.includes(PASSWORD)) return true;
    }
  }
  return [...page.querySelectorAll("input")].some((i) => (i as HTMLInputElement).value.includes(PASSWORD));
}

/** The kit gate's own props: the kit it shows and the opened account it holds. */
function gateProps(page: HTMLElement): { kit: FreshKit; opened: OpenedAccount } {
  const gate = fibers(page).find((f) => typeof f.type === "function" && (f.type as { name?: string }).name === "KitGate");
  if (gate === undefined) throw new Error("no kit gate");
  return gate.memoizedProps as { kit: FreshKit; opened: OpenedAccount };
}

async function until(what: string, holds: () => boolean, ms = 120_000): Promise<void> {
  const end = Date.now() + ms;
  while (!holds()) {
    if (Date.now() > end) throw new Error(`never: ${what}`);
    await settle(1);
    await new Promise((r) => setTimeout(r, 20));
  }
}

async function typeBack(page: HTMLElement): Promise<void> {
  const groups = [...page.querySelectorAll(".kit-secret span")].map((s) => (s.textContent ?? "").trim());
  await click(buttonNamed(page, "I've saved it"));
  const ask = [...page.querySelectorAll("p")].map((p) => p.textContent ?? "").find((t) => t.startsWith("Type groups")) ?? "";
  const asked = (ask.match(/\d+/g) ?? []).map(Number);
  const inputs = [...page.querySelectorAll("form input")] as HTMLInputElement[];
  for (let i = 0; i < asked.length; i++) await type(inputs[i]!, groups[asked[i]! - 1]!);
  await click(buttonNamed(page, "Confirm"));
}

const zeros = (a: Uint8Array) => a.every((x) => x === 0);
const hasTryAgain = (page: HTMLElement) => [...page.querySelectorAll("button")].some((b) => b.textContent === "Try again");

describe("the confirmed kit's retry view at sign-up and kit recovery, left past the idle limit", () => {
  let st: ReturnType<typeof browserStorages>;
  let drawn: Drawn | null = null;
  let forgot: ReturnType<typeof vi.fn<(notice?: string) => void>>;
  let client: ApiClient;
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
  });
  afterEach(async () => {
    await drawn?.unmount();
    drawn = null;
    vi.useRealTimers();
    vi.restoreAllMocks();
    vi.unstubAllGlobals();
    st.restore();
  });

  async function start(server: NoAnswerServer) {
    const pins = await pinnedStore();
    const pin = pins.pinFor(ORIGIN);
    if (pin === null) throw new Error("no pin");
    client = new ApiClient(ORIGIN);
    const ctx = { client, wire: server as unknown as WireApi, pins: pins as PinStore, origin: ORIGIN, storage: memoryStorage() };
    const policy = { signup: { mode: "open", full: false, ageConfirmRequired: false, powBits: 0 }, kdfParams: KDF } as never;
    drawn = await draw(createElement(FreshStart, { ctx, policy, policyError: false, onRetryPolicy: async () => {}, mode: { fresh: true }, onReady: () => {}, onForget: forgot, pin, cardNotice: null }));
    return { page: drawn.page, pins };
  }

  async function signUpToKit(server: NoAnswerServer) {
    const { page } = await start(server);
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
    return page;
  }

  async function recoverToKit(server: NoAnswerServer) {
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
    await until("the kit step", () => (page.textContent ?? "").includes(KIT_TITLE));
    return page;
  }

  const roads = [
    ["sign-up", signUpToKit],
    ["kit recovery", recoverToKit],
  ] as const;

  for (const [where, toKit] of roads) {
    it(`${where}: the retry view wipes the opened keys and the kit, clears the password, ends the flow and brings the form back with the notice`, async () => {
      // The idle check is an interval reading the clock, armed when React runs its effect: faked before the walk.
      vi.useFakeTimers({ toFake: ["setInterval", "clearInterval", "Date"], now: Date.now(), shouldAdvanceTime: true });
      const server = new NoAnswerServer();
      const page = await toKit(server);
      const { kit, opened } = gateProps(page);
      const held = [opened.uvk, opened.identity.privateKey, opened.signing.privateKey, kit.secret];
      expect(held.some(zeros)).toBe(false);
      await typeBack(page);
      await until("the retry view", () => hasTryAgain(page), 30_000);
      expect(server.sent).toContain("confirm");
      expect(passwordHeld(page)).toBe(true);
      vi.setSystemTime(Date.now() + (KIT_IDLE_SECONDS + 1) * 1_000);
      await act(async () => {
        vi.advanceTimersByTime((KIT_IDLE_SECONDS + 1) * 1_000);
      });
      vi.useRealTimers();
      await settle(6);
      expect({
        notices: forgot.mock.calls.map((c) => c[0] ?? "").filter((n) => n.startsWith("Timed out for your security. Sign in again")).length,
        retryView: hasTryAgain(page),
        password: passwordHeld(page),
        wiped: held.map(zeros),
        tokens: client.getTokens(),
        entered: vi.mocked(enterVault).mock.calls.length,
      }).toEqual({ notices: 1, retryView: false, password: false, wiped: [true, true, true, true], tokens: null, entered: 0 });
    }, 300_000);

    it(`${where}: the retry view warns 30 seconds before its idle limit, input starts the limit afresh, then it leaves`, async () => {
      vi.useFakeTimers({ toFake: ["setInterval", "clearInterval", "Date"], now: Date.now(), shouldAdvanceTime: true });
      const server = new NoAnswerServer();
      const page = await toKit(server);
      await typeBack(page);
      await until("the retry view", () => hasTryAgain(page), 30_000);
      const warned = () => (page.textContent ?? "").includes(KIT_RETRY_IDLE_WARNING);
      const timedOut = () => forgot.mock.calls.map((c) => c[0] ?? "").filter((n) => n.startsWith("Timed out for your security. Sign in again")).length;
      const pass = async (seconds: number) => {
        await act(async () => {
          vi.advanceTimersByTime(seconds * 1_000);
        });
        await settle();
      };
      await pass(KIT_IDLE_SECONDS - 32);
      expect(warned()).toBe(false);
      await pass(3);
      expect(warned()).toBe(true);
      await act(async () => {
        window.dispatchEvent(new KeyboardEvent("keydown", { key: "Shift" }));
      });
      await settle();
      expect(warned()).toBe(false);
      await pass(KIT_IDLE_SECONDS - 2);
      expect({ timedOut: timedOut(), retryView: hasTryAgain(page), warned: warned() }).toEqual({ timedOut: 0, retryView: true, warned: true });
      await pass(3);
      vi.useRealTimers();
      await settle(6);
      expect({ timedOut: timedOut(), retryView: hasTryAgain(page), warned: warned() }).toEqual({ timedOut: 1, retryView: false, warned: false });
    }, 300_000);
  }
});
