// While the generate offer saves a login's new password, Health writes nothing of that login either: Keep of one of its
// copies, Merge of its identical copies, and Move to Deleted items of it marked gone are greyed, and their actions, called
// directly, write nothing. Once the save has answered, they write again.
// Keep is driven on the vault page over the real store and a fake server (editorLockRig.testkit.ts): the store holds the
// new password as soon as the save starts, so the login's copies already differ there and Keep is what Health offers.
// Merge (of copies still identical) and the gone login's offer cannot stand beside a running save on the page, so
// Health and Staleness are drawn on their own, given the hold as the vault page gives it.
import { act, createElement, useState } from "react";
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import type { ApiClient } from "../api/client";
import { initSodium } from "../crypto/sodium";
import { ALICE } from "../vault/fakesyncserver.testkit";
import { buttonNamed, buttonsNamed, click, closePage, draw, settle } from "./dom.testkit";
import { drawScreen, freshProfile, GATE, type Rig, type Screen, signedIn, toGenerateOffer, within } from "./editorLockRig.testkit";
import { Health } from "./Health";
import { Staleness } from "./Staleness";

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

/** The server holds each send until [release] is called. */
function holdSends(rig: Rig): { release: () => void } {
  let release = () => {};
  const held = new Promise<void>((r) => (release = r));
  rig.server.beforePush = async () => held;
  return { release };
}

/** The one button named [name] on the page, or null where none is drawn, or more than one. */
const onlyButton = (page: ParentNode, name: string): HTMLButtonElement | null => {
  const all = buttonsNamed(page, name);
  return all.length === 1 ? all[0]! : null;
};

/**
 * The action [b] runs when pressed, called directly as the page's own handler, past the button's disabled mark, without
 * waiting for what it started: a write it began waits on the held server, and the page is only given its turns.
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

/** Each way the store writes an item, watched: how many saves and removals reached it. */
function watchWrites(rig: Rig): () => { save: number; remove: number } {
  const store = rig.who.store;
  const save = vi.spyOn(store, "save");
  const remove = vi.spyOn(store, "remove");
  return () => ({ save: save.mock.calls.length, remove: remove.mock.calls.length });
}

/**
 * The press [find] gives, then its action called directly, each followed the same way by [follow] where it is drawn
 * (the press that writes after a question): whether the first was greyed, and whether anything was written.
 */
