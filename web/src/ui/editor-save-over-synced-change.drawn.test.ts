// The vault screen's editor saving over a change another browser made while the editor was open. The editor's save goes
// from the revision the editor opened on, so the server meets the other change as a conflict and neither version is
// lost: the other browser's version stays the item or stands in the list as a conflict copy. Drawn over a real store on
// the grading server of itemcountercheck.testkit.ts, whose pushes can also go unanswered (the browser is offline).
import { afterAll, beforeAll, beforeEach, describe, expect, it } from "vitest";
import type { ItemDoc, Mutation } from "../api/types";
import { initSodium } from "../crypto/sodium";
import { type Browser, freshDb } from "../vault/fakesyncserver.testkit";
import { edit } from "../vault/itemcounter.testkit";
import { type CheckRig, checkRig, usernameOf, withLogin, withPersistentStorage } from "../vault/itemcountercheck.testkit";
import { conflictCopyId } from "../vault/store";
import { buttonNamed, click, closePage, settle, type } from "./dom.testkit";
import { drawVault, type DrawnVault } from "./vaultscreen.testkit";

beforeAll(async () => {
  await initSodium();
});
beforeEach(() => {
  freshDb();
});
afterAll(async () => {
  await closePage();
});

const NAME = "Garden gate";
const ITEM: ItemDoc = { type: "login", name: NAME, login: { username: "gate-keeper", password: "pw-g93", uris: ["https://gate.example.org"] } };
/** The user name the other browser writes while this browser's editor is open. */
const THEIRS = "keeper-from-the-other-browser";
/** The name the person types in this browser's editor. */
const MINE = "Garden gate at home";

interface Bed {
  g: CheckRig;
  id: string;
  screen: DrawnVault;
}

/** The other browser adds [ITEM] to the shared vault, this browser takes it in, and this browser's vault screen is drawn. */
async function bed(withCopy: boolean): Promise<Bed> {
  const g = await checkRig({ withCopy });
  g.server.grades = true;
  await g.alice.store.save(null, ITEM, [], undefined, g.shared);
  await g.bob.store.sync();
  const id = g.bob.store.list().find((i) => i.doc.name === NAME)?.itemId;
  if (id === undefined) throw new Error("rig: this browser does not list the item");
  const screen = await drawVault(g.bob);
  return { g, id, screen };
}

const editorOpen = (screen: DrawnVault): boolean => screen.page.querySelector("form.sheet") !== null;

/** The person opens the item named [name] from the list and presses Edit. */
async function openEditor(screen: DrawnVault, name: string): Promise<void> {
  const row = [...screen.page.querySelectorAll("button.item")].find((b) => b.querySelector(".name")?.textContent === name);
  if (row === undefined) throw new Error(`rig: no row named ${name}`);
  await click(row);
  await click(buttonNamed(screen.page, "Edit"));
  expect(editorOpen(screen), "rig: the editor opens").toBe(true);
}

/** The person presses the editor's Save; the save and what it starts are let settle. */
async function pressSave(screen: DrawnVault): Promise<void> {
  const save = [...screen.page.querySelectorAll("form.sheet button")].find((b) => b.textContent === "Save");
  if (save === undefined) throw new Error("rig: the editor has no Save");
  await click(save);
  await settle(40);
}

/** The person types [name] as the item's name in the open editor and presses Save. */
async function renameAndSave(screen: DrawnVault, name: string): Promise<void> {
  const lab = [...screen.page.querySelectorAll("form.sheet label")].find((l) => l.textContent?.startsWith("Name"));
  const input = lab?.parentElement?.querySelector("input");
  if (!input) throw new Error("rig: the editor has no Name field");
  await type(input as HTMLInputElement, name);
  await pressSave(screen);
}

/** The base revision of the first put of [itemId] among [sent]; null where there is none. */
const baseOf = (sent: readonly Mutation[], itemId: string): number | null => sent.find((m) => m.op === "put" && m.itemId === itemId)?.baseItemRev ?? null;

/** Every version of [itemId] that [who] lists (the item and its conflict copies), by name and user name. */
async function listedVersions(who: Browser, itemId: string, upToRev: number): Promise<{ name: string; username: string | undefined }[]> {
  const ids = new Set([itemId]);
  for (let rev = 1; rev <= upToRev; rev++) ids.add(await conflictCopyId(itemId, rev));
  return who.store
    .list()
    .filter((i) => ids.has(i.itemId))
    .map((i) => ({ name: i.doc.name, username: i.doc.login?.username }));
}

