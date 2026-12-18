// The ask before a secret is shown or copied, and before the setting is turned off, when this tab cannot check the
// master password: the dialog says so with its own line, never the wrong-password line, and nothing is shown, copied
// or changed. Drawn over the real gate, with a check that cannot run.
import { createElement, useState } from "react";
import { afterEach, beforeEach, describe, expect, it } from "vitest";
import { memoryStorage } from "../api/devicesecret";
import { askPlaceOf, WebAskGate } from "../vault/askgate";
import type { SecretUse, VaultStore } from "../vault/store";
import { AskAgainSetting, useAskHost } from "./AskAgain";
import { ASK_CONFIRM, ASK_UNCHECKED, ASK_UNCHECKED_SETTING_OFF, ASK_WRONG_PASSWORD } from "./copy";
import { buttonNamed, click, closePage, draw, type Drawn, openPage, settle, type } from "./dom.testkit";

const TYPED = "pw-a1";
const VALUE = "value-1";

function uncheckedGate(): WebAskGate {
  return new WebAskGate(askPlaceOf(memoryStorage()), "user-one", async () => "unchecked", { secret: () => VALUE, versionPassword: () => null });
}

/** A screen that asks for one value through the host and draws what it got. */
function Asker({ gate, use }: { gate: WebAskGate; use: SecretUse }) {
  const host = useAskHost(gate);
  const [got, setGot] = useState("");
  return createElement(
    "div",
    null,
    createElement("button", { type: "button", onClick: () => void host.request("item-1", "password", use).then((v) => setGot(v ?? "")) }, "Ask"),
    createElement("output", null, got),
    host.dialog,
  );
}

const dialog = (page: HTMLElement): HTMLElement | null => page.querySelector('[role="dialog"]');
const errLine = (page: HTMLElement): string | null => dialog(page)?.querySelector(".ask-err")?.textContent ?? null;

let screen: Drawn | null = null;
beforeEach(() => {
  openPage();
});
afterEach(async () => {
  await screen?.unmount();
  screen = null;
  await closePage();
});

describe("an ask this tab cannot check, web vault", () => {
  for (const use of ["show", "copy"] as const) {
    it(`a ${use} draws its own line, never the wrong-password line, and hands nothing over`, async () => {
      const gate = uncheckedGate();
      screen = await draw(createElement(Asker, { gate, use }));
      await click(buttonNamed(screen.page, "Ask"));
      const d = dialog(screen.page)!;
      expect(d).not.toBeNull();
      await type(d.querySelector("input") as HTMLInputElement, TYPED);
      await click(buttonNamed(d, ASK_CONFIRM));
      await settle();
      expect(errLine(screen.page)).toBe(ASK_UNCHECKED);
      expect(screen.page.textContent).not.toContain(ASK_WRONG_PASSWORD);
      expect(dialog(screen.page), "the ask stays").not.toBeNull();
      expect(screen.page.querySelector("output")!.textContent).toBe("");
      expect(gate.wrongAnswers()).toBe(0);
    });
  }

  it("the ask before turning the setting off draws its own line, and the setting stays on", async () => {
    const gate = uncheckedGate();
    screen = await draw(createElement(AskAgainSetting, { store: { askGate: gate } as unknown as VaultStore }));
    await click(screen.page.querySelector('input[role="switch"]')!);
    const d = dialog(screen.page)!;
    expect(d).not.toBeNull();
    await type(d.querySelector("input") as HTMLInputElement, TYPED);
    await click(buttonNamed(d, ASK_CONFIRM));
    await settle();
    expect(errLine(screen.page)).toBe(ASK_UNCHECKED_SETTING_OFF);
    expect(screen.page.textContent).not.toContain(ASK_WRONG_PASSWORD);
    expect(gate.askAgainOn).toBe(true);
    expect((screen.page.querySelector('input[role="switch"]') as HTMLInputElement).checked).toBe(true);
    expect(gate.wrongAnswers()).toBe(0);
  });

  it("the two lines are words of their own", () => {
    expect(typeof ASK_UNCHECKED).toBe("string");
    expect(typeof ASK_UNCHECKED_SETTING_OFF).toBe("string");
    expect(ASK_UNCHECKED).not.toBe(ASK_UNCHECKED_SETTING_OFF);
    expect(ASK_UNCHECKED).not.toBe(ASK_WRONG_PASSWORD);
  });
});
