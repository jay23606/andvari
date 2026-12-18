// At 1024 px and wider the web vault's page stands in two panes: the list on the left; on the right the item a row
// opened (without its "Back to vault" link, since the list stays beside it), an editor, or, while the list shows items
// and none is chosen, the diamond over one line. Up and Down move the choice through the list, Enter on the chosen row
// opens its editor, and Esc leaves the editor as its Cancel does. Below 1024 px the page is the one column it was, and
// Import, Export and Trash take one column at every width.
import { act } from "react";
import { afterAll, beforeAll, describe, expect, it, vi } from "vitest";
import { initSodium } from "../crypto/sodium";
import { BOB, browser, family, FakeSyncServer, person } from "../vault/fakesyncserver.testkit";
import { answerShowAsk, showOrCopyAsk } from "./askanswer.testkit";
import { buttonsNamed, click, closePage, drawnWhen, focused, openPage, pressEnter, settle, type } from "./dom.testkit";
import { drawVault, type DrawnVault } from "./vaultscreen.testkit";

const LINE = "Choose an item to see it here.";
const ALDER = { name: "Alder W1", password: "pw-alder-w1x" };
const BIRCH = { name: "Birch W2", password: "pw-birch-w2x" };
const CEDAR = { name: "Cedar R3", password: "pw-cedar-r3x" };

beforeAll(async () => {
  await initSodium();
});
afterAll(async () => {
  await closePage();
});

/**
 * Bob's vault drawn [width] px wide: the family's shared "bank" and two logins of his own. [readerItem]: Alice also
 * shares a vault with him as a reader, holding one login. [readOnlyCopy]: the screen is drawn as a read-only copy.
 */
async function drawnAt(width: number, opts: { readerItem?: boolean; readOnlyCopy?: boolean } = {}): Promise<DrawnVault> {
  openPage().happyDOM.setViewport({ width, height: 900 });
  const { alice, bob } = await family();
  for (const it of [ALDER, BIRCH]) await bob.store.save(null, { type: "login", name: it.name, login: { username: "bo", password: it.password } });
  if (opts.readerItem) {
    const ro = await alice.store.createSharedVault("Read only");
    await alice.store.addVaultMember(ro, BOB, "reader");
    await alice.store.save(null, { type: "login", name: CEDAR.name, login: { username: "al", password: CEDAR.password } }, [], undefined, ro);
    await bob.store.sync();
    expect((await bob.shared.answer(bob.shared.pendingAsks()[0]!, true)).kind).toBe("adopted");
    await bob.store.sync();
  }
  if (opts.readOnlyCopy) vi.spyOn(bob.store, "isReadOnlyCopy").mockReturnValue(true);
  return drawVault(bob);
}

/** A vault with no item at all, drawn 1440 px wide. */
async function drawnEmpty(): Promise<DrawnVault> {
  openPage().happyDOM.setViewport({ width: 1440, height: 900 });
  const carol = await browser(new FakeSyncServer(), person("cccccccc-cccc-4ccc-8ccc-cccccccccccc"), []);
  return drawVault(carol);
}

const nameOf = (r: Element): string => r.querySelector(".name")?.textContent ?? "";
/** The list pane's rows, in the list's order. */
const rows = (s: DrawnVault): HTMLButtonElement[] => [...s.page.querySelectorAll(".pane-list .item")] as HTMLButtonElement[];
function row(s: DrawnVault, name: string): HTMLButtonElement {
  const r = rows(s).find((x) => nameOf(x) === name);
  expect(r, `the list pane's row of ${name}`).toBeDefined();
  return r!;
}
function pane(s: DrawnVault): HTMLElement {
  const p = s.page.querySelector(".pane-item") as HTMLElement | null;
  expect(p, "the item pane").not.toBeNull();
  return p!;
}
/** The item pane's title: the item's name, or the editor's title. */
const title = (s: DrawnVault): string | null => pane(s).querySelector("h2")?.textContent ?? null;
/** The names of the rows marked as the chosen one. */
const chosen = (s: DrawnVault): string[] => rows(s).filter((r) => r.getAttribute("aria-current") === "true").map(nameOf);
const backLinks = (s: DrawnVault): number => buttonsNamed(s.page, "‹ Back to vault").length;
/** The page's main column holds the two panes (the stylesheet frames it for them). */
const framed = (s: DrawnVault): boolean => s.page.querySelector("main > .panes") !== null;

