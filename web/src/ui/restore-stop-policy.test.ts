import "fake-indexeddb/auto";
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import { initSodium } from "../crypto/sodium";
import { ALICE, type Browser, browser, FakeSyncServer, freshDb, person } from "../vault/fakesyncserver.testkit";
import { openVaultCache, readWaiting, vaultDbName } from "../vault/idbcache";
import type { Mutation } from "../api/types";
import { COPY_BEING_REMOVED_PREFIX, CopyStoppedError, copyIsBeingRemoved, keepPolicyWipeNotice, POLICY_WIPE_NOTICE_KEY, retryHeldPolicyWipes, senderForCopy, sendWaitingOnce, takePolicyWipeNotice } from "../vault/policywipe";
import { clearRestoreStop, markRestoreStop, RESTORE_STOP_PREFIX, restoreStopped } from "../vault/restorestop";
import { applyOrgOfflineCachePolicy, finishOwedWipes, policyWipeQuestion, saveSession, WIPE_OWED_PREFIX } from "./session";
import { login, markAt, webStorage } from "./restorestop.testkit";

/**
 * A browser that refused the stop's localStorage mark (a full storage), so that only the copy holds its stop after a jump
 * of the server's counter (vault/restorestop.ts): at the next start App reads the server's policy before anything reads
 * the copy (App.tsx loadPolicy). A policy that forbids copies on devices must not send what waits in that copy, nor
 * delete it (the stop comes first, and the operator's rule waits for the sign-out). Over the
 * store's real copy and the policy's real one attempt, as App.loadPolicy hands them over at a start (no account open).
 */

type Wire = { pushMutations: (...a: never[]) => Promise<unknown> };
const wireOf = (b: Browser): Wire => (b.store as unknown as { wire: Wire }).wire;

/** Alice's copy holding one change that waits (saved while the server could not be reached), closed as at a start. */
async function waitingCopy(server: FakeSyncServer): Promise<Browser> {
  const cache = await openVaultCache(ALICE);
  const alice = await browser(server, person(ALICE), [], { cache });
  await alice.store.save(null, login("one"));
  await alice.store.sync();
  const wire = wireOf(alice);
  const push = wire.pushMutations;
  wire.pushMutations = () => Promise.reject(new TypeError("offline"));
  try {
    await alice.store.save(null, login("two"));
  } finally {
    wire.pushMutations = push;
  }
  expect(await alice.store.queuedMutationCount()).toBe(1);
  saveSession({ baseUrl: "", userId: ALICE, personalVaultId: alice.account.personalVaultId, email: "alice@example.org", tokens: { accessToken: "a", refreshToken: "r" } });
  return alice;
}

/** App.loadPolicy's run at a start for a policy that forbids copies: the one attempt, then the wipe. */
async function policyForbidsCopies(alice: Browser) {
  const mayWrite = policyWipeQuestion(null, ALICE);
  const send = senderForCopy({ getTokens: () => ({}), boundUserId: ALICE }, wireOf(alice) as never, ALICE, mayWrite);
  return applyOrgOfflineCachePolicy(false, ALICE, { send, server: "srv", mayWrite }, { deleteWaitMs: UNTIL_ANSWERED });
}

/**
 * How long a wipe here waits for the browser's answer to its deletion: longer than any test runs (the longest delay a
 * timer takes), so the answer itself (deleted, or refused) ends the wait and a slow run never reads as a deletion held
 * up by an open connection. No deletion in this file is held up: each copy's connections give way or are closed.
 */
const UNTIL_ANSWERED = 2 ** 31 - 1;

beforeAll(async () => {
  await initSodium();
});
beforeEach(() => {
  freshDb();
  vi.stubGlobal("localStorage", webStorage((k) => k.startsWith(RESTORE_STOP_PREFIX)));
  vi.stubGlobal("sessionStorage", webStorage());
  vi.stubGlobal("navigator", { storage: { persisted: async () => true } });
});
afterEach(() => {
  vi.unstubAllGlobals();
});

