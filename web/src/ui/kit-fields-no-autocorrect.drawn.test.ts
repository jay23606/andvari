import "fake-indexeddb/auto";
import { createElement } from "react";
import { afterAll, afterEach, beforeAll, describe, expect, it, vi } from "vitest";
import { ApiClient } from "../api/client";
import { memoryStorage } from "../api/devicesecret";
import type { WireApi } from "../api/wireclient";
import { initSodium } from "../crypto/sodium";
import type { OpenedAccount } from "../vault/accountopen";
import type { KitWire } from "../vault/kitflow";
import type { PinStore, WebPin } from "../vault/pinstore";
import { KIT_PASTE_LABEL, SIGN_IN, SIGN_IN_FORGOT } from "./copy";
import { buttonNamed, click, closePage, draw, type Drawn, openPage } from "./dom.testkit";
import { KDF, ORIGIN, pinnedStore, RemakeServer } from "./forget-earlier.testkit";
import { KitGate } from "./KitCard";
import { FreshStart } from "./Welcome";

/**
 * The recovery kit's own inputs (the kit check's group fields, and the kit's text pasted to recover) take no spell
 * checking, no correction and no capitals: spellcheck "false", autocorrect "off", autocapitalize "off". Drawn.
 */
const pin = { origin: ORIGIN, card0Hash: "a".repeat(64), name: "RmFtaWx5", kind: "private" } as unknown as WebPin;
const opened = { identity: { publicKey: new Uint8Array(32).fill(3) } } as unknown as OpenedAccount;
const secret = new Uint8Array(32).map((_, i) => (i * 7 + 5) & 0xff);

/** The three as the DOM holds them on [el]. */
function three(el: Element): { spellcheck: string | null; autocorrect: string | null; autocapitalize: string | null } {
  return { spellcheck: el.getAttribute("spellcheck"), autocorrect: el.getAttribute("autocorrect"), autocapitalize: el.getAttribute("autocapitalize") };
}
const OFF = { spellcheck: "false", autocorrect: "off", autocapitalize: "off" };

describe("the recovery kit's inputs take no correction", () => {
  let drawn: Drawn | null = null;
  beforeAll(async () => {
    await initSodium();
    openPage();
  });
  afterAll(async () => {
    await closePage();
  });
  afterEach(async () => {
    await drawn?.unmount();
    drawn = null;
    vi.unstubAllGlobals();
  });

  it("the kit check's group fields", async () => {
    const wire: KitWire = { recoverySelfSetup: async () => "unused", recoverySelfConfirm: async () => {} };
    drawn = await draw(
      createElement(KitGate, {
        wire,
        kit: { secret, pieceId: "piece-1" },
        email: "gil@example.org",
        pin,
        opened,
        rotate: async () => ({ secret, pieceId: "piece-2" }),
        describe: () => "failed",
        onDone: () => {},
        onTimeout: () => {},
      }),
    );
    await click(buttonNamed(drawn.page, "I've saved it"));
    const groups = [...drawn.page.querySelectorAll("label")].filter((l) => /^Group \d+$/.test(l.textContent ?? ""));
    expect(groups.length).toBeGreaterThan(0);
    for (const label of groups) {
      const input = drawn.page.querySelector(`#${CSS.escape((label as HTMLLabelElement).htmlFor)}`);
      expect(input?.tagName.toLowerCase()).toBe("input");
      expect({ field: label.textContent, ...three(input!) }).toEqual({ field: label.textContent, ...OFF });
    }
  });

  it("the kit's text, pasted to recover", async () => {
    vi.stubGlobal("fetch", vi.fn(() => Promise.reject(new Error("nothing may be sent"))));
    const pins = await pinnedStore();
    const p = pins.pinFor(ORIGIN);
    if (p === null) throw new Error("no pin");
    const ctx = { client: new ApiClient(ORIGIN), wire: new RemakeServer() as unknown as WireApi, pins: pins as PinStore, origin: ORIGIN, storage: memoryStorage() };
    const policy = { signup: { mode: "open", full: false, ageConfirmRequired: false, powBits: 0 }, kdfParams: KDF } as never;
    drawn = await draw(createElement(FreshStart, { ctx, policy, policyError: false, onRetryPolicy: async () => {}, mode: { fresh: true }, onReady: () => {}, onForget: () => {}, pin: p, cardNotice: null }));
    await click(buttonNamed(drawn.page, SIGN_IN));
    await click(buttonNamed(drawn.page, SIGN_IN_FORGOT));
    const label = [...drawn.page.querySelectorAll("label")].find((l) => (l.textContent ?? "").startsWith(KIT_PASTE_LABEL)) as HTMLLabelElement | undefined;
    expect(label).toBeDefined();
    const field = drawn.page.querySelector(`#${CSS.escape(label!.htmlFor)}`);
    expect(field?.tagName.toLowerCase()).toBe("textarea");
    expect(three(field!)).toEqual(OFF);
  });
});