/** A key pressed where the focus is (the page's body where nothing has it), or at [at]. */
async function press(key: string, at?: Element | null): Promise<void> {
  const w = openPage();
  const target = (at ?? focused() ?? w.document.body) as unknown as EventTarget;
  await act(async () => {
    target.dispatchEvent(new w.KeyboardEvent("keydown", { key, bubbles: true, cancelable: true }) as unknown as Event);
  });
  await settle();
}

/** The list pane's "+ New" (spoken "New item"). */
function newButton(s: DrawnVault): HTMLButtonElement {
  const b = buttonsNamed(s.page, "+ New");
  expect(b, "one + New").toHaveLength(1);
  return b[0]!;
}

/** Chooses [words] ("+ Login", "+ Note") from the list pane's "+ New" menu. */
async function addNew(s: DrawnVault, words: string): Promise<void> {
  await click(newButton(s));
  const item = [...s.page.querySelectorAll('[role="menu"] [role="menuitem"]')].find((b) => b.textContent === words) as HTMLElement | undefined;
  expect(item, `the menu's ${words}`).toBeDefined();
  await click(item!);
}

/** Presses the item pane's Show of the password, answering the ask when one is drawn. */
async function showPassword(s: DrawnVault): Promise<void> {
  const b = [...pane(s).querySelectorAll("button")].find((x) => x.classList.contains("reveal") && x.textContent === "Show");
  expect(b, "the password's Show").toBeDefined();
  await click(b!);
  if (showOrCopyAsk(s.page) !== null) await answerShowAsk(s.page);
  await settle();
}

describe("the vault page at 1024 px and wider: two panes", () => {
  it("with items and none chosen, the item pane holds the diamond over one line, beside the list", async () => {
    const s = await drawnAt(1440);
    expect(framed(s), "the page is framed for two panes").toBe(true);
    expect(rows(s).map(nameOf).sort()).toEqual([ALDER.name, BIRCH.name, "bank"].sort());
    expect(pane(s).textContent).toBe(LINE);
    expect(pane(s).querySelector("svg")?.getAttribute("width"), "the diamond at 44 px").toBe("44");
    expect(chosen(s)).toEqual([]);
  }, 120_000);

  it("a row opens its item in the pane without Back to vault; the list stays and marks the chosen row", async () => {
    const s = await drawnAt(1440);
    await click(row(s, ALDER.name));
    expect(title(s)).toBe(ALDER.name);
    expect(backLinks(s), "no Back to vault beside the list").toBe(0);
    expect(rows(s)).toHaveLength(3);
    expect(chosen(s)).toEqual([ALDER.name]);
    expect(row(s, ALDER.name).classList.contains("selected")).toBe(true);
    await click(row(s, BIRCH.name));
    expect(title(s)).toBe(BIRCH.name);
    expect(chosen(s)).toEqual([BIRCH.name]);
    expect(row(s, ALDER.name).classList.contains("selected")).toBe(false);
    expect(pane(s).textContent).not.toContain(LINE);
  }, 120_000);

  it("with nothing listed the item pane stays empty: an empty vault, and a search that matches nothing", async () => {
    const empty = await drawnEmpty();
    await drawnWhen(() => empty.text().includes("Nothing here yet."), "the empty vault's line");
    expect(pane(empty).textContent).toBe("");
    expect(pane(empty).querySelector("svg"), "no diamond in the item pane").toBeNull();
    await empty.unmount();
    const s = await drawnAt(1440);
    await type(s.page.querySelector('input[aria-label="Search vault"]') as HTMLInputElement, "zzzz");
    await settle();
    expect(s.text()).toContain("Nothing matches that search.");
    expect(pane(s).textContent).toBe("");
    expect(pane(s).querySelector("svg")).toBeNull();
  }, 120_000);

  it("the list pane's toolbar: the search, then + New (spoken New item) with its menu of the kinds and the Import, Export and Trash presses; no separate add buttons", async () => {
    const s = await drawnAt(1440);
    const bar = s.page.querySelector(".pane-list .toolbar") as HTMLElement;
    expect(bar.firstElementChild?.getAttribute("aria-label"), "the search first").toBe("Search vault");
    expect(newButton(s).getAttribute("aria-label")).toBe("New item");
    for (const words of ["+ Login", "+ Note", "+ Card"]) expect(buttonsNamed(bar, words), words).toHaveLength(0);
    for (const label of ["Import", "Export", "Trash"]) expect(bar.querySelector(`button[aria-label="${label}"]`), label).not.toBeNull();
    expect(bar.querySelector('button[aria-label="More"]'), "no ⋯ menu").toBeNull();
    await click(newButton(s));
    expect([...s.page.querySelectorAll('[role="menu"] [role="menuitem"]')].map((b) => b.textContent).slice(0, 2)).toEqual(["+ Login", "+ Note"]);
    await press("Escape");
  }, 120_000);

  it("a new item's editor and an item's editor open in the pane, beside the list", async () => {
    const s = await drawnAt(1440);
    await addNew(s, "+ Login");
    expect(title(s)).toBe("New login");
    expect(pane(s).querySelector("form")).not.toBeNull();
    expect(rows(s)).toHaveLength(3);
    await click(buttonsNamed(pane(s), "‹ Cancel")[0]!);
    expect(pane(s).textContent).toBe(LINE);
    await click(row(s, ALDER.name));
    await click(buttonsNamed(pane(s), "Edit")[0]!);
    expect(title(s)).toBe("Edit");
    expect(rows(s)).toHaveLength(3);
  }, 120_000);

  it("an item's earlier versions open in the item pane", async () => {
    const s = await drawnAt(1440);
    await click(row(s, ALDER.name));
    await click(buttonsNamed(pane(s), "Earlier versions")[0]!);
    await drawnWhen(() => [...pane(s).querySelectorAll("label")].some((l) => (l.textContent ?? "").startsWith("Earlier versions")), "the earlier versions in the item pane");
    expect(rows(s)).toHaveLength(3);
  }, 120_000);
});

