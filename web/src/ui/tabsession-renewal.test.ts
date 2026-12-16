import "fake-indexeddb/auto"; // the offline copy's gate asks for IndexedDB
import { IDBFactory as FakeIDBFactory } from "fake-indexeddb";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { Tokens } from "../api/client";
import { OtherDocument, type RecordChange, renewalServer, renewOverTheWire, uuidOf } from "./o2renewal.rig.testkit";
import { SIGN_IN_MARK_FIELD, writeAsRenewal, writeAsSignIn } from "./o2renewal.seam.testkit";
import { webStorage } from "./restorestop.testkit";
import { clearSession, loadSession, resetTabClaim, type Session, SESSION_STORAGE_KEY, TAB_TOKENS_KEY } from "./session";
import { anotherSignedInElsewhere } from "./tabsession";

/**
 * A routine renewal of a session in one tab is not a sign-in, and must not end a kit capture in another tab; every
 * sign-in still does. The decision is tabsession.anotherSignedInElsewhere (App's one call for it), fed here with the
 * record changes that the other document's REAL write paths make: its sign-in write (the seam's writeAsSignIn) and its
 * renewal (the rotation hook, and the whole refresh over the wire). The capture's tab has no account live (sign-in,
 * sign-up, kit recovery) or the unlock road's own account; each case is asked for both.
 */

const ORIGIN = "https://vault.example.org";
const ALICE = uuidOf("1");
const BOB = uuidOf("2");
const CAROL = uuidOf("3");
const FIRST: Tokens = { accessToken: "ab0", refreshToken: "rb0" };
const LIVE: (string | null)[] = [null, ALICE];
type Copy = "on" | "off";
const COPIES: Copy[] = ["on", "off"];

const bobAt = (tokens: Tokens | null): Session => ({ baseUrl: ORIGIN, userId: BOB, personalVaultId: "v-b", email: "bob@example.com", tokens });

let server = renewalServer(FIRST.refreshToken);
let doc = new OtherDocument();

beforeEach(() => {
  (globalThis as { indexedDB?: IDBFactory }).indexedDB = new FakeIDBFactory() as unknown as IDBFactory;
  vi.stubGlobal("localStorage", webStorage());
  vi.stubGlobal("sessionStorage", webStorage());
  vi.stubGlobal("navigator", {});
  server = renewalServer(FIRST.refreshToken);
  vi.stubGlobal("fetch", async (url: string, init?: RequestInit) => {
    const route = `${init?.method ?? "GET"} ${new URL(url, ORIGIN).pathname}`;
    return server.answer(route, init) ?? new Response("{}", { status: 200, headers: { "Content-Type": "application/json" } });
  });
  resetTabClaim();
  doc = new OtherDocument();
});
afterEach(() => {
  vi.unstubAllGlobals();
});

function offlineCopy(copy: Copy, userId: string): void {
  if (copy === "on") localStorage.setItem(`andvari.cacheOptIn.${userId}`, "1");
}

/** What the capture's tab decides for each change, with no account live and with the unlock road's own account live. */
function heard(changes: readonly RecordChange[]): { live: string | null; ends: boolean[] }[] {
  return LIVE.map((live) => ({ live, ends: changes.map((e) => anotherSignedInElsewhere(e, live, loadSession())) }));
}
const all = (changes: readonly RecordChange[], ends: boolean) => LIVE.map((live) => ({ live, ends: changes.map(() => ends) }));

const record = (text: string | null): Record<string, unknown> => JSON.parse(text ?? "null") as Record<string, unknown>;
const markIn = (text: string | null): unknown => (SIGN_IN_MARK_FIELD === null ? undefined : record(text)[SIGN_IN_MARK_FIELD]);

/** Bob signs in in the other document (his sign-in's real write), before any capture here. */
async function bobSignsIn(copy: Copy, tokens: Tokens = FIRST): Promise<RecordChange[]> {
  offlineCopy(copy, BOB);
  const changes = await doc.run(() => writeAsSignIn(bobAt(tokens)));
  expect(changes, "the sign-in wrote the record").toHaveLength(1);
  return changes;
}

