// The newer versions of items that could not be saved as copies (given up, and kept: never sent again) at every end of a
// session and every removal of this browser's copy: each place counts them apart from the copies still waiting to be
// saved, in words true for a version nothing sends, right after the waiting copies' line, each with its own count. The
// waiting copies' lines count only those still waiting. Each place says what it said before where none is given up.
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import type { WireItem } from "../api/types";
import { initSodium } from "../crypto/sodium";
import { BOB, freshDb } from "../vault/fakesyncserver.testkit";
import { type CopyPutMark, type HeldVaultRecord, openVaultCache } from "../vault/idbcache";
import { checkRig, withPersistentStorage } from "../vault/itemcountercheck.testkit";
import { webStorage } from "../vault/policywipe-held.testkit";
import { copiesGivenUpAtRest, copiesOwedAtRest, copyMarkId, givenUpKeptWithHolds } from "../vault/store";
import {
  fill,
  FORGET_ANYWAY_LABEL,
  GIVEN_UP_CARRIED_MANY,
  GIVEN_UP_CARRIED_ONE,
  GIVEN_UP_IN_PAGE_MANY,
  GIVEN_UP_IN_PAGE_ONE,
  GIVEN_UP_REMOVED_AT_START_MANY,
  GIVEN_UP_REMOVED_AT_START_ONE,
  GIVEN_UP_REMOVED_MANY,
  GIVEN_UP_REMOVED_ONE,
  GIVEN_UP_SIGN_OUT_MANY,
  GIVEN_UP_SIGN_OUT_ONE,
  GIVEN_UP_STAY_MANY,
  GIVEN_UP_STAY_ONE,
  givenUpLine,
  OFFLINE_COPY_OFF_ANYWAY_LABEL,
  OFFLINE_COPY_OFF_ARMED_LABEL,
  OFFLINE_COPY_REMOVE_ANYWAY_LABEL,
  offlineCopyOffArmedLabel,
  offlineCopyOffAsk,
  OWED_COPIES_AT_REST_REMOVED_ONE,
  OWED_COPIES_AT_REST_STAY_ONE,
  OWED_COPIES_CARRIED_ONE,
  OWED_COPIES_IN_PAGE_ONE,
  OWED_COPIES_REMOVE_ONE,
  OWED_COPIES_REMOVED_AT_START_ONE,
  OWED_COPIES_SIGN_OUT_ONE,
  OWED_COPIES_UNSURE_ONE,
  owedAfterRemovalLines,
  owedAtRemovalCounted,
  owedAtRemovalLines,
  policyWipeText,
  POLICY_WIPE_ALL_SENT,
  REMADE_ACCOUNT_CONFIRM_ALWAYS,
  removedAtStartLines,
  sameOwedCount,
  SIGN_IN_ENDED_KEPT,
  SIGN_IN_ENDED_KEPT_COPY,
  STOPPED_COPY_REMOVE_KEEP_HINT,
  stoppedCopyRemoveAskWithOwed,
  unsentLine,
} from "./copy";
import { confirmLines, forgottenLine } from "./ForgetEarlier";
import { copiesOwedAtEnd } from "./opensession";
import { earlierCopyOf, endSaysGivenUp, endSaysOwed, finishOwedWipe, owedRemovedAtStartSaid, owedRemovedAtStartToSay, wipeVaultCache } from "./session";
import { clientEndLine, keptChangesLine, landedElsewhereNotice, lostChangesLine } from "./sessionend";
import { queueLossQuestion, wipeArmedLabel } from "./Settings";
import { SIGN_OUT_QUESTION, signOutAsk } from "./SignOutLink";
import { forgetArmedLabel, type ForgetAsk, forgetServerAsk } from "./Welcome";

beforeAll(async () => {
  await initSodium();
});
beforeEach(() => {
  freshDb();
  vi.stubGlobal("localStorage", webStorage());
  vi.stubGlobal("sessionStorage", webStorage());
  vi.spyOn(console, "warn").mockImplementation(() => undefined);
});
afterEach(() => {
  vi.restoreAllMocks();
  vi.unstubAllGlobals();
});

const NOTICE = "The end's own reason.";
const SERVER = "Home server";

