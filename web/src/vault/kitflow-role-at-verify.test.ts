import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import { ApiClient } from "../api/client";
import { WireShapeError } from "../api/decode";
import { DeviceIdentity, memoryStorage } from "../api/devicesecret";
import { decodeRecoveryVerify, type RecoveryCommitRequestV2 } from "../api/wire";
import { BAD_RESPONSE, WireApi } from "../api/wireclient";
import { openUvk } from "../crypto/member-recovery";
import { initSodium } from "../crypto/sodium";
import { kitDisplayForm } from "../crypto/trust/recoverykit";
import { vector } from "../crypto/trust/vectors";
import { commitKitRecovery, type KitInput, parseKitInput, verifyKit } from "./kitflow";
import { PinStore, type WebPin } from "./pinstore";
import { buildRegistration, type Registration } from "./registration";

/**
 * Kit recovery on the web, at the answer of the kit's check (spec 03 section 12, row 32): the answer may carry the
 * account's role. A role that is there and is not "member" is the operator account's, which never recovers in a
 * browser: it is refused at that answer, before the kit opens anything and before any commit is sent, even where the
 * card this browser pinned does not name the account. An absent role is not taken as member: the road runs as before,
 * to the card's checks and the commit's own role. The check runs through the web's own client over a stubbed fetch, so
 * the requests asserted are the ones that would leave the browser.
 */
vi.mock("../crypto/member-recovery", async (orig) => {
  const real = await orig<typeof import("../crypto/member-recovery")>();
  return { ...real, openUvk: vi.fn(real.openUvk) };
});

const cards = vector("instancecard.json");
const base: string[] = cards.chains.find((c: { name: string }) => c.name === "base").cards.map((c: { frameB64: string }) => c.frameB64);
const ORIGIN = "https://vault.example.org";
const KDF = { v: 1, alg: "argon2id13", ops: 3, memBytes: 67_108_864 };
const EMAIL = "alice@example.com";
const D1 = "d0000000-0000-4000-8000-000000000001";
/** The prelogin's nonce and the kit's ticket: 32 bytes each, base64url. */
const NONCE = "BwcH".repeat(10) + "Bwc";
const TICKET = "BQUF".repeat(10) + "BQU";
const PRELOGIN = "POST /api/v1/auth/prelogin";
const VERIFY = "POST /api/v1/recovery/self/verify";
const COMMIT = "POST /api/v1/recovery/self/commit";

interface Answers {
  /** Fields added to (or replacing those of) the check's answer; a key left out is absent on the wire. */
  readonly verify?: Record<string, unknown>;
  /** The role the commit's session answers with. */
  readonly sessionRole?: string;
}

/** A server over a stubbed fetch for the kit's two phases; answers [reg]'s account, records every request. */
function serve(reg: Registration, answers: Answers = {}): string[] {
  const seen: string[] = [];
  const json = (body: unknown) => new Response(JSON.stringify(body), { status: 200, headers: { "Content-Type": "application/json" } });
  vi.stubGlobal(
    "fetch",
    vi.fn(async (url: string, init?: RequestInit) => {
      const route = `${init?.method ?? "GET"} ${new URL(url).pathname}`;
      seen.push(route);
      if (route === PRELOGIN) return json({ kdfSalt: "c2FsdHNhbHRzYWx0c2FsdA", kdfParams: KDF, nonce: NONCE, expiresAt: 1765200120000 });
      if (route === VERIFY) {
        const r = reg.request;
        return json({ recoveryTicket: TICKET, userId: reg.userId, recoveryWrappedUvk: r.memberRecovery.recoveryWrappedUvk, encryptedIdentitySeed: r.encryptedIdentitySeed, identityPub: r.identityPub, ...answers.verify });
      }
      if (route === COMMIT) {
        const req = JSON.parse(init!.body as string) as RecoveryCommitRequestV2;
        const r = reg.request;
        const accountKeys = {
          kdfSalt: req.newKdfSalt, kdfParams: req.newKdfParams, wrappedUvk: req.newWrappedUvk, encryptedIdentitySeed: r.encryptedIdentitySeed,
          identityPub: r.identityPub, recoveryConfirmed: false, personalWrap: r.personalWrap, genesis: r.genesis,
        };
        return json({ userId: reg.userId, deviceId: D1, accessToken: "acc", refreshToken: "ref", accountKeys, role: answers.sessionRole ?? "member", totpEnrolled: false, mustEnrollTotp: false, recoveryPieceId: "piece2" });
      }
      return new Response(JSON.stringify({ error: "not_found" }), { status: 404, headers: { "Content-Type": "application/json" } });
    }),
  );
  return seen;
}