describe("rule 1: a renewal is not a sign-in", () => {
  for (const copy of COPIES) {
    it(`offline copy ${copy}: the rotation hook's write after a renewal of the account the record names ends no capture`, async () => {
      await bobSignsIn(copy);
      const changes = await doc.run(() => writeAsRenewal(BOB, { accessToken: "ab1", refreshToken: "rb1" }));
      expect(changes.length, "the renewal wrote the record, so a storage event reaches the other tabs").toBeGreaterThan(0);
      expect(heard(changes)).toEqual(all(changes, false));
    });

    it(`offline copy ${copy}: a whole renewal over the wire (the 401, the pair written with its mark, the new pair) ends no capture`, async () => {
      await bobSignsIn(copy);
      const changes = await doc.run(() => renewOverTheWire(ORIGIN));
      expect({ rotations: server.state.rotations, refused: server.state.refused, writes: changes.length >= 2 }).toEqual({ rotations: 1, refused: 0, writes: true });
      expect(record(changes.at(-1)!.newValue).userId).toBe(BOB);
      expect(heard(changes)).toEqual(all(changes, false));
    });
  }

  it("five renewals in a row, offline copy off (each record identical but for its per-write value): none ends a capture", async () => {
    await bobSignsIn("off");
    const changes: RecordChange[] = [];
    for (let i = 0; i < 5; i++) changes.push(...(await doc.run(() => renewOverTheWire(ORIGIN))));
    expect(server.state.rotations).toBe(5);
    expect(heard(changes)).toEqual(all(changes, false));
  });
});

describe("rule 2: every sign-in still ends it", () => {
  for (const copy of COPIES) {
    it(`offline copy ${copy}: the same account signs in again with a new pair`, async () => {
      await bobSignsIn(copy);
      const again = await doc.run(() => writeAsSignIn(bobAt({ accessToken: "ab9", refreshToken: "rb9" })));
      expect(heard(again)).toEqual(all(again, true));
    });

    it(`offline copy ${copy}: the same account signs in again and the server serves the very same answer (same pair, same everything)`, async () => {
      await bobSignsIn(copy);
      const again = await doc.run(() => writeAsSignIn(bobAt(FIRST)));
      expect(again, "the second sign-in's record differs, so it is heard").toHaveLength(1);
      expect(heard(again)).toEqual(all(again, true));
    });

    it(`offline copy ${copy}: another account signs in over the record`, async () => {
      await bobSignsIn(copy);
      offlineCopy(copy, CAROL);
      const carol = await doc.run(() => writeAsSignIn({ ...bobAt({ accessToken: "ac0", refreshToken: "rc0" }), userId: CAROL, email: "carol@example.com", personalVaultId: "v-c" }));
      expect(heard(carol)).toEqual(all(carol, true));
    });

    it(`offline copy ${copy}: after renewals, a sign-in again still ends it`, async () => {
      await bobSignsIn(copy);
      await doc.run(() => renewOverTheWire(ORIGIN));
      await doc.run(() => renewOverTheWire(ORIGIN));
      const again = await doc.run(() => writeAsSignIn(bobAt({ accessToken: "ab9", refreshToken: "rb9" })));
      expect(heard(again)).toEqual(all(again, true));
    });
  }

  it("a record this build refuses to read, written over the account's record, ends it", async () => {
    await bobSignsIn("off");
    const refused = await doc.run(() => localStorage.setItem(SESSION_STORAGE_KEY, JSON.stringify({ ...record(localStorage.getItem(SESSION_STORAGE_KEY)), isAdmin: false })));
    expect(heard(refused)).toEqual(all(refused, true));
  });

  it("control: the record removed (a sign-out in the other document) is the sign-out road's, not this decision's", async () => {
    await bobSignsIn("off");
    const gone = await doc.run(() => clearSession());
    expect(gone).toEqual([{ key: SESSION_STORAGE_KEY, oldValue: expect.any(String), newValue: null }]);
  });
});

describe("rule 3: a write that changes the account the record names is never a renewal", () => {
  for (const copy of COPIES) {
    it(`offline copy ${copy}: the record rewritten to name another account, every other field (any mark included) copied from the account's own`, async () => {
      await bobSignsIn(copy);
      const renamed = (text: string | null) => JSON.stringify({ ...record(text), userId: CAROL, email: "carol@example.com", w: "w2" });
      const afterSignIn = await doc.run(() => localStorage.setItem(SESSION_STORAGE_KEY, renamed(localStorage.getItem(SESSION_STORAGE_KEY))));
      expect(heard(afterSignIn)).toEqual(all(afterSignIn, true));

      await bobSignsIn(copy);
      await doc.run(() => writeAsRenewal(BOB, { accessToken: "ab1", refreshToken: "rb1" }));
      const afterRenewal = await doc.run(() => localStorage.setItem(SESSION_STORAGE_KEY, renamed(localStorage.getItem(SESSION_STORAGE_KEY))));
      expect(heard(afterRenewal)).toEqual(all(afterRenewal, true));
    });
  }
});