describe("the keys at 1024 px and wider", () => {
  it("Down and Up move the choice through the list's order, and the chosen row takes the focus", async () => {
    const s = await drawnAt(1440);
    const order = rows(s).map(nameOf);
    await press("ArrowDown");
    expect(chosen(s)).toEqual([order[0]]);
    expect(title(s)).toBe(order[0]);
    expect(focused()).toBe(row(s, order[0]!));
    await press("ArrowDown");
    expect(chosen(s)).toEqual([order[1]]);
    expect(focused()).toBe(row(s, order[1]!));
    await press("ArrowUp");
    expect(chosen(s)).toEqual([order[0]]);
    await press("ArrowUp");
    expect(chosen(s), "Up on the first row stays there").toEqual([order[0]]);
  }, 120_000);

  it("with none chosen and nothing focused, Up chooses the last row", async () => {
    const s = await drawnAt(1440);
    (focused() as HTMLElement | null)?.blur();
    const order = rows(s).map(nameOf);
    await press("ArrowUp", openPage().document.body as unknown as Element);
    expect(chosen(s)).toEqual([order.at(-1)]);
    expect(focused()).toBe(row(s, order.at(-1)!));
  }, 120_000);

  it("Down in the search field (focused as the vault opens under a mouse) chooses the first row and gives it the focus", async () => {
    const s = await drawnAt(1440);
    const search = s.page.querySelector('input[aria-label="Search vault"]') as HTMLInputElement;
    search.focus();
    const order = rows(s).map(nameOf);
    await press("ArrowDown", search);
    expect(chosen(s)).toEqual([order[0]]);
    expect(focused()).toBe(row(s, order[0]!));
  }, 120_000);

  it("a key in another field stays the field's: Down on the sort choice chooses nothing", async () => {
    const s = await drawnAt(1440);
    const sort = s.page.querySelector('select[aria-label="Sort"]') as HTMLSelectElement;
    sort.focus();
    await press("ArrowDown", sort);
    expect(chosen(s)).toEqual([]);
    expect(pane(s).textContent).toBe(LINE);
  }, 120_000);

  it("Enter on the chosen row opens its editor in the pane", async () => {
    const s = await drawnAt(1440);
    await press("ArrowDown");
    await pressEnter(focused()!);
    expect(title(s)).toBe("Edit");
    expect(rows(s)).toHaveLength(3);
  }, 120_000);

  it("Esc leaves an unchanged editor at once; with typed changes it asks first, as Cancel does", async () => {
    const s = await drawnAt(1440);
    await click(row(s, ALDER.name));
    await click(buttonsNamed(pane(s), "Edit")[0]!);
    await press("Escape");
    expect(pane(s).querySelector("form"), "the unchanged editor is left").toBeNull();
    expect(title(s)).toBe(ALDER.name);
    await click(buttonsNamed(pane(s), "Edit")[0]!);
    await type(pane(s).querySelector("form input") as HTMLInputElement, "Alder W1 renamed");
    await settle();
    await press("Escape");
    expect(buttonsNamed(pane(s), "Discard changes?").length, "typed changes are asked about first").toBeGreaterThan(0);
    expect(pane(s).querySelector("form")).not.toBeNull();
    await press("Escape");
    expect(pane(s).querySelector("form"), "the second Esc discards").toBeNull();
    expect(title(s)).toBe(ALDER.name);
  }, 120_000);

  it("Esc is the ask's while it stands over the editor: the ask closes and the editor stays", async () => {
    const s = await drawnAt(1440);
    await click(row(s, ALDER.name));
    await click(buttonsNamed(pane(s), "Edit")[0]!);
    const show = buttonsNamed(pane(s), "Show")[0];
    expect(show, "the editor's Show of the kept password").toBeDefined();
    await click(show!);
    const ask = showOrCopyAsk(s.page);
    expect(ask, "the ask before showing stands").not.toBeNull();
    const field = ask!.querySelector("input") as HTMLInputElement;
    field.focus();
    await press("Escape", field);
    expect(showOrCopyAsk(s.page), "Esc closed the ask").toBeNull();
    expect(pane(s).querySelector("form"), "and left the editor open").not.toBeNull();
    await press("Escape");
    expect(pane(s).querySelector("form"), "the next Esc leaves the unchanged editor").toBeNull();
  }, 120_000);
});

