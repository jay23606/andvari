// While the generate offer saves one login's new password, a second offer on another login starts nothing: its press is
// greyed, and its action called directly saves nothing. So the first login stays held until its own save ends: its Edit
// opens nothing, its Delete removes nothing, and Health's Keep or Merge of its copies writes nothing. A second offer that
// ran and ended first would have let every one of them through while the first save still ran.
// Drawn on the vault page over the real store and a fake server (editorLockRig.testkit.ts). The server holds only the
// first save it is sent, so a second save, had it started, would end at once.
import { act } from "react";
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import { initSodium } from "../crypto/sodium";
import { openAskGrace } from "../vault/askanswer.testkit";
import { ALICE } from "../vault/fakesyncserver.testkit";
import { buttonNamed, buttonsNamed, click, closePage, settle } from "./dom.testkit";
import { GENERATE_OFFER_LABEL } from "./editorLockSeam.testkit";
import { drawScreen, freshProfile, GATE, type Rig, type Screen, signedIn, toGenerateOffer, within } from "./editorLockRig.testkit";

beforeAll(async () => {
  await initSodium();
});
beforeEach(() => {
  freshProfile();
});
afterEach(() => {
  vi.unstubAllGlobals();
  vi.restoreAllMocks();
});
afterAll(async () => {
  await closePage();
});

/** The server holds the first send it is given until [release] is called; every later send is answered at once. */
function holdFirstSend(rig: Rig): { release: () => void } {
  let release = () => {};
  const held = new Promise<void>((r) => (release = r));
  let first = true;
  rig.server.beforePush = async () => {
    if (!first) return;
    first = false;
    await held;
  };
  return { release };
}

/** The one button named [name] on the page, or null where none is drawn, or more than one. */
const onlyButton = (screen: Screen, name: string): HTMLButtonElement | null => {
  const all = buttonsNamed(screen.page, name);
  return all.length === 1 ? all[0]! : null;
};

/** Whether an editor is open on the screen. */
const editorOpen = (screen: Screen): boolean => screen.page.querySelector("form.sheet") !== null;

/** An editor open on the screen is closed again, nothing typed in it. */
async function closeEditor(screen: Screen): Promise<void> {
  const cancel = onlyButton(screen, "Cancel");
  if (editorOpen(screen) && cancel !== null) await click(cancel);
}

/**
 * The action [b] runs when pressed, called directly as the page's own handler, past the button's disabled mark, without
 * waiting for what it started: a write it began may wait on the held server, and the page is only given its turns.
 */
async function startedDirectly(b: HTMLButtonElement): Promise<void> {
  const key = Object.keys(b).find((k) => k.startsWith("__reactProps$"));
  const run = key === undefined ? undefined : (b as unknown as Record<string, { onClick?: () => unknown }>)[key]?.onClick;
  if (run === undefined) throw new Error("the button holds no press action");
  await act(async () => {
    void run();
  });
  await settle();
}

/**
 * The press [find] gives, then its action called directly, each followed the same way by [follow] where it is drawn
 * (the press that writes after a question): whether the first was greyed (null: not drawn), and what it opened or wrote.
 */
async function triedTwice(
  writes: () => Record<string, number>,
  find: () => HTMLButtonElement | null,
  follow: () => HTMLButtonElement | null = () => null,
  screen?: Screen,
): Promise<{ disabled: boolean | null; opened: boolean; wrote: boolean }> {
  const before = JSON.stringify(writes());
  const b = find();
  if (b === null) return { disabled: null, opened: false, wrote: JSON.stringify(writes()) !== before };
  const disabled = b.disabled;
  let opened = false;
  for (const run of [async (x: HTMLButtonElement) => click(x), startedDirectly]) {
    const at = find();
    if (at !== null) await run(at);
    const next = follow();
    if (next !== null) await run(next);
    if (screen !== undefined && editorOpen(screen)) {
      opened = true;
      await closeEditor(screen);
    }
  }
  return { disabled, opened, wrote: JSON.stringify(writes()) !== before };
}

/** The vault's list, then the login named [name] from it: false where no such row is drawn. */
async function toLogin(screen: Screen, name: string): Promise<boolean> {
  await click(buttonNamed(screen.page, "Vault"));
  const row = [...screen.page.querySelectorAll("button.item")].find((b) => b.querySelector(".name")?.textContent === name);
  if (row === undefined) return false;
  await click(row);
  return true;
}

/** Health's Staleness again: a run over the logins never checked, and "Wrong password" on the first; its offer drawn. */
async function toAnotherOffer(screen: Screen): Promise<boolean> {
  await click(buttonNamed(screen.page, "Health"));
  await click(buttonNamed(screen.page, "Staleness"));
  const start = [...screen.page.querySelectorAll("button")].find((b) => /^Check the \d+ never-checked$/.test(b.textContent ?? ""));
  if (start === undefined) return false;
  await click(start);
  await click(buttonNamed(screen.page, "Wrong password"));
  return within(() => onlyButton(screen, GENERATE_OFFER_LABEL) !== null);
}

