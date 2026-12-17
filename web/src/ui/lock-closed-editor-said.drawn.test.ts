// A lock that closes an item's editor holding unsaved work (typed text, a generated password) is said at the account's
// next unlock: once, then never again. While the tab lives the line names the item; at rest this browser keeps only the
// kind and a count under the account, never the item's name nor anything typed, so after a reload the line names no
// item. A new item's editor is said as a new item, never named. Nothing is said for an editor left as it was, a new
// item's editor left empty, or a save that was pressed. The record goes at the account's sign-out and at its forgetting,
// and no other account reads it. Drawn over the real store and a fake server; read through the seam
// (editorLockSeam.testkit.ts).
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import { initSodium } from "../crypto/sodium";
import { ALICE, BOB } from "../vault/fakesyncserver.testkit";
import { buttonNamed, click, closePage, settle, type } from "./dom.testkit";
import { forget, loadPageAgain, lock, RECORD, signOut } from "./editorLockSeam.testkit";
import {
  drawScreen,
  editorField,
  freshProfile,
  GATE,
  keptAtRest,
  nextUnlock,
  openEditor,
  openNewLogin,
  passwordField,
  pressSave,
  type Rig,
  saidAtUnlock,
  type Screen,
  signedIn,
} from "./editorLockRig.testkit";

/** Typed into an editor and never saved. */
const TYPED = "typed words that were never saved 7741";
/** A new login's name, typed and never saved. */
const NEW_NAME = "Shed padlock 2208";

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

/** The account's next unlock in this tab, its vault screen drawn. */
const unlockAgain = async (rig: Rig): Promise<Screen> => drawScreen(await nextUnlock(rig));

/** On [screen]: the login's editor opened and typed into, then the lock. */
async function typedThenLocked(screen: Screen): Promise<void> {
  await openEditor(screen, GATE.name);
  await type(editorField(screen, "Notes"), TYPED);
  await lock(screen);
}

/** What the next unlock says of [name], and that screen, after a lock. */
async function saidNext(rig: Rig, name = GATE.name): Promise<{ said: ReturnType<typeof saidAtUnlock>; screen: Screen }> {
  const screen = await unlockAgain(rig);
  return { said: saidAtUnlock(screen.page, name), screen };
}

describe("a lock that closes an editor holding unsaved work is said at the next unlock", () => {
  it("an edit typed into: the next unlock in the same tab says it as an edit, naming the item; the one after says nothing", async () => {
    const rig = await signedIn(ALICE, { copy: false });
    await typedThenLocked(await drawScreen(rig.who));
    const first = await saidNext(rig);
    await lock(first.screen);
    const second = await saidNext(rig);
    expect({ first: first.said, second: second.said }).toEqual({ first: { kind: RECORD.EDIT, namesTheItem: true }, second: null });
  });

  it("at rest nothing holds the item's name, the typed text or the generated password; after a reload the edit is said once, naming no item", async () => {
    const rig = await signedIn(ALICE, { copy: true });
    const screen = await drawScreen(rig.who);
    await openEditor(screen, GATE.name);
    await type(editorField(screen, "Notes"), TYPED);
    // The editor's own Generate, over the stored password: it asks first, then puts a new password in the field.
    await click(buttonNamed(screen.page, "Generate"));
    await click(buttonNamed(screen.page, "Replace?"));
    const generated = passwordField(screen).value;
    expect(generated.length, "the editor holds a generated password").toBeGreaterThan(8);
    await lock(screen);
    await settle(20);
    const secrets = [GATE.name, TYPED, generated];
    const leaks = (await keptAtRest(rig.who)).filter((v) => secrets.some((s) => v.includes(s)));
    const Reloaded = await loadPageAgain();
    const first = await drawScreen(await nextUnlock(rig), Reloaded);
    const saidFirst = saidAtUnlock(first.page, GATE.name);
    const typedShown = [TYPED, generated].filter((s) => first.html().includes(s));
    await lock(first);
    const ReloadedAgain = await loadPageAgain();
    const second = await drawScreen(await nextUnlock(rig), ReloadedAgain);
    expect({ leaks, saidFirst, typedShown, saidSecond: saidAtUnlock(second.page, GATE.name) }).toEqual({
      leaks: [],
      saidFirst: { kind: RECORD.EDIT, namesTheItem: false },
      typedShown: [],
      saidSecond: null,
    });
  }, 120_000);

  it("a new item typed into: the next unlock says it as a new item, never naming it, and nothing typed is kept at rest", async () => {
    const rig = await signedIn(ALICE, { copy: false });
    const screen = await drawScreen(rig.who);
    await openNewLogin(screen);
    await type(editorField(screen, "Name"), NEW_NAME);
    await type(editorField(screen, "Username"), TYPED);
    await lock(screen);
    await settle(20);
    const leaks = (await keptAtRest(rig.who)).filter((v) => v.includes(NEW_NAME) || v.includes(TYPED));
    const { said } = await saidNext(rig, NEW_NAME);
    expect({ leaks, said }).toEqual({ leaks: [], said: { kind: RECORD.NEW_ITEM, namesTheItem: false } });
  });
});