describe("a policy that forbids copies, read at a start where only the copy holds its stop", () => {
  it("sends nothing of the copy and deletes nothing: the change still waits and the copy keeps its stop (a copy not stopped sends its change once and is wiped)", async () => {
    const control = new FakeSyncServer();
    const open = await waitingCopy(control);
    const before = control.writes.length;
    const notice = await policyForbidsCopies(open);
    expect({ writes: control.writes.slice(before), notice }).toEqual({ writes: [`push:${open.account.personalVaultId}`], notice: { server: "srv", unsent: 0, unsure: 0, held: 0, parked: 0 } });
    // The store's own connection closes (a deletion asked meanwhile then completes): the copy is gone.
    open.store.close();
    await vi.waitFor(async () => expect((await readWaiting(ALICE)).kind).toBe("none"), { timeout: 10_000, interval: 50 });

    freshDb();
    const server = new FakeSyncServer();
    const alice = await waitingCopy(server);
    const cache = await openVaultCache(ALICE);
    expect(await cache.setRestoreStop(markAt(await cache.cursor()))).toBe(true);
    cache.close();
    expect(restoreStopped(ALICE), "the browser refused the localStorage mark").toBe(false);
    const sentBefore = server.writes.length;
    await policyForbidsCopies(alice);
    expect(server.writes.slice(sentBefore)).toEqual([]);
    alice.store.close();
    await new Promise((r) => setTimeout(r, 200));
    const kept = await openVaultCache(ALICE);
    try {
      expect(await kept.restoreStop()).not.toBeNull();
    } finally {
      kept.close();
    }
    const waiting = await readWaiting(ALICE);
    expect(waiting.kind).toBe("read");
  }, 120_000);

  it("leaves nothing behind for a later start: no notice is kept or said, no mark of a removal under way stays, and the next start's retry deletes nothing (a copy not stopped whose deletion the browser refuses leaves both)", async () => {
    const control = new FakeSyncServer();
    const open = await waitingCopy(control);
    open.store.close();
    const real = indexedDB;
    vi.stubGlobal("indexedDB", refusingDeletes(real));
    expect(await policyForbidsCopies(open)).toBeNull();
    vi.stubGlobal("indexedDB", real);
    expect({ kept: localStorage.getItem(POLICY_WIPE_NOTICE_KEY) !== null, marked: copyIsBeingRemoved(ALICE) }).toEqual({ kept: true, marked: true });

    freshDb();
    vi.stubGlobal("localStorage", webStorage((k) => k.startsWith(RESTORE_STOP_PREFIX)));
    const server = new FakeSyncServer();
    const alice = await waitingCopy(server);
    alice.store.close();
    await stopTheCopy();
    const sentBefore = server.writes.length;
    expect(await policyForbidsCopies(alice), "no notice").toBeNull();
    expect({ kept: localStorage.getItem(POLICY_WIPE_NOTICE_KEY), said: takePolicyWipeNotice(), marked: copyIsBeingRemoved(ALICE) }).toEqual({ kept: null, said: null, marked: false });
    await retryHeldPolicyWipes({ deleteWaitMs: UNTIL_ANSWERED });
    expect(server.writes.slice(sentBefore)).toEqual([]);
    expect(await copyAsLeft()).toEqual({ stop: true, waiting: 1 });
  }, 120_000);

  it("with the localStorage mark, a copy that cannot be read is a stopped one: the policy deletes nothing (without the mark the same copy is deleted)", async () => {
    vi.stubGlobal("localStorage", webStorage());
    await unopenableCopy(ALICE);
    expect((await readWaiting(ALICE)).kind).toBe("unreadable");
    await applyOrgOfflineCachePolicy(false, ALICE, { send: null, server: "srv", mayWrite: () => true }, { deleteWaitMs: UNTIL_ANSWERED });
    expect((await readWaiting(ALICE)).kind, "deleted without the mark").toBe("none");
    expect(takePolicyWipeNotice(), "and said").not.toBeNull();

    await unopenableCopy(ALICE);
    expect(markRestoreStop(ALICE, markAt(5))).toBe(true);
    try {
      expect(await applyOrgOfflineCachePolicy(false, ALICE, { send: null, server: "srv", mayWrite: () => true }, { deleteWaitMs: UNTIL_ANSWERED })).toBeNull();
      await retryHeldPolicyWipes({ deleteWaitMs: UNTIL_ANSWERED });
      expect((await readWaiting(ALICE)).kind).toBe("unreadable");
      expect({ said: takePolicyWipeNotice(), marked: copyIsBeingRemoved(ALICE) }).toEqual({ said: null, marked: false });
    } finally {
      clearRestoreStop(ALICE);
    }
  }, 120_000);
});

/** [real], with every deletion refused by the browser (it answers with an error). */
function refusingDeletes(real: IDBFactory): IDBFactory {
  return new Proxy(real, {
    get(t, k) {
      if (k === "deleteDatabase")
        return () => {
          const req = {} as IDBOpenDBRequest & { onerror: (() => void) | null };
          setTimeout(() => req.onerror?.(), 0);
          return req;
        };
      const v = Reflect.get(t, k, t) as unknown;
      return typeof v === "function" ? (v as (...a: unknown[]) => unknown).bind(t) : v;
    },
  });
}