describe("each place's pair, one then many", () => {
  it("every place has its own words for a version given up, apart from the waiting copies' words, and none for 0", () => {
    const pairs: [Parameters<typeof givenUpLine>[1], string, string][] = [
      ["inPage", GIVEN_UP_IN_PAGE_ONE, GIVEN_UP_IN_PAGE_MANY],
      ["removed", GIVEN_UP_REMOVED_ONE, GIVEN_UP_REMOVED_MANY],
      ["remove", GIVEN_UP_REMOVED_ONE, GIVEN_UP_REMOVED_MANY],
      ["stays", GIVEN_UP_STAY_ONE, GIVEN_UP_STAY_MANY],
      ["signOut", GIVEN_UP_SIGN_OUT_ONE, GIVEN_UP_SIGN_OUT_MANY],
      ["carried", GIVEN_UP_CARRIED_ONE, GIVEN_UP_CARRIED_MANY],
      ["removedAtStart", GIVEN_UP_REMOVED_AT_START_ONE, GIVEN_UP_REMOVED_AT_START_MANY],
    ];
    for (const [where, one, many] of pairs) {
      expect(givenUpLine(1, where), where).toBe(one);
      expect(givenUpLine(3, where), where).toBe(fill(many, "3"));
      expect(givenUpLine(0, where), where).toBeUndefined();
      for (const words of [one, many]) {
        expect(words, `${where}: never as waiting to be saved`).not.toContain("waiting to be saved");
        expect(words, `${where}: never as sent at the next sign-in`).not.toContain("sign in again");
      }
    }
  });
});

describe("the ends of a session", () => {
  it("the browser's own end that keeps the copy: the waiting copies, then the given-up ones that stay, then those only in the page, each counted apart", () => {
    const line = clientEndLine(NOTICE, 0, { atRest: 1, inPage: 1, givenUpAtRest: 1, givenUpHeld: 1, givenUpInPage: 2 });
    expect(line).toBe([NOTICE, OWED_COPIES_AT_REST_STAY_ONE, fill(GIVEN_UP_STAY_MANY, "2"), OWED_COPIES_IN_PAGE_ONE, fill(GIVEN_UP_IN_PAGE_MANY, "2"), SIGN_IN_ENDED_KEPT_COPY].join(" "));
    expect(clientEndLine(NOTICE, 1, { atRest: 0, inPage: 0, givenUpInPage: 1 }), "a given-up version only in the page goes: not 'with anything not sent'").toBe([NOTICE, unsentLine(1), GIVEN_UP_IN_PAGE_ONE, SIGN_IN_ENDED_KEPT_COPY].join(" "));
    expect(clientEndLine(NOTICE, 1, { atRest: 0, inPage: 0 }), "control").toBe([NOTICE, unsentLine(1), SIGN_IN_ENDED_KEPT].join(" "));
  });

  it("the server's end that keeps the copy: the given-up versions it keeps stay, the page's go", () => {
    expect(keptChangesLine(0, { atRest: 1, inPage: 0, givenUpAtRest: 1 })).toBe(`${OWED_COPIES_AT_REST_STAY_ONE} ${GIVEN_UP_STAY_ONE}`);
    expect(keptChangesLine(0, { atRest: 0, inPage: 0, givenUpHeld: 1, givenUpInPage: 1 })).toBe(`${GIVEN_UP_STAY_ONE} ${GIVEN_UP_IN_PAGE_ONE}`);
    expect(keptChangesLine(0, { atRest: 0, inPage: 0 }), "control").toBeUndefined();
  });

  it("an end whose sign-out removes the copy: those the copy kept go with it, those only in the page go with the session, those held apart stay", () => {
    expect(lostChangesLine("expired", NOTICE, 0, { atRest: 1, inPage: 1, givenUpAtRest: 2, givenUpInPage: 1, givenUpHeld: 1 })).toBe(
      [NOTICE, OWED_COPIES_AT_REST_REMOVED_ONE, fill(GIVEN_UP_REMOVED_MANY, "2"), OWED_COPIES_IN_PAGE_ONE, GIVEN_UP_IN_PAGE_ONE, GIVEN_UP_STAY_ONE].join(" "),
    );
    expect(lostChangesLine("expired", NOTICE, 0, { atRest: 0, inPage: 0 }), "control").toBe(NOTICE);
  });

  it("a landing for a session that ended elsewhere: only the page's own, which go with it", () => {
    expect(landedElsewhereNotice(NOTICE, { atRest: 3, inPage: 1, givenUpAtRest: 2, givenUpInPage: 1 })).toBe(`${NOTICE} ${OWED_COPIES_IN_PAGE_ONE} ${GIVEN_UP_IN_PAGE_ONE}`);
  });
});

