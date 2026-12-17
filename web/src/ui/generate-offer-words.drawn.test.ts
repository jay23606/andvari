// The web's words for the generate offer and the lock, each under its condition and drawn both ways, byte for byte:
// the saved-first line only after a generate save the server took; the site step alone only after a generate save that
// waits in the offline copy, under the save's own waiting line; the not-sent-yet line never (with no offline copy a save
// that cannot reach the server fails); at the next unlock the edit's line naming the item in the same tab, the edit's
// line without a name after a reload (one and many), the new item's line for one and for more than one; nothing where
// nothing unsaved was lost. Drawn over the real store and a fake server with the editor rig (editorLockRig.testkit.ts).
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import { initSodium } from "../crypto/sodium";
import { ALICE } from "../vault/fakesyncserver.testkit";
import { closePage, type } from "./dom.testkit";
import { lock, loadPageAgain } from "./editorLockSeam.testkit";
import {
  drawScreen,
  editorField,
  freshProfile,
  GATE,
  nextUnlock,
  openEditor,
  openNewLogin,
  pressGenerateOffer,
  type Rig,
  type Screen,
  serverIs,
  type ServerIs,
  signedIn,
  toGenerateOffer,
} from "./editorLockRig.testkit";

/** The approved lines, byte for byte; the curly quotes of the edit's line written as escapes. */
const SAVED_SITE_STEP = "The new password is saved. Now change it on the site. If the site doesn't take it, the old one is in this item's earlier versions.";
const EDIT_CUT = (name: string) => `andvari locked while you were editing \u{201c}${name}\u{201d}, so the changes you hadn't saved weren't kept.`;
const NEW_ITEM_CUT = "andvari locked while you were adding an item, so it wasn't saved.";
const EDIT_CUT_AT_REST_ONE = "Before andvari was last closed, it locked while you were editing an item, so the changes you hadn't saved weren't kept. This device no longer knows which item it was.";
const EDIT_CUT_AT_REST_MANY = (n: number) => `Before andvari was last closed, it locked while you were editing ${n} items, so the changes you hadn't saved weren't kept. This device no longer knows which items they were.`;
const NEW_ITEMS_CUT = (n: number) => `andvari locked while you were adding ${n} items, so they weren't saved.`;
const SITE_STEP = "Now change it on the site.";
const NOT_SENT_KEEP_OPEN = "The new password isn't sent yet, and it's kept only while this page stays open and unlocked. Keep it open and unlocked, and change it on the site once it's sent.";
/** The web's own waiting line for a change kept in the offline copy (the list's "pending sync" tag says it too). */
const WAITING_LINE = "Saved on this device \u{2014} waiting to sync when you reconnect";

beforeAll(async () => {
  await initSodium();
});
beforeEach(() => {
  freshProfile();
});
afterEach(() => {
  vi.unstubAllGlobals();
});
afterAll(async () => {
  await closePage();
});

/** What the page says of the generate offer: the outcome's words, and the site step's, each null where not drawn. */
function offerSaid(page: ParentNode): { outcome: string | null; siteStep: string | null } {
  return {
    outcome: page.querySelector("[data-generate-save]")?.textContent ?? null,
    siteStep: page.querySelector("[data-generate-site-step]")?.textContent ?? null,
  };
}

/** The generate offer taken on Alice's login in a browser profile of its own, the server as [mode] says, the offline copy as [copy] says. */
async function offerTaken(copy: boolean, mode: ServerIs): Promise<Screen> {
  freshProfile();
  const rig = await signedIn(ALICE, { copy });
  const screen = await drawScreen(rig.who);
  await toGenerateOffer(screen);
  serverIs(rig, mode);
  await pressGenerateOffer(screen);
  return screen;
}

/** The lines the vault screen says at an unlock of what a lock closed, in order. */
const lockLines = (page: ParentNode): string[] => [...page.querySelectorAll("[data-lock-closed-editor]")].map((e) => e.textContent ?? "");

