import "fake-indexeddb/auto"; // the browser's IndexedDB: nothing of a new kit may land there
import { createElement } from "react";
import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { afterAll, afterEach, beforeAll, describe, expect, it, vi } from "vitest";
import { ApiError } from "../api/client";
import { memoryStorage } from "../api/devicesecret";
import type { RecoverySelfSetupRequestV2 } from "../api/wire";
import { type Prover, UnreadableAnswerError } from "../api/wireclient";
import { toB64 } from "../crypto/bytes";
import { allZero } from "../crypto/keyfloor";
import type { MemberRecoveryPiece } from "../crypto/member-recovery";
import { checkedSignPubB64 } from "../crypto/member-recovery";
import { initSodium } from "../crypto/sodium";
import { fromB64Canonical } from "../crypto/trust/grammar";
import { verifyCardChain } from "../crypto/trust/instancecard";
import { vector } from "../crypto/trust/vectors";
import { openAccount } from "../vault/accountopen";
import { rotateKit } from "../vault/kitflow";
import { dropHeldKit, heldKitSealed, heldKitWaiting } from "../vault/kithold";
import { PinStore } from "../vault/pinstore";
import { buildRegistration } from "../vault/registration";
import { SessionWrap } from "../vault/sessionwrap";
import { type Reauthed, rotateKitFor, type SettingsSession, type SettingsWire } from "../vault/settingsflow";
import { KIT_ROTATE_DONE, KIT_ROTATE_NOT_SENT, KIT_ROTATE_UNKNOWN } from "./copy";
import { buttonNamed, click, closePage, draw, drawnWhen, openPage, settle, type } from "./dom.testkit";
import { RotateKitCard } from "./KitCard";
import { kitRotateText } from "./reauthtext";

/**
 * "Make a new recovery kit" in Settings, once its request has left: a kit the server may hold is never thrown away.
 * A lost answer (none came, a 5xx, an answer that does not read) keeps the new kit and shows it, with the line that this
 * browser cannot tell which kit works; a success whose piece id does not read shows it with the line that it is now the
 * account's only kit. Neither is checked at the server (only here), held across a lock, or written to any storage; a lock
 * wipes it and the hand-over zeroes it. A clear refusal, or a request of which nothing left, wipes it. The sign-up and
 * sign-in journey (Welcome.tsx) is not this road and stays as it was.
 */

// Every member-recovery piece drawn, so a test can see the new kit's own bytes zeroed.
const pieces: MemberRecoveryPiece[] = [];
vi.mock("../crypto/member-recovery", async (orig) => {
  const m = await orig<typeof import("../crypto/member-recovery")>();
  return {
    ...m,
    generate: async (userId: string, uvk: Uint8Array) => {
      const piece = await m.generate(userId, uvk);
      pieces.push(piece);
      return piece;
    },
  };
});

const rec = vector("recovery.json");
const KDF = { v: 1, alg: "argon2id13", ops: 3, memBytes: 67_108_864 };
const EMAIL = "alice@example.com";
const PASSWORD = "correct horse battery";
const NOW = 1_763_164_800_000;
const framesOf = (chain: string): string[] => rec.cardChains[chain].frames as string[];
let ORIGIN = "";

// The approved words, as the web shows them
const LOST = "andvari didn't get a clear answer from the server, so it can't tell whether this new kit is the one that works. Save it now, and keep your old kit too.";
const TAKEN = "This is now this account's only recovery kit: any earlier kit no longer works. Save it now.";

/** What the kit request does when it is called; [sending] is the wire's "the request itself goes out now". */
let answer: (sending: (() => void) | undefined) => Promise<string> = async () => GOOD_ID;
// A piece id that reads (set once sodium is up).
let GOOD_ID = "";
const sent: RecoverySelfSetupRequestV2[] = [];
const confirms: (string | null)[] = [];

const wire = {
  recoverySelfSetup: async (req: RecoverySelfSetupRequestV2, _p: Prover, sending?: () => void) => {
    sent.push(req);
    return answer(sending);
  },
  recoverySelfConfirm: async (id: string | null) => {
    confirms.push(id);
  },
} as unknown as SettingsWire;

