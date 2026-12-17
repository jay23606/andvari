import "fake-indexeddb/auto";
import { createElement } from "react";
import { afterAll, afterEach, beforeAll, describe, expect, it, vi } from "vitest";
import { memoryStorage } from "../api/devicesecret";
import type { RecoverySelfSetupRequestV2 } from "../api/wire";
import type { Prover } from "../api/wireclient";
import { initSodium } from "../crypto/sodium";
import { fromB64Canonical } from "../crypto/trust/grammar";
import { verifyCardChain } from "../crypto/trust/instancecard";
import { vector } from "../crypto/trust/vectors";
import { openAccount } from "../vault/accountopen";
import { dropHeldKit } from "../vault/kithold";
import { PinStore } from "../vault/pinstore";
import { buildRegistration } from "../vault/registration";
import { type SessionKeys, SessionWrap } from "../vault/sessionwrap";
import { changePassword, type CopyKeeper, type Reauthed, rotateKitFor, type SettingsSession, type SettingsWire } from "../vault/settingsflow";
import { KIT_ROTATE_NOT_SENT, KIT_ROTATE_UNKNOWN } from "./copy";
import { buttonNamed, click, closePage, draw, drawnWhen, openPage, settle, type } from "./dom.testkit";
import { RotateKitCard } from "./KitCard";
import { kitRotateText } from "./reauthtext";

/**
 * "Make a new recovery kit" in Settings, stopped BEFORE its request left this browser: the password step (a password
 * change left pending is settled, then the proof is made here) or the making of the new kit threw. Nothing of the kit's
 * request was sent, so the old kit still works: the result is the refusal "not sent", and the words say nothing was
 * sent, never that the old kit may already have stopped working. The password change's own road is not this one and
 * stays as it was.
 */

