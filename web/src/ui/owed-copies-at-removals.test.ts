// The conflict copies this browser owes and has not seen taken, at every road that deletes this browser's copy and is not
// a sign-out: "Forget this server", "Forget the earlier account", a server's policy that forbids the copy (at a start, or
// with the vault open), the first screen's removal of a stopped copy, and the turn-off that waited for an opening. Each
// copy is a newer version held here that a served older one displaced; it is no change made in this browser, so it is
// never counted as one: every question before such a removal counts it apart, after the changes' line, and every line
// after it says the copies that went with the copy. A copy the open page keeps in its memory when the copy goes is not
// said after the removal: the page's next sync sends it. A copy whose put left in the one send before the removal and got
// no answer is said as such where it went with the copy. The two landings of a session that ended elsewhere say the
// copies that went with the page. Settings' own turn-off and removal are drawn in owed-copies-at-removals.drawn.test.ts.
import { forceCloseDatabase } from "fake-indexeddb";
import { readFileSync } from "node:fs";
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import { ApiError } from "../api/client";
import { initSodium } from "../crypto/sodium";
import { ALICE, BOB, browser, type Browser, contact, freshDb, listed, person } from "../vault/fakesyncserver.testkit";
import { openVaultCache, owedCopyRowsAtRest } from "../vault/idbcache";
import { CheckRig, CheckServer, triedOtherPuts } from "../vault/itemcountercheck.testkit";
import { senderForCopy, TURN_OFF_WAITS_PREFIX } from "../vault/policywipe";
import { webStorage } from "../vault/policywipe-held.testkit";
import { copiesOwedAtRest, copyMarkId } from "../vault/store";
import {
  ANOTHER_ACCOUNT_SIGNED_IN,
  fill,
  FORGET_ANYWAY_LABEL,
  FORGET_ARMED_LABEL,
  FORGET_HELD_ARMED_LABEL,
  FORGET_HELD_ASK,
  FORGET_STOPPED_ARMED_LABEL,
  FORGET_STOPPED_NO_BACKUP,
  OFFLINE_COPY_OFF_ANYWAY_LABEL,
  OFFLINE_COPY_OFF_ARMED_LABEL,
  OFFLINE_COPY_OFF_WAITS,
  offlineCopyOffArmedLabel,
  offlineCopyOffAsk,
  OWED_COPIES_AT_REST_REMOVED_MANY,
  OWED_COPIES_AT_REST_REMOVED_ONE,
  OWED_COPIES_CARRIED_MANY,
  OWED_COPIES_CARRIED_ONE,
  OWED_COPIES_IN_PAGE_MANY,
  OWED_COPIES_IN_PAGE_ONE,
  OWED_COPIES_REMOVE_MANY,
  OWED_COPIES_REMOVE_ONE,
  OWED_COPIES_UNSURE_MANY,
  OWED_COPIES_UNSURE_ONE,
  owedAfterRemovalLines,
  owedCopiesLine,
  POLICY_WIPE_ALL_SENT,
  policyWipeText,
  REMADE_ACCOUNT_CONFIRM,
  REMADE_ACCOUNT_CONFIRM_ALWAYS,
  REMADE_ACCOUNT_CONFIRM_COPY_ALL_SENT,
  REMADE_ACCOUNT_FORGOTTEN,
  STOPPED_COPY_REMOVE_ASK,
  STOPPED_COPY_REMOVE_KEEP_HINT,
  stoppedCopyRemoveAsk,
  stoppedCopyRemoveAskWithOwed,
  UNSENT_LOST_MANY,
  UNSENT_LOST_ONE,
  UNSENT_SEND_FIRST_FAILED,
} from "./copy";
import { confirmLines, forgottenLine } from "./ForgetEarlier";
import { webLocks } from "./offline-copy-per-account.testkit";
import { copiesOwedAtEnd, START_STOP_READ_MS } from "./opensession";
import { applyOrgOfflineCachePolicy, earlierCopyOf, finishWaitingTurnOff, type OwnCopyTab, removeStoppedCopy } from "./session";
import { landedElsewhereNotice, lostChangesLine } from "./sessionend";
import { forgetArmedLabel, forgetHeldSession, forgetServerAsk } from "./Welcome";