/** Once both browsers synced, each lists the other browser's user name and the name saved here, on the item or a copy. */
async function neitherLost(b: Bed, mine: string): Promise<void> {
  await b.g.bob.store.sync();
  await b.g.alice.store.sync();
  for (const [who, browser] of [["this browser", b.g.bob], ["the other browser", b.g.alice]] as const) {
    const v = await listedVersions(browser, b.id, b.g.server.rev);
    expect(v.some((x) => x.username === THEIRS), `${who}: the other browser's user name is lost: ${JSON.stringify(v)}`).toBe(true);
    expect(v.some((x) => x.name.startsWith(mine)), `${who}: the name saved in the editor is lost: ${JSON.stringify(v)}`).toBe(true);
  }
}

/** The other browser changes the item's user name; this browser's screen takes the change in while its editor stays open. */
async function theirChangeSyncsIn(b: Bed): Promise<void> {
  await edit(b.g.alice, b.id, (d) => withLogin(d, { username: THEIRS }));
  await b.screen.bell();
  expect(usernameOf(b.g.bob, b.id), "rig: the other browser's change reached this browser").toBe(THEIRS);
  expect(editorOpen(b.screen), "rig: the editor stays open").toBe(true);
}

describe("the vault editor's save over a change another browser made while the editor was open", () => {
  it("goes from the revision the editor opened on, and neither version is lost", async () => {
    const b = await bed(false);
    await openEditor(b.screen, NAME);
    const opened = b.g.bob.store.get(b.id)!.rev;
    await theirChangeSyncsIn(b);
    const from = b.g.server.sent.length;
    await renameAndSave(b.screen, MINE);
    await neitherLost(b, MINE);
    expect(baseOf(b.g.server.sent.slice(from), b.id), "the put goes from the revision the editor opened on").toBe(opened);
  });

  it("a save the server did not answer keeps the editor open, and its next Save still goes from the revision the editor opened on", async () => {
    const b = await bed(false);
    await openEditor(b.screen, NAME);
    const opened = b.g.bob.store.get(b.id)!.rev;
    await theirChangeSyncsIn(b);
    b.g.server.noAnswerFor = () => true;
    await renameAndSave(b.screen, MINE);
    expect(editorOpen(b.screen), "a save that was not made keeps the editor open").toBe(true);
    b.g.server.noAnswerFor = null;
    const from = b.g.server.sent.length;
    await pressSave(b.screen);
    await neitherLost(b, MINE);
    expect(baseOf(b.g.server.sent.slice(from), b.id), "the put goes from the revision the editor opened on").toBe(opened);
  });

  it("a save that waits offline goes, when it is sent, from the revision the editor opened on, and neither version is lost", async () => {
    await withPersistentStorage(async () => {
      const b = await bed(true);
      await openEditor(b.screen, NAME);
      const opened = b.g.bob.store.get(b.id)!.rev;
      await theirChangeSyncsIn(b);
      b.g.server.noAnswerFor = () => true;
      const before = b.g.server.sent.length;
      await renameAndSave(b.screen, MINE);
      expect(editorOpen(b.screen), "rig: the save is made and waits offline (the editor closes)").toBe(false);
      expect(baseOf(b.g.server.sent.slice(before), b.id), "rig: nothing of it reached the server yet").toBeNull();
      b.g.server.noAnswerFor = null;
      const from = b.g.server.sent.length;
      await b.g.bob.store.sync();
      const sentBase = baseOf(b.g.server.sent.slice(from), b.id);
      await neitherLost(b, MINE);
      expect(sentBase, "the waiting put goes from the revision the editor opened on").toBe(opened);
    });
  });

  it("an editor opened after a save that waits offline, while the other browser's change holds that same revision at the server: the save meets the conflict and overwrites nothing", async () => {
    await withPersistentStorage(async () => {
      const b = await bed(true);
      // This browser is offline: its puts (they carry the name typed here) get no answer; the other browser's land.
      b.g.server.noAnswerFor = (m) => m.op === "put" && b.g.openPut(m).name !== NAME;
      await openEditor(b.screen, NAME);
      await renameAndSave(b.screen, "Garden gate first");
      expect(editorOpen(b.screen), "rig: the first save is made and waits offline").toBe(false);
      await edit(b.g.alice, b.id, (d) => withLogin(d, { username: THEIRS }));
      const theirs = b.g.server.items.get(b.id)!.rev;
      expect(b.g.bob.store.get(b.id)!.rev, "rig: the revision this browser holds after its waiting save is the other browser's revision at the server").toBe(theirs);
      b.g.server.noAnswerFor = null;
      await openEditor(b.screen, "Garden gate first");
      const from = b.g.server.sent.length;
      await renameAndSave(b.screen, MINE);
      const sentBase = baseOf(b.g.server.sent.slice(from), b.id);
      await neitherLost(b, MINE);
      expect(sentBase, "the put goes from below the other browser's revision, so it meets the conflict").not.toBeNull();
      expect(sentBase!, "the put goes from below the other browser's revision, so it meets the conflict").toBeLessThan(theirs);
    });
  });
});
