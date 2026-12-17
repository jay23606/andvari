// The files added to or removed from an open editor, and the Health button of the top bar. The editor is never drawn
// under Health: while an editor is open, Health asks the editor to close first, and an editor holding work asks
// "Discard changes?" and stays open. So the files it holds stay with it, and its Save keeps them.
import { afterAll, beforeAll, describe, expect, it } from "vitest";
import { toB64, utf8 } from "../crypto/bytes";
import { randomBytes } from "../crypto/provider";
import { initSodium } from "../crypto/sodium";
import type { ItemDoc } from "../api/types";
import { family, freshDb } from "../vault/fakesyncserver.testkit";
import { buttonNamed, click, closePage } from "./dom.testkit";
import { byText, drawVault, type DrawnVault } from "./vaultscreen.testkit";

beforeAll(async () => {
  await initSodium();
});
afterAll(async () => {
  await closePage();
});

const SHED: ItemDoc = { type: "login", name: "Garden shed", login: { username: "shed-41", password: "pw-a1", uris: ["https://shed.example.org"] } };
const KEPT_FILE = "shed-plan.txt";
const ADDED_FILE = "trip-list.txt";

/** Alice owns "Family" with [SHED] holding one file; bob, a writer of it, has the vault screen open. */
async function opened() {
  freshDb();
  const { alice, bob, old } = await family();
  const files = [{ id: "4d2a7c1e-8b3f-4e6a-9c5d-1f0e2b3a4c5d", data: utf8("the shed's plan") }];
  const doc: ItemDoc = { ...SHED, attachments: [{ id: files[0]!.id, name: KEPT_FILE, size: files[0]!.data.length, fileKey: toB64(randomBytes(32)) }] };
  await alice.store.save(null, doc, files, undefined, old);
  await bob.store.sync();
  const shed = bob.store.list().find((i) => i.doc.name === SHED.name)!;
  const screen = await drawVault(bob);
  expect(byText(screen.page, SHED.name), screen.text()).toBeDefined();
  return { bob, shed, screen };
}

async function openEditor(screen: DrawnVault): Promise<void> {
  const row = [...screen.page.querySelectorAll("button.item")].find((b) => b.querySelector(".name")?.textContent === SHED.name);
  expect(row, SHED.name).toBeDefined();
  await click(row!);
  await click(buttonNamed(screen.page, "Edit"));
  expect(screen.page.querySelector("form.sheet")).not.toBeNull();
}

/** A file picked into the editor's Attach files, as the browser hands it to the page. */
async function attach(screen: DrawnVault, name: string, text: string): Promise<void> {
  const win = screen.page.ownerDocument.defaultView as unknown as Window & typeof globalThis;
  const input = [...screen.page.querySelectorAll("input")].find((i) => i.getAttribute("aria-label") === "Attach files") as HTMLInputElement;
  const file = new win.File([text], name, { type: "text/plain" });
  const { act } = await import("react");
  await act(async () => {
    Object.defineProperty(input, "files", { configurable: true, value: [file] });
    input.dispatchEvent(new win.Event("change", { bubbles: true }));
  });
  await screen.bell().catch(() => {});
}

const healthButton = (screen: DrawnVault): HTMLButtonElement =>
  [...screen.page.querySelectorAll("button.navbtn")].find((b) => b.textContent === "Health") as HTMLButtonElement;

/** The files the open editor lists, by name. */
const editorFiles = (screen: DrawnVault): string[] =>
  [...screen.page.querySelectorAll("form.sheet .attach-name")].map((n) => n.textContent ?? "");

/** What the page shows after Health was pressed once over the open editor. */
const afterHealth = (screen: DrawnVault) => ({
  editorOpen: screen.page.querySelector("form.sheet") !== null,
  healthOn: healthButton(screen).getAttribute("aria-current") === "page",
  asked: screen.text().includes("Discard changes?"),
  files: editorFiles(screen),
});

describe("an open editor's files and the Health button", () => {
  it("a file added, then Health pressed: the editor stays open with the file, and its Save keeps it", async () => {
    const { bob, shed, screen } = await opened();
    await openEditor(screen);
    await attach(screen, ADDED_FILE, "the list");
    expect(editorFiles(screen)).toEqual([KEPT_FILE, ADDED_FILE]);
    await click(healthButton(screen));
    expect(afterHealth(screen)).toEqual({ editorOpen: true, healthOn: false, asked: true, files: [KEPT_FILE, ADDED_FILE] });
    await click(buttonNamed(screen.page, "Save"));
    await screen.bell();
    expect(screen.page.querySelector("form.sheet"), screen.text()).toBeNull();
    expect(bob.store.get(shed.itemId)?.doc.attachments?.map((a) => a.name)).toEqual([KEPT_FILE, ADDED_FILE]);
  });

  it("a kept file removed, then Health pressed: the editor stays open without it, and its Save drops it", async () => {
    const { bob, shed, screen } = await opened();
    await openEditor(screen);
    const row = [...screen.page.querySelectorAll("form.sheet .attach-row")].find((r) => r.querySelector(".attach-name")?.textContent === KEPT_FILE)!;
    await click(buttonNamed(row, "Remove"));
    expect(editorFiles(screen)).toEqual([]);
    await click(healthButton(screen));
    expect(afterHealth(screen)).toEqual({ editorOpen: true, healthOn: false, asked: true, files: [] });
    await click(buttonNamed(screen.page, "Save"));
    await screen.bell();
    expect(screen.page.querySelector("form.sheet"), screen.text()).toBeNull();
    expect(bob.store.get(shed.itemId)?.doc.attachments ?? []).toEqual([]);
  });
});