describe("what the two panes keep", () => {
  it("beside an editor with typed changes, a row or an add press asks first, as Cancel does, and the typing stays", async () => {
    const s = await drawnAt(1440);
    await addNew(s, "+ Login");
    await click(row(s, ALDER.name));
    expect(title(s), "an unchanged editor simply gives way to the row").toBe(ALDER.name);
    await click(buttonsNamed(pane(s), "Edit")[0]!);
    await type(pane(s).querySelector("form input") as HTMLInputElement, "Alder W1 renamed");
    await settle();
    await click(row(s, BIRCH.name));
    expect(buttonsNamed(pane(s), "Discard changes?").length, "the row press asks first").toBeGreaterThan(0);
    expect(title(s)).toBe("Edit");
    expect((pane(s).querySelector("form input") as HTMLInputElement).value, "the typing stays").toBe("Alder W1 renamed");
    await click(row(s, BIRCH.name));
    expect(pane(s).querySelector("form"), "the second press discards, as Cancel's does").toBeNull();
    expect(title(s), "and opens nothing more").toBe(ALDER.name);
    await click(buttonsNamed(pane(s), "Edit")[0]!);
    await type(pane(s).querySelector("form input") as HTMLInputElement, "Alder W1 again");
    await settle();
    for (const pressIt of [() => addNew(s, "+ Login"), () => click(s.page.querySelector('button[aria-label="Import"]')!), () => click(s.page.querySelector('button[aria-label="Trash"]')!)]) {
      await pressIt();
      expect(title(s), "the editor stays").toBe("Edit");
      expect((pane(s).querySelector("form input") as HTMLInputElement).value).toBe("Alder W1 again");
      expect(buttonsNamed(pane(s), "Discard changes?").length).toBeGreaterThan(0);
      // Typing again takes the question back, as it does after a Cancel press.
      await type(pane(s).querySelector("form input") as HTMLInputElement, "Alder W1 again");
      await type(pane(s).querySelector("form input") as HTMLInputElement, "Alder W1 again!");
      await type(pane(s).querySelector("form input") as HTMLInputElement, "Alder W1 again");
      await settle();
    }
  }, 120_000);
});

