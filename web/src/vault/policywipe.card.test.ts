import "fake-indexeddb/auto"; // the browser's IndexedDB, where the offline copy lives
import { IDBFactory as FakeIDBFactory } from "fake-indexeddb";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { ApiClient, CardNotVerifiedError, RefreshUnansweredError, SessionEndedElsewhereError, SessionNotConfirmedError } from "../api/client";
import { browserStorage } from "../api/devicesecret";
import type { Mutation, PushResponse } from "../api/types";
import { initSodium } from "../crypto/sodium";
import { vector } from "../crypto/trust/vectors";
import { createWebContext, type WebContext } from "../ui/opensession";
import { applyOrgOfflineCachePolicy } from "../ui/session";
import { webStorage } from "../ui/restorestop.testkit";
import { openVaultCache, readWaiting } from "./idbcache";
import { RESTORE_STOP } from "./restorestop";
import { copyIsBeingRemoved, copyRemovalRefusal, type PolicyWipeClock, type SendOnce, sendWaitingOnce, senderForCopy } from "./policywipe";
import { SAVE_COPY_BEING_REMOVED, SAVE_COPY_REMOVAL_HELD } from "../ui/copy";
import { saveErrorText } from "../ui/saveerror";

/**
 * The one try before a policy's wipe, over the real transport and its card check: a try the card check held back (the
 * card did not verify, or its read had not settled when the attempt's limit came) never left the browser, so nothing of
 * it is counted as "may have arrived", and the wipe waits, the copy closed for new changes, until the card verifies. A
 * try that left and got no answer is still counted as one that may have arrived, and the copy goes as before.
 */
const cards = vector("instancecard.json");
const BASE: string[] = cards.chains.find((c: { name: string }) => c.name === "base").cards.map((c: { frameB64: string }) => c.frameB64);
const ORIGIN = "https://vault.example.org";
const X = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa";
const anyVault = (): boolean => true;
const mutation = (n: number): Mutation => ({ mutationId: `m${n}`, op: "delete", itemId: `i${n}`, vaultId: "v1", baseItemRev: 1 });

/** How the card's read is answered: the chain, no card, never, or another server's chain (the pin forks). */
let card: "served" | "withheld" | "never" | "other" = "served";
const OTHER: string[] = cards.chains.find((c: { name: string }) => c.name === "public").cards.map((c: { frameB64: string }) => c.frameB64);
/** How a push is answered: every change taken, no answer at all (the network failed), or a 401 (nothing taken). */
let push: "taken" | "network" | "unauthorized" = "taken";
let pushes: string[][] = [];
/** What happens as a push is answered with its 401, before the answer comes back (the card's state may turn then). */
let onUnauthorized: (() => Promise<void>) | null = null;
/** The requests that renewed the session and left (each one gets no answer, the network failed, unless `onRefresh` is set). */
let refreshes = 0;
/** What happens while a renewal is answered: when set, the renewal is answered (the pin may fork meanwhile). */
let onRefresh: (() => Promise<void>) | null = null;

function install(): void {
  vi.stubGlobal("fetch", async (url: string, init?: RequestInit) => {
    const path = new URL(url, ORIGIN).pathname;
    const json = (body: unknown) => new Response(JSON.stringify(body), { status: 200, headers: { "Content-Type": "application/json" } });
    if (path === "/api/v1/instance") {
      if (card === "never") return new Promise<Response>(() => {});
      return json({ cards: card === "withheld" ? [] : card === "other" ? OTHER : BASE.slice(0, 2), rotations: [] });
    }
    if (path === "/api/v1/sync/push") {
      const body = JSON.parse(String(init?.body)) as { mutations: Mutation[] };
      pushes.push(body.mutations.map((m) => m.mutationId));
      if (push === "network") throw new TypeError("Failed to fetch");
      if (push === "unauthorized") {
        await onUnauthorized?.();
        return new Response(JSON.stringify({ error: "unauthorized" }), { status: 401, headers: { "Content-Type": "application/json" } });
      }
      return json({ rev: 2, results: body.mutations.map((m) => ({ mutationId: m.mutationId, status: "applied" })) } satisfies PushResponse);
    }
    if (path === "/api/v1/auth/refresh") {
      refreshes++;
      if (onRefresh !== null) {
        await onRefresh();
        return json({ accessToken: "a2", refreshToken: "r2" });
      }
      throw new TypeError("Failed to fetch");
    }
    return json({});
  });
}

/** A page load's context whose pin was made, and so verified, in it (the Trust Gate), with X's session. */
async function verifiedHere(): Promise<WebContext> {
  const ctx = createWebContext(new ApiClient(ORIGIN), ORIGIN, browserStorage, null);
  const g = await ctx.pins.begin(ORIGIN);
  if (g.kind !== "needs_trust_gate") throw new Error(g.kind);
  ctx.pins.confirmTrustGate(g.ticket);
  return signedIn(ctx);
}

