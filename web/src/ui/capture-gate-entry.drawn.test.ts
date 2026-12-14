import { act, createElement, useState } from "react";
import { afterAll, afterEach, beforeAll, describe, expect, it, vi } from "vitest";
import { initSodium } from "../crypto/sodium";
import { kitGroups } from "../crypto/trust/recoverykit";
import type { OpenedAccount } from "../vault/accountopen";
import { endKitCaptures, KitCaptureHold } from "../vault/kitcapture";
import type { KitWire } from "../vault/kitflow";
import type { WebPin } from "../vault/pinstore";
import { KIT_IDLE_SECONDS } from "./KitCard";
import { buttonNamed, click, closePage, draw, openPage, settle, type } from "./dom.testkit";
import type { WebContext } from "./opensession";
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

/** The vault's entry as the test runs it: waits for [entry.go], then hands back a store and keys the test can watch. */
const entry = vi.hoisted(() => ({
  go: Promise.resolve() as Promise<void>,
  started: 0,
  closed: 0,
  vaultKeysWiped: 0,
}));
vi.mock("./opensession", async (real) => ({
  ...(await real<typeof import("./opensession")>()),
  enterVault: async () => {
    entry.started += 1;
    await entry.go;
    return {
      account: { wipeVaultKeys: () => void (entry.vaultKeysWiped += 1) },
      store: { close: () => void (entry.closed += 1), settled: async () => {} },
      meta: {},
    };
  },
}));

/**
 * A kit capture's gate and the entry it hands on to, drawn with the person's acts: what ends the sign-in flow's server
 * session when the form comes back, the idle limit on the confirm's retry view, a lock landing while the vault's entry
 * is running, a fault after the keys were handed on, and the time limit's notice said no later than the form comes back.
 */
const ORIGIN = "https://vault.example.org";
const pin = { origin: ORIGIN, card0Hash: "a".repeat(64), name: "RmFtaWx5", kind: "private" } as unknown as WebPin;
/** The time limit's notice, as the screen hands it to its way out (read by its first words). */
const isTimeoutNotice = (line: string | undefined) => line !== undefined && line.startsWith("forget Timed out for your security. Sign in again");

function aWire(confirm: () => Promise<void>): KitWire {
  return { recoverySelfSetup: async () => "unused", recoverySelfConfirm: () => confirm() };
}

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

const bytesOf = (c: Capture): Uint8Array[] => [c.opened.uvk, c.opened.identity.privateKey, c.opened.signing.privateKey, c.opened.personalVk!, c.kit.secret];
const zeros = (a: Uint8Array) => a.every((x) => x === 0);

/**
 * The screen that holds the capture, as SignIn and Unlock do: the gate while it holds one, else its form. [fake]: the
 * entry the gate hands on to; without it the screen's own entry (useEnter) runs, whose hand-over is counted in [ready].
 * Every step that matters is written to [log] in the order it came.
 */
