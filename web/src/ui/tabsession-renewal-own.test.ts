import "fake-indexeddb/auto"; // the offline copy's gate asks for IndexedDB
import { IDBFactory as FakeIDBFactory } from "fake-indexeddb";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { Tokens } from "../api/client";
import { OtherDocument, type RecordChange, uuidOf } from "./o2renewal.rig.testkit";
import { writeAsRenewal, writeAsSignIn } from "./o2renewal.seam.testkit";
import { webStorage } from "./restorestop.testkit";
import { loadSession, resetTabClaim, type Session } from "./session";
import { anotherSignedInElsewhere } from "./tabsession";

/**
 * The account live in this tab (a kit capture on its unlock road) signs in again in another tab: the new sign-in mark
 * ends the capture, as for any other account, while a renewal of that same session still ends nothing. Fed with the
 * record changes of the other document's real write paths (its sign-in write and its client's rotation hook), and asked
 * with that account live and with none.
 */

const ORIGIN = "https://vault.example.org";
const ALICE = uuidOf("1");
const FIRST: Tokens = { accessToken: "aa0", refreshToken: "ra0" };
const RENEWED: Tokens = { accessToken: "aa1", refreshToken: "ra1" };
const AGAIN: Tokens = { accessToken: "aa9", refreshToken: "ra9" };
const LIVE: (string | null)[] = [ALICE, null];
type Copy = "on" | "off";
const COPIES: Copy[] = ["on", "off"];

const aliceAt = (tokens: Tokens | null): Session => ({ baseUrl: ORIGIN, userId: ALICE, personalVaultId: "v-a", email: "alice@example.com", tokens });

let doc = new OtherDocument();

beforeEach(() => {
  (globalThis as { indexedDB?: IDBFactory }).indexedDB = new FakeIDBFactory() as unknown as IDBFactory;
  vi.stubGlobal("localStorage", webStorage());
  vi.stubGlobal("sessionStorage", webStorage());
  vi.stubGlobal("navigator", {});
  vi.stubGlobal("fetch", async () => new Response("{}", { status: 200, headers: { "Content-Type": "application/json" } }));
  resetTabClaim();
  doc = new OtherDocument();
});
afterEach(() => {
  vi.unstubAllGlobals();
});

/** What the capture's tab decides for each change, with the account live and with none. */
function heard(changes: readonly RecordChange[]): { live: string | null; ends: boolean[] }[] {
  return LIVE.map((live) => ({ live, ends: changes.map((e) => anotherSignedInElsewhere(e, live, loadSession())) }));
}

describe("the account live here signs in again in another tab", () => {
  for (const copy of COPIES) {
    it(`offline copy ${copy}: a renewal of its session ends nothing, its sign-in again ends the capture`, async () => {
      if (copy === "on") localStorage.setItem(`andvari.cacheOptIn.${ALICE}`, "1");
      const first = await doc.run(() => writeAsSignIn(aliceAt(FIRST)));
      const renewal = await doc.run(() => writeAsRenewal(ALICE, RENEWED));
      const again = await doc.run(() => writeAsSignIn(aliceAt(AGAIN)));
      expect({ first: first.length, renewal: renewal.length, again: again.length }, "each write changed the record once").toEqual({ first: 1, renewal: 1, again: 1 });
      expect(heard([...renewal, ...again])).toEqual(LIVE.map((live) => ({ live, ends: [false, true] })));
    });
  }
});
