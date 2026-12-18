// The generate offer says its save is saved only once the server applied it: a change of the login that still waits in
// this browser (its row queued to be sent, or parked with its vault held back) is said as waiting, never as saved. An
// applied save is always said: where the person left the login before the answer came, as a notice on the vault page
// that names the login by the name the vault holds, never by what an editor open meanwhile holds typed. While the save
// runs, Add and the login's Edit open nothing: an editor opened then would hold the old password, and its Save would
// write it back over the new one. Nor does anything else write that login meanwhile (Delete, Restore of an earlier
// version, Move or Copy to a vault), while Show and Copy of its password stay live. And the names this page keeps in
// memory of editors a lock closed go with the account when this browser forgets it.
// Drawn over the real store, a fake server and the real offline copy (editorLockRig.testkit.ts).
import { act } from "react";
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import type { Mutation, WireVault } from "../api/types";
import { initSodium } from "../crypto/sodium";
import { openAskGrace } from "../vault/askanswer.testkit";
import { ALICE } from "../vault/fakesyncserver.testkit";
import { openVaultCache } from "../vault/idbcache";
import { answerShowAsk } from "./askanswer.testkit";
import { EDITOR_SECRET_KEPT_HINT, fill, GENERATE_SAVED_ELSEWHERE, GENERATE_SAVED_ELSEWHERE_UNNAMED } from "./copy";
import { buttonNamed, buttonsNamed, click, closePage, settle, type } from "./dom.testkit";
import { clearEditorCuts, editorCutLines, noteEditorCut } from "./editorcut";
import { OUTCOME } from "./editorLockSeam.testkit";
import { drawScreen, editorField, freshProfile, GATE, GATE_PASSWORD, generateSaid, openEditor, passwordField, pressGenerateOffer, pressSave, type Rig, type Screen, serverPassword, signedIn, toGenerateOffer, within } from "./editorLockRig.testkit";
import { shownName } from "./itemtext";
import { wipeLocalAccountState } from "./session";
import { HIDDEN_MASK } from "./Vault";

/** The notice's words, as they must be shown ({0}: the login's name). */
const NOTICE_NAMED = "The new password for \u{201c}{0}\u{201d} is saved. Now change it on the site. If the site doesn't take it, the old one is in that item's earlier versions.";
/** The same, for a login whose name is blank. */
const NOTICE_UNNAMED = "The new password for a login with no name is saved. Now change it on the site. If the site doesn't take it, the old one is in that item's earlier versions.";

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

/** The vault page's notice of an applied save said after the person left the login; null where none is shown. */
const savedElsewhere = (page: ParentNode): string | null => page.querySelector("[data-generate-saved-elsewhere]")?.textContent ?? null;

/** A change of the rig's login, as a row the store queues or parks: the login as the server holds it. */
function rowOfTheLogin(rig: Rig, id: string): Mutation {
  const row = rig.server.items.get(rig.itemId)!;
  return { mutationId: id, op: "put", itemId: rig.itemId, vaultId: row.vaultId, baseItemRev: row.rev, item: { formatVersion: row.formatVersion, attachmentIds: [], blob: row.blob! } };
}

/**
 * The store's save of the offer answers as it does where its change still waits: the save itself goes through, then
 * [after] leaves the store as the save's own reconcile can (a row of the login still queued after an offline reconcile,
 * or one parked with its vault held back), the "pending sync" mark cleared.
 */
function saveThenLeave(rig: Rig, after: () => Promise<void>): void {
  const store = rig.who.store;
  const real = store.save.bind(store);
  vi.spyOn(store, "save").mockImplementation(async (...a: Parameters<typeof store.save>) => {
    await real(...a);
    await after();
  });
}

/** Alice's vault screen at the generate offer for [name]'s login, the server up. */
async function atTheOffer(copy: boolean, name = GATE.name): Promise<{ rig: Rig; screen: Screen }> {
  let rig = await signedIn(ALICE, { copy, withLogin: name === GATE.name });
  if (name !== GATE.name) {
    await rig.who.store.save(null, { ...GATE, name });
    rig = { ...rig, itemId: rig.who.store.list().find((i) => i.doc.type === "login")!.itemId };
  }
  const screen = await drawScreen(rig.who);
  await toGenerateOffer(screen);
  return { rig, screen };
}

/** The server holds each send until [release] is called. */
function holdSends(rig: Rig): { release: () => void } {
  let release = () => {};
  const held = new Promise<void>((r) => (release = r));
  rig.server.beforePush = async () => held;
  return { release };
}