describe("the removals of the copy", () => {
  it("the question before a removal: those that go with the copy, then those the page keeps, each family's given-up line after its waiting one", () => {
    const owed = { remove: 1, carried: 1, givenUpRemove: 1, givenUpCarried: 2 };
    expect(owedAtRemovalLines(owed)).toEqual([OWED_COPIES_REMOVE_ONE, GIVEN_UP_REMOVED_ONE, OWED_COPIES_CARRIED_ONE, fill(GIVEN_UP_CARRIED_MANY, "2")]);
    expect(owedAtRemovalLines({ remove: 0, carried: 0, givenUpCarried: 1 })).toEqual([GIVEN_UP_CARRIED_ONE]);
    expect(owedAtRemovalLines({ remove: 1, carried: 0 }), "control").toEqual([OWED_COPIES_REMOVE_ONE]);
  });

  it("'Turn off anyway' and 'Remove anyway' arm for given-up versions as for waiting copies, and a count that moved asks again", () => {
    const only = { remove: 0, carried: 0, givenUpCarried: 1 };
    expect(owedAtRemovalCounted(only)).toBe(true);
    expect(offlineCopyOffArmedLabel(0, only)).toBe(OFFLINE_COPY_OFF_ANYWAY_LABEL);
    expect(offlineCopyOffArmedLabel(0, { remove: 0, carried: 0 }), "control").toBe(OFFLINE_COPY_OFF_ARMED_LABEL);
    expect(offlineCopyOffAsk(0, false, false, only)).toEqual([GIVEN_UP_CARRIED_ONE]);
    expect(wipeArmedLabel({ unsent: 0, owed: { remove: 0, carried: 0, givenUpRemove: 1 } })).toBe(OFFLINE_COPY_REMOVE_ANYWAY_LABEL);
    expect(sameOwedCount(only, { remove: 0, carried: 0 })).toBe(false);
    expect(sameOwedCount(only, { ...only })).toBe(true);
  });

  it("after a removal: those that went with it, then those whose send got no answer", () => {
    expect(owedAfterRemovalLines({ gone: 1, unsure: 1, givenUpGone: 1 }, SERVER)).toEqual([OWED_COPIES_AT_REST_REMOVED_ONE, GIVEN_UP_REMOVED_ONE, fill(OWED_COPIES_UNSURE_ONE, SERVER)]);
    expect(owedAfterRemovalLines({ gone: 0, unsure: 0, givenUpGone: 2 }, SERVER)).toEqual([fill(GIVEN_UP_REMOVED_MANY, "2")]);
  });

  it("the stopped copy's removal asks about them before its closing hint", () => {
    const ask = ["The question.", STOPPED_COPY_REMOVE_KEEP_HINT];
    expect(stoppedCopyRemoveAskWithOwed(ask, 1, 1)).toEqual(["The question.", OWED_COPIES_REMOVE_ONE, GIVEN_UP_REMOVED_ONE, STOPPED_COPY_REMOVE_KEEP_HINT]);
    expect(stoppedCopyRemoveAskWithOwed(ask, 0, 2)).toEqual(["The question.", fill(GIVEN_UP_REMOVED_MANY, "2"), STOPPED_COPY_REMOVE_KEEP_HINT]);
  });

  it("a server's rule's removal: never 'nothing was lost' while a given-up version went with the copy", () => {
    expect(policyWipeText({ server: SERVER, unsent: 0, unsure: 0, givenUp: 1 })).toBe(`${fill(POLICY_WIPE_ALL_SENT, SERVER)} ${GIVEN_UP_REMOVED_ONE}`);
  });

  it("Forget this server: asked about also where nothing else is, and the press is 'Forget anyway'", async () => {
    const ask = await forgetServerAsk(BOB, async () => 0, { where: "no_backup", held: async () => false, owed: async () => 1, givenUp: async () => 2 });
    expect(ask?.text).toBe(`${OWED_COPIES_REMOVE_ONE} ${fill(GIVEN_UP_REMOVED_MANY, "2")}`);
    const only = await forgetServerAsk(BOB, async () => 0, { where: "no_backup", held: async () => false, owed: async () => 0, givenUp: async () => 1 });
    expect(only?.text).toBe(GIVEN_UP_REMOVED_ONE);
    expect(forgetArmedLabel(only as ForgetAsk)).toBe(FORGET_ANYWAY_LABEL);
  });

  it("the person's sign-out: signing out removes them; nothing says they can be sent first", async () => {
    const both = await signOutAsk(BOB, { unsent: async () => 0, durable: async () => true, stopped: async () => false, owed: async () => 1, givenUp: async () => 2 }, "SEND-FIRST");
    expect(both?.text).toBe(`${SIGN_OUT_QUESTION} ${OWED_COPIES_SIGN_OUT_ONE} ${fill(GIVEN_UP_SIGN_OUT_MANY, "2")} SEND-FIRST`);
    const only = await signOutAsk(BOB, { unsent: async () => 0, durable: async () => true, stopped: async () => false, owed: async () => 0, givenUp: async () => 1 }, "SEND-FIRST");
    expect(only?.text).toBe(`${SIGN_OUT_QUESTION} ${GIVEN_UP_SIGN_OUT_ONE}`);
  });

  it("Forget the earlier account: the second confirmation and the line after it count them apart", () => {
    const lines = confirmLines("bea@example.org", { kept: true, unsent: 0, held: 0, owed: 1, givenUp: 1 });
    expect(lines.slice(-3)).toEqual([OWED_COPIES_REMOVE_ONE, GIVEN_UP_REMOVED_ONE, REMADE_ACCOUNT_CONFIRM_ALWAYS]);
    expect(forgottenLine("bea@example.org", 1, 2).endsWith(`${OWED_COPIES_AT_REST_REMOVED_ONE} ${fill(GIVEN_UP_REMOVED_MANY, "2")}`)).toBe(true);
  });

  it("the first screen after a made wipe of a copy: the waiting copies' line, then the given-up versions' line", () => {
    expect(removedAtStartLines(1, 2)).toEqual([OWED_COPIES_REMOVED_AT_START_ONE, fill(GIVEN_UP_REMOVED_AT_START_MANY, "2")]);
    expect(removedAtStartLines(0, 1)).toEqual([GIVEN_UP_REMOVED_AT_START_ONE]);
    expect(removedAtStartLines(1, 0), "control").toEqual([OWED_COPIES_REMOVED_AT_START_ONE]);
  });
});