/** Alice's copy takes its own stop (as a sync in another tab writes it), the localStorage mark refused. */
async function stopTheCopy(): Promise<void> {
  const cache = await openVaultCache(ALICE);
  try {
    expect(await cache.setRestoreStop(markAt(await cache.cursor()))).toBe(true);
  } finally {
    cache.close();
  }
  expect(restoreStopped(ALICE), "the browser refused the localStorage mark").toBe(false);
}

/** What Alice's copy holds now: its stop, and how many changes wait in it (null: no copy). */
async function copyAsLeft(): Promise<{ stop: boolean; waiting: number } | null> {
  const w = await readWaiting(ALICE);
  if (w.kind === "none") return null;
  if (w.kind !== "read") throw new Error(w.kind);
  const cache = await openVaultCache(ALICE);
  try {
    return { stop: (await cache.restoreStop()) !== null, waiting: w.pending.length };
  } finally {
    cache.close();
  }
}

/** A copy of Alice's at a schema this build cannot open. */
function unopenableCopy(userId: string): Promise<void> {
  return new Promise((resolve, reject) => {
    const r = indexedDB.open(vaultDbName(userId), 7);
    r.onupgradeneeded = () => {
      r.result.createObjectStore("queue", { keyPath: "seq", autoIncrement: true });
    };
    r.onsuccess = () => {
      r.result.close();
      resolve();
    };
    r.onerror = () => reject(r.error);
  });
}

describe("a copy that takes its stop while the policy's one attempt runs (a sync of another tab meets the jump)", () => {
  it("is not deleted, and nothing is said of a removal (the same copy without the stop is deleted once the attempt is over)", async () => {
    const run = async (stops: boolean) => {
      const server = new FakeSyncServer();
      const alice = await waitingCopy(server);
      alice.store.close();
      const mayWrite = policyWipeQuestion(null, ALICE);
      const send = senderForCopy({ getTokens: () => ({}), boundUserId: ALICE }, wireOf(alice) as never, ALICE, mayWrite)!;
      // The stop is written while the attempt holds its batch, after the run's first read of the copy.
      const sendThenStop: typeof send = async (batch, signal) => {
        if (stops) await stopTheCopy();
        return send(batch, signal);
      };
      const notice = await applyOrgOfflineCachePolicy(false, ALICE, { send: sendThenStop, server: "srv", mayWrite }, { deleteWaitMs: UNTIL_ANSWERED });
      return { notice, left: await copyAsLeft(), said: takePolicyWipeNotice() };
    };
    const control = await run(false);
    expect(control.left, "deleted").toBeNull();
    expect({ notice: control.notice?.server, said: control.said?.server }).toEqual({ notice: "srv", said: "srv" });
    freshDb();
    vi.stubGlobal("localStorage", webStorage((k) => k.startsWith(RESTORE_STOP_PREFIX)));
    expect(await run(true)).toEqual({ notice: null, left: { stop: true, waiting: 1 }, said: null });
  }, 120_000);
});

/** Alice's copy as {@link waitingCopy} leaves it, with [more] further changes waiting in its queue. */
async function copyWithMoreWaiting(server: FakeSyncServer, more: number): Promise<Browser> {
  const alice = await waitingCopy(server);
  const cache = await openVaultCache(ALICE);
  try {
    for (let i = 0; i < more; i++) {
      expect(await cache.enqueue({ mutationId: crypto.randomUUID(), op: "delete", itemId: crypto.randomUUID(), vaultId: alice.account.personalVaultId, baseItemRev: 1 })).toBe(true);
    }
  } finally {
    cache.close();
  }
  return alice;
}