/** The person goes back from the login's detail to the vault's list. */
async function backToList(screen: Screen): Promise<void> {
  const back = [...screen.page.querySelectorAll("button")].find((b) => (b.textContent ?? "").endsWith("Back to vault"));
  if (back === undefined) throw new Error(`no way back to the list: ${screen.text()}`);
  await click(back);
}

/** The offer pressed while sends are held, then the person goes back to the vault's list before the answer. */
async function pressThenLeave(rig: Rig, screen: Screen): Promise<{ release: () => Promise<void> }> {
  const sends = holdSends(rig);
  const offer = [...screen.page.querySelectorAll("button")].find((b) => b.textContent === "Generate a new password");
  if (offer === undefined) throw new Error("no offer");
  await act(async () => (offer as HTMLButtonElement).click());
  await backToList(screen);
  return {
    release: async () => {
      sends.release();
      await settle(40);
      await within(() => savedElsewhere(screen.page) !== null);
      await settle();
    },
  };
}

describe("saved only once the server applied it", () => {
  it("a save the server applied, the person still on the login: said as saved (control)", async () => {
    const { screen } = await atTheOffer(true);
    await pressGenerateOffer(screen);
    expect(generateSaid(screen.page).outcome).toBe(OUTCOME.APPLIED);
  });

  it("a save whose row of the login is still queued once it returns is said as waiting, never as saved", async () => {
    const { rig, screen } = await atTheOffer(true);
    saveThenLeave(rig, async () => {
      expect(await (await openVaultCache(rig.person.userId)).enqueue(rowOfTheLogin(rig, "m-still-queued")), "bed: the row is queued").toBe(true);
    });
    await pressGenerateOffer(screen);
    expect(generateSaid(screen.page).outcome).toBe(OUTCOME.WAITING);
  });

  it("a save whose change of the login is parked with its vault held back is said as waiting, never as saved", async () => {
    const { rig, screen } = await atTheOffer(true);
    saveThenLeave(rig, async () => {
      const holding = (rig.who.store as unknown as { holding: Map<string, unknown> }).holding;
      holding.set("v-held-back", {
        vault: { vaultId: "v-held-back" } as WireVault,
        grant: null,
        items: [],
        reason: "deleted",
        verified: true,
        cachedName: "Held back",
        parked: [rowOfTheLogin(rig, "m-parked")],
        expungeAt: Date.now() + 30 * 24 * 3600 * 1000,
      });
    });
    await pressGenerateOffer(screen);
    expect(generateSaid(screen.page).outcome).toBe(OUTCOME.WAITING);
  });
});

describe("an applied save is said where the person left the login", () => {
  it("applied after the person went back to the list: the vault page says it, naming the login", async () => {
    const { rig, screen } = await atTheOffer(false);
    const { release } = await pressThenLeave(rig, screen);
    await release();
    const said = savedElsewhere(screen.page);
    expect(said).toBe(fill(GENERATE_SAVED_ELSEWHERE, shownName(GATE.name)));
    expect(said).toBe(NOTICE_NAMED.replace("{0}", GATE.name));
  });

  it("the login's name is the one the vault holds: no editor opens meanwhile to hold another typed", async () => {
    const { rig, screen } = await atTheOffer(false);
    const { release } = await pressThenLeave(rig, screen);
    const opened = await openEditor(screen, GATE.name).then(
      () => true,
      () => false,
    );
    if (opened) await type(editorField(screen, "Name"), "Typed over 77");
    // Edit opened nothing: the person goes back to the list again, so the answer comes while they are elsewhere.
    else await backToList(screen);
    await release();
    const said = savedElsewhere(screen.page);
    expect({ said, opened, typed: (said ?? "").includes("Typed over 77") }).toEqual({ said: NOTICE_NAMED.replace("{0}", GATE.name), opened: false, typed: false });
  });

  it("a login whose name is blank is said as a login with no name", async () => {
    const { rig, screen } = await atTheOffer(false, "");
    const { release } = await pressThenLeave(rig, screen);
    await release();
    const said = savedElsewhere(screen.page);
    expect(said).toBe(GENERATE_SAVED_ELSEWHERE_UNNAMED);
    expect(said).toBe(NOTICE_UNNAMED);
  });

  it("a save that still waits after the person left is not said as saved", async () => {
    const { rig, screen } = await atTheOffer(true);
    saveThenLeave(rig, async () => {
      expect(await (await openVaultCache(rig.person.userId)).enqueue(rowOfTheLogin(rig, "m-still-queued")), "bed: the row is queued").toBe(true);
    });
    const { release } = await pressThenLeave(rig, screen);
    await release();
    expect(savedElsewhere(screen.page)).toBeNull();
  });
});