async function triedTwice(
  writes: () => { save: number; remove: number },
  find: () => HTMLButtonElement | null,
  follow: () => HTMLButtonElement | null,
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

/** Alice's account with her login and an identical copy of it (the same site, user name and password). */
async function withACopy(): Promise<Rig> {
  const rig = await signedIn(ALICE, { copy: false });
  await rig.who.store.save(null, { ...GATE, name: "Garden gate copy" });
  return rig;
}

/** The hold the vault page gives Health while the generate offer saves a login: set here by the test. */
interface Hold {
  ids: Set<string>;
  /** Sets the login drawn as held (greyed). */
  waitOn: (id: string | null) => void;
}

/** A hold of nothing yet; [waitOn] is wired when the view is drawn. */
const freshHold = (): Hold => ({ ids: new Set<string>(), waitOn: () => {} });

/** Holds [id] (or nothing, for null) as the vault page does: the action's check and the greyed buttons. */
async function holdOn(hold: Hold, id: string | null): Promise<void> {
  hold.ids.clear();
  if (id !== null) hold.ids.add(id);
  await act(async () => hold.waitOn(id));
  await settle();
}

describe("while the offer's save runs, Health writes nothing of the login", () => {
  it("Keep of one of its copies, on the vault page: greyed, and its actions called directly write nothing; once the save answered, Keep writes", async () => {
    const rig = await withACopy();
    const screen: Screen = await drawScreen(rig.who);
    await toGenerateOffer(screen);
    const sends = holdSends(rig);
    await act(async () => buttonNamed(screen.page, "Generate a new password").click());
    await settle();
    await click(buttonNamed(screen.page, "Health"));
    await click(buttonNamed(screen.page, "Duplicates"));
    const writes = watchWrites(rig);
    const keep = await triedTwice(writes, () => buttonsNamed(screen.page, "Keep this one…")[0] ?? null, () => onlyButton(screen.page, "Keep"));
    const during = writes();
    sends.release();
    await settle(40);
    await within(() => screen.page.querySelector("[data-generate-save], [data-generate-saved-elsewhere]") !== null);
    await settle();
    // Health's Duplicates again, now that the save has answered.
    if (onlyButton(screen.page, "Duplicates") === null) await click(buttonNamed(screen.page, "Health"));
    await click(buttonNamed(screen.page, "Duplicates"));
    const first = buttonsNamed(screen.page, "Keep this one…")[0] ?? null;
    const offeredAgain = first !== null && !first.disabled;
    if (first !== null) await click(first);
    const confirm = onlyButton(screen.page, "Keep");
    if (confirm !== null) await click(confirm);
    await within(() => writes().remove > 0);
    expect({ keep, during, offeredAgain, after: writes().save > 0 && writes().remove > 0 }).toEqual({
      keep: { disabled: true, wrote: false },
      during: { save: 0, remove: 0 },
      offeredAgain: true,
      after: true,
    });
  });

  it("Merge of its identical copies: greyed, its question's Merge called directly writes nothing; once not held, Merge writes", async () => {
    const rig = await withACopy();
    const store = rig.who.store;
    const hold = freshHold();
    const client = { events: () => () => {}, hibpRange: async () => "" } as unknown as ApiClient;
    function Held() {
      const [on, setOn] = useState<string | null>(null);
      hold.waitOn = setOn;
      return createElement(Health, {
        items: store.list(),
        client,
        userId: rig.person.userId,
        onOpenItem: () => {},
        store,
        onChanged: () => {},
        writesWaitOn: on,
        writesHeld: (id: string) => hold.ids.has(id),
      });
    }
    const drawn = await draw(createElement(Held));
    try {
      await settle();
      await click(buttonNamed(drawn.page, "Duplicates"));
      // The question opened before the hold: only its Merge, which writes, is left to try.
      await click(buttonNamed(drawn.page, "Merge…"));
      expect(onlyButton(drawn.page, "Merge"), "bed: the merge's question is open").not.toBeNull();
      await holdOn(hold, rig.itemId);
      const writes = watchWrites(rig);
      const merge = await triedTwice(writes, () => onlyButton(drawn.page, "Merge"), () => null);
      const during = writes();
      await holdOn(hold, null);
      const again = onlyButton(drawn.page, "Merge") ?? onlyButton(drawn.page, "Merge…");
      const offeredAgain = again !== null && !again.disabled;
      if (again !== null) await click(again);
      const confirm = onlyButton(drawn.page, "Merge");
      if (confirm !== null) await click(confirm);
      await within(() => writes().remove > 0);
      expect({ merge, during, offeredAgain, after: writes().save > 0 && writes().remove > 0 }).toEqual({
        merge: { disabled: true, wrote: false },
        during: { save: 0, remove: 0 },
        offeredAgain: true,
        after: true,
      });
    } finally {
      await drawn.unmount();
    }
  });
});

describe("the gone login's Move to Deleted items, while its writes are held", () => {
  it("is greyed and its action called directly removes nothing; once they are not held, it removes the login", async () => {
    const rig = await signedIn(ALICE, { copy: false });
    const store = rig.who.store;
    // The list as Health handed it when the run began.
    const items = store.list();
    const hold = freshHold();
    function Held() {
      const [on, setOn] = useState<string | null>(null);
      hold.waitOn = setOn;
      return createElement(Staleness, {
        items,
        roleFor: (vaultId: string) => store.vaults().find((v) => v.vaultId === vaultId)?.role ?? null,
        store,
        onOpenItem: () => {},
        onChanged: () => {},
        clearSeconds: 30,
        writesWaitOn: on,
        writesHeld: (id: string) => hold.ids.has(id),
      });
    }
    const drawn = await draw(createElement(Held));
    try {
      await settle();
      const start = [...drawn.page.querySelectorAll("button")].find((b) => /^Check the \d+ never-checked$/.test(b.textContent ?? ""));
      if (start === undefined) throw new Error(`no run over the never-checked logins: ${drawn.page.textContent}`);
      await click(start);
      await click(buttonNamed(drawn.page, "Account is gone"));
      expect(onlyButton(drawn.page, "Move to Deleted items"), "bed: the gone login's offer stands").not.toBeNull();
      await holdOn(hold, rig.itemId);
      const removes = vi.spyOn(store, "remove");
      const button = buttonNamed(drawn.page, "Move to Deleted items");
      const disabled = button.disabled;
      await click(button);
      // A removal that went through takes the offer away with it.
      const still = onlyButton(drawn.page, "Move to Deleted items");
      if (still !== null) await startedDirectly(still);
      const during = removes.mock.calls.length;
      await holdOn(hold, null);
      const again = onlyButton(drawn.page, "Move to Deleted items");
      const offeredAgain = again !== null && !again.disabled;
      if (again !== null) await click(again);
      await within(() => removes.mock.calls.length > 0);
      expect({ disabled, during, offeredAgain, after: removes.mock.calls.map((c) => c[0]) }).toEqual({
        disabled: true,
        during: 0,
        offeredAgain: true,
        after: [rig.itemId],
      });
    } finally {
      await drawn.unmount();
    }
  });
});
