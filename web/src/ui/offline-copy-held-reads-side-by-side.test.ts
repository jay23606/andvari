import "fake-indexeddb/auto"; // the browser's IndexedDB, where the offline copy and the held store live
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { heldDbName, vaultDbName } from "../vault/idbcache";
import { change, copyAtRest, freshBrowser, heldCopy, heldStoreWith, SHARED, U } from "./offline-copy-held.testkit";
import { earlierCopyOf, unsentChangeCount } from "./session";

/**
 * The asks before an account's end count the copy and the held store a server's rule kept apart from it. The two are
 * read side by side, not one after the other, so the count is ready as soon as the slower of the two reads is: both
 * databases are asked for before either answers.
 */

beforeEach(() => {
  freshBrowser();
});
afterEach(() => {
  vi.restoreAllMocks();
  vi.unstubAllGlobals();
});

/** Records the name of every database this browser is asked to open, in order. */
function opensAsked(): string[] {
  const asked: string[] = [];
  const f = indexedDB;
  const open = f.open.bind(f);
  vi.spyOn(f, "open").mockImplementation((name: string, version?: number) => {
    asked.push(name);
    return version === undefined ? open(name) : open(name, version);
  });
  return asked;
}

async function copyAndHeldStore(): Promise<void> {
  await copyAtRest({});
  await heldStoreWith([heldCopy(SHARED, [change("p1", SHARED)])]);
}

describe("the copy and the held store are read side by side", () => {
  it("forget-earlier's count: both are asked for before either answers", async () => {
    await copyAndHeldStore();
    const asked = opensAsked();
    const counted = earlierCopyOf(U);
    expect(asked, "both asked for at once").toEqual(expect.arrayContaining([vaultDbName(U), heldDbName(U)]));
    expect(await counted).toEqual({ kept: true, unsent: 1, held: 0 });
  });

  it("the sign-out's and forget-server's count: both are asked for before either answers", async () => {
    await copyAndHeldStore();
    const asked = opensAsked();
    const counted = unsentChangeCount(U);
    expect(asked, "both asked for at once").toEqual(expect.arrayContaining([vaultDbName(U), heldDbName(U)]));
    expect(await counted).toBe(1);
  });
});