// When set, making the new kit's piece throws (before anything of the request exists).
let failMaking: Error | null = null;
vi.mock("../crypto/member-recovery", async (orig) => {
  const m = await orig<typeof import("../crypto/member-recovery")>();
  return {
    ...m,
    generate: async (userId: string, uvk: Uint8Array) => {
      if (failMaking !== null) throw failMaking;
      return m.generate(userId, uvk);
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

/** Every kit request the wire was asked to send, and every time it said the request itself goes out. */
const asked: RecoverySelfSetupRequestV2[] = [];
let goingOut = 0;
/** The account's keys as the server holds them (read only to settle a pending password change). */
let served: SessionKeys | null = null;
const passwordChanges: unknown[] = [];

const wire = {
  recoverySelfSetup: async (req: RecoverySelfSetupRequestV2, _p: Prover, sending?: () => void) => {
    asked.push(req);
    goingOut++;
    sending?.();
    return "A".repeat(43) + "=";
  },
  recoverySelfConfirm: async () => {},
  accountKeys: async () => {
    if (served === null) throw new Error("no keys");
    return served;
  },
  changePassword: async (req: unknown) => {
    passwordChanges.push(req);
  },
} as unknown as SettingsWire;

/** An account made as sign-up makes it, unlocked on this browser, with the wrap sign-up sealed; [copy] its offline copy. */
async function session(copy?: CopyKeeper): Promise<SettingsSession> {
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
  return { wire, pins, origin: ORIGIN, account: EMAIL, opened: o.account, wrap: new SessionWrap({ kdfSalt: r.kdfSalt, kdfParams: r.kdfParams, wrappedUvk: r.wrappedUvk }), copy };
}

/** [rotateKitFor], with a throw out of it kept as what it threw (so a test fails at its assertion, not on the throw). */
async function rotated(s: SettingsSession): Promise<Reauthed<unknown> | { readonly kind: "threw"; readonly error: unknown }> {
  try {
    return await rotateKitFor(s, PASSWORD);
  } catch (e) {
    return { kind: "threw", error: e };
  }
}

/** A session whose password change has no answer yet, and whose offline copy cannot take the settled keys. */
async function pendingSessionWithFailingCopy(): Promise<SettingsSession> {
  const copy: CopyKeeper = {
    keepPending: async () => "written",
    settle: async () => {
      throw new Error("the offline copy could not be written");
    },
  };
  const s = await session(copy);
  const own = s.wrap.current!;
  s.wrap.beginChange({ kdfSalt: "B".repeat(22), kdfParams: own.kdfParams, wrappedUvk: "C".repeat(40) });
  // The server holds the session's own wrap: the change did not land, and the copy is then told so (and throws).
  served = own;
  return s;
}

const NOT_SENT = { kind: "refused", code: "not_sent" };

describe("Settings: a new kit's request that never left says nothing was sent", () => {
  beforeAll(async () => {
    await initSodium();
    ORIGIN = verifyCardChain(framesOf("rotated-once").map((f) => fromB64Canonical(f)!)).cards[0]!.fields.origin;
    openPage();
  });
  afterEach(() => {
    vi.restoreAllMocks();
    dropHeldKit();
    failMaking = null;
    served = null;
    asked.length = 0;
    goingOut = 0;
    passwordChanges.length = 0;
  });
  afterAll(async () => {
    await closePage();
  });

  it("the proof made here throws: refused not_sent, and the words say nothing was sent", async () => {
    const s = await session();
    vi.spyOn(s.wrap, "prove").mockRejectedValueOnce(new Error("the derivation failed"));
    const r = await rotated(s);
    expect(asked.length, "rig check: the kit request was never asked for").toBe(0);
    expect(r).toEqual(NOT_SENT);
    expect(kitRotateText(r as Exclude<Reauthed<unknown>, { kind: "done" }>)).toBe(KIT_ROTATE_NOT_SENT);
  });

  it("settling a pending password change throws: refused not_sent, and the words say nothing was sent", async () => {
    const s = await pendingSessionWithFailingCopy();
    const r = await rotated(s);
    expect(asked.length, "rig check: the kit request was never asked for").toBe(0);
    expect(r).toEqual(NOT_SENT);
    expect(kitRotateText(r as Exclude<Reauthed<unknown>, { kind: "done" }>)).toBe(KIT_ROTATE_NOT_SENT);
  });

  it("making the new kit throws: refused not_sent, and the words say nothing was sent", async () => {
    const s = await session();
    failMaking = new Error("the new kit could not be made");
    const r = await rotated(s);
    expect(asked.length, "rig check: the kit request was never asked for").toBe(0);
    expect(r).toEqual(NOT_SENT);
    expect(kitRotateText(r as Exclude<Reauthed<unknown>, { kind: "done" }>)).toBe(KIT_ROTATE_NOT_SENT);
  });

  it("drawn: the card says nothing was sent, never that the old kit may have stopped working", async () => {
    const s = await session();
    failMaking = new Error("the new kit could not be made");
    const a = await draw(createElement(RotateKitCard, { settings: s }));
    await type(a.page.querySelector('input[type="password"]') as HTMLInputElement, PASSWORD);
    await click(buttonNamed(a.page, "Make a new recovery kit"));
    await drawnWhen(() => !(a.page.querySelector('input[type="password"]') as HTMLInputElement | null)?.disabled, "the making ends");
    await settle(6);
    expect(a.page.querySelector(".kit-document"), "no kit is shown").toBe(null);
    expect(a.page.textContent).not.toContain(KIT_ROTATE_UNKNOWN);
    expect(a.page.textContent).toContain(KIT_ROTATE_NOT_SENT);
    await a.unmount();

    // The password step throws: the same.
    const b = await draw(createElement(RotateKitCard, { settings: s }));
    failMaking = null;
    vi.spyOn(s.wrap, "prove").mockRejectedValueOnce(new Error("the derivation failed"));
    await type(b.page.querySelector('input[type="password"]') as HTMLInputElement, PASSWORD);
    await click(buttonNamed(b.page, "Make a new recovery kit"));
    await drawnWhen(() => !(b.page.querySelector('input[type="password"]') as HTMLInputElement | null)?.disabled, "the making ends");
    await settle(6);
    expect(b.page.textContent).not.toContain(KIT_ROTATE_UNKNOWN);
    expect(b.page.textContent).toContain(KIT_ROTATE_NOT_SENT);
    expect(asked.length, "rig check: the kit request was never asked for").toBe(0);
    await b.unmount();
  });

  it("control: once the request went out, it is no longer a request that never left", async () => {
    const s = await session();
    const r = await rotated(s);
    expect(goingOut).toBe(1);
    expect(r.kind).toBe("done");
    (r as { value: { secret: Uint8Array } }).value.secret.fill(0);
  });

  it("control: the password change's own road is unchanged (the same throws still come out of it as throws)", async () => {
    const s = await session();
    vi.spyOn(s.wrap, "prove").mockRejectedValueOnce(new Error("the derivation failed"));
    await expect(changePassword(s, PASSWORD, "another long password here", null)).rejects.toThrow("the derivation failed");
    const p = await pendingSessionWithFailingCopy();
    await expect(changePassword(p, PASSWORD, "another long password here", null)).rejects.toThrow("the offline copy could not be written");
    expect(passwordChanges).toEqual([]);
  });
});