/** A later page load over the same pin: its card has not been read in it yet. */
function laterPageLoad(): WebContext {
  return signedIn(createWebContext(new ApiClient(ORIGIN), ORIGIN, browserStorage, null));
}

function signedIn(ctx: WebContext): WebContext {
  ctx.client.setTokens({ accessToken: "a", refreshToken: "r" });
  ctx.client.boundUserId = X;
  return ctx;
}

async function copyWith(queued: Mutation[]): Promise<void> {
  const cache = await openVaultCache(X);
  for (const m of queued) expect(await cache.enqueue(m)).toBe(true);
  cache.close();
}

async function waiting(): Promise<number | null> {
  const w = await readWaiting(X);
  if (w.kind === "none") return null;
  if (w.kind !== "read") throw new Error(w.kind);
  return w.pending.length;
}

const ruleOf = (ctx: WebContext, send: SendOnce | null = senderForCopy(ctx.client, ctx.wire, X, anyVault)) =>
  applyOrgOfflineCachePolicy(false, X, { send, server: "Family", mayWrite: anyVault });

/** A clock a test drives: timers fire only when [fireNext] says so, in time order. */
class DrivenClock implements PolicyWipeClock {
  t = 0;
  private timers: { at: number; fn: () => void; live: boolean }[] = [];
  now(): number {
    return this.t;
  }
  after(ms: number, fn: () => void): () => void {
    const timer = { at: this.t + ms, fn, live: true };
    this.timers.push(timer);
    return () => {
      timer.live = false;
    };
  }
  fireNext(): boolean {
    const next = this.timers.filter((x) => x.live).sort((a, b) => a.at - b.at)[0];
    if (!next) return false;
    next.live = false;
    this.t = Math.max(this.t, next.at);
    next.fn();
    return true;
  }
}

const settle = (ms = 5) => new Promise((r) => setTimeout(r, ms));

beforeEach(async () => {
  await initSodium();
  (globalThis as { indexedDB?: IDBFactory }).indexedDB = new FakeIDBFactory() as unknown as IDBFactory;
  vi.stubGlobal("localStorage", webStorage());
  vi.stubGlobal("sessionStorage", webStorage());
  card = "served";
  push = "taken";
  pushes = [];
  onUnauthorized = null;
  refreshes = 0;
  onRefresh = null;
  install();
});
afterEach(() => vi.unstubAllGlobals());