beforeAll(async () => {
  await initSodium();
});
beforeEach(() => {
  freshDb();
  vi.stubGlobal("localStorage", webStorage());
  vi.stubGlobal("sessionStorage", webStorage());
  // One browser's Web Locks, and a storage that is persistent, so a change may wait in the offline copy.
  vi.stubGlobal("navigator", { locks: webLocks(), storage: { persist: async () => true, persisted: async () => true } });
  vi.spyOn(console, "warn").mockImplementation(() => undefined);
});
afterEach(() => {
  vi.restoreAllMocks();
  vi.unstubAllGlobals();
});

const EMAIL = "bob@example.org";
const SERVER = "srv";
const CLIENT = { getTokens: (): unknown => ({}), boundUserId: BOB as string | null };
const everyVault = (): boolean => true;
/** A put of a conflict copy: a new row, sent with no base. */
const copyPut = (m: { op: string; baseItemRev?: number }): boolean => m.op === "put" && m.baseItemRev === 0;

/**
 * Alice owns "Family" (with one login of her own) and Bob is a writer of it who accepted, on a check server that grades
 * puts as the server does and keeps old versions. Bob keeps an offline copy unless [withCopy] is false.
 */
async function rig(withCopy: boolean): Promise<CheckRig> {
  const server = new CheckServer();
  server.keepsTrash = true;
  server.grades = true;
  const a = person(ALICE);
  const b = person(BOB);
  const cache = withCopy ? await openVaultCache(BOB) : undefined;
  const alice = await browser(server, a, [contact(b, "Bob")]);
  const bob = await browser(server, b, [contact(a, "Alice")], { cache });
  const shared = await alice.store.createSharedVault("Family");
  await alice.store.addVaultMember(shared, BOB, "writer");
  await alice.store.save(null, { type: "login", name: "bank", login: { username: "a", password: "pw1" } }, [], undefined, shared);
  await bob.store.sync();
  expect((await bob.shared.answer(bob.shared.pendingAsks()[0]!, true)).kind, "rig: Bob accepts the vault").toBe("adopted");
  await bob.store.sync();
  expect(listed(bob.store, shared), "rig: Bob lists the vault").toBe(true);
  return new CheckRig(server, alice, bob, shared, withCopy, cache);
}

/**
 * Bob's open page holds the newer version of an item; the server serves an older one with the conflict flag, so the page
 * owes the copy of its newer version. The copy's put gets no answer, nothing of it is stored, and it is not taken.
 */
async function owedCopy(g: CheckRig): Promise<string> {
  const x = await g.itemSeenAt([2, 3, 5]);
  g.replay(x, 3, true);
  g.server.noAnswerFor = copyPut;
  await g.bob.store.sync().catch(() => undefined);
  g.server.noAnswerFor = null;
  expect(g.bob.store.copySourceOf(x), "rig: Bob's page holds the copy's source").not.toBeNull();
  expect(g.copiesOf(x).length, "rig: the server took nothing of the copy").toBe(0);
  return x;
}

/**
 * Another page of this browser, over the same offline copy, comes to owe the copy of a newer version of another item
 * (its put gets no answer there), and closes. Bob's open page never saw that item: only the copy at rest keeps that copy.
 */
async function anotherPageOwes(g: CheckRig): Promise<string> {
  const cache = await openVaultCache(BOB);
  const other: Browser = await browser(g.server, g.bob.person, g.bob.contacts, { cache, again: g.bob.profile, sync: false });
  g.server.noAnswerFor = copyPut; // the other page tries the open page's copy too: no answer for it either
  await other.store.sync().catch(() => undefined);
  const y = await g.itemSeenAt([2, 3, 5], { by: [other], name: OTHER_NAME });
  g.replay(y, 3, true);
  await other.store.sync().catch(() => undefined);
  g.server.noAnswerFor = null;
  expect(other.store.copySourceOf(y), "rig: the other page owes its copy").not.toBeNull();
  other.store.close();
  cache.close();
  expect(g.bob.store.copySourceOf(y), "rig: the open page holds nothing of it").toBeNull();
  return y;
}

/** The name of the item whose copy another page owes (the open page's is the kit's own, "Router"). */
const OTHER_NAME = "Printer";

/**
 * The ids the copies owed for [itemIds] are counted under at rest: for each version Bob's copy keeps as a copy's source,
 * the id of its mark, made from the item and that version. Read from the copy as it is.
 */