/** An account made as sign-up makes it, unlocked on this browser, with the wrap sign-up sealed. */
async function session(): Promise<SettingsSession> {
  const storage = memoryStorage();
  const cards = framesOf("rotated-once");
  const pins = new PinStore(storage, async () => ({ cards, rotations: [rec.rotationFrames["A-to-B"]] }), null);
  const g = await pins.begin(ORIGIN);
  if (g.kind !== "needs_trust_gate") throw new Error(g.kind);
  pins.confirmTrustGate(g.ticket);
  const pin = pins.pinFor(ORIGIN)!;
  const reg = await buildRegistration({
    email: EMAIL, displayName: "Alice", password: PASSWORD, kdfParams: KDF, signupTicket: "t", pin, ageConfirmed: true,
    device: { platform: "web", name: "x", deviceSecret: "A".repeat(43) }, nowMs: NOW,
  });
  const r = reg.request;
  const keys = { kdfSalt: r.kdfSalt, kdfParams: r.kdfParams, wrappedUvk: r.wrappedUvk, encryptedIdentitySeed: r.encryptedIdentitySeed, identityPub: r.identityPub, recoveryConfirmed: true, personalWrap: r.personalWrap, genesis: r.genesis };
  const o = await openAccount(reg.userId, reg.uvk.slice(), keys, pin.instanceId, null, () => false);
  if (o.kind !== "opened") throw new Error(o.reason);
  return { wire, pins, origin: ORIGIN, account: EMAIL, opened: o.account, wrap: new SessionWrap({ kdfSalt: r.kdfSalt, kdfParams: r.kdfParams, wrappedUvk: r.wrappedUvk }) };
}

/** Whether [secret] is the kit the last request sent: its sign key is the one that request named. */
async function isTheSentKit(secret: Uint8Array): Promise<boolean> {
  const pub = await checkedSignPubB64(secret);
  return pub !== null && sent.length > 0 && sent[sent.length - 1]!.memberRecovery.recoverySignPub === pub;
}

const lastPiece = (): MemberRecoveryPiece => pieces[pieces.length - 1]!;

// ---- drawn ----

const shownGroups = (page: HTMLElement): string[] => [...page.querySelectorAll(".kit-secret span")].map((e) => (e.textContent ?? "").trim());

async function makeKit(page: HTMLElement): Promise<void> {
  await type(page.querySelector('input[type="password"]') as HTMLInputElement, PASSWORD);
  await click(buttonNamed(page, "Make a new recovery kit"));
  // The making ends: the kit is on show, or the form is back (no password field busy any more).
  await drawnWhen(() => page.querySelector(".kit-document") !== null || !(page.querySelector('input[type="password"]') as HTMLInputElement | null)?.disabled, "the making ends");
  await settle(6);
}

async function typeTheRightGroups(page: HTMLElement, groups: string[]): Promise<void> {
  for (const label of [...page.querySelectorAll("label")]) {
    const m = /^Group (\d+)$/.exec(label.textContent ?? "");
    if (!m) continue;
    await type(page.querySelector(`#${CSS.escape(label.htmlFor)}`) as HTMLInputElement, groups[Number(m[1]) - 1]!);
  }
}

/** The kit is nowhere in the page's storage: not in localStorage, sessionStorage, IndexedDB or the cache. */
async function inNoStorage(groups: string[], secretB64: string, idbBefore: string[]): Promise<void> {
  for (const store of [localStorage, sessionStorage]) {
    for (let i = 0; i < store.length; i++) {
      const v = store.getItem(store.key(i)!) ?? "";
      expect(v.includes(secretB64) || groups.some((g) => g.length > 0 && v.includes(g)), `storage key ${store.key(i)}`).toBe(false);
    }
  }
  expect((await indexedDB.databases()).map((d) => d.name ?? "")).toEqual(idbBefore);
  expect(cacheCalls).toEqual([]);
}

const cacheCalls: string[] = [];
const fakeCaches = {
  open: async (name: string) => {
    cacheCalls.push(`open ${name}`);
    return { put: async () => cacheCalls.push("put"), add: async () => cacheCalls.push("add"), addAll: async () => cacheCalls.push("addAll") };
  },
  match: async () => {
    cacheCalls.push("match");
    return undefined;
  },
  has: async () => false,
  keys: async () => [],
  delete: async () => false,
};

