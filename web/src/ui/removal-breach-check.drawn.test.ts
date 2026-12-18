// The breach check of an item's password sends a prefix of the password's digest. The store asks again after the
// digest and before the request whether the item is still there: a removal carried out while the digest ran sends nothing.
import { act } from "react";
import { afterAll, beforeAll, describe, expect, it, vi } from "vitest";
import { initSodium } from "../crypto/sodium";
import { listed } from "../vault/fakesyncserver.testkit";
import { buttonNamed, click, closePage, settle } from "./dom.testkit";
import { GATE, opened, openItem, removeBob, type Opened } from "./removal.testkit";

/**
 * [next]: what runs at the start of the next digest (the real digest runs right after it). [ran]: the last digest's
 * whole run, the work at its start included, ended (fulfilled or not), so that a test waits for that event and not
 * for a count of turns: under a loaded machine the removal and the sync take longer than any fixed count.
 */
const atDigest: { next: (() => Promise<void>) | null; ran: Promise<void> | null } = { next: null, ran: null };
vi.mock("../crypto/hibp", async (importOriginal) => {
  const orig = await importOriginal<typeof import("../crypto/hibp")>();
  return {
    ...orig,
    hibpSha1UpperHex: (...args: Parameters<typeof orig.hibpSha1UpperHex>) => {
      const h = atDigest.next;
      atDigest.next = null;
      const run = (async () => {
        if (h) await h(); // a wrapper around the real digest, acting at its start
        return orig.hibpSha1UpperHex(...args);
      })();
      atDigest.ran = run.then(
        () => undefined,
        () => undefined,
      );
      return run;
    },
  };
});

/** Presses the check with [atStart] run at the start of its digest; returns once the digest and that work ended. */
async function checkWith(f: Opened, atStart: () => Promise<void>): Promise<void> {
  atDigest.ran = null;
  atDigest.next = atStart;
  await click(buttonNamed(f.screen.page, "Check breach exposure"));
  const ran = atDigest.ran as Promise<void> | null;
  expect(ran, "the check started its digest").not.toBeNull();
  await act(async () => ran!);
  // The guard is asked right after the digest, and the range request would be sent in the same step: a few turns
  // let that step and React's drawing of its end run.
  await settle(3);
}

beforeAll(async () => {
  await initSodium();
});
afterAll(async () => {
  await closePage();
});

describe("the breach check across a removal", () => {
  it("control: with no removal, the check asks for one range", async () => {
    const f = await opened();
    await openItem(f.screen, GATE.name);
    await checkWith(f, async () => {});
    expect(f.screen.ranges).toHaveLength(1);
    await f.screen.unmount();
  });

  it("a removal carried out during the breach check's digest: no range request leaves", async () => {
    const f = await opened();
    await openItem(f.screen, GATE.name);
    await checkWith(f, async () => {
      await removeBob(f.alice, f.old);
      await f.bob.store.sync();
    });
    expect({ listed: listed(f.bob.store, f.old), ranges: f.screen.ranges }).toEqual({ listed: false, ranges: [] });
    await f.screen.unmount();
  });

  it("the same removal arriving late, as under a loaded machine: no range request leaves", async () => {
    const f = await opened();
    await openItem(f.screen, GATE.name);
    await checkWith(f, async () => {
      await new Promise((r) => setTimeout(r, 100)); // bounded: one timer
      await removeBob(f.alice, f.old);
      await f.bob.store.sync();
    });
    expect({ listed: listed(f.bob.store, f.old), ranges: f.screen.ranges }).toEqual({ listed: false, ranges: [] });
    await f.screen.unmount();
  });
});