async function owedIdsAtRest(itemIds: readonly string[]): Promise<string[]> {
  const ids: string[] = [];
  for (const row of (await owedCopyRowsAtRest(BOB))?.sources.values() ?? []) {
    const r = row as { itemId?: unknown; blob?: unknown };
    if (typeof r.itemId === "string" && typeof r.blob === "string" && itemIds.includes(r.itemId)) ids.push(await copyMarkId(r.itemId, r.blob));
  }
  return ids;
}

/**
 * The names of the rows of the shared vault the server holds that were not there in [before]: the copies made since.
 * (A page that syncs over a row served with the conflict flag makes that row's copy from the item's history as well,
 * whichever page owed it: this counts what the server holds, not why.)
 */
const newNames = (g: CheckRig, before: ReadonlySet<string>): string[] => g.liveRows().filter((r) => !before.has(r.itemId)).map((r) => g.openRow(r).name);

/** The puts of the copy owed for [x] (the open page's, named as the kit's own item) tried from index [from] on. */
const ownCopyPuts = (g: CheckRig, x: string, from: number) => triedOtherPuts(g.server, x, from).filter(copyPut).filter((m) => g.openPut(m).name.startsWith("Router"));

/** Bob's page closes: the store lets go of its offline copy, which stays. */
function lock(g: CheckRig): void {
  g.bob.store.close();
  g.cache?.close();
}

/** The browser closes Bob's page's connection to his offline copy, which stays on disk: the page lets go of it. */
async function browserClosesTheCopy(g: CheckRig): Promise<void> {
  const db = (g.cache as unknown as { db: IDBDatabase }).db;
  forceCloseDatabase(db as unknown as Parameters<typeof forceCloseDatabase>[0]);
  for (let i = 0; i < 100 && g.bob.store.cacheDurable; i++) await new Promise<void>((r) => setTimeout(r, 0));
  expect(g.bob.store.cacheDurable, "rig: the page let go of the copy the browser closed").toBe(false);
}

/** What Bob's open page holds to turn his own copy off from it, as App gives it to Settings. */
function ownTab(g: CheckRig): OwnCopyTab {
  const store = g.bob.store;
  return { client: CLIENT, wire: g.server.wireFor(BOB), mayWrite: everyVault, account: g.bob.account, owed: () => store.owedCopiesAtRemoval(), server: SERVER };
}

/** The sender of a policy's one attempt for Bob's copy: with his open account, or none (a start with no vault open). */
const policySend = (g: CheckRig, open: boolean) => ({ send: senderForCopy(CLIENT, g.server.wireFor(BOB), BOB, everyVault, open ? g.bob.account : undefined), server: SERVER, mayWrite: everyVault });

const sorted = (ids: readonly string[]): string[] => [...ids].sort();
const src = (f: string): string => readFileSync(new URL(f, import.meta.url), "utf8");
/** [text] holds each of [parts], in this order. */
function inOrder(text: string, parts: readonly string[], what: string): void {
  let at = -1;
  for (const p of parts) {
    const i = text.indexOf(p, at + 1);
    expect(i, `${what}: ${p}`).toBeGreaterThan(at);
    at = i;
  }
}
/** The part of [text] from [from] to [to] (the end where [to] is absent). */
function between(text: string, from: string, to: string): string {
  const a = text.indexOf(from);
  expect(a, from).toBeGreaterThan(-1);
  const b = text.indexOf(to, a + from.length);
  return text.slice(a, b < 0 ? undefined : b);
}

describe("an owed copy is no change: the counts that say changes leave it out, and it is counted apart", () => {
  it("in a page that keeps no copy: not queued and not one of its changes not sent; counted only as a copy in the page", async () => {
    const g = await rig(false);
    await owedCopy(g);
    expect(await g.bob.store.queuedMutationCount(), "queued changes").toBe(0);
    expect(await g.bob.store.unsentChangeCount(), "changes not sent").toBe(0);
    expect(await g.bob.store.copiesOwedOnlyInPage(), "the copy, counted apart").toBe(1);
  });

  it("in a page that let go of its copy while the copy stays on disk: not one of its changes not sent, and not counted in the page, since it stays with the copy", async () => {
    const g = await rig(true);
    await owedCopy(g);
    await browserClosesTheCopy(g);
    expect(await g.bob.store.unsentChangeCount(), "changes not sent").toBe(0);
    expect(await g.bob.store.copiesOwedOnlyInPage(), "the copy, not counted in the page").toBe(0);
  });
});