/**
 * Bob's copy at rest with an owed copy still waiting (a source with no mark) and one given up (a source whose mark says
 * so), written as the store keeps them, and a held copy of another vault that keeps one given-up version.
 */
async function copyWithBoth(): Promise<{ waiting: string; givenUp: string }> {
  const g = await checkRig();
  await g.alice.store.save(null, { type: "login", name: "second", login: { username: "b", password: "pw2" } }, [], undefined, g.shared);
  await g.bob.store.sync();
  const rows = [...g.server.items.values()].filter((r) => r.vaultId === g.shared && !r.deleted && r.blob !== null);
  expect(rows.length, "rig: two items in the vault").toBe(2);
  const [waiting, givenUp] = rows as [WireItem, WireItem];
  const cache = await openVaultCache(BOB);
  await cache.keepItemAtRest(waiting.itemId, [["item.copysource.", waiting, await copyMarkId(waiting.itemId, waiting.blob ?? "")]], null);
  await cache.keepItemAtRest(givenUp.itemId, [["item.copysource.", givenUp, await copyMarkId(givenUp.itemId, givenUp.blob ?? "")]], null);
  const mark: CopyPutMark = { itemId: givenUp.itemId, vaultId: g.shared, copyId: crypto.randomUUID(), mutationId: crypto.randomUUID(), state: "given-up" };
  await cache.takeCopyPut(await copyMarkId(givenUp.itemId, givenUp.blob ?? ""), "given-up", mark);
  const otherVault = crypto.randomUUID();
  const held = {
    vault: { vaultId: otherVault, type: "shared", rev: 1, metaBlob: "", createdAt: 0 },
    grant: null,
    items: [],
    reason: "removed",
    verified: true,
    parked: [],
    expungeAt: Date.now() + 86_400_000,
    givenUp: [{ itemId: crypto.randomUUID(), source: { ...givenUp, vaultId: otherVault }, mark: { ...mark, vaultId: otherVault } }],
  } as unknown as HeldVaultRecord;
  await cache.putHeld(held);
  cache.close();
  return { waiting: waiting.itemId, givenUp: givenUp.itemId };
}