describe("what the two panes keep closed", () => {
  it("a password shown in the item pane is hidden again when another item is chosen, and when its editor closes", async () => {
    const s = await drawnAt(1440);
    await click(row(s, ALDER.name));
    await showPassword(s);
    expect(s.html(), "shown").toContain(ALDER.password);
    await click(row(s, BIRCH.name));
    expect(s.html(), "another item chosen by a click").not.toContain(ALDER.password);
    await click(row(s, ALDER.name));
    expect(s.html(), "chosen again, it is hidden").not.toContain(ALDER.password);
    await showPassword(s);
    expect(s.html()).toContain(ALDER.password);
    row(s, ALDER.name).focus();
    await press("ArrowDown");
    expect(chosen(s)).not.toEqual([ALDER.name]);
    expect(s.html(), "another item chosen by a key").not.toContain(ALDER.password);
    await click(row(s, ALDER.name));
    await showPassword(s);
    expect(s.html()).toContain(ALDER.password);
    await click(buttonsNamed(pane(s), "Edit")[0]!);
    expect(s.html(), "the editor holds no hidden value").not.toContain(ALDER.password);
    await press("Escape");
    expect(title(s)).toBe(ALDER.name);
    expect(s.html(), "the editor closed: the password is hidden again").not.toContain(ALDER.password);
  }, 120_000);

  it("a read-only copy offers no add, no import and no edit in the two panes", async () => {
    const s = await drawnAt(1440, { readOnlyCopy: true });
    expect(framed(s)).toBe(true);
    for (const words of ["+ Login", "+ Note", "+ Card", "+ New"]) expect(buttonsNamed(s.page, words), words).toHaveLength(0);
    expect(s.page.querySelector('button[aria-label="New item"]'), "no New item").toBeNull();
    expect(s.page.querySelector('button[aria-label="Import"]'), "no Import").toBeNull();
    await click(row(s, ALDER.name));
    expect(title(s)).toBe(ALDER.name);
    expect(buttonsNamed(pane(s), "Edit"), "no Edit").toHaveLength(0);
    row(s, ALDER.name).focus();
    await pressEnter(row(s, ALDER.name));
    expect(pane(s).querySelector("form"), "Enter opens no editor").toBeNull();
    expect(title(s)).toBe(ALDER.name);
  }, 120_000);

  it("an item a reader holds: Enter on its chosen row opens no editor", async () => {
    const s = await drawnAt(1440, { readerItem: true });
    await click(row(s, CEDAR.name));
    expect(title(s)).toBe(CEDAR.name);
    expect(buttonsNamed(pane(s), "Edit"), "no Edit for a reader").toHaveLength(0);
    row(s, CEDAR.name).focus();
    await pressEnter(row(s, CEDAR.name));
    expect(pane(s).querySelector("form"), "Enter opens no editor").toBeNull();
  }, 120_000);
});

describe("one column", () => {
  it("control: at 1023 px the page is the one column it was, and the keys move nothing", async () => {
    const s = await drawnAt(1023);
    expect(s.page.querySelector(".panes")).toBeNull();
    expect(framed(s)).toBe(false);
    expect(s.text()).not.toContain(LINE);
    await press("ArrowDown");
    expect(s.page.querySelector('.item[aria-current="true"]')).toBeNull();
    const r = [...s.page.querySelectorAll(".vault-list .item")].find((x) => nameOf(x) === ALDER.name);
    expect(r).toBeDefined();
    await click(r!);
    expect(backLinks(s), "the item has its Back to vault").toBe(1);
    expect(s.page.querySelectorAll(".vault-list .item"), "the list gives way to the item").toHaveLength(0);
  }, 120_000);

  it("Import, Export and Trash take one column at 1440 px", async () => {
    const s = await drawnAt(1440);
    await click(s.page.querySelector('button[aria-label="Import"]')!);
    expect(s.text()).toContain("Import passwords (CSV)");
    expect(s.page.querySelector(".panes")).toBeNull();
    expect(framed(s)).toBe(false);
    await click(buttonsNamed(s.page, "‹ Back to vault")[0]!);
    expect(s.page.querySelector(".panes"), "back on the vault's two panes").not.toBeNull();
    await click(s.page.querySelector('button[aria-label="Export"]')!);
    await click([...s.page.querySelectorAll('[role="menu"] [role="menuitem"]')].find((b) => b.textContent === "Back up vault…")!);
    expect(s.page.querySelector(".panes")).toBeNull();
    expect(framed(s)).toBe(false);
    await click(buttonsNamed(s.page, "‹ Back to vault")[0]!);
    await click(s.page.querySelector('button[aria-label="Trash"]')!);
    expect(s.page.querySelector(".panes")).toBeNull();
    expect(framed(s)).toBe(false);
  }, 120_000);
});