describe("Forget this server", () => {
  it("the question counts the copies the copy keeps apart, after the changes' line, and asks with them alone; the press is then Forget anyway", async () => {
    const g = await rig(true);
    await owedCopy(g);
    lock(g);
    const notStopped = async (): Promise<boolean> => false;
    const nothingHeld = async (): Promise<boolean> => false;
    const alone = await forgetServerAsk(BOB, async () => 0, { where: "no_backup", stopped: notStopped, held: nothingHeld });
    expect(alone, "no change: the copy alone").toEqual({ text: OWED_COPIES_REMOVE_ONE, unsent: 0, owed: 1 });
    expect(forgetArmedLabel(alone)).toBe(FORGET_ANYWAY_LABEL);
    const withChanges = await forgetServerAsk(BOB, async () => 2, { where: "no_backup", stopped: notStopped, held: nothingHeld });
    expect(withChanges, "after the changes' line").toEqual({ text: `${fill(UNSENT_LOST_MANY, "2")} ${OWED_COPIES_REMOVE_ONE}`, unsent: 2, owed: 1 });
    expect(forgetArmedLabel(withChanges), "changes are counted: the label names them").toBe(FORGET_ARMED_LABEL);
    const held = await forgetServerAsk(BOB, async () => 0, { where: "no_backup", stopped: notStopped, held: async () => true });
    expect(held, "after the held copies' line").toEqual({ text: `${FORGET_HELD_ASK} ${OWED_COPIES_REMOVE_ONE}`, unsent: 0, held: true, owed: 1 });
    expect(forgetArmedLabel(held)).toBe(FORGET_HELD_ARMED_LABEL);
    const stopped = await forgetServerAsk(BOB, async () => 0, { where: "no_backup", stopped: async () => true, held: nothingHeld });
    expect(stopped, "over a stopped copy, read from the rows at rest").toEqual({ text: `${FORGET_STOPPED_NO_BACKUP} ${OWED_COPIES_REMOVE_ONE}`, unsent: 0, stopped: true, owed: 1 });
    expect(forgetArmedLabel(stopped)).toBe(FORGET_STOPPED_ARMED_LABEL);
    const many = await forgetServerAsk(BOB, async () => 0, { where: "no_backup", stopped: notStopped, held: nothingHeld, owed: async () => 3 });
    expect(many?.text).toBe(fill(OWED_COPIES_REMOVE_MANY, "3"));
    // Controls: none owed asks nothing more than before; a count that cannot be read is not said.
    expect(await forgetServerAsk(BOB, async () => 0, { where: "no_backup", stopped: notStopped, held: nothingHeld, owed: async () => 0 })).toBeNull();
    expect(await forgetServerAsk(BOB, async () => 1, { where: "no_backup", stopped: notStopped, held: nothingHeld, owed: () => Promise.reject(new Error("no")) })).toEqual({ text: UNSENT_LOST_ONE, unsent: 1 });
  });

  it("the forgetting removes them with the copy, and the first screen then says so (the person's own sign-out, with that line)", async () => {
    const g = await rig(true);
    await owedCopy(g);
    lock(g);
    expect(await copiesOwedAtRest(BOB)).toBe(1);
    const client = { getTokens: () => null, setTokens: () => {} };
    expect(await forgetHeldSession({ client } as never, { session: { userId: BOB, baseUrl: "", personalVaultId: "", email: EMAIL, tokens: null } })).toBe("forgotten");
    expect(await copiesOwedAtRest(BOB), "gone with the copy").toBe(0);
    // The line after, as the card hands it on, and as the sign-out that follows lands with it.
    expect(owedCopiesLine(1, "removed")).toBe(OWED_COPIES_AT_REST_REMOVED_ONE);
    expect(lostChangesLine("user", owedCopiesLine(2, "removed"), 0)).toBe(fill(OWED_COPIES_AT_REST_REMOVED_MANY, "2"));
  });

  it("the wiring: each card counts them before the forgetting, and hands the line on; App's sign-out lands with it", () => {
    const welcome = src("./Welcome.tsx");
    inOrder(between(welcome, "function HeldWithoutPin(", "export function PinStop("), ["const owed = await copiesOwedAtRest(held.session.userId);", "const r = await forgetHeldSession(ctx, held);", "leaveAfterForget(held, owed, givenUp);"], "HeldWithoutPin");
    inOrder(between(welcome, "export function PinStop(", 'if (first.kind === "blocked")'), ["owed = await copiesOwedAtRest(held.session.userId);", "const r = await forgetHeldSession(ctx, held);", "ctx.pins.forget(ctx.origin);", "leaveAfterForget(held, owed, givenUp);"], "PinStop");
    inOrder(between(welcome, "function leaveAfterForget(", "\n}\n"), ['const line = owedCopiesLine(owed, "removed");', "held.onForgetWithLine(line);", "else held.onForget();"], "leaveAfterForget");
    expect(welcome).toContain("onForget: p.onForget, onForgetWithLine: p.onForgetWithLine }");
    expect(welcome).toContain("useUnsentArm(() => forgetServerAsk(userId, undefined, { where, operator }), forget,");
    const app = src("./App.tsx");
    inOrder(between(app, "onForgetWithLine={(line: string) => {", "}}"), ['endKitCaptures("sign_out");', 'void signOut(line, "user");'], "App");
  });
});

