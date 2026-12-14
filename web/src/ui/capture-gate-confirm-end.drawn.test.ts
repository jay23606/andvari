import { act, createElement, useState } from "react";
import { afterAll, beforeAll, describe, expect, it } from "vitest";
import { initSodium } from "../crypto/sodium";
import { kitGroups } from "../crypto/trust/recoverykit";
import type { OpenedAccount } from "../vault/accountopen";
import { type CaptureEnd, endKitCaptures, KitCaptureHold } from "../vault/kitcapture";
import type { KitWire } from "../vault/kitflow";
import type { WebPin } from "../vault/pinstore";
import { buttonNamed, click, closePage, draw, openPage, settle, type } from "./dom.testkit";
import type { WebContext } from "./opensession";
import type { SignInFlow } from "./tabsession";
import { type Capture, CaptureGate } from "./Welcome";

/**
 * A kit capture's gate whose hold ends (a lock, a sign-out, or the gate leaving the page) while the person's confirm of
 * the kit is still on its way to the server: when the confirm comes back, nothing enters the vault. The hold has ended,
 * so the gate does not hand on to the entry, and the vault is never opened. Drawn, with the person's acts: the kit typed
 * back and confirmed, the end landing while the confirm is in flight, then the server's answer.
 */
const ORIGIN = "https://vault.example.org";
const pin = { origin: ORIGIN, card0Hash: "a".repeat(64), name: "RmFtaWx5", kind: "private" } as unknown as WebPin;

/** A server whose confirm answers only when the test says so. */
function slowConfirm() {
  let answer: () => void = () => {};
  const asked: (string | null)[] = [];
  const wire: KitWire = {
    recoverySelfSetup: async () => "unused",
    recoverySelfConfirm: (pieceId) => {
      asked.push(pieceId);
      return new Promise<void>((resolve) => {
        answer = resolve;
      });
    },
  };
  return { wire, asked, answer: () => answer() };
}

function aCapture(): Capture {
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
    flow: {} as SignInFlow,
  };
}

/** The opened keys and the kit secret a capture holds. */
const bytesOf = (c: Capture): Uint8Array[] => [c.opened.uvk, c.opened.identity.privateKey, c.opened.signing.privateKey, c.opened.personalVk!, c.kit.secret];
const zeros = (a: Uint8Array) => a.every((x) => x === 0);

/**
 * The screen that holds the capture: the gate while [show] says so; every entry into the vault is counted, and [fails]
 * makes the entry throw after it was counted.
 */