/** Whether an editor is open on the screen. */
const editorOpen = (screen: Screen): boolean => screen.page.querySelector("form.sheet") !== null;

/**
 * The action [b] runs when pressed, called directly as the page's own handler, past the button's disabled mark: what
 * the action itself does, whatever the button shows.
 */
async function actionCalledDirectly(b: HTMLButtonElement): Promise<void> {
  const key = Object.keys(b).find((k) => k.startsWith("__reactProps$"));
  if (key === undefined) throw new Error("the button holds no handler");
  const run = (b as unknown as Record<string, { onClick?: () => void }>)[key]?.onClick;
  if (run === undefined) throw new Error("the button holds no press action");
  await act(async () => run());
  await settle();
}

/** The offer pressed while the server holds each send: the login's detail is on show while its save waits. */
async function pressAndHold(rig: Rig, screen: Screen): Promise<{ release: () => Promise<void> }> {
  const sends = holdSends(rig);
  await act(async () => buttonNamed(screen.page, "Generate a new password").click());
  await settle();
  return {
    release: async () => {
      sends.release();
      await settle(40);
      await within(() => generateSaid(screen.page).outcome !== null || savedElsewhere(screen.page) !== null);
      await settle();
    },
  };
}

describe("while the offer's save runs, no editor opens", () => {
  it("the login's Edit opens nothing: greyed, and its action called directly opens nothing", async () => {
    const { rig, screen } = await atTheOffer(false);
    const { release } = await pressAndHold(rig, screen);
    const disabled = buttonNamed(screen.page, "Edit").disabled;
    await click(buttonNamed(screen.page, "Edit"));
    const openedByThePress = editorOpen(screen);
    if (openedByThePress) await click(buttonNamed(screen.page, "Cancel"));
    await actionCalledDirectly(buttonNamed(screen.page, "Edit"));
    const openedByTheAction = editorOpen(screen);
    if (openedByTheAction) await click(buttonNamed(screen.page, "Cancel"));
    await release();
    expect({ disabled, openedByThePress, openedByTheAction }).toEqual({ disabled: true, openedByThePress: false, openedByTheAction: false });
  });

  it("Add opens nothing: greyed, and its actions called directly open nothing", async () => {
    const { rig, screen } = await atTheOffer(false);
    const { release } = await pressAndHold(rig, screen);
    await backToList(screen);
    // An editor that opened is closed again (nothing typed in it), so each press is tried on the list.
    const closeOpened = async () => {
      if (editorOpen(screen)) await click(buttonNamed(screen.page, "Cancel"));
    };
    const seen: Record<string, { disabled: boolean; openedByThePress: boolean; openedByTheAction: boolean }> = {};
    for (const name of ["+ Login", "+ Note"]) {
      const disabled = buttonNamed(screen.page, name).disabled;
      await click(buttonNamed(screen.page, name));
      const openedByThePress = editorOpen(screen);
      await closeOpened();
      await actionCalledDirectly(buttonNamed(screen.page, name));
      seen[name] = { disabled, openedByThePress, openedByTheAction: editorOpen(screen) };
      await closeOpened();
    }
    await release();
    const none = { disabled: true, openedByThePress: false, openedByTheAction: false };
    expect(seen).toEqual({ "+ Login": none, "+ Note": none });
    expect(buttonsNamed(screen.page, "+ Login").map((b) => b.disabled), "Add is offered again once the save ended").toEqual([false]);
  });

  it("after the save ends, Edit opens on the new password, and its Save keeps it", async () => {
    const { rig, screen } = await atTheOffer(false);
    const { release } = await pressAndHold(rig, screen);
    // Edit pressed while the save runs; the editor in use below is whichever one that press, or a later one, opened.
    await click(buttonNamed(screen.page, "Edit"));
    await release();
    const saved = serverPassword(rig);
    expect(saved, "bed: the offer's save reached the server").not.toBe(GATE_PASSWORD);
    if (!editorOpen(screen)) await click(buttonNamed(screen.page, "Edit"));
    expect(editorOpen(screen), "Edit opens once the save ended").toBe(true);
    // The editor holds the password kept, as a kept field is drawn: no value in the field, the fixed mask in its row,
    // and described as kept unchanged.
    const kept = passwordField(screen);
    expect({
      value: kept.value,
      mask: kept.closest(".secret-row")?.querySelector('[aria-hidden="true"].kept-mask')?.textContent ?? null,
      said: kept.ownerDocument.getElementById(kept.getAttribute("aria-describedby") ?? "")?.textContent ?? null,
    }, "the editor holds the password kept").toEqual({ value: "", mask: HIDDEN_MASK, said: fill(EDITOR_SECRET_KEPT_HINT, "Password") });
    await click(buttonsNamed(screen.page, "Show")[0]!);
    await answerShowAsk(screen.page);
    expect(passwordField(screen).value).toBe(saved);
    await pressSave(screen);
    expect(serverPassword(rig)).toBe(saved);
    // The store keeps the new password too, read with the grace open.
    await openAskGrace(rig.who.store);
    expect(rig.who.store.openItem(rig.itemId)?.doc.login?.password, "the store keeps the new password").toBe(saved);
  });
});