describe("rule 4: the browser's own sign-in mark tells them apart", () => {
  it("each sign-in writes a mark of this browser's own: new at every sign-in, even for the very same server answer, and made of nothing the server served", async () => {
    expect(SIGN_IN_MARK_FIELD, "the record names the sign-in that wrote it").not.toBeNull();
    const one = await bobSignsIn("off");
    const two = await doc.run(() => writeAsSignIn(bobAt(FIRST)));
    const m1 = markIn(one[0]!.newValue);
    const m2 = markIn(two[0]!.newValue);
    expect(typeof m1).toBe("string");
    expect(typeof m2).toBe("string");
    expect(m1).not.toBe(m2);
    expect((m1 as string).length).toBeGreaterThanOrEqual(16);
    for (const served of [FIRST.accessToken, FIRST.refreshToken, BOB, "bob@example.com", "v-b", ORIGIN]) expect(m1 as string).not.toContain(served);
  });

  for (const copy of COPIES) {
    it(`offline copy ${copy}: every write of a renewal (the hook, and the whole refresh over the wire) keeps the mark byte for byte`, async () => {
      expect(SIGN_IN_MARK_FIELD, "the record names the sign-in that wrote it").not.toBeNull();
      const signIn = await bobSignsIn(copy);
      const mark = markIn(signIn[0]!.newValue);
      expect(typeof mark).toBe("string");
      const writes = [...(await doc.run(() => renewOverTheWire(ORIGIN))), ...(await doc.run(() => writeAsRenewal(BOB, { accessToken: "ab7", refreshToken: "rb7" })))];
      expect(writes.length).toBeGreaterThanOrEqual(3);
      expect(writes.map((w) => markIn(w.newValue))).toEqual(writes.map(() => mark));
    });

    it(`offline copy ${copy}: a renewal never makes a mark: over a record that has none (an older build's), it writes none`, async () => {
      expect(SIGN_IN_MARK_FIELD, "the record names the sign-in that wrote it").not.toBeNull();
      offlineCopy(copy, BOB);
      await doc.run(() => {
        localStorage.setItem(SESSION_STORAGE_KEY, JSON.stringify({ ...bobAt(copy === "on" ? FIRST : null), w: "w-old" }));
        if (copy === "off") sessionStorage.setItem(TAB_TOKENS_KEY, JSON.stringify({ tabId: "t-old", userId: BOB, tokens: FIRST }));
      });
      const writes = await doc.run(() => renewOverTheWire(ORIGIN));
      expect(writes.length).toBeGreaterThan(0);
      expect(writes.map((w) => SIGN_IN_MARK_FIELD! in record(w.newValue))).toEqual(writes.map(() => false));
    });
  }
});

describe("rule 5: a record of an older build of this release line (no mark) counts as a sign-in", () => {
  for (const copy of COPIES) {
    it(`offline copy ${copy}: the account's record as an older build wrote it, renewed by the rotation hook: the capture ends`, async () => {
      offlineCopy(copy, BOB);
      await doc.run(() => {
        localStorage.setItem(SESSION_STORAGE_KEY, JSON.stringify({ ...bobAt(copy === "on" ? FIRST : null), w: "w-old" }));
        if (copy === "off") sessionStorage.setItem(TAB_TOKENS_KEY, JSON.stringify({ tabId: "t-old", userId: BOB, tokens: FIRST }));
      });
      const changes = await doc.run(() => writeAsRenewal(BOB, { accessToken: "ab1", refreshToken: "rb1" }));
      expect(changes.length).toBeGreaterThan(0);
      expect(heard(changes)).toEqual(all(changes, true));
    });
  }

  it("a marked record written again by an older build (its text drops the mark): the capture ends", async () => {
    const signIn = await bobSignsIn("off");
    const { ...older } = record(signIn[0]!.newValue);
    if (SIGN_IN_MARK_FIELD !== null) delete older[SIGN_IN_MARK_FIELD];
    const changes = await doc.run(() => localStorage.setItem(SESSION_STORAGE_KEY, JSON.stringify({ ...older, w: "w-old" })));
    expect(heard(changes)).toEqual(all(changes, true));
  });

  it("an unmarked record written again unmarked (the text differs only in its per-write value): the capture ends", async () => {
    await doc.run(() => localStorage.setItem(SESSION_STORAGE_KEY, JSON.stringify({ ...bobAt(null), w: "w-1" })));
    const changes = await doc.run(() => localStorage.setItem(SESSION_STORAGE_KEY, JSON.stringify({ ...bobAt(null), w: "w-2" })));
    expect(heard(changes)).toEqual(all(changes, true));
  });
});