describe("a second offer while the first offer's save runs", () => {
  it("starts nothing, and the first login's Edit, Delete and Health's Keep or Merge stay refused until its own save ends", async () => {
    // Alice's login and an identical copy of it: two logins, each with an offer of its own.
    const rig = await signedIn(ALICE, { copy: false });
    const store = rig.who.store;
    await store.save(null, { ...GATE, name: "Garden gate copy" });
    const screen = await drawScreen(rig.who);
    await toGenerateOffer(screen);

    const saves = vi.spyOn(store, "save");
    // Every removal is answered with a failure, so each login stays on the page; the press reached the store all the same.
    const removes = vi.spyOn(store, "remove").mockRejectedValue(new Error("refused here"));
    const sends = holdFirstSend(rig);
    await act(async () => buttonNamed(screen.page, GENERATE_OFFER_LABEL).click());
    await settle();
    const firstId = (saves.mock.calls[0]?.[0] as string | null | undefined) ?? null;
    expect(firstId, "bed: the first offer's save started").not.toBeNull();
    const firstName = store.get(firstId!)!.doc.name ?? "";
    const secondId = store.list().find((i) => i.doc.type === "login" && i.itemId !== firstId)!.itemId;
    await openAskGrace(store);
    // Passwords are read whole, opened from the item's sealed envelope (the listed copy holds them closed).
    const passwordOf = (id: string): string | undefined => store.openItem(id)?.doc.login?.password;
    const secondPassword = passwordOf(secondId);
    expect(secondPassword, "bed: the other login's password is read").toBe(GATE.login?.password);

    // The second offer, on the other login, pressed and then its action called directly.
    expect(await toAnotherOffer(screen), "bed: the other login's offer is drawn").toBe(true);
    const savesAtTheSecond = saves.mock.calls.length;
    const offer = onlyButton(screen, GENERATE_OFFER_LABEL)!;
    const offerDisabled = offer.disabled;
    await click(offer);
    const still = onlyButton(screen, GENERATE_OFFER_LABEL);
    if (still !== null) await startedDirectly(still);
    await settle(40);
    const second = {
      disabled: offerDisabled,
      saved: saves.mock.calls.slice(savesAtTheSecond).some((c) => c[0] === secondId),
      keepsItsPassword: passwordOf(secondId) === secondPassword,
    };

    // The first login, while its own save still runs.
    const writes = () => ({ save: saves.mock.calls.length, remove: removes.mock.calls.length });
    const atTheFirst = writes();
    const reached = await toLogin(screen, firstName);
    const edit = await triedTwice(writes, () => onlyButton(screen, "Edit"), () => null, screen);
    const del = await triedTwice(writes, () => onlyButton(screen, "Delete"), () => onlyButton(screen, "Confirm delete"));
    await click(buttonNamed(screen.page, "Health"));
    await click(buttonNamed(screen.page, "Duplicates"));
    // The copies' cluster offers Keep (passwords differ) or Merge (identical), as the list on the page has them now.
    const health = await triedTwice(
      writes,
      () => buttonsNamed(screen.page, "Keep this one…")[0] ?? buttonsNamed(screen.page, "Merge…")[0] ?? null,
      () => onlyButton(screen, "Keep") ?? onlyButton(screen, "Merge"),
    );
    const during = { save: writes().save - atTheFirst.save, remove: writes().remove - atTheFirst.remove };

    // The first save ends: the first login's Edit and Delete act again.
    sends.release();
    await settle(40);
    await within(() => screen.page.querySelector("[data-generate-save], [data-generate-saved-elsewhere]") !== null);
    await settle();
    const firstPassword = passwordOf(firstId!);
    const savedFirst = firstPassword !== undefined && firstPassword !== GATE.login?.password;
    const back = await toLogin(screen, firstName);
    const editAgain = onlyButton(screen, "Edit");
    if (editAgain !== null) await click(editAgain);
    const editOpensAfter = editorOpen(screen);
    await closeEditor(screen);
    const removesBefore = removes.mock.calls.length;
    const deleteAgain = onlyButton(screen, "Delete");
    if (deleteAgain !== null) await click(deleteAgain);
    const confirm = onlyButton(screen, "Confirm delete");
    if (confirm !== null) await click(confirm);
    await within(() => removes.mock.calls.length > removesBefore);
    const deleteReachesAfter = removes.mock.calls.slice(removesBefore).some((c) => c[0] === firstId);

    const refused = { disabled: true, opened: false, wrote: false };
    expect({ second, reached, edit, delete: del, health, during, savedFirst, back, editOpensAfter, deleteReachesAfter }).toEqual({
      second: { disabled: true, saved: false, keepsItsPassword: true },
      reached: true,
      edit: refused,
      delete: refused,
      health: refused,
      during: { save: 0, remove: 0 },
      savedFirst: true,
      back: true,
      editOpensAfter: true,
      deleteReachesAfter: true,
    });
  });
});
