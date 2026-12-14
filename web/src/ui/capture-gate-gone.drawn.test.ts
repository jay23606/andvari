import { act, createElement, useState } from "react";
import { afterAll, beforeAll, describe, expect, it } from "vitest";
import { initSodium } from "../crypto/sodium";
import type { OpenedAccount } from "../vault/accountopen";
import { endKitCaptures, KitCaptureHold } from "../vault/kitcapture";
import type { WebPin } from "../vault/pinstore";
import { closePage, draw, openPage, settle } from "./dom.testkit";
import type { WebContext } from "./opensession";
import type { SignInFlow } from "./tabsession";
import { type Capture, CaptureGate } from "./Welcome";

/**
 * A kit capture at sign-in or unlock holds the opened account (its UVK, its private keys, the personal vault key) and the
 * kit's secret while its gate is on show. When the gate goes away without entering the vault (the hold ended by a lock,
 * a sign-out, or the gate leaving on its own), those bytes are filled with zeros and the screen that held the capture
 * drops it. On the road into the vault the keys are the session's and nothing is wiped. Drawn: a screen holding the
 * capture as the unlock card does, whose own branch moves away from the gate as the card's does after a lock.
 */
const ORIGIN = "https://vault.example.org";
const pin = { origin: ORIGIN, card0Hash: "a".repeat(64), name: "RmFtaWx5", kind: "private" } as unknown as WebPin;
const zeros = (a: Uint8Array) => a.every((x) => x === 0);

function aCapture(): { capture: Capture; bytes: Uint8Array[] } {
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
  const kit = { secret: new Uint8Array(32).map((_, i) => i + 7), pieceId: "piece-1" };
  const hold = new KitCaptureHold("pw-a1", new Uint8Array(64).fill(5), "u-1", ORIGIN);
  const capture: Capture = {
    opened,
    keys: { kdfSalt: "c2FsdA", kdfParams: { v: 1, alg: "argon2id13", ops: 3, memBytes: 67108864 } } as Capture["keys"],
    wrap: { kdfSalt: "c2FsdA", kdfParams: { v: 1, alg: "argon2id13", ops: 3, memBytes: 67108864 }, wrappedUvk: "d3JhcA" } as Capture["wrap"],
    email: "gil@example.org",
    pin,
    cardNotice: null,
    kit,
    hold,
    flow: {} as SignInFlow,
  };
  return { capture, bytes: [opened.uvk, opened.identity.privateKey, opened.signing.privateKey, opened.personalVk!, kit.secret] };
}

/** The screen that holds the capture: the gate while [show] says so, its sign-in form otherwise. */
function drawHolder(start: Capture) {
  const seen: { capture: Capture | null; hide: () => void; entered: number } = { capture: start, hide: () => {}, entered: 0 };
  const enter = async () => {
    seen.entered++;
  };
  function Holder() {
    const [capture, setCapture] = useState<Capture | null>(start);
    const [show, setShow] = useState(true);
    seen.capture = capture;
    seen.hide = () => setShow(false);
    if (capture && show) {
      return createElement(CaptureGate, { ctx: {} as WebContext, capture, enter, onForget: () => {}, onGone: () => setCapture(null) });
    }
    return createElement("p", null, "sign in");
  }
  return { seen, holder: Holder };
}

describe("a kit capture's gate that goes away without entering the vault", () => {
  beforeAll(async () => {
    await initSodium();
    openPage();
  });
  afterAll(async () => {
    await closePage();
  });

  for (const end of ["lock", "sign_out", "abandon"] as const) {
    it(`${end}: the opened keys and the kit secret are zeros, and the capture is dropped`, async () => {
      const { capture, bytes } = aCapture();
      const { seen, holder } = drawHolder(capture);
      const d = await draw(createElement(holder));
      try {
        expect(d.page.querySelector(".kit-document")).not.toBeNull();
        expect(bytes.some(zeros)).toBe(false);
        if (end !== "abandon") endKitCaptures(end);
        await act(async () => seen.hide());
        await settle();
        expect(capture.hold.ended).toBe(end);
        bytes.forEach((b, i) => expect(zeros(b), `array ${i}`).toBe(true));
        expect(seen.capture).toBeNull();
      } finally {
        await d.unmount();
      }
    });
  }

  // The screen stays: a lock from another tab (App's lock channel) or a sign-out leaves the unlock card, or the sign-in
  // form on the first screen or the unlock card's sign-in, where it is; only the hold ends. Both screens hold the
  // capture as the holder here does (their gate's onGone drops it).
  for (const end of ["lock", "sign_out"] as const) {
    it(`${end} with the gate kept on show: the keys and the kit secret are zeros at the end, the capture is dropped, the form is back`, async () => {
      const { capture, bytes } = aCapture();
      const { seen, holder } = drawHolder(capture);
      const d = await draw(createElement(holder));
      try {
        expect(d.page.querySelector(".kit-document")).not.toBeNull();
        await act(async () => endKitCaptures(end));
        await settle();
        expect(capture.hold.ended).toBe(end);
        bytes.forEach((b, i) => expect(zeros(b), `array ${i}`).toBe(true));
        expect(seen.capture).toBeNull();
        expect(seen.entered).toBe(0);
        expect(d.page.querySelector(".kit-document")).toBeNull();
        expect([...d.page.querySelectorAll("button")].map((b) => b.textContent)).toEqual([]);
        expect(d.page.textContent).toBe("sign in");
      } finally {
        await d.unmount();
      }
    });
  }

  it("on the road into the vault the keys are left to the session", async () => {
    const { capture, bytes } = aCapture();
    const { seen, holder } = drawHolder(capture);
    const d = await draw(createElement(holder));
    try {
      await capture.hold.enter(async () => {});
      await act(async () => seen.hide());
      await settle();
      expect(capture.hold.ended).toBe("used");
      expect(bytes.slice(0, 4).some(zeros)).toBe(false);
      expect(seen.capture).toBe(capture);
    } finally {
      await d.unmount();
    }
  });
});