describe("Forget the earlier account", () => {
  it("the confirmation counts them apart after the copy's line; the line after says they went with it", async () => {
    const g = await rig(true);
    await owedCopy(g);
    lock(g);
    expect(await earlierCopyOf(BOB)).toMatchObject({ kept: true, unsent: 0, owed: 1 });
    expect(confirmLines(EMAIL, { kept: true, unsent: 0, held: 0, owed: 1 })).toEqual([fill(REMADE_ACCOUNT_CONFIRM, EMAIL), REMADE_ACCOUNT_CONFIRM_COPY_ALL_SENT, OWED_COPIES_REMOVE_ONE, REMADE_ACCOUNT_CONFIRM_ALWAYS]);
    expect(confirmLines(EMAIL, { kept: true, unsent: 0, held: 0 }), "control: none owed").toEqual([fill(REMADE_ACCOUNT_CONFIRM, EMAIL), REMADE_ACCOUNT_CONFIRM_COPY_ALL_SENT, REMADE_ACCOUNT_CONFIRM_ALWAYS]);
    expect(forgottenLine(EMAIL, 2)).toBe(`${fill(REMADE_ACCOUNT_FORGOTTEN, EMAIL)} ${fill(OWED_COPIES_AT_REST_REMOVED_MANY, "2")}`);
    expect(forgottenLine(EMAIL, undefined), "control: none owed").toBe(fill(REMADE_ACCOUNT_FORGOTTEN, EMAIL));
  });

  it("the wiring: the forgetting asks again where the count moved, and says the count it removed", () => {
    const session = src("./session.ts");
    const forget = between(session, "export async function forgetEarlierAccount(", "\n}\n");
    expect(forget).toContain("(now.owed ?? 0) !== (shown.owed ?? 0)) return { kind: \"not_confirmed\", copy: now };");
    expect(forget).toContain("const left = await copiesOwedAtRest(userId);");
    expect(src("./ForgetEarlier.tsx")).toContain("onDone(forgottenLine(offer.email, r.owed, r.givenUp));");
  });
});

