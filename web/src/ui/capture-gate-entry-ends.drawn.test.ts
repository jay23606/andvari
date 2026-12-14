import { act, createElement, useState } from "react";
import { afterAll, afterEach, beforeAll, describe, expect, it, vi } from "vitest";
import { initSodium } from "../crypto/sodium";
import { kitGroups } from "../crypto/trust/recoverykit";
import type { OpenedAccount } from "../vault/accountopen";
import { endKitCaptures, KitCaptureHold } from "../vault/kitcapture";
import type { KitWire } from "../vault/kitflow";
import type { WebPin } from "../vault/pinstore";
import { KIT_RETRY_IDLE_WARNING } from "./copy";
import { KIT_IDLE_SECONDS } from "./KitCard";
import { buttonNamed, click, closePage, draw, openPage, settle, type } from "./dom.testkit";
import { OperatorAccountError, type WebContext } from "./opensession";
import { webStorage } from "./restorestop.testkit";
import { loadSession, saveSession } from "./session";
import type { SignInFlow } from "./tabsession";
import { type Capture, CaptureGate, useEnter } from "./Welcome";

/** Every end of a flow's server session the screens asked for, by the flow it named. */
const ended = vi.hoisted(() => ({ flows: [] as unknown[] }));
vi.mock("./tabsession", async (real) => ({
  ...(await real<typeof import("./tabsession")>()),
  abandonSignIn: (_client: unknown, flow: unknown) => {
    ended.flows.push(flow);
    return null;
  },
}));

/** The vault's entry as the test runs it: [first] (the record write, or a refusal), then a wait for [go]. */
const entry = vi.hoisted(() => ({
  first: async () => {},
  go: Promise.resolve() as Promise<void>,
  started: 0,
  closed: 0,
}));
vi.mock("./opensession", async (real) => ({
  ...(await real<typeof import("./opensession")>()),
  enterVault: async () => {
    entry.started += 1;
    await entry.first();
    await entry.go;
    return { account: { wipeVaultKeys: () => {} }, store: { close: () => void (entry.closed += 1), settled: async () => {} }, meta: {} };
  },
}));

/**
 * The ends of a kit capture's entry, drawn with the person's acts: the retry view's idle limit never acts while the
 * entry runs, the session record an entry saved goes when a lock stops that entry on the sign-in road, and the sign-in
 * flow's server session is ended once on the operator road, though the sign-out after it ends the hold too.
 */
const ORIGIN = "https://vault.example.org";
const pin = { origin: ORIGIN, card0Hash: "a".repeat(64), name: "RmFtaWx5", kind: "private" } as unknown as WebPin;
const isTimeoutNotice = (line: string) => line.startsWith("forget Timed out for your security. Sign in again");
const wire: KitWire = { recoverySelfSetup: async () => "unused", recoverySelfConfirm: async () => {} };

function aCapture(kind: SignInFlow["kind"]): Capture {
  const opened = {
    userId: "u-1",
    uvk: new Uint8Array(32).fill(1),
    identity: { publicKey: new Uint8Array(32).fill(9), privateKey: new Uint8Array(32).fill(2) },
    signing: { publicKey: new Uint8Array(32).fill(9), privateKey: new Uint8Array(64).fill(3) },
    genesis: {},
    personalVaultId: "v-1",
    personalVk: new Uint8Array(32).fill(4),
    accountId: "abcd-efgh",
  } as unknown as OpenedAccount;
  return {
    opened,
    keys: { kdfSalt: "c2FsdA", kdfParams: { v: 1, alg: "argon2id13", ops: 3, memBytes: 67108864 } } as Capture["keys"],
    wrap: { kdfSalt: "c2FsdA", kdfParams: { v: 1, alg: "argon2id13", ops: 3, memBytes: 67108864 }, wrappedUvk: "d3JhcA" } as Capture["wrap"],
    email: "gil@example.org",
    pin,
    cardNotice: null,
    kit: { secret: new Uint8Array(32).map((_, i) => i + 7), pieceId: "piece-1" },
    hold: new KitCaptureHold("pw-a1", new Uint8Array(64).fill(5), "u-1", ORIGIN),
    flow: { kind, installed: () => {}, given: () => null },
  };
}

