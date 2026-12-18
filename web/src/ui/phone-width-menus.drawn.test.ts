// At phone width (560 px and narrower) the vault's toolbar keeps ONE row under the search: one add press that reads
// "+ New" (spoken "New item") opens the menu of the kinds, and one "⋯" press (spoken "More") holds the rest of today's
// toolbar in its order: Import, the two exports and Trash. Wider than 560 px the toolbar stands as it is.
import { afterAll, beforeAll, describe, expect, it } from "vitest";
import { initSodium } from "../crypto/sodium";
import { family } from "../vault/fakesyncserver.testkit";
import { buttonsNamed, click, closePage, openPage } from "./dom.testkit";
import { drawVault, type DrawnVault } from "./vaultscreen.testkit";

beforeAll(async () => {
  await initSodium();
});
afterAll(async () => {
  await closePage();
});

async function drawnAt(width: number): Promise<DrawnVault> {
  openPage().happyDOM.setViewport({ width, height: 844 });
  const { bob } = await family();
  await bob.store.save(null, { type: "login", name: "Shed Y2", login: { username: "bo", password: "ypw5512" } });
  return drawVault(bob);
}

/** The toolbar's buttons a screen reader names [name] (their aria-label). */
const spoken = (page: ParentNode, name: string): HTMLButtonElement[] =>
  [...page.querySelectorAll(".toolbar button")].filter((b) => b.getAttribute("aria-label") === name) as HTMLButtonElement[];

/** The words of the open menu's items, in order. */
const menuWords = (page: ParentNode): (string | null)[] =>
  [...page.querySelectorAll('[role="menu"] [role="menuitem"]')].map((b) => b.textContent);

/** Presses the open menu's item that reads [words]. */
async function choose(page: ParentNode, words: string): Promise<void> {
  const item = [...page.querySelectorAll('[role="menu"] [role="menuitem"]')].find((b) => b.textContent === words);
  expect(item, `the menu offers ${words}: ${JSON.stringify(menuWords(page))}`).toBeDefined();
  await click(item!);
}

describe("the toolbar's other presses at phone width", () => {
  it("control: wider than 560 px Import, Export and Trash stand as their own presses, and nothing is called More", async () => {
    const screen = await drawnAt(1440);
    expect(spoken(screen.page, "Import")).toHaveLength(1);
    expect(spoken(screen.page, "Export")).toHaveLength(1);
    expect(spoken(screen.page, "Trash")).toHaveLength(1);
    expect(spoken(screen.page, "More")).toHaveLength(0);
  }, 120_000);

  it("at 390 px one ⋯ press, spoken More, holds Import, both exports and Trash in the toolbar's order", async () => {
    const screen = await drawnAt(390);
    const more = spoken(screen.page, "More");
    expect(more, "one press called More").toHaveLength(1);
    expect(more[0]!.textContent).toBe("⋯");
    expect(more[0]!.getAttribute("aria-haspopup")).toBe("menu");
    expect(spoken(screen.page, "Import"), "no Import press of its own").toHaveLength(0);
    expect(spoken(screen.page, "Export"), "no Export press of its own").toHaveLength(0);
    expect(spoken(screen.page, "Trash"), "no Trash press of its own").toHaveLength(0);
    await click(more[0]!);
    expect(menuWords(screen.page)).toEqual(["Import", "Back up vault…", "Export for another password manager…", "Trash"]);
  }, 120_000);

  it("at 390 px More's Trash opens the trash, and its Import opens the import", async () => {
    const screen = await drawnAt(390);
    const more = spoken(screen.page, "More");
    expect(more, "one press called More").toHaveLength(1);
    await click(more[0]!);
    await choose(screen.page, "Trash");
    expect([...screen.page.querySelectorAll("h2")].map((h) => h.textContent)).toContain("Trash");
    const again = await drawnAt(390);
    await click(spoken(again.page, "More")[0]!);
    await choose(again.page, "Import");
    expect([...again.page.querySelectorAll("h2")].map((h) => h.textContent)).toContain("Import passwords (CSV)");
  }, 120_000);
});

describe("the add press at phone width", () => {
  it("at 390 px it reads + New, is spoken New item, and opens the menu of the kinds", async () => {
    const screen = await drawnAt(390);
    const add = buttonsNamed(screen.page, "+ New");
    expect(add, "one press that reads + New").toHaveLength(1);
    expect(add[0]!.getAttribute("aria-label")).toBe("New item");
    expect(add[0]!.getAttribute("aria-haspopup")).toBe("menu");
    await click(add[0]!);
    expect(menuWords(screen.page).slice(0, 2)).toEqual(["+ Login", "+ Note"]);
  }, 120_000);
});