describe("a server's policy that forbids the copy", () => {
  it("at a start with no vault open: nothing of them can be sent, and the notice says they went with the copy, never that nothing was lost", async () => {
    const g = await rig(true);
    const x = await owedCopy(g);
    lock(g);
    const at = g.server.tried.length;
    const n = await applyOrgOfflineCachePolicy(false, BOB, policySend(g, false), { deleteWaitMs: 50 });
    expect(n).toMatchObject({ unsent: 0, unsure: 0, owed: 1 });
    expect(policyWipeText(n!)).toBe(`${fill(POLICY_WIPE_ALL_SENT, SERVER)} ${OWED_COPIES_AT_REST_REMOVED_ONE}`);
    expect(triedOtherPuts(g.server, x, at).filter(copyPut), "nothing of the copy was sent").toEqual([]);
    expect(await copiesOwedAtRest(BOB)).toBe(0);
  });

  it("with the vault open: the page sends its own once first; the one it keeps in its memory is not said, another page's is, and the kept one is sent at the next sync", async () => {
    const g = await rig(true);
    const x = await owedCopy(g);
    await anotherPageOwes(g);
    expect(await copiesOwedAtRest(BOB), "rig: both at rest").toBe(2);
    const before = new Set(g.server.items.keys());
    const at = g.server.tried.length;
    g.server.noAnswerFor = copyPut; // the one send's put gets no answer
    await g.bob.store.sendOwedCopiesOnce();
    g.server.noAnswerFor = null;
    expect(triedOtherPuts(g.server, x, at).filter(copyPut).length, "the page's own was sent once").toBe(1);
    const page = g.bob.store;
    const n = await applyOrgOfflineCachePolicy(false, BOB, policySend(g, true), { deleteWaitMs: 50, owedGoneWith: (ids) => page.owedCopiesGoneWith(ids) });
    expect(n, "only the other page's, which went with the copy").toMatchObject({ owed: 1 });
    expect(n?.owedUnsure, "the page kept its own: not said, though its put got no answer").toBeUndefined();
    expect(policyWipeText(n!)).toBe(`${fill(POLICY_WIPE_ALL_SENT, SERVER)} ${OWED_COPIES_AT_REST_REMOVED_ONE}`);
    expect(page.cacheDurable, "rig: the page runs without the copy").toBe(false);
    expect(page.copySourceOf(x), "the page keeps its own in its memory").not.toBeNull();
    await page.sync();
    expect(newNames(g, before).filter((n) => n.startsWith("Router")), "the kept one is sent at the next sync").toHaveLength(1);
    expect(new Set(ownCopyPuts(g, x, at).map((m) => m.mutationId)).size, "under the one change id of its put before the removal").toBe(1);
    expect(page.copySourceOf(x), "and is owed no more").toBeNull();
  });

  it("with the vault open, where the page's own could not be moved into its memory: it went with the copy, said as unsure where its put left with no answer, as removed where its put was answered", async () => {
    for (const answer of ["none", "refused"] as const) {
      freshDb();
      const g = await rig(true);
      const x = await owedCopy(g);
      g.server.noAnswerFor = answer === "none" ? copyPut : null;
      if (answer === "refused") g.server.beforePush = async () => {
        throw new ApiError(503, "unavailable", "down");
      };
      await g.bob.store.sendOwedCopiesOnce();
      g.server.noAnswerFor = null;
      g.server.beforePush = null;
      vi.spyOn(g.cache!, "moveCopyRecords").mockRejectedValue(new Error("the move does not commit"));
      const page = g.bob.store;
      const n = await applyOrgOfflineCachePolicy(false, BOB, policySend(g, true), { deleteWaitMs: 50, owedGoneWith: (ids) => page.owedCopiesGoneWith(ids) });
      expect(policyWipeText(n!), answer).toBe(`${fill(POLICY_WIPE_ALL_SENT, SERVER)} ${answer === "none" ? fill(OWED_COPIES_UNSURE_ONE, SERVER) : OWED_COPIES_AT_REST_REMOVED_ONE}`);
      expect(page.copySourceOf(x), `${answer}: the page lets go of it`).toBeNull();
      vi.restoreAllMocks();
    }
  });

  it("the words: removed, then unsure, each counted, after the changes' notice", () => {
    expect(policyWipeText({ server: SERVER, unsent: 1, unsure: 0, owed: 2, owedUnsure: 3 })).toContain(`${fill(OWED_COPIES_AT_REST_REMOVED_MANY, "2")} ${fill(OWED_COPIES_UNSURE_MANY, SERVER, "3")}`);
  });

  it("the wiring: App sends the page's own once before the removal and hands the page's count after it to the run", () => {
    const app = src("./App.tsx");
    inOrder(between(app, "const loadPolicy = useCallback(", "}, []);"), ["const openStore = p0.kind === \"vault\" ? p0.store : null;", "if (sent !== null && openStore !== null) await openStore.sendOwedCopiesOnce();", "owedGoneWith: (ids) => openStore.owedCopiesGoneWith(ids)"], "loadPolicy");
  });
});

