// What the tests of held copies under a server's policy share: one browser (its storage, its IndexedDB, its Web Locks),
// Bob's held copy of "Family" made by the real road (the owner removes him, his browser pulls it), the rule's removal as
// App.loadPolicy runs it for an open tab, and the account's next opening on the same browser profile. This file is rig: a
// change to what it does needs a written security review.
import { expect, vi } from "vitest";
import type { Mutation, PushResponse } from "../api/types";
import { POLICY_WIPE_NOTHING_LOST, fill } from "../ui/copy";
import { applyOrgOfflineCachePolicy, policyWipeQuestion, setOfflineCopyEnabled } from "../ui/session";
import { BOB, type Browser, browser, family, type FakeSyncServer, freshDb, heldOf } from "./fakesyncserver.testkit";
import { openVaultCache } from "./idbcache";
import { type PolicyWipeNotice, senderForCopy } from "./policywipe";
import { noticeText, openingCache } from "./policyWipeHeldSeam";

/** The name the server's card gives it, as the notice says it. */
export const SERVER = "Family server";

export const DAY = 86_400_000;

/** The browser's localStorage: one per test, as a fresh browser profile has. */
export function webStorage(): Storage {
  const m = new Map<string, string>();
  return {
    get length() {
      return m.size;
    },
    clear: () => m.clear(),
    getItem: (k: string) => m.get(k) ?? null,
    key: (i: number) => [...m.keys()][i] ?? null,
    removeItem: (k: string) => void m.delete(k),
    setItem: (k: string, v: string) => void m.set(k, String(v)),
  } as Storage;
}

/** One exclusive Web Lock per name, granted in the order asked (what navigator.locks does across a browser's tabs). */
export function webLocks() {
  const tails = new Map<string, Promise<unknown>>();
  return {
    request(name: string, a: unknown, b?: unknown): Promise<unknown> {
      const fn = (typeof a === "function" ? a : b) as (lock: unknown) => Promise<unknown>;
      const before = tails.get(name) ?? Promise.resolve();
      const run = before.then(() => fn({ name }));
      tails.set(
        name,
        run.catch(() => {}),
      );
      return run;
    },
  };
}

/**
 * A fresh browser: one localStorage, one sessionStorage, one IndexedDB origin and one set of Web Locks that every account
 * signed in on it in this test uses. Its storage is persistent (persisted() answers true), so a store may keep a change in
 * the copy while the server cannot be reached.
 */
export function oneBrowser(): void {
  vi.stubGlobal("localStorage", webStorage());
  vi.stubGlobal("sessionStorage", webStorage());
  vi.stubGlobal("navigator", { locks: webLocks(), storage: { persist: async () => true, persisted: async () => true } });
  freshDb();
}

type Wire = { pushMutations: (...a: unknown[]) => Promise<unknown> };
export const wireOf = (b: Browser): Wire => (b.store as unknown as { wire: Wire }).wire;

/** Runs [fn] with the item wire's sends failing as a request with no answer: what [fn] changes is queued. */
export async function offline(b: Browser, fn: () => Promise<unknown>): Promise<void> {
  const wire = wireOf(b);
  const send = wire.pushMutations;
  wire.pushMutations = () => Promise.reject(new TypeError("offline"));
  try {
    await fn();
  } finally {
    wire.pushMutations = send;
  }
}

/** The account open in [b]'s tab, as App.loadPolicy hands it to the question asked of each change. */
const openIn = (b: Browser) => ({
  userId: b.account.userId,
  personalVaultId: b.account.personalVaultId,
  pulled: () => b.store.pulledInThisSession(),
  mayWrite: (v: string) => b.store.mayWrite(v),
});

/**
 * The server's rule is read as forbidding the offline copy in [b]'s tab, with that account open: what waits is sent once
 * through the tab's own session, counted, and the copy is removed (ui/session.ts applyOrgOfflineCachePolicy, as App runs
 * it). Resolves to what is said, or null.
 */
export async function ruleForbids(b: Browser): Promise<PolicyWipeNotice | null> {
  const userId = b.account.userId;
  const mayWrite = policyWipeQuestion(openIn(b), userId);
  const send = senderForCopy({ getTokens: () => ({}), boundUserId: userId }, wireOf(b) as never, userId, mayWrite);
  return applyOrgOfflineCachePolicy(false, userId, { send, server: SERVER, mayWrite }, { deleteWaitMs: 50 });
}

/** A read of the rules that allows the offline copy again. */
export async function ruleAllows(userId: string): Promise<void> {
  await applyOrgOfflineCachePolicy(true, userId);
}

/** The account's next opening on the same browser profile, with the cache the vault's own opening gives it now (H3). */
export async function nextOpening(server: FakeSyncServer, b: Browser): Promise<Browser> {
  return browser(server, b.person, b.contacts, { cache: await openingCache(b.account.userId), again: b.profile });
}

/** "Family" (one login, "bank", password "pw1"), Alice its owner and Bob a writer who accepted; Bob keeps a copy here. */
export async function familyWithBobsCopy() {
  oneBrowser();
  await setOfflineCopyEnabled(BOB, true);
  return family(await openVaultCache(BOB));
}

/** The owner removes Bob from [vaultId] and his browser pulls it: it holds the vault's copy, with its one item. */
export async function removeBob(alice: Browser, bob: Browser, vaultId: string): Promise<{ expungeAt: number }> {
  await alice.store.removeVaultMember(vaultId, BOB);
  await bob.store.sync();
  expect(heldOf(bob), "rig: Bob's browser holds the vault's copy").toEqual([vaultId]);
  const row = bob.store.heldVaults().find((h) => h.vaultId === vaultId)!;
  expect(row.itemCount, "rig: the held copy has its one item").toBe(1);
  return { expungeAt: row.expungeAt };
}

/** Bob removed from "Family" by its owner, his browser holding the copy. */
export async function bobHoldsFamily() {
  const { server, alice, bob, old } = await familyWithBobsCopy();
  const { expungeAt } = await removeBob(alice, bob, old);
  return { server, alice, bob, old, expungeAt };
}

/** The words of [n] never say that nothing was lost. */
export function expectNeverNothingLost(n: PolicyWipeNotice): void {
  const text = noticeText(n);
  expect(text, "never 'nothing was lost' while held copies are kept").not.toBe(fill(POLICY_WIPE_NOTHING_LOST, n.server));
  expect(text.toLowerCase(), "never 'nothing was lost' while held copies are kept").not.toContain("nothing was lost");
}

/**
 * Whether the kept item blob [blob] holds [word]. A kept blob is the unpadded base64url of the sealed bytes, so the word's
 * UTF-8 bytes are looked for in the bytes the blob decodes to, not in its base64 text: there a short word turns up by
 * chance, and a text that is only base64-encoded is not found. A blob that is not base64 is searched as it is.
 */
export function blobHolds(blob: string, word: string): boolean {
  if (!/^[A-Za-z0-9+/_-]*={0,2}$/.test(blob)) return blob.includes(word);
  return Buffer.from(blob, "base64url").includes(word);
}

/** A server that takes every change it is sent. */
export const takesAll = async (b: Mutation[]): Promise<PushResponse> => ({ rev: 1, results: b.map((m) => ({ mutationId: m.mutationId, status: "applied" as const })) });

/** A raw copy of [userId] on this browser holding [queued] (as a tab of that account left it). */
export async function rawCopyWith(userId: string, queued: Mutation[]): Promise<void> {
  const cache = await openVaultCache(userId);
  for (const m of queued) expect(await cache.enqueue(m), "rig: the change is in the copy").toBe(true);
  cache.close();
}
