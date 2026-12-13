import "fake-indexeddb/auto"; // the browser's IndexedDB, where the offline copy and the held store live
import { createElement, type ReactElement } from "react";
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import type { Mutation } from "../api/types";
import { initSodium } from "../crypto/sodium";
import { ALICE } from "../vault/fakesyncserver.testkit";
import { openVaultCache, readWaiting, type VaultCache } from "../vault/idbcache";
import { fill, FORGET_ARMED_LABEL, FORGET_THIS_SERVER, UNSENT_LOST_MANY, UNSENT_LOST_ONE } from "./copy";
import { buttonNamed, click, closePage, draw, type Drawn, openPage, settle } from "./dom.testkit";
import { household, type Household, lock, login, offline, online, openAccount, type Session, waitingIn } from "./offline-copy-per-account.testkit";
import { turnOwnCopyOn } from "./offlineCopyPerAccountSeam";
import * as session from "./session";
import { OfflineCopyCard } from "./Settings";
import { SIGN_OUT_ARMED_LABEL, SIGN_OUT_LABEL, SignOutLink } from "./SignOutLink";
import { forgetHeldSession, RecordDamaged } from "./Welcome";

/**
 * The person's own Sign out, "Forget this server" and Settings' "Remove the offline copy now" ask over the changes not
 * sent, and remove at the second click. A change another tab queues into the copy after that click counted (here: while
 * the removal waits for the copy's lock) is counted again under that lock: the question is asked again at the new
 * count, and nothing is removed. At the click over the new count, the removal is made.
 */

let h: Household;
let drawn: Drawn | null = null;

beforeAll(async () => {
  await initSodium();
  openPage();
  // React's page code reads the page's navigator when it is loaded: loaded now, before the rig stands in its own.
  await import("react-dom/client");
});
beforeEach(() => {
  h = household();
});
afterEach(async () => {
  if (drawn) await drawn.unmount();
  drawn = null;
  vi.unstubAllGlobals();
});
afterAll(async () => {
  await closePage();
});

/** Alice's copy on, her vault open, and one change made while no push reaches the server (kept in her copy). */
async function aliceWithOneWaiting(): Promise<Session> {
  await turnOwnCopyOn(ALICE);
  const alice = await openAccount(h.server, h.alice);
  expect(alice.cache.durable, "rig: Alice's copy is on").toBe(true);
  offline(h.server);
  await alice.who.store.save(null, login("Made offline"));
  online(h.server);
  expect(await waitingIn(ALICE), "rig: one change waits in her copy").toHaveLength(1);
  return alice;
}

/** One more change, queued into Alice's copy by another tab's store, on its own connection opened before. */
function oneMoreFrom(other: VaultCache, vaultId: string): () => Promise<void> {
  return async () => {
    const m: Mutation = { mutationId: crypto.randomUUID(), op: "put", itemId: crypto.randomUUID(), vaultId, baseItemRev: 0, item: { formatVersion: 1, attachmentIds: [], blob: "c2VhbGVkLWVsc2V3aGVyZQ" } };
    expect(await other.enqueue(m), "rig: the other tab's change is kept in the copy").toBe(true);
  };
}

/**
 * Once [hook.armed], the first time this tab asks for the lock every removal of Alice's copy takes, [land] runs first:
 * another tab's change lands after the click counted, before the removal holds the lock.
 */
function landAtTheCopyLock(land: () => Promise<void>): { armed: boolean; landed: boolean } {
  const nav = navigator as unknown as { locks: { request(name: string, a: unknown, b?: unknown): Promise<unknown> }; storage: unknown };
  const inner = nav.locks;
  const hook = { armed: false, landed: false };
  vi.stubGlobal("navigator", {
    storage: nav.storage,
    locks: {
      request(name: string, a: unknown, b?: unknown): Promise<unknown> {
        if (hook.armed && !hook.landed && name === `andvari-policy-wipe-${ALICE}`) {
          hook.landed = true;
          return land().then(() => inner.request(name, a, b));
        }
        return inner.request(name, a, b);
      },
    },
  });
  return hook;
}

