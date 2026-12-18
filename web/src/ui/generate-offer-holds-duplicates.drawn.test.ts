// While the generate offer saves a login's new password, the duplicates clean-up writes nothing of that login, on the
// two roads the hold of generate-offer-holds-health.drawn.test.ts does not cover:
// - Merge, when the offer's save starts while the store plans the merge (after the press, before the write): the press
//   reads the hold again once the plan is back, and writes nothing.
// - "Not duplicates" and its undo, Restore: greyed while the save runs, and their actions, called directly, write
//   nothing. Once the save has answered, they write again.
// Health is drawn on its own, given the hold as the vault page gives it (as the Merge case of the test named above).
import { act, createElement, useState } from "react";
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import type { ApiClient } from "../api/client";
import { initSodium } from "../crypto/sodium";
import { ALICE } from "../vault/fakesyncserver.testkit";
import { buttonNamed, buttonsNamed, click, closePage, draw, settle } from "./dom.testkit";
import { freshProfile, GATE, type Rig, signedIn, within } from "./editorLockRig.testkit";
import { Health } from "./Health";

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

/** The one button named [name] on the page, or null where none is drawn, or more than one. */
const onlyButton = (page: ParentNode, name: string): HTMLButtonElement | null => {
  const all = buttonsNamed(page, name);
  return all.length === 1 ? all[0]! : null;
};

/** The one button whose name starts with [start] and is not [start] alone, or null where none is drawn, or more. */
const onlyButtonStarting = (page: ParentNode, start: string): HTMLButtonElement | null => {
  const all = [...page.querySelectorAll("button")].filter((b) => {
    const text = b.textContent ?? "";
    return text.startsWith(start) && text !== start;
  });
  return all.length === 1 ? all[0]! : null;
};

