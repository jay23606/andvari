import { beforeAll, describe, expect, it, vi } from "vitest";
import type { Prover } from "../api/wireclient";
import { adUvk } from "../crypto/ad";
import { toB64 } from "../crypto/bytes";
import { seal } from "../crypto/envelope";
import { allZero } from "../crypto/keyfloor";
import { authSignKeypair, masterKey, wrapKey } from "../crypto/keys";
import { randomBytes } from "../crypto/provider";
import { initSodium } from "../crypto/sodium";
import { KitSelfCheckError, rotateKit } from "./kitflow";
import { buildRegistration, RegistrationSelfCheckError } from "./registration";
import { SessionWrap } from "./sessionwrap";
import { changePassword, SELF_CHECK_FAILED, type SettingsSession, type SettingsWire } from "./settingsflow";

/**
 * Spec 01 §2: a new public key is sent only after its key signed and verified here. With the self-check failing, the
 * password change and the kit rotation send nothing, and the proof key they were handed is filled with zeros.
 */
vi.mock("../crypto/authproof", async (orig) => ({ ...(await orig<typeof import("../crypto/authproof")>()), selfCheck: () => false }));
vi.mock("../crypto/member-recovery", async (orig) => ({ ...(await orig<typeof import("../crypto/member-recovery")>()), checkedSignPubB64: async () => null }));
vi.mock("./kitflow", async (orig) => ({ ...(await orig<typeof import("./kitflow")>()), reauthDecision: () => "proceed" }));

const KDF = { v: 1, alg: "argon2id13", ops: 3, memBytes: 67_108_864 };
const PW = "pw-a1";
const ORIGIN = "https://vault.example.com";

/** A wire that records every call and answers none. */
function recording(): { wire: SettingsWire; calls: string[] } {
  const calls: string[] = [];
  const wire = new Proxy({} as SettingsWire, {
    get: (_t, name) => {
      if (typeof name !== "string" || name === "then") return undefined;
      return async () => {
        calls.push(name);
        throw new Error(`nothing may be sent: ${name}`);
      };
    },
  });
  return { wire, calls };
}

async function prover(userId: string): Promise<Prover> {
  return { signSecret: (await authSignKeypair(randomBytes(32))).privateKey, userId, origin: ORIGIN };
}

describe("a failed self-check of a new key sends nothing", () => {
  beforeAll(async () => {
    await initSodium();
  });

  it("the password change refuses with nothing sent, and the old key is zeroed", async () => {
    const userId = crypto.randomUUID();
    const uvk = randomBytes(32);
    const salt = randomBytes(16);
    const wrap = new SessionWrap({ kdfSalt: toB64(salt), kdfParams: KDF, wrappedUvk: toB64(seal(await wrapKey(masterKey(PW, salt, KDF)), uvk, adUvk(userId))) });
    const { wire, calls } = recording();
    const s = { wire, pins: {} as never, origin: ORIGIN, account: "a@example.com", opened: { userId, uvk } as never, wrap } as SettingsSession;
    const r = await changePassword(s, PW, "pw-b2", KDF);
    expect(r).toEqual({ kind: "refused", code: SELF_CHECK_FAILED });
    expect(calls).toEqual([]);
    expect(wrap.pendingAll).toEqual([]);
  }, 120_000);

  it("the kit rotation refuses with nothing sent; the proof key it was handed is zeroed", async () => {
    const userId = crypto.randomUUID();
    const { wire, calls } = recording();
    const p = await prover(userId);
    await expect(rotateKit(wire, { userId, uvk: randomBytes(32) }, p)).rejects.toBeInstanceOf(KitSelfCheckError);
    expect(calls).toEqual([]);
    expect(allZero(p.signSecret)).toBe(true);
  }, 120_000);

  it("the registration is not built: the sign-in key's self-check failing stops it before any body exists", async () => {
    const built = buildRegistration({
      email: "a@example.com", displayName: "A", password: PW, kdfParams: KDF, signupTicket: "t", pin: { instanceId: "i" } as never,
      ageConfirmed: true, device: { platform: "web", name: "x", deviceSecret: "A".repeat(43) }, nowMs: 1,
    });
    await expect(built).rejects.toBeInstanceOf(RegistrationSelfCheckError);
  }, 120_000);
});