function drawHolder(start: Capture, wire: KitWire, opts: { fake?: () => Promise<void>; readyThrows?: boolean } = {}) {
  const seen = { capture: start as Capture | null, ready: 0, log: [] as string[] };
  const ctx = { wire, client: {} } as unknown as WebContext;
  function Holder() {
    const [capture, setCapture] = useState<Capture | null>(start);
    seen.capture = capture;
    const onForget = (notice?: string) => void seen.log.push(`forget ${notice ?? ""}`);
    const real = useEnter(
      ctx,
      () => {
        seen.ready += 1;
        seen.log.push("ready");
        if (opts.readyThrows === true) throw new Error("a fault after the hand-over");
      },
      onForget,
      "password",
    );
    const enter = opts.fake !== undefined ? (opts.fake as never) : real;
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

async function typeTheRightGroups(page: HTMLElement, secret: Uint8Array): Promise<void> {
  const all = kitGroups(secret);
  for (const label of [...page.querySelectorAll("label")]) {
    const m = /^Group (\d+)$/.exec(label.textContent ?? "");
    if (!m) continue;
    const input = page.querySelector(`#${CSS.escape(label.htmlFor)}`) as HTMLInputElement;
    await type(input, all[Number(m[1]) - 1]!);
  }
}

/** The kit saved, typed back and confirmed. */
async function confirmTheKit(page: HTMLElement, secret: Uint8Array): Promise<void> {
  await click(buttonNamed(page, "I've saved it"));
  await settle();
  await typeTheRightGroups(page, secret);
  await click(buttonNamed(page, "Confirm"));
  await settle();
}

describe("a kit capture's gate and the entry it hands on to", () => {
  beforeAll(async () => {
    await initSodium();
    openPage();
  });
  afterEach(() => {
    vi.useRealTimers();
    ended.flows = [];
    entry.go = Promise.resolve();
    entry.started = 0;
    entry.closed = 0;
    entry.vaultKeysWiped = 0;
  });
  afterAll(async () => {
    await closePage();
  });

  it("sign-in road: an entry that throws before the hand-over brings the form back and ends that flow's server session once", async () => {
    const capture = aCapture("sign_in");
    const secret = capture.kit.secret.slice();
    const { seen, holder } = drawHolder(capture, aWire(async () => {}), {
      fake: async () => {
        throw new Error("the vault did not open");
      },
    });
    const d = await draw(createElement(holder));
    try {
      await confirmTheKit(d.page, secret);
      await settle(6);
      expect(capture.hold.ended).toBe("abandon");
      bytesOf(capture).forEach((b, i) => expect(zeros(b), `array ${i}`).toBe(true));
      expect(d.page.textContent).toBe("sign in");
      expect(ended.flows).toEqual([capture.flow]);
    } finally {
      await d.unmount();
    }
  });

  it("sign-in road: a lock with the gate on show brings the form back and ends that flow's server session once", async () => {
    const capture = aCapture("sign_in");
    const { holder } = drawHolder(capture, aWire(async () => {}));
    const d = await draw(createElement(holder));
    try {
      await act(async () => endKitCaptures("lock"));
      await settle();
      expect(capture.hold.ended).toBe("lock");
      expect(d.page.textContent).toBe("sign in");
      expect(ended.flows).toEqual([capture.flow]);
    } finally {
      await d.unmount();
    }
  });

  it("unlock road: an entry that throws brings the unlock card back and keeps its held session (no end is asked)", async () => {
    const capture = aCapture("unlock");
    const secret = capture.kit.secret.slice();
    const { holder } = drawHolder(capture, aWire(async () => {}), {
      fake: async () => {
        throw new Error("the vault did not open");
      },
    });
    const d = await draw(createElement(holder));
    try {
      await confirmTheKit(d.page, secret);
      await settle(6);
      expect(capture.hold.ended).toBe("abandon");
      expect(d.page.textContent).toBe("sign in");
      expect(ended.flows).toEqual([]);
    } finally {
      await d.unmount();
    }
  });

  it("the confirm's retry view left past the idle limit: every array is zeros, the gate is gone, the flow ended once", async () => {
    // The idle check is an interval reading the clock, armed when React runs its effect: the faked interval and clock
    // go in before the walk, moving with real time, so the check is armed on them whichever turn runs that effect.
    vi.useFakeTimers({ toFake: ["setInterval", "clearInterval", "Date"], now: Date.now(), shouldAdvanceTime: true });
    const capture = aCapture("sign_in");
    const secret = capture.kit.secret.slice();
    const { seen, holder } = drawHolder(
      capture,
      aWire(async () => {
        throw new Error("no answer");
      }),
    );
    const d = await draw(createElement(holder));
    try {
      await confirmTheKit(d.page, secret);
      expect(buttonNamed(d.page, "Try again")).toBeTruthy();
      expect(capture.hold.ended).toBeNull();
      vi.setSystemTime(Date.now() + (KIT_IDLE_SECONDS + 1) * 1_000);
      await act(async () => {
        vi.advanceTimersByTime((KIT_IDLE_SECONDS + 1) * 1_000);
      });
      await settle();
      expect(capture.hold.ended).toBe("abandon");
      bytesOf(capture).forEach((b, i) => expect(zeros(b), `array ${i}`).toBe(true));
      expect(d.page.textContent).toBe("sign in");
      expect(seen.log.filter(isTimeoutNotice)).toHaveLength(1);
      expect(ended.flows).toEqual([capture.flow]);
    } finally {
      await d.unmount();
    }
  });

  it("a lock landing while the vault's entry runs: the keys are never handed on, every array is zeros, the gate is gone", async () => {
    const capture = aCapture("sign_in");
    const secret = capture.kit.secret.slice();
    let go: () => void = () => {};
    entry.go = new Promise<void>((resolve) => (go = resolve));
    const { seen, holder } = drawHolder(capture, aWire(async () => {}));
    const d = await draw(createElement(holder));
    try {
      await confirmTheKit(d.page, secret);
      expect(entry.started).toBe(1);
      expect(capture.hold.ended).toBe("used");
      // Another tab locks (App's lock channel ends every standing capture) while the entry is still on its way.
      await act(async () => endKitCaptures("lock"));
      await act(async () => go());
      await settle(6);
      expect(seen.ready).toBe(0);
      expect(capture.hold.ended).toBe("lock");
      bytesOf(capture).forEach((b, i) => expect(zeros(b), `array ${i}`).toBe(true));
      expect(entry.closed).toBe(1);
      await vi.waitFor(() => expect(entry.vaultKeysWiped).toBe(1), { timeout: 10_000, interval: 10 });
      expect(d.page.textContent).toBe("sign in");
    } finally {
      await d.unmount();
    }
  });

  it("a fault after the keys were handed on never zeroes them: the hold stays at its entry", async () => {
    const capture = aCapture("sign_in");
    const secret = capture.kit.secret.slice();
    const { seen, holder } = drawHolder(capture, aWire(async () => {}), { readyThrows: true });
    const d = await draw(createElement(holder));
    try {
      await confirmTheKit(d.page, secret);
      await settle(6);
      expect(seen.ready).toBe(1);
      expect(capture.hold.ended).toBe("used");
      const opened = bytesOf(capture).slice(0, 4);
      opened.forEach((b, i) => expect(zeros(b), `array ${i}`).toBe(false));
      expect(seen.log).not.toContain("gone");
      expect(ended.flows).toEqual([]);
    } finally {
      await d.unmount();
    }
  });

  it("the kit's time limit says its notice before the form comes back, never after", async () => {
    vi.useFakeTimers({ toFake: ["setInterval", "clearInterval", "Date"], now: Date.now(), shouldAdvanceTime: true });
    const capture = aCapture("sign_in");
    const { seen, holder } = drawHolder(capture, aWire(async () => {}));
    const d = await draw(createElement(holder));
    try {
      vi.setSystemTime(Date.now() + (KIT_IDLE_SECONDS + 1) * 1_000);
      await act(async () => {
        vi.advanceTimersByTime((KIT_IDLE_SECONDS + 1) * 1_000);
      });
      await settle();
      expect(d.page.textContent).toBe("sign in");
      expect(seen.log).toHaveLength(2);
      expect(isTimeoutNotice(seen.log[0]), `first: ${seen.log[0]}`).toBe(true);
      expect(seen.log[1]).toBe("gone");
      bytesOf(capture).forEach((b, i) => expect(zeros(b), `array ${i}`).toBe(true));
      expect(ended.flows).toEqual([capture.flow]);
    } finally {
      await d.unmount();
    }
  });
});