/**
 * Alice's vault screen at the generate offer for her login, with a second vault of hers to move or copy it into, and
 * one earlier version of the login (the fake serves none: the login as first saved is given as the server keeps it).
 */
async function atTheOfferWithAnotherVault(): Promise<{ rig: Rig; screen: Screen }> {
  const rig = await signedIn(ALICE, { copy: false });
  await rig.who.store.createSharedVault("Trips 58");
  await rig.who.store.sync();
  const row = rig.server.items.get(rig.itemId)!;
  const wire = (rig.who.store as unknown as { wire: Record<string, unknown> }).wire;
  wire.itemVersions = async (itemId: string) => ({ itemId, versions: itemId === rig.itemId ? [{ rev: row.rev, blob: row.blob, formatVersion: row.formatVersion, archivedAt: 1 }] : [] });
  const screen = await drawScreen(rig.who);
  await toGenerateOffer(screen);
  return { rig, screen };
}

/**
 * Each way the store writes the login from its detail, watched. [refused]: each answers with a failure, so the page
 * stays on the login's detail and says so (the press reached the store all the same); else every call goes through.
 */
function watchWrites(rig: Rig, refused = false): () => Record<string, number> {
  const store = rig.who.store;
  const remove = vi.spyOn(store, "remove");
  const save = vi.spyOn(store, "save");
  const gesture = vi.spyOn(store, "runGesture");
  if (refused) for (const s of [remove, save, gesture] as { mockRejectedValue(e: Error): unknown }[]) s.mockRejectedValue(new Error("refused here"));
  return () => ({ delete: remove.mock.calls.length, save: save.mock.calls.length, moveOrCopy: gesture.mock.calls.length });
}

/** The one button named [name] on the page, or null where none is drawn. */
const onlyButton = (screen: Screen, name: string): HTMLButtonElement | null => {
  const all = buttonsNamed(screen.page, name);
  return all.length === 1 ? all[0]! : null;
};

/** The press that writes in the open move or copy choice (its label [label]), or null where the choice is not open. */
const choicePress = (screen: Screen, label: string): HTMLButtonElement | null => {
  const field = [...screen.page.querySelectorAll(".field")].find((f) => f.querySelector("label")?.textContent === label);
  return (field?.querySelector("button.primary") as HTMLButtonElement | null | undefined) ?? null;
};

/**
 * Like {@link actionCalledDirectly}, without waiting for what the action started: a write the action began waits on the
 * held server, and the page is only given its turns.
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
 * (the press that writes after a question): whether the first was greyed, and whether anything was written.
 */
async function triedTwice(
  writes: () => Record<string, number>,
  find: () => HTMLButtonElement | null,
  follow: () => HTMLButtonElement | null = () => null,
): Promise<{ disabled: boolean | null; wrote: boolean }> {
  const before = JSON.stringify(writes());
  const b = find();
  if (b === null) return { disabled: null, wrote: JSON.stringify(writes()) !== before };
  const disabled = b.disabled;
  for (const run of [async (x: HTMLButtonElement) => click(x), startedDirectly]) {
    const at = find();
    if (at !== null) await run(at);
    const next = follow();
    if (next !== null) await run(next);
  }
  return { disabled, wrote: JSON.stringify(writes()) !== before };
}