/**
 * The action [b] runs when pressed, called directly as the page's own handler, past the button's disabled mark, without
 * waiting for what it started; the page is only given its turns.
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

/** The press [find] gives, then its action called directly: whether the button was greyed, and whether anything was written. */
async function triedTwice(
  writes: () => { save: number; remove: number },
  find: () => HTMLButtonElement | null,
): Promise<{ disabled: boolean | null; wrote: boolean }> {
  const before = JSON.stringify(writes());
  const b = find();
  if (b === null) return { disabled: null, wrote: JSON.stringify(writes()) !== before };
  const disabled = b.disabled;
  for (const run of [async (x: HTMLButtonElement) => click(x), startedDirectly]) {
    const at = find();
    if (at !== null) await run(at);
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

/** Holds [id] (or nothing, for null) as the vault page does: the action's check and the greyed buttons. */
async function holdOn(hold: Hold, id: string | null): Promise<void> {
  hold.ids.clear();
  if (id !== null) hold.ids.add(id);
  await act(async () => hold.waitOn(id));
  await settle();
}

/**
 * Health drawn on its own over [rig]'s store, its hold given by [hold]. A change Health reports draws it again from the
 * store's list, as the vault page does after a write, so a group marked not duplicates moves to its own list.
 */
async function drawHeld(rig: Rig, hold: Hold): Promise<Awaited<ReturnType<typeof draw>>> {
  const store = rig.who.store;
  const client = { events: () => () => {}, hibpRange: async () => "" } as unknown as ApiClient;
  function Held() {
    const [on, setOn] = useState<string | null>(null);
    const [, setDrawn] = useState(0);
    hold.waitOn = setOn;
    return createElement(Health, {
      items: store.list(),
      client,
      userId: rig.person.userId,
      onOpenItem: () => {},
      store,
      onChanged: () => setDrawn((n) => n + 1),
      writesWaitOn: on,
      writesHeld: (id: string) => hold.ids.has(id),
    });
  }
  return draw(createElement(Held));
}

describe("Merge, when the offer's save starts while the store plans it", () => {
  it("writes nothing: the press reads the hold again once the plan is back; once not held, Merge writes", async () => {
    const rig = await withACopy();
    const store = rig.who.store;
    const hold: Hold = { ids: new Set<string>(), waitOn: () => {} };
    const drawn = await drawHeld(rig, hold);
    try {
      await settle();
      await click(buttonNamed(drawn.page, "Duplicates"));
      const ask = onlyButtonStarting(drawn.page, "Merge");
      if (ask === null) throw new Error(`no Merge question to open: ${drawn.page.textContent}`);
      await click(ask);
      expect(onlyButton(drawn.page, "Merge"), "bed: the merge's question is open").not.toBeNull();
      // The offer's save starts inside the store's plan of the merge: after the press read the hold, before any write.
      const plan = store.mergeDuplicates.bind(store);
      let planned = 0;
      const planning = vi.spyOn(store, "mergeDuplicates").mockImplementation(async (ids, keepId, opts) => {
        if (opts?.probe === true) {
          planned++;
          hold.ids.add(rig.itemId);
        }
        return plan(ids, keepId, opts);
      });
      const writes = watchWrites(rig);
      await click(buttonNamed(drawn.page, "Merge"));
      await settle();
      const during = writes();
      planning.mockRestore();
      await holdOn(hold, null);
      const again = onlyButton(drawn.page, "Merge") ?? onlyButtonStarting(drawn.page, "Merge");
      const offeredAgain = again !== null && !again.disabled;
      if (again !== null) await click(again);
      const confirm = onlyButton(drawn.page, "Merge");
      if (confirm !== null) await click(confirm);
      await within(() => writes().remove > 0);
      expect({ planned, during, offeredAgain, after: writes().save > 0 && writes().remove > 0 }).toEqual({
        planned: 1,
        during: { save: 0, remove: 0 },
        offeredAgain: true,
        after: true,
      });
    } finally {
      await drawn.unmount();
    }
  });
});

describe("Not duplicates and its undo, while the login's writes are held", () => {
  it("Not duplicates: greyed, and its action called directly writes nothing; once not held, it writes", async () => {
    const rig = await withACopy();
    const hold: Hold = { ids: new Set<string>(), waitOn: () => {} };
    const drawn = await drawHeld(rig, hold);
    try {
      await settle();
      await click(buttonNamed(drawn.page, "Duplicates"));
      expect(onlyButtonStarting(drawn.page, "Not duplicates"), "bed: Not duplicates is offered").not.toBeNull();
      await holdOn(hold, rig.itemId);
      const writes = watchWrites(rig);
      const dismiss = await triedTwice(writes, () => onlyButtonStarting(drawn.page, "Not duplicates"));
      const during = writes();
      await holdOn(hold, null);
      const again = onlyButtonStarting(drawn.page, "Not duplicates");
      const offeredAgain = again !== null && !again.disabled;
      if (again !== null) await click(again);
      await within(() => writes().save > 0);
      expect({ dismiss, during, offeredAgain, after: writes().save > 0 }).toEqual({
        dismiss: { disabled: true, wrote: false },
        during: { save: 0, remove: 0 },
        offeredAgain: true,
        after: true,
      });
    } finally {
      await drawn.unmount();
    }
  });

  it("Restore of a group marked not duplicates: greyed, and its action called directly writes nothing; once not held, it writes", async () => {
    const rig = await withACopy();
    const hold: Hold = { ids: new Set<string>(), waitOn: () => {} };
    const drawn = await drawHeld(rig, hold);
    try {
      await settle();
      await click(buttonNamed(drawn.page, "Duplicates"));
      const mark = onlyButtonStarting(drawn.page, "Not duplicates");
      if (mark === null) throw new Error(`no Not duplicates to press: ${drawn.page.textContent}`);
      await click(mark);
      const marked = await within(() => onlyButton(drawn.page, "Restore") !== null);
      expect(marked, `bed: the group is marked not duplicates: ${drawn.page.textContent}`).toBe(true);
      await holdOn(hold, rig.itemId);
      const writes = watchWrites(rig);
      const restore = await triedTwice(writes, () => onlyButton(drawn.page, "Restore"));
      const during = writes();
      await holdOn(hold, null);
      const again = onlyButton(drawn.page, "Restore");
      const offeredAgain = again !== null && !again.disabled;
      if (again !== null) await click(again);
      await within(() => writes().save > 0);
      expect({ restore, during, offeredAgain, after: writes().save > 0 }).toEqual({
        restore: { disabled: true, wrote: false },
        during: { save: 0, remove: 0 },
        offeredAgain: true,
        after: true,
      });
    } finally {
      await drawn.unmount();
    }
  });
});