describe("a copy that takes its stop while the policy's one attempt hands its changes over to be sent", () => {
  it("the stop written as the attempt hands its batch over: nothing of the copy reaches the server after it, and the copy is left with its stop and its change (a copy not stopped sends its change and is wiped)", async () => {
    const run = async (stops: boolean) => {
      const server = new FakeSyncServer();
      const alice = await waitingCopy(server);
      const mayWrite = policyWipeQuestion(null, ALICE);
      const send = senderForCopy({ getTokens: () => ({}), boundUserId: ALICE }, wireOf(alice) as never, ALICE, mayWrite)!;
      let at = server.writes.length;
      const handedOver: typeof send = async (batch, signal) => {
        if (stops) await stopTheCopy();
        at = server.writes.length;
        return send(batch, signal);
      };
      await applyOrgOfflineCachePolicy(false, ALICE, { send: handedOver, server: "srv", mayWrite }, { deleteWaitMs: UNTIL_ANSWERED });
      const sent = server.writes.slice(at);
      alice.store.close();
      return { alice, sent };
    };
    const control = await run(false);
    expect(control.sent).toEqual([`push:${control.alice.account.personalVaultId}`]);
    await vi.waitFor(async () => expect(await copyAsLeft(), "wiped").toBeNull(), { timeout: 10_000, interval: 50 });

    freshDb();
    vi.stubGlobal("localStorage", webStorage((k) => k.startsWith(RESTORE_STOP_PREFIX)));
    const stopped = await run(true);
    expect(stopped.sent, "nothing reaches the server after the stop").toEqual([]);
    expect(await copyAsLeft()).toEqual({ stop: true, waiting: 1 });
    expect(takePolicyWipeNotice()).toBeNull();
  }, 120_000);

  it("a queue of more than one batch, the stop written after the first batch's answer: no later batch reaches the server (a copy that takes no stop sends every batch once and is wiped)", async () => {
    const more = 249;
    const run = async (stops: boolean) => {
      const server = new FakeSyncServer();
      const alice = await copyWithMoreWaiting(server, more);
      const mayWrite = policyWipeQuestion(null, ALICE);
      const send = senderForCopy({ getTokens: () => ({}), boundUserId: ALICE }, wireOf(alice) as never, ALICE, mayWrite)!;
      const w = await readWaiting(ALICE);
      if (w.kind !== "read") throw new Error(w.kind);
      const waiting = w.pending.map((m) => m.mutationId);
      const handedOver: string[][] = [];
      let atStop: number | null = null;
      const stopAfterFirst: typeof send = async (batch, signal) => {
        handedOver.push(batch.map((m) => m.mutationId));
        const answer = await send(batch, signal);
        if (stops && atStop === null) {
          await stopTheCopy();
          atStop = server.writes.length;
        }
        return answer;
      };
      const before = server.writes.length;
      await applyOrgOfflineCachePolicy(false, ALICE, { send: stopAfterFirst, server: "srv", mayWrite }, { deleteWaitMs: UNTIL_ANSWERED });
      const reached = server.writes.slice(before);
      const afterStop = atStop === null ? null : server.writes.slice(atStop);
      alice.store.close();
      return { waiting, handedOver, reached, afterStop };
    };
    const control = await run(false);
    expect(control.waiting.length).toBe(more + 1);
    expect(control.handedOver.length, "more than one batch").toBe(2);
    expect(control.handedOver.flat(), "every change handed over once, in order").toEqual(control.waiting);
    expect(control.reached.length, "every change reached the server once").toBe(more + 1);
    await vi.waitFor(async () => expect(await copyAsLeft(), "wiped").toBeNull(), { timeout: 10_000, interval: 50 });

    freshDb();
    vi.stubGlobal("localStorage", webStorage((k) => k.startsWith(RESTORE_STOP_PREFIX)));
    const stopped = await run(true);
    expect(stopped.reached.length, "the first batch reached the server before the stop").toBe(200);
    expect(stopped.afterStop, "nothing reaches the server after the stop").toEqual([]);
    expect(await copyAsLeft()).toEqual({ stop: true, waiting: more + 1 });
    expect(takePolicyWipeNotice()).toBeNull();
  }, 120_000);
});

describe("a batch the sender refuses because the copy took its stop", () => {
  const change = (n: number): Mutation => ({ mutationId: `m${n}`, op: "delete", itemId: `i${n}`, vaultId: "v1", baseItemRev: 1 });
  const waiting = Array.from({ length: 450 }, (_, i) => change(i));
  it("counts as not sent, neither taken nor unsure, and ends the run there (a batch whose request fails without an answer is unsure)", async () => {
    const run = (refusal: () => Error) => {
      let calls = 0;
      return sendWaitingOnce(waiting, async (b) => {
        calls++;
        if (calls === 2) throw refusal();
        return { rev: 1, results: b.map((m) => ({ mutationId: m.mutationId, status: "applied" as const })) };
      }, () => true, new Set());
    };
    const failed = await run(() => new TypeError("offline"));
    expect({ taken: failed.taken.size, unsure: failed.unsure.size, requests: failed.requests, end: failed.end }).toEqual({ taken: 200, unsure: 200, requests: 2, end: "failed" });
    const stopped = await run(() => new CopyStoppedError());
    expect({ taken: stopped.taken.size, unsure: stopped.unsure.size, requests: stopped.requests, end: stopped.end }).toEqual({ taken: 200, unsure: 0, requests: 1, end: "copy_stopped" });
  });
});

