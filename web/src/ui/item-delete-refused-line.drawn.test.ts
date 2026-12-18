// The vault screen's line for a delete made on this page that the server refused because the item had been changed
// elsewhere first: the server answers `conflict` with the item as it keeps it, which differs from the version the delete
// was made on. The notice list then says the refused delete once, naming the item, in the vault's form or, for a vault
// with no name to show, in the form without one. Drawn over a real store on the server of conflictfiles.testkit.ts,
// which refuses a delete from an older revision as the server does.
import { afterAll, beforeAll, describe, expect, it } from "vitest";
import type { ItemDoc } from "../api/types";
import { initSodium } from "../crypto/sodium";
import { ConflictFilesServer } from "../vault/conflictfiles.testkit";
import { ALICE, BOB, browser, contact, freshDb, listed, person } from "../vault/fakesyncserver.testkit";
import { fill, ITEM_DELETE_REFUSED_ONE, ITEM_DELETE_REFUSED_ONE_NO_VAULT_NAME } from "./copy";
import { buttonNamed, click, closePage, settle } from "./dom.testkit";
import { drawVault, type DrawnVault } from "./vaultscreen.testkit";

beforeAll(async () => {
  await initSodium();
});
afterAll(async () => {
  await closePage();
});

const NAME = "Garden gate";
const ITEM: ItemDoc = { type: "login", name: NAME, login: { username: "gate-keeper", password: "pw-g93", uris: ["https://gate.example.org"] } };
/** The item after the other browser's edit: its user name changed, its name kept. */
const EDITED: ItemDoc = { type: "login", name: NAME, login: { username: "keeper-from-the-other-browser", password: "pw-g93", uris: ["https://gate.example.org"] } };

/**
 * Alice owns a shared vault named [vaultName] and Bob writes in it. Alice adds the item, Bob's browser takes it in, and
 * Bob's vault screen is drawn. Bob's browser keeps no copy at rest.
 */
async function bed(vaultName: string) {
  freshDb();
  const server = new ConflictFilesServer();
  const a = person(ALICE);
  const b = person(BOB);
  const alice = await browser(server, a, [contact(b, "Bob")]);
  const bob = await browser(server, b, [contact(a, "Alice")], {});
  const vaultId = await alice.store.createSharedVault(vaultName);
  await alice.store.addVaultMember(vaultId, BOB, "writer");
  await bob.store.sync();
  expect((await bob.shared.answer(bob.shared.pendingAsks()[0]!, true)).kind, "rig: Bob accepts the vault").toBe("adopted");
  await bob.store.sync();
  expect(listed(bob.store, vaultId), "rig: Bob lists the vault").toBe(true);
  await alice.store.save(null, ITEM, [], undefined, vaultId);
  await bob.store.sync();
  const id = bob.store.list().find((i) => i.doc.name === NAME)?.itemId;
  if (id === undefined) throw new Error("rig: Bob's browser does not list the item");
  const screen = await drawVault(bob);
  return { server, alice, bob, vaultId, id, screen };
}

/** The words of each notice the page draws (a message box with its own Dismiss), in order. */
function noticeLines(screen: DrawnVault): string[] {
  return [...screen.page.querySelectorAll<HTMLElement>("div.msg")]
    .filter((box) => [...box.querySelectorAll("button")].some((x) => x.textContent === "Dismiss"))
    .map((box) => box.firstElementChild?.textContent ?? "");
}

/** The person opens the item named [name] from the list and deletes it with the item view's Delete. */
async function deleteOnThePage(screen: DrawnVault, name: string): Promise<void> {
  const row = [...screen.page.querySelectorAll("button.item")].find((x) => x.querySelector(".name")?.textContent === name);
  if (row === undefined) throw new Error(`rig: no row named ${name}`);
  await click(row);
  await click(buttonNamed(screen.page, "Delete"));
  await click(buttonNamed(screen.page, "Confirm delete"));
  await settle(40);
}

/**
 * The other browser's edit lands first; then Bob's page deletes the item from the revision it holds, and the server
 * refuses the delete with the item as it keeps it (the edited version).
 */
async function deleteRefused(vaultName: string) {
  const b = await bed(vaultName);
  const held = b.bob.store.get(b.id)!.rev;
  await b.alice.store.save(b.id, EDITED, [], undefined, b.vaultId);
  await b.alice.store.sync();
  expect(b.server.items.get(b.id)?.rev ?? 0, "rig: the other browser's edit landed first").toBeGreaterThan(held);
  await deleteOnThePage(b.screen, NAME);
  await b.screen.bell();
  expect(b.server.trail, "rig: the server refused the page's delete as a conflict").toContain(`delete:${b.id}:conflict`);
  return b;
}

describe("a delete made on this page that the server refused because the item had been changed elsewhere first", () => {
  it("is said once, naming the item and its vault, and nothing else is said", async () => {
    const b = await deleteRefused("Family");
    const line = fill(ITEM_DELETE_REFUSED_ONE, NAME, "Family");
    expect(noticeLines(b.screen), "the notice list says the refused delete, and only that").toEqual([line]);
    await b.screen.bell();
    expect(noticeLines(b.screen), "a later sync says nothing more").toEqual([line]);
  });

  it("in a vault with no name to show, is said in the form without the vault", async () => {
    const b = await deleteRefused("");
    expect(noticeLines(b.screen), "the notice list says the refused delete without a vault, and only that").toEqual([fill(ITEM_DELETE_REFUSED_ONE_NO_VAULT_NAME, NAME)]);
  });
});