const wireApi = () => new WireApi(new ApiClient("http://server", null), new DeviceIdentity(memoryStorage()));
const zero = (b: Uint8Array) => b.every((x) => x === 0);

function typedKit(reg: Registration): KitInput & { readonly kind: "typed" } {
  const input = parseKitInput(kitDisplayForm(reg.recoverySecret), EMAIL);
  if (input.kind !== "typed") throw new Error(input.kind);
  return input;
}

describe("kit recovery: the role the kit check's answer carries", () => {
  let pins: PinStore;
  let pin: WebPin;
  let reg: Registration;

  beforeAll(async () => {
    await initSodium();
    pins = new PinStore(memoryStorage(), async () => ({ cards: base.slice(0, 2), rotations: [] }), null);
    const g = await pins.begin(ORIGIN);
    if (g.kind !== "needs_trust_gate") throw new Error("gate");
    pins.confirmTrustGate(g.ticket);
    pin = pins.pinFor(ORIGIN)!;
    reg = await buildRegistration({
      email: EMAIL, displayName: "Alice", password: "correct horse", kdfParams: KDF, signupTicket: "t", pin, ageConfirmed: true,
      device: { platform: "web", name: "x", deviceSecret: "A".repeat(43) }, nowMs: 1763164800000,
    });
    // The account is a member's as far as this browser knows: the card it pinned names another account as the operator.
    expect(pin.operator).not.toBe(reg.userId);
  }, 60_000);

  beforeEach(() => {
    vi.mocked(openUvk).mockClear();
  });
  afterEach(() => vi.unstubAllGlobals());

  it("the answer's role is read as served: absent stays absent and is never member; a role that is not a string refuses the answer", () => {
    const answer = { recoveryTicket: TICKET, userId: "0f8e2c1a-3b4d-4e5f-8a9b-0c1d2e3f4a5b", recoveryWrappedUvk: "AQEAAA", encryptedIdentitySeed: "AQEAAA", identityPub: "dmn5TI1-jtERdRVMZoWG5QFr3LXPGreVJcHDayMnGio" };
    const absent = decodeRecoveryVerify(answer);
    expect(absent.role).toBeUndefined();
    expect("role" in absent).toBe(false);
    for (const role of ["operator", "member", "admin", ""]) expect(decodeRecoveryVerify({ ...answer, role }).role, role).toBe(role);
    for (const role of [null, 1, true, {}, ["member"]]) {
      let field: string | null = null;
      try {
        decodeRecoveryVerify({ ...answer, role } as never);
      } catch (e) {
        field = e instanceof WireShapeError ? e.field : "not a wire refusal";
      }
      expect(field, JSON.stringify(role)).toBe("role");
    }
  });

  it("a role-only operator is refused at the check's answer: the kit opens nothing and no commit is sent", async () => {
    for (const role of ["operator", "admin", "Member", "", " member"]) {
      const seen = serve(reg, { verify: { role } });
      const input = typedKit(reg);
      const r = await verifyKit({ wire: wireApi(), pins, origin: ORIGIN, input, knownIdentityPub: () => null });
      expect(r, JSON.stringify(role)).toEqual({ kind: "operator" });
      expect(openUvk, JSON.stringify(role)).not.toHaveBeenCalled();
      expect(seen, JSON.stringify(role)).toEqual([PRELOGIN, VERIFY]);
      // Nothing is kept: the kit typed is wiped, as on every way out of the check.
      expect(zero(input.secret), JSON.stringify(role)).toBe(true);
      vi.unstubAllGlobals();
    }
  }, 60_000);

  it("a role that is not a string is a malformed answer: refused before the kit opens anything, and nothing is sent after it", async () => {
    for (const role of [null, 1]) {
      const seen = serve(reg, { verify: { role } });
      const r = await verifyKit({ wire: wireApi(), pins, origin: ORIGIN, input: typedKit(reg), knownIdentityPub: () => null });
      expect(r.kind, JSON.stringify(role)).toBe("refused");
      if (r.kind === "refused") expect(r.error.code, JSON.stringify(role)).toBe(BAD_RESPONSE);
      expect(openUvk, JSON.stringify(role)).not.toHaveBeenCalled();
      expect(seen, JSON.stringify(role)).toEqual([PRELOGIN, VERIFY]);
      vi.unstubAllGlobals();
    }
  }, 60_000);

  it("control: the role member runs as before: the kit opens the account, the commit is sent and the account opens", async () => {
    const seen = serve(reg, { verify: { role: "member" } });
    const wire = wireApi();
    const v = await verifyKit({ wire, pins, origin: ORIGIN, input: typedKit(reg), knownIdentityPub: () => null });
    expect(v.kind).toBe("verified");
    if (v.kind !== "verified") return;
    expect(openUvk).toHaveBeenCalledTimes(1);
    expect(seen).toEqual([PRELOGIN, VERIFY]);
    const c = await commitKitRecovery({ wire, pins, origin: ORIGIN, verified: v.verified, newPassword: "new horse battery", kdfParams: KDF, deviceName: "x" });
    expect(c.kind).toBe("recovered");
    expect(seen).toEqual([PRELOGIN, VERIFY, COMMIT]);
  }, 60_000);

  it("control: an absent role runs as before: the kit opens the account, and the commit's own role still decides", async () => {
    for (const sessionRole of ["member", "operator"] as const) {
      const seen = serve(reg, { sessionRole });
      const wire = wireApi();
      const v = await verifyKit({ wire, pins, origin: ORIGIN, input: typedKit(reg), knownIdentityPub: () => null });
      expect(v.kind, sessionRole).toBe("verified");
      if (v.kind !== "verified") return;
      expect(openUvk, sessionRole).toHaveBeenCalledTimes(1);
      const c = await commitKitRecovery({ wire, pins, origin: ORIGIN, verified: v.verified, newPassword: "new horse battery", kdfParams: KDF, deviceName: "x" });
      // The backstop after the commit: an operator session is never opened here, and the UVK is wiped.
      if (sessionRole === "operator") {
        expect(c).toEqual({ kind: "operator" });
        expect(zero(v.verified.uvk)).toBe(true);
      } else {
        expect(c.kind).toBe("recovered");
      }
      expect(seen, sessionRole).toEqual([PRELOGIN, VERIFY, COMMIT]);
      vi.mocked(openUvk).mockClear();
      vi.unstubAllGlobals();
    }
  }, 120_000);

  it("control: the account the pinned card names as the operator is refused at the answer as before, whatever role it carries", async () => {
    for (const verify of [{}, { role: "member" }, { role: "operator" }]) {
      const seen = serve(reg, { verify: { ...verify, userId: pin.operator } });
      const r = await verifyKit({ wire: wireApi(), pins, origin: ORIGIN, input: typedKit(reg), knownIdentityPub: () => null });
      expect(r, JSON.stringify(verify)).toEqual({ kind: "operator" });
      expect(openUvk, JSON.stringify(verify)).not.toHaveBeenCalled();
      expect(seen, JSON.stringify(verify)).toEqual([PRELOGIN, VERIFY]);
      vi.unstubAllGlobals();
    }
  }, 60_000);
});