describe("the two roads of a start that remove a copy, over a copy that only holds its stop", () => {
  it("a removal held from an earlier run (the browser refused the deletion), tried again at the next start: a copy not stopped is deleted then; one that has taken its stop since is left as it is, and nothing of it is sent", async () => {
    const control = new FakeSyncServer();
    const open = await waitingCopy(control);
    open.store.close();
    const real = indexedDB;
    vi.stubGlobal("indexedDB", refusingDeletes(real));
    expect(await policyForbidsCopies(open)).toBeNull();
    vi.stubGlobal("indexedDB", real);
    // The next start, as App.loadPolicy runs it: the policy's one attempt (its held branch), then the retry.
    await policyForbidsCopies(open);
    await retryHeldPolicyWipes({ deleteWaitMs: UNTIL_ANSWERED });
    expect(await copyAsLeft(), "deleted").toBeNull();

    freshDb();
    vi.stubGlobal("localStorage", webStorage((k) => k.startsWith(RESTORE_STOP_PREFIX)));
    const server = new FakeSyncServer();
    const alice = await waitingCopy(server);
    alice.store.close();
    const fresh = indexedDB;
    vi.stubGlobal("indexedDB", refusingDeletes(fresh));
    await policyForbidsCopies(alice);
    vi.stubGlobal("indexedDB", fresh);
    expect(localStorage.getItem(POLICY_WIPE_NOTICE_KEY), "a removal held with its notice").not.toBeNull();
    await stopTheCopy();
    const sentBefore = server.writes.length;
    await policyForbidsCopies(alice);
    await retryHeldPolicyWipes({ deleteWaitMs: UNTIL_ANSWERED });
    expect(server.writes.slice(sentBefore)).toEqual([]);
    expect(await copyAsLeft()).toEqual({ stop: true, waiting: 1 });
    expect(takePolicyWipeNotice(), "nothing is said of a removal").toBeNull();
    expect({ kept: localStorage.getItem(POLICY_WIPE_NOTICE_KEY), marked: copyIsBeingRemoved(ALICE) }, "the held removal ends with its notice and its mark").toEqual({ kept: null, marked: false });
  }, 120_000);

  it("a held removal whose mark says it is held up, left by a tab that closed (no deletion is pending now), over a copy that has taken its stop since: the copy is left as it is and nothing of it is sent (a copy not stopped is deleted then)", async () => {
    const run = async (stops: boolean) => {
      const server = new FakeSyncServer();
      const alice = await waitingCopy(server);
      alice.store.close();
      keepPolicyWipeNotice(ALICE, { server: "srv", unsent: 0, unsure: 0 }, false);
      localStorage.setItem(COPY_BEING_REMOVED_PREFIX + ALICE, "blocked");
      if (stops) await stopTheCopy();
      const sentBefore = server.writes.length;
      await policyForbidsCopies(alice);
      return { sent: server.writes.slice(sentBefore), left: await copyAsLeft() };
    };
    expect(await run(false), "a copy not stopped").toEqual({ sent: [], left: null });
    freshDb();
    vi.stubGlobal("localStorage", webStorage((k) => k.startsWith(RESTORE_STOP_PREFIX)));
    expect(await run(true)).toEqual({ sent: [], left: { stop: true, waiting: 1 } });
    expect(takePolicyWipeNotice(), "nothing is said of a removal").toBeNull();
  }, 120_000);

  it("a sign-out's owed wipe (the person's own word): finished at the next start over a copy that only holds its stop, and the stop goes with the copy (with nothing owed the copy stays)", async () => {
    const server = new FakeSyncServer();
    const alice = await waitingCopy(server);
    alice.store.close();
    await stopTheCopy();
    await finishOwedWipes();
    expect(await copyAsLeft(), "nothing owed: the copy stays").toEqual({ stop: true, waiting: 1 });
    const sentBefore = server.writes.length;
    localStorage.setItem(WIPE_OWED_PREFIX + ALICE, "1");
    await finishOwedWipes();
    expect(await copyAsLeft(), "the copy is gone, its stop with it").toBeNull();
    expect(restoreStopped(ALICE)).toBe(false);
    expect(server.writes.slice(sentBefore), "nothing of the copy was sent").toEqual([]);
  }, 120_000);
});