describe("the first screen's removal of a stopped copy", () => {
  it("asks with them counted from the rows at rest (the copy is not opened), sends nothing, and says after that they went with it", async () => {
    const g = await rig(true);
    await owedCopy(g);
    lock(g);
    const owed = await copiesOwedAtRest(BOB);
    expect(stoppedCopyRemoveAskWithOwed(stoppedCopyRemoveAsk(EMAIL, 0, false), owed)).toEqual([fill(STOPPED_COPY_REMOVE_ASK, EMAIL), OWED_COPIES_REMOVE_ONE, STOPPED_COPY_REMOVE_KEEP_HINT]);
    expect(stoppedCopyRemoveAskWithOwed(stoppedCopyRemoveAsk(EMAIL, 1, false), 0), "control: none owed").toEqual(stoppedCopyRemoveAsk(EMAIL, 1, false));
    const at = g.server.tried.length;
    expect(await removeStoppedCopy(BOB)).toBe("removed");
    expect(g.server.tried.length - at, "nothing is sent").toBe(0);
    expect(await copiesOwedAtRest(BOB)).toBe(0);
  });

  it("the wiring: counted on opening the question and again before the removal, and said after it at both forms", () => {
    const welcome = src("./Welcome.tsx");
    const wayOut = between(welcome, "function StoppedCopyWayOut(", ": a kept session at an origin with no pin record is a blocked server");
    inOrder(wayOut, ["setOwed(await copiesOwedAtRest(stopped.userId));", "const left = await copiesOwedAtRest(stopped.userId);", "const r = await removeStoppedCopy(stopped.userId);", 'if (r === "removed") onRemoved(left, leftGivenUp);'], "StoppedCopyWayOut");
    expect(wayOut).toContain("stoppedCopyRemoveAskWithOwed(stoppedCopyRemoveAsk(stopped.email, ask.unsent, ask.held, operator), owed, givenUp)");
    expect(wayOut, "nothing is sent").not.toMatch(/sendOwedCopiesOnce|sendBeforeDelete/);
    expect(welcome).toContain("setRemovedLine(withOwedRemoved(withoutLastSentence(STOPPED_COPY_REMOVED), owed, givenUp));");
    expect(welcome).toContain("setRemovedLine(withOwedRemoved(storedCardNamesOperator(ctx.pins, ctx.origin, stoppedFor.userId) ? withoutLastSentence(STOPPED_COPY_REMOVED) : STOPPED_COPY_REMOVED, owed, givenUp));");
  });
});

describe("the turn-off of this account's own copy", () => {
  it("the question's lines: the changes' lines, then those that go, then those the page keeps; with no change, the owed ones alone and Turn off anyway", () => {
    expect(offlineCopyOffAsk(2, false, false, { remove: 1, carried: 2 })).toEqual([UNSENT_SEND_FIRST_FAILED, fill(UNSENT_LOST_MANY, "2"), OWED_COPIES_REMOVE_ONE, fill(OWED_COPIES_CARRIED_MANY, "2")]);
    expect(offlineCopyOffAsk(0, true, false, { remove: 1, carried: 0 }), "no change: nothing about changes, so no wait either").toEqual([OWED_COPIES_REMOVE_ONE]);
    expect(offlineCopyOffAsk(0, false, false, { remove: 0, carried: 1 })).toEqual([OWED_COPIES_CARRIED_ONE]);
    expect(offlineCopyOffAsk(1, true, false, null), "control: none owed").toEqual([OFFLINE_COPY_OFF_WAITS, UNSENT_LOST_ONE]);
    expect(offlineCopyOffArmedLabel(0, { remove: 1, carried: 0 })).toBe(OFFLINE_COPY_OFF_ANYWAY_LABEL);
    expect(offlineCopyOffArmedLabel(1, { remove: 1, carried: 0 })).toBe(OFFLINE_COPY_OFF_ARMED_LABEL);
    expect(owedAfterRemovalLines({ gone: 2, unsure: 1 }, SERVER)).toEqual([fill(OWED_COPIES_AT_REST_REMOVED_MANY, "2"), fill(OWED_COPIES_UNSURE_ONE, SERVER)]);
  });

  it("the later removal at the opening, after a turn-off that waited: the copies do not hold it back; only another page's is said after it", async () => {
    const g = await rig(true);
    const x = await owedCopy(g);
    const y = await anotherPageOwes(g);
    const owedIds = await owedIdsAtRest([x, y]);
    expect(owedIds.length, "rig: one version of each item owes its copy at rest").toBe(2);
    localStorage.setItem(TURN_OFF_WAITS_PREFIX + BOB, String(Date.now()));
    const r = await finishWaitingTurnOff(BOB, ownTab(g));
    expect(r?.gone, "removed").toBe(true);
    expect(r?.owed, "counted apart").toMatchObject({ remove: 1, carried: 1 });
    expect(sorted(r!.owed!.atRest)).toEqual(sorted(owedIds));
    g.bob.store.demoteCache();
    expect(owedAfterRemovalLines(await g.bob.store.owedCopiesGoneWith(r!.owed!.atRest), SERVER)).toEqual([OWED_COPIES_AT_REST_REMOVED_ONE]);
  });

  it("the wiring: App's tab counts them and names the server; the bar at the opening asks with them and says after", () => {
    const app = src("./App.tsx");
    expect(app).toContain("owed: () => store.owedCopiesAtRemoval(), server: serverNameOf(ctx.pins, ctx.origin)");
    inOrder(between(app, "const finishTurnOffAtOpening = async (", "/** The bar's armed button"), ["const r = await finishWaitingTurnOff(userId, tab);", "...(await owedGoneAfterTurnOff(store, r, tab))", "owed: r.owed ?? null"], "finishTurnOffAtOpening");
    inOrder(between(app, "const copyOffArmed = async (", "const onUnlocked = "), ["turnOwnOfflineCopyOff(userId, tab, { notSent, owed })", "await owedGoneAfterTurnOff(store, r, tab)"], "copyOffArmed");
    expect(app).toContain("offlineCopyOffAsk(copyOffOpen.copyOff.notSent, false, true, copyOffOpen.copyOff.owed)");
    expect(app).toContain("{offlineCopyOffArmedLabel(copyOffOpen.copyOff.notSent, copyOffOpen.copyOff.owed)}");
    expect(src("./session.ts")).toContain("return turnOwnOfflineCopyOff(userId, tab, undefined, { owedAsks: false });");
  });
});