describe("a try held back by the card check never left: the wipe waits for the card", () => {
  it("the card verified, a wipe begins, the card turns withheld before the try: the wipe waits, nothing is counted unsure; once the card verifies the rule sends the changes and the copy goes", async () => {
    const ctx = await verifiedHere();
    await copyWith([mutation(1), mutation(2)]);
    const real = senderForCopy(ctx.client, ctx.wire, X, anyVault)!;
    // Between the rule and the try, a read of the card meets no card (a sync's read, say).
    const turned: SendOnce = Object.assign(
      async (m: Mutation[], signal: AbortSignal) => {
        card = "withheld";
        await ctx.pins.refresh(ORIGIN);
        expect(ctx.pins.checkedHere(ORIGIN)).toBe(false);
        return real(m, signal);
      },
      { left: real.left },
    );
    expect(await ruleOf(ctx, turned), "nothing is said: the copy is not wiped").toBeNull();
    expect(pushes, "nothing left").toEqual([]);
    expect(await waiting(), "the changes still wait in the copy").toBe(2);
    expect(copyIsBeingRemoved(X), "the copy stays closed for new changes while the wipe waits").toBe(true);

    card = "served";
    expect(await ruleOf(ctx), "the rule read again once the card verifies").toEqual({ server: "Family", unsent: 0, unsure: 0, held: 0, parked: 0 });
    expect(pushes).toEqual([["m1", "m2"]]);
    expect(await waiting(), "the copy is gone").toBeNull();
    expect(copyIsBeingRemoved(X)).toBe(false);
  });

  it("a later page load whose card read does not settle before the attempt's limit: nothing is counted unsure and nothing is wiped", async () => {
    await verifiedHere();
    const ctx = laterPageLoad();
    await copyWith([mutation(1)]);
    card = "never";
    const clock = new DrivenClock();
    const run = applyOrgOfflineCachePolicy(false, X, { send: senderForCopy(ctx.client, ctx.wire, X, anyVault), server: "Family", mayWrite: anyVault }, { clock });
    let done = false;
    void run.then(() => (done = true));
    for (let i = 0; i < 200 && !done; i++) {
      await settle();
      clock.fireNext();
    }
    expect(done, "the run ended at the attempt's limit").toBe(true);
    expect(await run, "nothing is said: the copy is not wiped").toBeNull();
    expect(pushes, "nothing left").toEqual([]);
    expect(await waiting(), "the change still waits in the copy").toBe(1);
  });

  it("the card verified when the rule was read, then the pin forks before the try: the wipe waits, nothing is counted unsure or unsent; once traffic may go again the rule sends the changes and the copy goes", async () => {
    const ctx = await verifiedHere();
    await copyWith([mutation(1), mutation(2)]);
    const gate = ctx.client.trafficGate;
    ctx.client.trafficGate = () => "forked";
    expect(await ruleOf(ctx), "nothing is said: the copy is not wiped").toBeNull();
    expect(pushes, "nothing left").toEqual([]);
    expect(await waiting(), "the changes still wait in the copy").toBe(2);
    expect(copyIsBeingRemoved(X), "the copy stays closed for new changes while the wipe waits").toBe(true);

    ctx.client.trafficGate = gate;
    expect(await ruleOf(ctx), "the rule run again once traffic may go").toEqual({ server: "Family", unsent: 0, unsure: 0, held: 0, parked: 0 });
    expect(pushes).toEqual([["m1", "m2"]]);
    expect(await waiting(), "the copy is gone").toBeNull();
    expect(copyIsBeingRemoved(X)).toBe(false);
  });

  it("the copy's own stop is not a try held back by the traffic gate: it ends the run as before, with nothing counted unsure", async () => {
    const ctx = await verifiedHere();
    ctx.client.stoppedCopyGate = () => RESTORE_STOP;
    const r = await sendWaitingOnce([mutation(1), mutation(2)], senderForCopy(ctx.client, ctx.wire, X, anyVault), anyVault, new Set());
    expect(pushes, "nothing left").toEqual([]);
    expect([r.taken.size, r.unsure.size, r.end]).toEqual([0, 0, "failed"]);
  });

  it("a try that met the card check's refusal is not counted as one that may have arrived", async () => {
    const r = await sendWaitingOnce([mutation(1), mutation(2)], async () => {
      throw new CardNotVerifiedError("withheld");
    }, anyVault, new Set());
    expect([r.taken.size, r.unsure.size]).toEqual([0, 0]);
    expect([r.end, r.requests]).toEqual(["never_left", 0]);
  });

  it("a push answered 401 whose session renewal the card check then holds back took nothing: the wipe waits, nothing is counted; once the card verifies the rule sends the changes and the copy goes", async () => {
    const ctx = await verifiedHere();
    await copyWith([mutation(1), mutation(2)]);
    push = "unauthorized";
    // While the push is answered, a read of the card meets no card: the renewal that follows the 401 is held back.
    onUnauthorized = async () => {
      onUnauthorized = null;
      card = "withheld";
      await ctx.pins.refresh(ORIGIN);
      expect(ctx.pins.checkedHere(ORIGIN)).toBe(false);
    };
    expect(await ruleOf(ctx), "nothing is said: the copy is not wiped").toBeNull();
    expect(pushes, "the push went out once and was refused").toEqual([["m1", "m2"]]);
    expect(refreshes, "the renewal never left").toBe(0);
    expect(await waiting(), "the changes still wait in the copy").toBe(2);
    expect(copyIsBeingRemoved(X), "the copy stays closed for new changes while the wipe waits").toBe(true);

    card = "served";
    push = "taken";
    expect(await ruleOf(ctx), "the rule read again once the card verifies").toEqual({ server: "Family", unsent: 0, unsure: 0, held: 0, parked: 0 });
    expect(pushes).toEqual([["m1", "m2"], ["m1", "m2"]]);
    expect(await waiting(), "the copy is gone").toBeNull();
    expect(copyIsBeingRemoved(X)).toBe(false);
  });

  it("a push answered 401 whose session renewal gets no answer took nothing: its changes are counted not sent, not unsure, and the copy goes", async () => {
    const ctx = await verifiedHere();
    await copyWith([mutation(1), mutation(2)]);
    push = "unauthorized";
    expect(await ruleOf(ctx)).toEqual({ server: "Family", unsent: 2, unsure: 0, held: 0, parked: 0 });
    expect(pushes).toEqual([["m1", "m2"]]);
    expect(refreshes, "the renewal left once").toBe(1);
    expect(await waiting()).toBeNull();
  });

  it("a push answered 401 whose session renewal leaves and has its answer dropped as the pin forks took nothing: the wipe waits, nothing is counted, the copy stays closed", async () => {
    const ctx = await verifiedHere();
    await copyWith([mutation(1), mutation(2)]);
    push = "unauthorized";
    // While the renewal is answered, a read of the card meets another server's chain: the pin forks, and the
    // traffic gate drops the renewal's answer.
    onRefresh = async () => {
      onRefresh = null;
      card = "other";
      expect((await ctx.pins.refresh(ORIGIN)).kind).toBe("fork");
    };
    expect(await ruleOf(ctx), "nothing is said: the copy is not wiped").toBeNull();
    expect(pushes, "the push went out once and was refused").toEqual([["m1", "m2"]]);
    expect(refreshes, "the renewal left once").toBe(1);
    expect(ctx.pins.state(ORIGIN).kind).toBe("forked");
    expect(await waiting(), "the changes still wait in the copy").toBe(2);
    expect(copyIsBeingRemoved(X), "the copy stays closed for new changes while the wipe waits").toBe(true);
  });

  it("a renewal after a 401 that failed is told by what held it: the card check's refusal never left; any other failure counts the batch as not sent", async () => {
    const ends: unknown[][] = [];
    for (const e of [new RefreshUnansweredError("unanswered", new CardNotVerifiedError("withheld")), new RefreshUnansweredError("unanswered", new TypeError("Failed to fetch")), new RefreshUnansweredError("unavailable"), new SessionNotConfirmedError(), new SessionEndedElsewhereError()]) {
      const r = await sendWaitingOnce([mutation(1), mutation(2)], async () => {
        throw e;
      }, anyVault, new Set());
      ends.push([r.end, r.taken.size, r.unsure.size]);
    }
    expect(ends).toEqual([["never_left", 0, 0], ["failed", 0, 0], ["failed", 0, 0], ["failed", 0, 0], ["failed", 0, 0]]);
  });

  it("the ordinary road is unchanged: the card verified, the try sent, the copy wiped", async () => {
    const ctx = await verifiedHere();
    await copyWith([mutation(1)]);
    expect(await ruleOf(ctx)).toEqual({ server: "Family", unsent: 0, unsure: 0, held: 0, parked: 0 });
    expect(pushes).toEqual([["m1"]]);
    expect(await waiting()).toBeNull();
  });

  it("a real network failure is still counted as may have arrived, and the copy goes", async () => {
    const ctx = await verifiedHere();
    await copyWith([mutation(1), mutation(2)]);
    push = "network";
    expect(await ruleOf(ctx)).toEqual({ server: "Family", unsent: 0, unsure: 2, held: 0, parked: 0 });
    expect(await waiting()).toBeNull();
  });
});