function drawHolder(start: Capture, wire: KitWire, fails = false) {
  const seen = { entered: [] as unknown[], hide: () => {}, capture: start as Capture | null };
  const ctx = { wire } as unknown as WebContext;
  const enter = async (v: unknown) => {
    seen.entered.push(v);
    if (fails) throw new Error("the vault did not open");
  };
  function Holder() {
    const [capture, setCapture] = useState<Capture | null>(start);
    const [show, setShow] = useState(true);
    seen.capture = capture;
    seen.hide = () => setShow(false);
    if (capture && show) {
      return createElement(CaptureGate, { ctx, capture, enter: enter as never, onForget: () => {}, onGone: () => setCapture(null) });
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

describe("a kit capture's hold that ends while the kit's confirm is in flight", () => {
  beforeAll(async () => {
    await initSodium();
    openPage();
  });
  afterAll(async () => {
    await closePage();
  });

  const cases: { name: string; end: Exclude<CaptureEnd, "used">; land: "keep" | "hide" }[] = [
    { name: "a lock, the gate still on show", end: "lock", land: "keep" },
    { name: "a sign-out, the gate still on show", end: "sign_out", land: "keep" },
    { name: "a lock that takes the gate off the page", end: "lock", land: "hide" },
    { name: "the gate leaving the page (unmount)", end: "abandon", land: "hide" },
  ];
  for (const c of cases) {
    it(`${c.name}: when the confirm comes back, enter() is never called and the vault does not open`, async () => {
      const capture = aCapture();
      const secret = capture.kit.secret.slice();
      const server = slowConfirm();
      const { seen, holder } = drawHolder(capture, server.wire);
      const d = await draw(createElement(holder));
      try {
        await click(buttonNamed(d.page, "I've saved it"));
        await settle();
        await typeTheRightGroups(d.page, secret);
        await click(buttonNamed(d.page, "Confirm"));
        await settle();
        expect(server.asked).toEqual(["piece-1"]);
        expect(capture.hold.ended).toBeNull();
        // The end lands while the confirm is on its way.
        const end = c.end;
        if (end !== "abandon") await act(async () => endKitCaptures(end));
        if (c.land === "hide") await act(async () => seen.hide());
        await settle();
        expect(capture.hold.ended).toBe(c.end);
        // At the end, not only when the screen goes: the keys and the kit secret are zeros and the capture is dropped.
        bytesOf(capture).forEach((b, i) => expect(zeros(b), `array ${i} at the end`).toBe(true));
        expect(seen.capture).toBeNull();
        expect(d.page.textContent).toBe("sign in");
        // The server answers the confirm.
        await act(async () => server.answer());
        await settle(6);
        expect(seen.entered).toEqual([]);
        expect(capture.hold.ended).toBe(c.end);
        bytesOf(capture).forEach((b, i) => expect(zeros(b), `array ${i} after the answer`).toBe(true));
        expect(seen.capture).toBeNull();
        expect([...d.page.querySelectorAll("button")].map((b) => b.textContent)).toEqual([]);
      } finally {
        await d.unmount();
      }
    });
  }

  it("with no end, the confirm's answer enters the vault once (the road in is unchanged)", async () => {
    const capture = aCapture();
    const secret = capture.kit.secret.slice();
    const server = slowConfirm();
    const { seen, holder } = drawHolder(capture, server.wire);
    const d = await draw(createElement(holder));
    try {
      await click(buttonNamed(d.page, "I've saved it"));
      await settle();
      await typeTheRightGroups(d.page, secret);
      await click(buttonNamed(d.page, "Confirm"));
      await settle();
      await act(async () => server.answer());
      await settle(6);
      expect(seen.entered).toHaveLength(1);
      expect(capture.hold.ended).toBe("used");
    } finally {
      await d.unmount();
    }
  });

  it("an entry that throws (not the operator's refusal) ends the hold: the keys are zeros, the capture is dropped, no dead retry", async () => {
    const capture = aCapture();
    const secret = capture.kit.secret.slice();
    const server = slowConfirm();
    const { seen, holder } = drawHolder(capture, server.wire, true);
    const d = await draw(createElement(holder));
    try {
      await click(buttonNamed(d.page, "I've saved it"));
      await settle();
      await typeTheRightGroups(d.page, secret);
      await click(buttonNamed(d.page, "Confirm"));
      await settle();
      await act(async () => server.answer());
      await settle(6);
      expect(seen.entered).toHaveLength(1);
      expect(capture.hold.ended).toBe("abandon");
      bytesOf(capture).forEach((b, i) => expect(zeros(b), `array ${i}`).toBe(true));
      expect(seen.capture).toBeNull();
      expect(d.page.textContent).toBe("sign in");
    } finally {
      await d.unmount();
    }
  });

  it("the gate leaving the page just ahead of the confirm's answer in the same turn: nothing enters", async () => {
    const capture = aCapture();
    const secret = capture.kit.secret.slice();
    const server = slowConfirm();
    const { seen, holder } = drawHolder(capture, server.wire);
    const d = await draw(createElement(holder));
    try {
      await click(buttonNamed(d.page, "I've saved it"));
      await settle();
      await typeTheRightGroups(d.page, secret);
      await click(buttonNamed(d.page, "Confirm"));
      await settle();
      // The kit gate fills the confirmed kit with zeros and hands on at once, in one turn: the gate leaves the page
      // right before that, so its unmount and the confirm's continuation share one turn, the unmount first.
      // React's page code is loaded only once the page is in place (dom.testkit), so its flushSync is read here.
      const { flushSync } = await import("react-dom");
      const own = capture.kit.secret;
      own.fill = function (...a: Parameters<Uint8Array["fill"]>) {
        delete (own as { fill?: unknown }).fill;
        flushSync(() => seen.hide());
        return own.fill(...a);
      };
      await act(async () => server.answer());
      await settle(6);
      expect(seen.entered).toEqual([]);
      expect(capture.hold.ended).toBe("abandon");
      bytesOf(capture).forEach((b, i) => expect(zeros(b), `array ${i}`).toBe(true));
      expect(seen.capture).toBeNull();
    } finally {
      await d.unmount();
    }
  });
});