describe("the two landings of a session that ended elsewhere while the vault was open", () => {
  it("the copies only in the page go with it, said after the landing's notice; the copy at rest is not this landing's", async () => {
    const g = await rig(false);
    await owedCopy(g);
    const owed = await copiesOwedAtEnd(BOB, g.bob.store, { readCopy: false, pageWaitMs: START_STOP_READ_MS });
    expect(owed).toEqual({ atRest: 0, inPage: 1 });
    expect(landedElsewhereNotice("Signed out in another tab.", owed)).toBe(`Signed out in another tab. ${OWED_COPIES_IN_PAGE_ONE}`);
    expect(landedElsewhereNotice(ANOTHER_ACCOUNT_SIGNED_IN, { atRest: 3, inPage: 2 })).toBe(`${ANOTHER_ACCOUNT_SIGNED_IN} ${fill(OWED_COPIES_IN_PAGE_MANY, "2")}`);
    expect(landedElsewhereNotice(ANOTHER_ACCOUNT_SIGNED_IN), "control: none").toBe(ANOTHER_ACCOUNT_SIGNED_IN);
  });

  it("the wiring: each landing is made at once, then counts the page's copies and says them while it is on show", () => {
    const app = src("./App.tsx");
    inOrder(between(app, "const sayOwedAfterLanding = useCallback(", "}, []);"), ["copiesOwedAtEnd(userId, store, { readCopy: false, pageWaitMs: START_STOP_READ_MS })", "landedElsewhereNotice(notice, owed)"], "sayOwedAfterLanding");
    inOrder(app, ['{ kind: "welcome", notice: "Signed out in another tab." }', 'sayOwedAfterLanding("Signed out in another tab.", shown.account.userId, shown.store);'], "signed out in another tab");
    inOrder(between(app, "const endByServer = useCallback(", "const endByClient = useCallback("), ["{ kind: \"welcome\", notice: ANOTHER_ACCOUNT_SIGNED_IN }", "sayOwedAfterLanding(ANOTHER_ACCOUNT_SIGNED_IN, held,"], "endByServer");
    inOrder(app,["endedInAnotherTabRef.current = () => {", "{ kind: \"welcome\", notice: ANOTHER_ACCOUNT_SIGNED_IN }", "sayOwedAfterLanding(ANOTHER_ACCOUNT_SIGNED_IN, shown.account.userId, shown.store);"], "another tab");
    expect(app).toContain("notice={phase.kind === \"welcome\" && landedOwed !== null && phase.notice === landedOwed.notice ? landedOwed.line : phaseNotice}");
  });
});