describe("the counts", () => {
  it("at rest: a given-up version is never counted as waiting, and is counted apart; the held copies' are counted apart again", async () => {
    await withPersistentStorage(async () => {
      await copyWithBoth();
      expect(await copiesOwedAtRest(BOB), "only the copy still waiting").toBe(1);
      expect(await copiesGivenUpAtRest(BOB), "the given-up version the copy keeps").toBe(1);
      expect(await givenUpKeptWithHolds(BOB), "the one kept with a held copy").toBe(1);
      expect(await copiesOwedAtEnd(BOB, null)).toEqual({ atRest: 1, inPage: 0, givenUpAtRest: 1, givenUpHeld: 1 });
    });
  });

  it("the questions that read the copy at rest count them as their end takes them", async () => {
    await withPersistentStorage(async () => {
      await copyWithBoth();
      const signOut = await signOutAsk(BOB, { unsent: async () => 0, durable: async () => true, stopped: async () => false });
      expect(signOut?.text ?? "", "the sign-out takes both, the held one too").toContain(`${OWED_COPIES_SIGN_OUT_ONE} ${fill(GIVEN_UP_SIGN_OUT_MANY, "2")}`);
      const forget = await forgetServerAsk(BOB, async () => 0, { where: "no_backup" });
      expect(forget?.text ?? "", "Forget this server takes both").toContain(`${OWED_COPIES_REMOVE_ONE} ${fill(GIVEN_UP_REMOVED_MANY, "2")}`);
      expect((await earlierCopyOf(BOB)).givenUp, "Forget the earlier account takes both").toBe(2);
    });
  });

  it("the removal question asked from the page counts those the page keeps as carried, the others as removed", async () => {
    const lines = await queueLossQuestion({
      unsentChangeCount: async () => 0,
      owedCopiesAtRemoval: async () => ({ atRest: [], remove: 0, carried: 0, givenUpAtRest: ["a", "b"], givenUpRemove: 1, givenUpCarried: 1 }),
    });
    expect(lines?.question).toBe(`${GIVEN_UP_REMOVED_ONE} ${GIVEN_UP_CARRIED_ONE}`);
    expect(lines?.owed?.givenUpCarried).toBe(1);
  });

  it("a wipe a start makes says the given-up versions it removed on the next screen, the held copies' too where it takes them", async () => {
    await withPersistentStorage(async () => {
      await copyWithBoth();
      await finishOwedWipe(BOB);
      const notes = owedRemovedAtStartToSay();
      expect(notes.map((t) => [t.n, t.g ?? 0]), "the waiting one, then in a note of its own the given-up one the copy kept and the one its held copy kept").toEqual([
        [1, 0],
        [0, 2],
      ]);
      owedRemovedAtStartSaid(notes.map((t) => t.id));
      expect(owedRemovedAtStartToSay(), "said once").toEqual([]);
    });
  });

  it("an end that says them itself leaves none to say after its wipe; a wipe that keeps the held copies never counts theirs", async () => {
    await withPersistentStorage(async () => {
      await copyWithBoth();
      endSaysOwed(BOB, 1);
      endSaysGivenUp(BOB, 1);
      await wipeVaultCache(BOB, { keepHeld: true });
      expect(owedRemovedAtStartToSay(), "said by the end itself").toEqual([]);
      expect(await givenUpKeptWithHolds(BOB), "the held copy's version stays").toBe(1);
    });
  });
});
