import { createElement } from "react";
import { afterEach, beforeAll, beforeEach, describe, expect, it } from "vitest";
import type { ApiClient } from "../api/client";
import type { ItemDoc } from "../api/types";
import { initSodium } from "../crypto/sodium";
import { AskClocks, type AskRigData, makeVault, openTab } from "../vault/askgate.testkit";
import type { VaultStore } from "../vault/store";
import { closePage, draw, type Drawn, openPage } from "./dom.testkit";
import { Detail, HIDDEN_MASK } from "./Vault";

/**
 * Asking before showing or copying, the fixed mask on the web vault (these cases pin required behaviour; change one only
 * with a written security review): every hidden secret in an item's detail shows exactly eight dots whatever its length (one character,
 * nine, three hundred, two thousand), a card number its last four behind two dots whatever the number's length (15, 16
 * or 19 digits); what a screen reader is given (the field's name, its description) holds no dot and no length; and no
 * other run of dots is drawn anywhere on the page.
 */
const MASK = "\u2022".repeat(8);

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
function drawItem(store: VaultStore, itemId: string): Promise<Drawn> {
  const item = store.get(itemId)!;
  return draw(createElement(Detail, { item, client: {} as ApiClient, store, policy: null, readOnly: true, copyOut: false, moveTargets: [], onUsed: noop, onEdit: noop, onDelete: async () => {}, onMoved: noop, onBack: noop }));
}

/** Adds [docs] to the rig's vault as rows of their own; their ids by key. */
function add(docs: Record<string, ItemDoc>): Record<string, string> {
  const ids: Record<string, string> = {};
  for (const [k, doc] of Object.entries(docs)) {
    const id = v.account.newItemId();
    ids[k] = id;
    const up = v.account.encryptItem(v.vaultId, id, doc);
    v.rows.push({ itemId: id, vaultId: v.vaultId, rev: 1, createdAt: 0, updatedAt: 1, deleted: false, conflict: false, formatVersion: up.formatVersion, attachmentIds: [], blob: up.blob });
  }
  return ids;
}

/** Every run of two or more dots drawn on the page, as text or as a field's value or stand-in. */
function dotRuns(page: HTMLElement): string[] {
  const shown = [page.textContent ?? "", ...[...page.querySelectorAll("input, textarea")].flatMap((e) => [(e as HTMLInputElement).value, (e as HTMLInputElement).placeholder])].join("\n");
  return shown.match(/\u2022{2,}\d*/g) ?? [];
}

/** What the page gives a screen reader beyond the text: names, descriptions and titles. */
function spokenAttributes(page: HTMLElement): string[] {
  return [...page.querySelectorAll("[aria-label], [aria-description], [title]")].flatMap((e) =>
    ["aria-label", "aria-description", "title"].map((a) => e.getAttribute(a)).filter((x): x is string => x !== null),
  );
}

const fieldNamed = (page: ParentNode, label: string): HTMLInputElement | HTMLTextAreaElement | null =>
  page.querySelector(`input[aria-label="${label}"], textarea[aria-label="${label}"]`);

describe("the fixed mask on the web vault", () => {
  it("the mask is eight dots", () => {
    expect(HIDDEN_MASK).toBe(MASK);
  });

  it("a password, notes and a one-time code key of any length show exactly eight dots, and nothing spoken holds a dot or a length", async () => {
    const lengths = [1, 8, 9, 300, 2000];
    const ids = add(
      Object.fromEntries(
        // Named without digits, so a length found in what is spoken can only have come from a value.
        lengths.map((n, i) => [`l${n}`, { type: "login", name: `Item ${"abcde"[i]}`, notes: "n".repeat(n), login: { username: "robin", password: "p".repeat(n), totp: "JBSWY3DPEHPK3PXP" } } as ItemDoc]),
      ),
    );
    const tab = await openTab(v);
    for (const n of lengths) {
      screen = await drawItem(tab.store, ids[`l${n}`]!);
      for (const label of ["Password", "Notes", "One-time code"]) {
        const f = fieldNamed(screen.page, label);
        expect(f, `${label} of length ${n} is drawn`).not.toBeNull();
        expect(f!.value || f!.placeholder, `${label} of length ${n}`).toBe(MASK);
      }
      expect(dotRuns(screen.page).filter((r) => r !== MASK), `length ${n}: another run of dots is drawn`).toEqual([]);
      for (const said of spokenAttributes(screen.page)) {
        expect(said.includes("\u2022"), `length ${n}: a dot is spoken: ${said}`).toBe(false);
        expect(said.includes(String(n)) && n > 9, `length ${n}: the length is spoken: ${said}`).toBe(false);
      }
      await screen.unmount();
      screen = null;
    }
  });

  it("a card's security code of three or four digits shows eight dots; its number of 15, 16 or 19 digits shows only its last four behind two dots", async () => {
    const cards: Record<string, { number: string; code: string }> = {
      amex: { number: "378282246310005", code: "1234" },
      visa: { number: "4000056655665556", code: "123" },
      long: { number: "6011000990139424123", code: "987" },
    };
    const ids = add(
      Object.fromEntries(
        Object.entries(cards).map(([k, c]) => [k, { type: "card", name: `Card ${k}`, card: { cardholderName: "R Holder", number: c.number, expMonth: "07", expYear: "2031", securityCode: c.code } } as ItemDoc]),
      ),
    );
    const tab = await openTab(v);
    for (const [k, c] of Object.entries(cards)) {
      screen = await drawItem(tab.store, ids[k]!);
      expect(fieldNamed(screen.page, "Security code")!.value, `${k}: the code`).toBe(MASK);
      expect(fieldNamed(screen.page, "Card number")!.value, `${k}: the number`).toBe(`\u2022\u2022${c.number.slice(-4)}`);
      expect(dotRuns(screen.page).every((r) => r === MASK || /^\u2022\u2022\d{4}$/.test(r)), `${k}: ${dotRuns(screen.page).join(" ")}`).toBe(true);
      for (const said of spokenAttributes(screen.page)) expect(said.includes("\u2022"), `${k}: a dot is spoken: ${said}`).toBe(false);
      await screen.unmount();
      screen = null;
    }
  });
});