const text = (): string => drawn?.page.textContent ?? "";
const two = fill(UNSENT_LOST_MANY, "2");

/**
 * The confirm over one change, then another tab's change landing after the second click counted: the question is asked
 * again over 2 and nothing is removed; the click over 2 removes. [first]/[armed]: the buttons' names.
 */
async function askedAgainThenRemoved(card: ReactElement, first: string, armed: string, acted: () => boolean, alice: Session): Promise<void> {
  const other = await openVaultCache(ALICE);
  expect(other.durable, "rig: the other tab's store holds the copy").toBe(true);
  const hook = landAtTheCopyLock(oneMoreFrom(other, alice.who.profile.personalVaultId));
  drawn = await draw(card);
  await vi.waitFor(() => buttonNamed(drawn!.page, first), { timeout: 10_000, interval: 10 });
  await click(buttonNamed(drawn.page, first));
  await vi.waitFor(() => expect(text()).toContain(UNSENT_LOST_ONE), { timeout: 10_000, interval: 10 });

  hook.armed = true;
  await click(buttonNamed(drawn.page, armed));
  await vi.waitFor(() => expect(hook.landed && (text().includes(two) || acted())).toBe(true), { timeout: 15_000, interval: 10 });
  await settle();
  const waiting = await waitingIn(ALICE);
  expect(acted(), "nothing is removed after the count moved").toBe(false);
  expect(waiting, "both changes stay in the copy").toHaveLength(2);
  expect(text(), "the question is asked again over the new count").toContain(two);
  expect(session.wipeIsOwed(ALICE), "no removal is owed").toBe(false);

  await click(buttonNamed(drawn.page, armed));
  await vi.waitFor(async () => expect((await readWaiting(ALICE)).kind).toBe("none"), { timeout: 15_000, interval: 10 });
  expect(acted(), "the click over the new count removes").toBe(true);
  other.close();
}

describe("a change landing after the confirming click counted: the count is read again under the copy's lock", () => {
  it("Sign out: asked again over 2, nothing removed; the click over 2 signs out", async () => {
    const alice = await aliceWithOneWaiting();
    let signedOut = false;
    const card = createElement(SignOutLink, {
      userId: ALICE,
      onSignOut: () => {
        // App.signOut's own sign-out: the account's copy and its held store go.
        signedOut = true;
        void session.wipeVaultCache(ALICE);
      },
    });
    await askedAgainThenRemoved(card, SIGN_OUT_LABEL, SIGN_OUT_ARMED_LABEL, () => signedOut, alice);
    lock(alice);
  }, 60_000);

  it("Forget this server: asked again over 2, nothing removed; the click over 2 forgets", async () => {
    const alice = await aliceWithOneWaiting();
    let forgot = false;
    const held = { session: { userId: ALICE, baseUrl: "", personalVaultId: alice.who.profile.personalVaultId, email: "alice@example.org", tokens: null } };
    const card = createElement(RecordDamaged, {
      origin: "https://vault.example.org",
      userId: ALICE,
      onForget: async () => {
        forgot = true;
        await forgetHeldSession({ client: { getTokens: () => null, setTokens: () => {} } } as never, held as never);
      },
    });
    await askedAgainThenRemoved(card, FORGET_THIS_SERVER, FORGET_ARMED_LABEL, () => forgot, alice);
    lock(alice);
  }, 60_000);

  it("Remove the offline copy now: asked again over 2, nothing removed; the click over 2 removes the copy", async () => {
    const alice = await aliceWithOneWaiting();
    const removed = (): boolean => text().includes("Offline copy removed.");
    const card = createElement(OfflineCopyCard, { store: alice.who.store, userId: ALICE });
    await askedAgainThenRemoved(card, "Remove the offline copy now", "Remove it and lose them", removed, alice);
    lock(alice);
  }, 60_000);
});
