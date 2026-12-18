import { createElement } from "react";
import { afterEach, beforeAll, beforeEach, describe, expect, it } from "vitest";
import type { ItemDoc } from "../api/types";
import { initSodium } from "../crypto/sodium";
import { keptFieldHeard, keptStandIn } from "../vault/askGateSeam";
import { ASK_CANARY, AskClocks, type AskRigData, type AskTab, asking, makeVault, openTab, SEARCHABLE, yes } from "../vault/askgate.testkit";
import { buttonsNamed, click, closePage, draw, type Drawn, openPage, settle } from "./dom.testkit";
import { Editor } from "./Vault";

/**
 * Asking before showing or copying, the web vault's editor with the real gate (these cases pin required behaviour; change
 * one only with a written security review):
 *  - a hidden field the editor holds KEPT shows the fixed mask of eight dots and holds no value;
 *  - its Show goes through the ask outside the grace: the ask goes on show and no value enters the page until the
 *    yes; a cancel leaves nothing; inside the grace it comes at once;
 *  - a screen reader hears, for a kept field, the approved line "{0}, unchanged. Type a new one to replace it."
 *    (the approved wording "editor-secret-kept-hint"), so the dots are never taken for the value.
 */
const MASK = "\u2022".repeat(8);
const KEPT_LINE = ", unchanged. Type a new one to replace it.";
const TOTP_LABEL = "One-time code setup key (otpauth:// link or text)";

let clocks: AskClocks;
let v: AskRigData;
let screen: Drawn | null = null;

beforeAll(async () => {
  await initSodium();
});
beforeEach(async () => {
  openPage();
  clocks = new AskClocks();
  clocks.install();
  v = await makeVault();
});
afterEach(async () => {
  await screen?.unmount();
  screen = null;
  clocks.restore();
  await closePage();
});

const noop = (): void => {};
function drawEditor(tab: AskTab, itemId: string): Promise<Drawn> {
  const e = tab.store.editItem(itemId)!;
  const onSave = async (d: ItemDoc) => tab.store.save(itemId, d, [], undefined, e.vaultId);
  return draw(createElement(Editor, { initial: e.doc, policy: null, ownsTarget: () => true, onSave, onCancel: noop, store: tab.store, itemId }));
}
const fieldNamed = (page: ParentNode, label: string): HTMLInputElement | HTMLTextAreaElement =>
  page.querySelector(`input[aria-label="${label}"], textarea[aria-label="${label}"]`) as HTMLInputElement;
const pageText = (page: HTMLElement): string => page.outerHTML + [...page.querySelectorAll("input, textarea")].map((e) => (e as HTMLInputElement).value).join("|");
const heldValues = (page: HTMLElement): string[] => SEARCHABLE.filter((c) => pageText(page).includes(c));

describe("the editor's kept fields with the real gate", () => {
  it("each kept field shows the fixed mask and holds no value", async () => {
    const tab = await openTab(v);
    screen = await drawEditor(tab, v.loginId);
    expect(heldValues(screen.page), "a stored secret is in the editor before any Show").toEqual([]);
    for (const label of ["Password", TOTP_LABEL]) {
      const f = fieldNamed(screen.page, label);
      expect(f, label).not.toBeNull();
      expect({ value: f.value, standIn: keptStandIn(f) }, label).toEqual({ value: "", standIn: MASK });
    }
    await screen.unmount();
    screen = await drawEditor(tab, v.cardId);
    for (const label of ["Card number", "Security code"]) {
      const f = fieldNamed(screen.page, label);
      expect({ value: f.value, standIn: keptStandIn(f) }, label).toEqual({ value: "", standIn: MASK });
    }
    expect(pageText(screen.page)).not.toContain(ASK_CANARY.CARD_NUMBER);
  });

  it("the Show of a kept field outside the grace is asked first; nothing enters the page before the yes, and a cancel leaves nothing", async () => {
    const tab = await openTab(v);
    screen = await drawEditor(tab, v.loginId);
    await click(buttonsNamed(screen.page, "Show")[0]!);
    await settle();
    const a = asking(tab.gate, "the editor's Show");
    expect(a.use).toBe("show");
    expect(a.itemId).toBe(v.loginId);
    expect(heldValues(screen.page), "the value entered the page before the yes").toEqual([]);
    tab.gate.cancelAsk();
    await settle();
    expect(heldValues(screen.page), "the value entered the page after a cancel").toEqual([]);
    expect(fieldNamed(screen.page, "Password").value).toBe("");
    // Asked again; the yes puts the stored value in the field.
    await click(buttonsNamed(screen.page, "Show")[0]!);
    await settle();
    asking(tab.gate, "the editor's second Show");
    expect(await yes(tab.gate, clocks)).toBe("ok");
    await settle();
    expect(fieldNamed(screen.page, "Password").value).toBe(ASK_CANARY.PASSWORD);
  });

  it("inside the grace the next Show comes at once, with no ask", async () => {
    const tab = await openTab(v);
    screen = await drawEditor(tab, v.loginId);
    const [showPassword] = buttonsNamed(screen.page, "Show");
    await click(showPassword!);
    await settle();
    asking(tab.gate);
    await yes(tab.gate, clocks);
    await settle();
    clocks.advanceMono(5_000);
    const showCode = buttonsNamed(screen.page, "Show")[0]!;
    await click(showCode);
    await settle();
    expect(tab.gate.ask, "asked again inside the grace").toBeNull();
    expect(fieldNamed(screen.page, TOTP_LABEL).value).toBe(ASK_CANARY.TOTP);
  });

  it("a screen reader hears each kept field as kept: '{0}, unchanged. Type a new one to replace it.'", async () => {
    const tab = await openTab(v);
    screen = await drawEditor(tab, v.loginId);
    expect(keptFieldHeard(screen.page, "Password"), "the password field").toBe(`Password${KEPT_LINE}`);
    const code = keptFieldHeard(screen.page, TOTP_LABEL);
    expect(code?.endsWith(KEPT_LINE), `the one-time code key field: ${code}`).toBe(true);
    await screen.unmount();
    screen = await drawEditor(tab, v.cardId);
    for (const label of ["Card number", "Security code"]) {
      const heard = keptFieldHeard(screen.page, label);
      expect(heard, label).toBe(`${label}${KEPT_LINE}`);
      expect(/[\u2022\d]/.test(heard ?? ""), `${label}: neither a dot nor a digit is said`).toBe(false);
    }
  });
});