describe("a change refused while the wipe waits for the card says that it waits, not 'in a moment'", () => {
  const HELD =
    "This change wasn't made. Your server doesn't allow a copy in this browser, but andvari couldn't verify the server, so the copy stays here, read-only. Once the server checks out, and if its rules still say so, andvari sends what's waiting, removes the copy and tells you what happened.";

  it("the held refusal carries its words byte for byte", () => {
    expect(SAVE_COPY_REMOVAL_HELD).toBe(HELD);
  });

  it("held for the card: the held refusal; once the card verifies, the run's refusal while its try is made, then none", async () => {
    const ctx = await verifiedHere();
    await copyWith([mutation(1), mutation(2)]);
    const real = senderForCopy(ctx.client, ctx.wire, X, anyVault)!;
    const turned: SendOnce = Object.assign(
      async (m: Mutation[], signal: AbortSignal) => {
        card = "withheld";
        await ctx.pins.refresh(ORIGIN);
        return real(m, signal);
      },
      { left: real.left },
    );
    expect(await ruleOf(ctx, turned), "nothing is said: the copy is not wiped").toBeNull();
    expect(pushes, "nothing left").toEqual([]);
    expect(copyIsBeingRemoved(X), "the copy stays closed for new changes").toBe(true);
    expect(saveErrorText(copyRemovalRefusal(X), true), "a change says the wipe waits for the card").toBe(HELD);

    card = "served";
    const again = senderForCopy(ctx.client, ctx.wire, X, anyVault)!;
    const atTry: string[] = [];
    const watched: SendOnce = Object.assign(
      async (m: Mutation[], signal: AbortSignal) => {
        atTry.push(saveErrorText(copyRemovalRefusal(X), true));
        return again(m, signal);
      },
      { left: again.left },
    );
    expect(await ruleOf(ctx, watched), "the rule read again once the card verifies").toEqual({ server: "Family", unsent: 0, unsure: 0, held: 0, parked: 0 });
    expect(atTry, "the run's own refusal while its try is made").toEqual([SAVE_COPY_BEING_REMOVED]);
    expect(await waiting(), "the copy is gone").toBeNull();
    expect(copyIsBeingRemoved(X), "nothing is refused any more").toBe(false);
  });
});