const openedBytes = (c: Capture): Uint8Array[] => [c.opened.uvk, c.opened.identity.privateKey, c.opened.signing.privateKey, c.opened.personalVk!];
const zeros = (a: Uint8Array) => a.every((x) => x === 0);

/** The screen that holds the capture, with the screen's own entry (useEnter); [afterForget] runs after its way out. */
function drawHolder(start: Capture, afterForget: () => void = () => {}, gateWire: KitWire = wire) {
  const seen = { ready: 0, log: [] as string[] };
  const ctx = { wire: gateWire, client: {} } as unknown as WebContext;
  function Holder() {
    const [capture, setCapture] = useState<Capture | null>(start);
    const onForget = (notice?: string) => {
      seen.log.push(`forget ${notice ?? ""}`);
      afterForget();
    };
    const enter = useEnter(
      ctx,
      () => {
        seen.ready += 1;
        seen.log.push("ready");
      },
      onForget,
      "password",
    );
    if (capture) {
      return createElement(CaptureGate, {
        ctx,
        capture,
        enter,
        onForget,
        onGone: () => {
          seen.log.push("gone");
          setCapture(null);
        },
      });
    }
    return createElement("p", null, "sign in");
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

describe("the ends of a kit capture's entry", () => {
  beforeAll(async () => {
    await initSodium();
    openPage();
  });
  afterEach(() => {
    vi.useRealTimers();
    vi.unstubAllGlobals();
    ended.flows = [];
    entry.first = async () => {};
    entry.go = Promise.resolve();
    entry.started = 0;
    entry.closed = 0;
  });
  afterAll(async () => {
    await closePage();
  });

  it("an entry stalled past the retry view's idle limit: nothing is wiped, the flow is not ended, and the vault opens on its own keys", async () => {
    vi.useFakeTimers({ toFake: ["setInterval", "clearInterval", "Date"], now: Date.now(), shouldAdvanceTime: true });
    const capture = aCapture("sign_in");
    const secret = capture.kit.secret.slice();
    let go: () => void = () => {};
    entry.go = new Promise<void>((resolve) => (go = resolve));
    const { seen, holder } = drawHolder(capture);
    const d = await draw(createElement(holder));
    try {
      await confirmTheKit(d.page, secret);
      expect(entry.started).toBe(1);
      vi.setSystemTime(Date.now() + (KIT_IDLE_SECONDS + 1) * 1_000);
      await act(async () => {
        vi.advanceTimersByTime((KIT_IDLE_SECONDS + 1) * 1_000);
      });
      await settle();
      expect(seen.log.filter(isTimeoutNotice)).toEqual([]);
      expect(ended.flows).toEqual([]);
      openedBytes(capture).forEach((b, i) => expect(zeros(b), `array ${i}`).toBe(false));
      await act(async () => go());
      await settle(6);
      expect(seen.ready).toBe(1);
      expect(capture.hold.ended).toBe("used");
      openedBytes(capture).forEach((b, i) => expect(zeros(b), `array ${i} after the entry`).toBe(false));
      expect(seen.log).not.toContain("gone");
    } finally {
      await d.unmount();
    }
  });

  it("sign-in road: the retry view warns 30 seconds before its idle limit, input starts the limit afresh, then it leaves", async () => {
    // The idle check is an interval reading the clock, armed when React runs its effect: faked before the walk.
    vi.useFakeTimers({ toFake: ["setInterval", "clearInterval", "Date"], now: Date.now(), shouldAdvanceTime: true });
    const capture = aCapture("sign_in");
    const secret = capture.kit.secret.slice();
    const noAnswer: KitWire = { recoverySelfSetup: async () => "unused", recoverySelfConfirm: async () => Promise.reject(new Error("no answer")) };
    const { seen, holder } = drawHolder(capture, () => {}, noAnswer);
    const d = await draw(createElement(holder));
    const warned = () => (d.page.textContent ?? "").includes(KIT_RETRY_IDLE_WARNING);
    const tryAgain = () => [...d.page.querySelectorAll("button")].some((b) => b.textContent === "Try again");
    const pass = async (seconds: number) => {
      await act(async () => {
        vi.advanceTimersByTime(seconds * 1_000);
      });
      await settle();
    };
    try {
      await confirmTheKit(d.page, secret);
      expect(tryAgain()).toBe(true);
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
      expect(seen.log.filter(isTimeoutNotice)).toEqual([]);
      expect(tryAgain()).toBe(true);
      expect(warned()).toBe(true);
      await pass(3);
      expect(seen.log.filter(isTimeoutNotice)).toHaveLength(1);
      expect(seen.log).toContain("gone");
      expect(capture.hold.ended).toBe("abandon");
      openedBytes(capture).forEach((b, i) => expect(zeros(b), `array ${i}`).toBe(true));
    } finally {
      await d.unmount();
    }
  });

  it("sign-in road: a lock stopping the entry after it saved the session record removes that record", async () => {
    vi.stubGlobal("localStorage", webStorage());
    vi.stubGlobal("sessionStorage", webStorage());
    entry.first = async () => saveSession({ baseUrl: ORIGIN, userId: "u-1", personalVaultId: "v-1", email: "gil@example.org", tokens: { accessToken: "a", refreshToken: "r" } });
    let go: () => void = () => {};
    entry.go = new Promise<void>((resolve) => (go = resolve));
    const capture = aCapture("sign_in");
    const secret = capture.kit.secret.slice();
    const { seen, holder } = drawHolder(capture);
    const d = await draw(createElement(holder));
    try {
      await confirmTheKit(d.page, secret);
      expect(loadSession()?.userId).toBe("u-1");
      await act(async () => endKitCaptures("lock"));
      await act(async () => go());
      await settle(6);
      expect(seen.ready).toBe(0);
      expect(capture.hold.ended).toBe("lock");
      expect(loadSession()).toBeNull();
      expect(localStorage.getItem("andvari.session")).toBeNull();
    } finally {
      await d.unmount();
    }
  });

  it("sign-in road from an unlock card: a lock stopping the entry puts back the record held before it, with no pair", async () => {
    vi.stubGlobal("localStorage", webStorage());
    vi.stubGlobal("sessionStorage", webStorage());
    saveSession({ baseUrl: ORIGIN, userId: "u-1", personalVaultId: "v-1", email: "gil@example.org", tokens: null });
    const before = loadSession();
    entry.first = async () => saveSession({ baseUrl: ORIGIN, userId: "u-1", personalVaultId: "v-1", email: "gil@example.org", tokens: { accessToken: "a", refreshToken: "r" } });
    let go: () => void = () => {};
    entry.go = new Promise<void>((resolve) => (go = resolve));
    const capture = aCapture("sign_in");
    const secret = capture.kit.secret.slice();
    const { seen, holder } = drawHolder(capture);
    const d = await draw(createElement(holder));
    try {
      await confirmTheKit(d.page, secret);
      expect(loadSession()?.tokens?.refreshToken).toBe("r");
      await act(async () => endKitCaptures("lock"));
      await act(async () => go());
      await settle(6);
      expect(seen.ready).toBe(0);
      expect(loadSession()).toEqual(before);
    } finally {
      await d.unmount();
    }
  });

  it("operator road: the sign-in flow's server session is ended once, though the sign-out after the refusal ends the hold too", async () => {
    entry.first = async () => {
      throw new OperatorAccountError();
    };
    const capture = aCapture("sign_in");
    const secret = capture.kit.secret.slice();
    // App's way out on this road is endByClient, whose sign-out ends every standing capture first.
    const { seen, holder } = drawHolder(capture, () => endKitCaptures("sign_out"));
    const d = await draw(createElement(holder));
    try {
      await confirmTheKit(d.page, secret);
      await settle(6);
      expect(seen.ready).toBe(0);
      expect(seen.log.filter((l) => l.startsWith("forget "))).toHaveLength(1);
      expect(capture.hold.ended).toBe("sign_out");
      openedBytes(capture).forEach((b, i) => expect(zeros(b), `array ${i}`).toBe(true));
      expect(ended.flows).toEqual([capture.flow]);
    } finally {
      await d.unmount();
    }
  });
});