describe("the generate offer's words", () => {
  it("the saved-first line after a save the server took, and only there: never after a refused save, a waiting one, or with the copy off out of reach", async () => {
    const took = offerSaid((await offerTaken(false, "up")).page);
    const refusedScreen = await offerTaken(false, "refuses-the-login");
    const refused = { step: offerSaid(refusedScreen.page).siteStep, saysSavedFirst: refusedScreen.text().includes(SAVED_SITE_STEP) };
    const waits = offerSaid((await offerTaken(true, "unreachable")).page);
    const copyOffOut = (await offerTaken(false, "unreachable")).text().includes(SAVED_SITE_STEP);
    expect({
      took,
      refused,
      waitsSaysSavedFirst: waits.siteStep === SAVED_SITE_STEP || (waits.outcome ?? "").includes(SAVED_SITE_STEP),
      copyOffOutSaysSavedFirst: copyOffOut,
    }).toEqual({ took: { outcome: SAVED_SITE_STEP, siteStep: SAVED_SITE_STEP }, refused: { step: null, saysSavedFirst: false }, waitsSaysSavedFirst: false, copyOffOutSaysSavedFirst: false });
  }, 60_000);

  it("the site step alone after the save's own waiting line where the save waits in the offline copy, and only there", async () => {
    const waits = offerSaid((await offerTaken(true, "unreachable")).page);
    const took = offerSaid((await offerTaken(true, "up")).page);
    const failed = offerSaid((await offerTaken(true, "server-fault")).page);
    expect({
      waits,
      tookStep: took.siteStep,
      failedStep: failed.siteStep,
    }).toEqual({ waits: { outcome: WAITING_LINE + SITE_STEP, siteStep: SITE_STEP }, tookStep: SAVED_SITE_STEP, failedStep: null });
  }, 60_000);

  it("the not-sent-yet line is never said: with no offline copy a save that cannot reach the server is said as its failure", async () => {
    const screen = await offerTaken(false, "unreachable");
    expect({ saysNotSent: screen.text().includes(NOT_SENT_KEEP_OPEN), siteStep: offerSaid(screen.page).siteStep, failed: screen.page.querySelector('[data-generate-save="FAILED"]') !== null }).toEqual({
      saysNotSent: false,
      siteStep: null,
      failed: true,
    });
  }, 30_000);
});

describe("the next unlock's words", () => {
  /** Alice's login's editor typed into, then the lock. */
  async function editCut(rig: Rig): Promise<void> {
    const screen = await drawScreen(rig.who);
    await openEditor(screen, GATE.name);
    await type(editorField(screen, "Notes"), "typed and never saved");
    await lock(screen);
  }

  it("the edit's line names the item in the same tab; nothing where the editor was left as it was", async () => {
    const rig = await signedIn(ALICE, { copy: false });
    await editCut(rig);
    const named = await drawScreen(await nextUnlock(rig));
    const saidNamed = lockLines(named.page);
    await openEditor(named, GATE.name);
    await lock(named);
    const untouched = await drawScreen(await nextUnlock(rig));
    expect({ saidNamed, untouched: lockLines(untouched.page) }).toEqual({ saidNamed: [EDIT_CUT(GATE.name)], untouched: [] });
  });

  it("the edit's line for one after a reload, which never names the item; never the named line there", async () => {
    const rig = await signedIn(ALICE, { copy: false });
    await editCut(rig);
    const Reloaded = await loadPageAgain();
    const screen = await drawScreen(await nextUnlock(rig), Reloaded);
    expect(lockLines(screen.page)).toEqual([EDIT_CUT_AT_REST_ONE]);
  });

  it("the edits' line for many and the new items' line from a record at rest of two edits and two new items", async () => {
    const rig = await signedIn(ALICE, { copy: false });
    const Reloaded = await loadPageAgain();
    const record = await import("./editorcut");
    record.noteEditorCut(ALICE, "EDIT", "");
    record.noteEditorCut(ALICE, "EDIT", "");
    record.noteEditorCut(ALICE, "NEW_ITEM", "");
    record.noteEditorCut(ALICE, "NEW_ITEM", "");
    const screen = await drawScreen(await nextUnlock(rig), Reloaded);
    expect(lockLines(screen.page)).toEqual([EDIT_CUT_AT_REST_MANY(2), NEW_ITEMS_CUT(2)]);
  });

  it("the new item's line for a new item typed into; nothing for a new item left empty", async () => {
    const rig = await signedIn(ALICE, { copy: false });
    const first = await drawScreen(rig.who);
    await openNewLogin(first);
    await type(editorField(first, "Name"), "Shed padlock");
    await lock(first);
    const typed = await drawScreen(await nextUnlock(rig));
    const saidTyped = lockLines(typed.page);
    await openNewLogin(typed);
    await lock(typed);
    const empty = await drawScreen(await nextUnlock(rig));
    expect({ saidTyped, empty: lockLines(empty.page) }).toEqual({ saidTyped: [NEW_ITEM_CUT], empty: [] });
  });
});