describe("Settings: a new kit the server may hold is never thrown away", () => {
  let s: SettingsSession;
  beforeAll(async () => {
    await initSodium();
    GOOD_ID = toB64(new Uint8Array(32).fill(7));
    ORIGIN = verifyCardChain(framesOf("rotated-once").map((f) => fromB64Canonical(f)!)).cards[0]!.fields.origin;
    openPage();
    vi.stubGlobal("caches", fakeCaches);
    s = await session();
  });
  afterEach(() => {
    dropHeldKit();
    answer = async () => GOOD_ID;
    confirms.length = 0;
  });
  afterAll(async () => {
    vi.unstubAllGlobals();
    await closePage();
  });

  it("a: a lost answer keeps the new kit and shows it, with the line that this browser cannot tell which kit works", async () => {
    const lost: unknown[] = [new TypeError("the network failed"), new ApiError(503, "unavailable", "down"), new UnreadableAnswerError("no piece id", true, {})];
    for (const e of lost) {
      answer = async (sending) => {
        sending?.();
        throw e;
      };
      const r = await rotateKitFor(s, PASSWORD);
      expect(r.kind, `${String(e)}: the kit is handed on`).toBe("done");
      const kit = (r as { value: { secret: Uint8Array; pieceId: string | null; checkHere?: string } }).value;
      expect(kit.checkHere, String(e)).toBe("lost");
      expect(kit.pieceId).toBe(null);
      expect(await isTheSentKit(kit.secret), `${String(e)}: the kit shown is the one sent`).toBe(true);
      kit.secret.fill(0);
    }

    answer = async (sending) => {
      sending?.();
      throw new TypeError("the network failed");
    };
    const a = await draw(createElement(RotateKitCard, { settings: s }));
    await makeKit(a.page);
    const groups = shownGroups(a.page);
    expect(groups.length, "the new kit is on show").toBeGreaterThan(0);
    expect(a.page.textContent).toContain(LOST);
    expect(await isTheSentKit(lastPiece().recoverySecret)).toBe(true);
    await click(buttonNamed(a.page, "I've saved it"));
    await typeTheRightGroups(a.page, groups);
    await click(buttonNamed(a.page, "Confirm"));
    await settle(6);
    expect(confirms, "checked here only: the server is never told").toEqual([]);
    expect(a.page.textContent, "never says the old kit no longer works").not.toContain(KIT_ROTATE_DONE);
    expect(allZero(lastPiece().recoverySecret), "zeroed after the hand-over").toBe(true);
    await a.unmount();
  });

  it("b: a success whose piece id does not read shows the new kit, with the line that it is now the account's only kit", async () => {
    answer = async (sending) => {
      sending?.();
      return "not-a-piece";
    };
    const r = await rotateKitFor(s, PASSWORD);
    expect(r.kind).toBe("done");
    const kit = (r as { value: { secret: Uint8Array; pieceId: string | null; checkHere?: string } }).value;
    expect(kit.checkHere).toBe("id_unread");
    expect(kit.pieceId, "an id that does not read is never used").toBe(null);
    expect(await isTheSentKit(kit.secret)).toBe(true);
    kit.secret.fill(0);

    const a = await draw(createElement(RotateKitCard, { settings: s }));
    await makeKit(a.page);
    const groups = shownGroups(a.page);
    expect(groups.length, "the new kit is on show").toBeGreaterThan(0);
    expect(a.page.textContent).toContain(TAKEN);
    await click(buttonNamed(a.page, "I've saved it"));
    await typeTheRightGroups(a.page, groups);
    await click(buttonNamed(a.page, "Confirm"));
    await settle(6);
    expect(confirms, "checked here only: the server is never told").toEqual([]);
    expect(a.page.textContent).toContain(KIT_ROTATE_DONE);
    expect(allZero(lastPiece().recoverySecret)).toBe(true);
    await a.unmount();
  });

  it("c: a clear refusal, or a request of which nothing left, wipes the new kit and says nothing changed", async () => {
    // A clear refusal (the server answered that it did not take it).
    for (const [e, kind] of [[new ApiError(400, "bad_request", "no"), "refused"], [new ApiError(429, "rate_limited", "wait"), "rate_limited"]] as const) {
      answer = async (sending) => {
        sending?.();
        throw e;
      };
      const r = await rotateKitFor(s, PASSWORD);
      expect(r.kind, e.code).toBe(kind);
      expect(allZero(lastPiece().recoverySecret), `${e.code}: wiped`).toBe(true);
    }
    // Nothing of the request left this browser: never "the kit may have changed".
    for (const e of [new TypeError("no connection was made"), new ApiError(0, "bad_nonce", "the nonce did not read")]) {
      answer = async () => {
        throw e;
      };
      const r = await rotateKitFor(s, PASSWORD);
      expect(r, `${String(e)}: nothing was sent`).toEqual({ kind: "refused", code: "not_sent" });
      expect(allZero(lastPiece().recoverySecret), `${String(e)}: wiped`).toBe(true);
    }
  });

  it("c (words): a request of which nothing left says nothing changed, never that the old kit may have stopped working", async () => {
    answer = async () => {
      throw new TypeError("no connection was made");
    };
    const r = await rotateKitFor(s, PASSWORD);
    expect(r.kind).not.toBe("done");
    expect(kitRotateText(r as Exclude<Reauthed<unknown>, { kind: "done" }>)).not.toBe(KIT_ROTATE_UNKNOWN);
    expect(kitRotateText(r as Exclude<Reauthed<unknown>, { kind: "done" }>)).toBe(KIT_ROTATE_NOT_SENT);
  });

  it("d: the kit is in no storage and never held across a lock; a lock wipes it, the hand-over zeroes it", async () => {
    const idbBefore = (await indexedDB.databases()).map((d) => d.name ?? "");
    answer = async (sending) => {
      sending?.();
      throw new TypeError("the network failed");
    };
    const a = await draw(createElement(RotateKitCard, { settings: s }));
    await makeKit(a.page);
    const groups = shownGroups(a.page);
    expect(groups.length, "the new kit is on show").toBeGreaterThan(0);
    const secret = lastPiece().recoverySecret;
    const secretB64 = toB64(secret);
    await inNoStorage(groups, secretB64, idbBefore);
    await click(buttonNamed(a.page, "I've saved it"));
    await settle(200);
    expect(heldKitSealed(), "never held across a lock").toBe(null);
    await inNoStorage(groups, secretB64, idbBefore);
    // The lock: the vault, and this card with it, is taken off the page.
    await a.unmount();
    await settle(3);
    expect(allZero(secret), "a lock wipes it").toBe(true);
    expect(heldKitWaiting({ userId: s.opened.userId, origin: ORIGIN }, Date.now()), "nothing comes back at the next unlock").toBe(false);

    // The hand-over: typed back, it is zeroed.
    const b = await draw(createElement(RotateKitCard, { settings: s }));
    await makeKit(b.page);
    const again = shownGroups(b.page);
    const second = lastPiece().recoverySecret;
    expect(second).not.toBe(secret);
    const secondB64 = toB64(second);
    await click(buttonNamed(b.page, "I've saved it"));
    await typeTheRightGroups(b.page, again);
    await click(buttonNamed(b.page, "Confirm"));
    await settle(6);
    expect(allZero(second), "zeroed after the hand-over").toBe(true);
    await inNoStorage(again, secondB64, idbBefore);
    await b.unmount();
  });

  it("e (control): the sign-up and sign-in journey's kit is not this road and stays as it was", async () => {
    const p = (): Prover => ({ signSecret: new Uint8Array(64).fill(1), userId: s.opened.userId, origin: ORIGIN });
    // A lost answer on the journey's road: the kit is wiped, and the error goes to the journey's caller as before.
    answer = async (sending) => {
      sending?.();
      throw new TypeError("the network failed");
    };
    await expect(rotateKit(s.wire, s.opened, p())).rejects.toBeInstanceOf(TypeError);
    expect(allZero(lastPiece().recoverySecret)).toBe(true);
    // An id that does not read is handed on as it came, as before.
    answer = async (sending) => {
      sending?.();
      return "not-a-piece";
    };
    const kit = await rotateKit(s.wire, s.opened, p());
    expect(kit.pieceId).toBe("not-a-piece");
    expect((kit as { checkHere?: string }).checkHere).toBe(undefined);
    kit.secret.fill(0);
    // Welcome.tsx calls the journey's road, never the Settings one.
    const welcome = readFileSync(fileURLToPath(new URL("./Welcome.tsx", import.meta.url)), "utf8");
    expect(welcome).toContain("return rotateKit(ctx.wire, opened, p);");
    expect(welcome).toContain("return { kit: await rotateKit(ctx.wire, opened, p), hold };");
    expect(welcome).toContain("return rotateKit(ctx.wire, capture.opened, hold.prover(ctx.pins, { origin: ctx.origin, account })).then(made);");
    expect(welcome).not.toContain('"settings")');
  });
});