describe("nothing is said where the lock lost nothing unsaved", () => {
  it("an editor left as it was, a new item's editor left empty, a save pressed and done, a save on its way at the lock: nothing is said", async () => {
    const rig = await signedIn(ALICE, { copy: false });
    // First a lock that is said, so that each case below is read on a rig that says it.
    await typedThenLocked(await drawScreen(rig.who));
    const check = await saidNext(rig);

    await openEditor(check.screen, GATE.name);
    await lock(check.screen);
    const leftAsItWas = await saidNext(rig);

    await openNewLogin(leftAsItWas.screen);
    await lock(leftAsItWas.screen);
    const newLeftEmpty = await saidNext(rig);

    await openEditor(newLeftEmpty.screen, GATE.name);
    await type(editorField(newLeftEmpty.screen, "Notes"), TYPED);
    await pressSave(newLeftEmpty.screen);
    expect(newLeftEmpty.screen.page.querySelector("form.sheet"), "the save is done and the editor closed").toBeNull();
    await lock(newLeftEmpty.screen);
    const savedAndDone = await saidNext(rig);

    // The send is held at the server until after the lock: the save was pressed, and its answer comes after the lock.
    let release = (): void => {};
    const held = new Promise<void>((r) => (release = r));
    rig.server.beforePush = () => held;
    await openEditor(savedAndDone.screen, GATE.name);
    await type(editorField(savedAndDone.screen, "Notes"), `${TYPED} again`);
    await pressSave(savedAndDone.screen);
    await lock(savedAndDone.screen);
    release();
    await settle(40);
    rig.server.beforePush = null;
    const savingAtLock = await saidNext(rig);

    expect({
      check: check.said,
      leftAsItWas: leftAsItWas.said,
      newLeftEmpty: newLeftEmpty.said,
      savedAndDone: savedAndDone.said,
      savingAtLock: savingAtLock.said,
    }).toEqual({ check: { kind: RECORD.EDIT, namesTheItem: true }, leftAsItWas: null, newLeftEmpty: null, savedAndDone: null, savingAtLock: null });
  }, 120_000);
});

describe("the record goes at sign-out and at forgetting, and no other account reads it", () => {
  it("after the account's sign-out, its next sign-in here says nothing", async () => {
    const rig = await signedIn(ALICE, { copy: false });
    await typedThenLocked(await drawScreen(rig.who));
    const check = await saidNext(rig);
    await typedThenLocked(check.screen);
    await signOut(ALICE);
    const afterSignOut = await saidNext(rig);
    expect({ check: check.said, afterSignOut: afterSignOut.said }).toEqual({ check: { kind: RECORD.EDIT, namesTheItem: true }, afterSignOut: null });
  });

  it("after this browser forgets the account, its next sign-in here says nothing", async () => {
    const rig = await signedIn(ALICE, { copy: false });
    await typedThenLocked(await drawScreen(rig.who));
    const check = await saidNext(rig);
    await typedThenLocked(check.screen);
    await forget(ALICE, `${ALICE.slice(0, 8)}@example.org`);
    const afterForget = await saidNext(rig);
    expect({ check: check.said, afterForget: afterForget.said }).toEqual({ check: { kind: RECORD.EDIT, namesTheItem: true }, afterForget: null });
  });

  it("another account unlocking in the same browser hears nothing of it, and the account itself still does", async () => {
    const alice = await signedIn(ALICE, { copy: false });
    await typedThenLocked(await drawScreen(alice.who));
    const bob = await signedIn(BOB, { copy: false, server: alice.server, withLogin: false });
    const bobScreen = await drawScreen(bob.who);
    const toBob = saidAtUnlock(bobScreen.page, GATE.name);
    await lock(bobScreen);
    const toAlice = (await saidNext(alice)).said;
    expect({ toBob, toAlice }).toEqual({ toBob: null, toAlice: { kind: RECORD.EDIT, namesTheItem: true } });
  });
});