describe("while the offer's save runs, nothing else writes the login", () => {
  it("Delete, Restore of an earlier version, Move and Copy to a vault: greyed, and their actions called directly write nothing", async () => {
    const { rig, screen } = await atTheOfferWithAnotherVault();
    const { release } = await pressAndHold(rig, screen);
    const writes = watchWrites(rig);
    const seen: Record<string, { disabled: boolean | null; wrote: boolean }> = {};
    // Move and Copy are chosen in a control that only opens a choice of vault; the press in it is the one that writes.
    for (const [key, opens, label] of [["move", "Move to vault…", "Move to another vault"], ["copy", "Copy to vault…", "Copy to another vault"]] as const) {
      const open = onlyButton(screen, opens);
      if (open !== null) await click(open);
      seen[key] = await triedTwice(writes, () => choicePress(screen, label));
      const cancel = onlyButton(screen, "Cancel");
      if (cancel !== null) await click(cancel);
    }
    const history = onlyButton(screen, "Earlier versions");
    if (history !== null) await click(history);
    await within(() => onlyButton(screen, "Restore") !== null);
    seen.restore = await triedTwice(writes, () => onlyButton(screen, "Restore"), () => onlyButton(screen, "Overwrite current?"));
    seen.delete = await triedTwice(writes, () => onlyButton(screen, "Delete"), () => onlyButton(screen, "Confirm delete"));
    const during = writes();
    await release();
    const held = { disabled: true, wrote: false };
    expect({ seen, during }).toEqual({ seen: { move: held, copy: held, restore: held, delete: held }, during: { delete: 0, save: 0, moveOrCopy: 0 } });
  });

  it("Show and Copy of the password stay live while the save runs", async () => {
    const copied: string[] = [];
    Object.defineProperty(globalThis.navigator, "clipboard", { configurable: true, value: { writeText: async (t: string) => { copied.push(t); } } });
    const { rig, screen } = await atTheOfferWithAnotherVault();
    const { release } = await pressAndHold(rig, screen);
    const show = buttonNamed(screen.page, "Show");
    const copy = buttonsNamed(screen.page, "Copy")[1]!;
    const live = { show: show.disabled, copy: copy.disabled };
    await click(show);
    await answerShowAsk(screen.page);
    const field = screen.page.querySelector('input[aria-label="Password"]') as HTMLInputElement | null;
    const shownValue = field?.value ?? "";
    await click(copy);
    await within(() => copied.length > 0);
    await release();
    expect({ live, shown: shownValue.length > 0 && !shownValue.startsWith("•"), copied: copied.length === 1 && copied[0] === shownValue }).toEqual({
      live: { show: false, copy: false },
      shown: true,
      copied: true,
    });
  });

  it("after the save ends, each of them reaches the store again", async () => {
    const { rig, screen } = await atTheOfferWithAnotherVault();
    const { release } = await pressAndHold(rig, screen);
    await release();
    // Each write is refused by the store here, so the login's detail stays on show for the next press.
    const writes = watchWrites(rig, true);
    for (const [opens, label] of [["Move to vault…", "Move to another vault"], ["Copy to vault…", "Copy to another vault"]] as const) {
      await click(buttonNamed(screen.page, opens));
      await click(choicePress(screen, label)!);
      await click(buttonNamed(screen.page, "Cancel"));
    }
    await click(buttonNamed(screen.page, "Earlier versions"));
    await within(() => onlyButton(screen, "Restore") !== null);
    await click(buttonNamed(screen.page, "Restore"));
    await click(buttonNamed(screen.page, "Overwrite current?"));
    await click(buttonNamed(screen.page, "Delete"));
    await click(buttonNamed(screen.page, "Confirm delete"));
    await within(() => writes().delete === 1);
    expect(writes()).toEqual({ delete: 1, save: 1, moveOrCopy: 2 });
  });
});

describe("the names of editors a lock closed go with the account", () => {
  it("once this browser forgets the account, no line names an item from before", async () => {
    const userId = "u-forgotten-1";
    clearEditorCuts(userId);
    noteEditorCut(userId, "EDIT", "Garden gate");
    expect(editorCutLines(userId).map((l) => l.text.includes("Garden gate")), "control: the line names the item").toEqual([true]);
    await wipeLocalAccountState(userId, "forgotten@example.org", "confirmed");
    // A record of one closed edit at rest again under the same account: the page may name only what it learnt since.
    localStorage.setItem(`andvari.editorcut.${userId}`, JSON.stringify({ edit: 1, adding: 0 }));
    expect(editorCutLines(userId).map((l) => l.text.includes("Garden gate"))).toEqual([false]);
  });
});
