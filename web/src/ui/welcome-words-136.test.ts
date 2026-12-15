import { readFileSync } from "node:fs";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";
import { beforeAll, describe, expect, it } from "vitest";
import { ApiError } from "../api/client";
import { memoryStorage } from "../api/devicesecret";
import type { AccountStateResponseV2, NewDevice, SessionResponseV2 } from "../api/wire";
import type { WireApi } from "../api/wireclient";
import { WEAK_KDF_MESSAGE } from "../crypto/keys";
import { randomBytes } from "../crypto/provider";
import { initSodium } from "../crypto/sodium";
import { vector } from "../crypto/trust/vectors";
import type { StateWrite } from "../vault/accountdocstore";
import type { OpenedAccount } from "../vault/accountopen";
import { commitKitRecovery, type KitRecoveryWire, type KitVerified } from "../vault/kitflow";
import { PinStore } from "../vault/pinstore";
import { ESCROW_WRONG_FORM } from "../vault/settingsflow";
import { ESCROW_WRONG_FORM_TEXT, MAIL_UNAVAILABLE, SIGNIN_BACKOFF, SIGNUP_FULL } from "./copy";
import { writeSignupRecovery } from "./opensession";
import { kitCommitScreen, recordStepLine, refusalText } from "./Welcome";

/**
 * The Welcome screen's refusal lines in their approved words: the kit a server does not accept, the sign-up's recovery
 * choice not saved (refused), not known to be saved, or saved and not kept here, the sign-up refusals by code, the kit
 * recovery's ended ticket, and the fallback for a refusal with no line of its own.
 */
const here = dirname(fileURLToPath(import.meta.url));
const welcome = readFileSync(join(here, "Welcome.tsx"), "utf8");
const lit = (s: string) => s.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
const said = (code: string, status = 400) => refusalText(new ApiError(status, code, "the server's own words"));

const NOT_SAVED = "Your account was made, but andvari couldn't save your recovery choice to it yet. Try again.";
const NOT_KNOWN = "Your account was made, but andvari can't tell whether your recovery choice was saved to it. Try again.";
const NOT_KEPT = "Your account was made and your recovery choice was saved to it, but this browser couldn't store it. Try again.";
const TOO_LONG = "This recovery took too long, so nothing was sent. Start again with your kit.";
const REFUSED = "The server refused this, so nothing was changed.";

describe("Welcome's refusal lines", () => {
  it("a kit the server does not accept says so in the apps' words, with no placeholder mark", () => {
    const line = "This kit doesn't open an account on this server. It may be for another account, or a newer kit may have replaced it.";
    expect(welcome).toMatch(new RegExp(`verifyKit\\([\\s\\S]{0,600}case "invalid_credentials":\\s*setStep\\(\\{ kind: "input" \\}\\);\\s*setErr\\(${lit(JSON.stringify(line))}\\);\\s*return;`));
    expect(welcome).not.toContain("That kit doesn't open an account here.");
    expect(welcome).not.toContain("PLACEHOLDER");
  });

  it("the sign-up's record step draws the line of what its write answered, with no internal code", () => {
    expect(welcome).toContain("const kind = await writeSignupRecovery(ctx, opened, Date.now(), chosen.current, (w) => (seen.w = w));");
    expect(welcome).toContain("else setStep({ kind: \"record\", ...s, error: recordStepLine(told) });");
    expect(welcome).not.toContain("couldn't be saved to your account (");
  });

  it("the sign-up refusals the apps also answer read in the apps' words", () => {
    expect({
      signup_closed: said("signup_closed"),
      signup_full: said("signup_full"),
      invalid_email: said("invalid_email"),
      email_domain_blocked: said("email_domain_blocked"),
      age_confirm_required: said("age_confirm_required"),
      bad_code: said("bad_code"),
      bad_ticket: said("bad_ticket"),
      email_taken: said("email_taken", 409),
      signup_daily_max: said("signup_daily_max"),
    }).toEqual({
      signup_closed: "This server isn't taking new accounts right now.",
      signup_full: "Sign-up is full right now.",
      invalid_email: "That doesn't look like an email address.",
      email_domain_blocked: "This server doesn't take sign-ups from addresses at that email domain.",
      age_confirm_required: "To create an account, confirm that you are 13 or older.",
      bad_code: "That code didn't work. Check it, or send a new one. Codes last 15 minutes.",
      bad_ticket: "Your email check expired before the account was made (it lasts 30 minutes). Start again.",
      email_taken: "An account with this email address already exists. Sign in instead.",
      signup_daily_max: "This server has taken all the new accounts it can for today. Try again tomorrow.",
    });
  });

  it("the full sign-up's button keeps its label, which is not the refusal's sentence", () => {
    expect(welcome).toContain(`{create === "full" ? SIGNUP_FULL : CREATE_ACCOUNT_HERE}`);
    expect(said("signup_full")).not.toBe(SIGNUP_FULL);
  });

  it("the proof of work's refusals say andvari couldn't get ready, and the web's own four lines stay", () => {
    const pow = "andvari couldn't get ready to send the code. Try again.";
    expect({
      pow_required: said("pow_required"),
      bad_pow: said("bad_pow"),
      mail_unavailable: said("mail_unavailable", 503),
      rate_limited: said("rate_limited", 429),
      kdf_too_weak: said("kdf_too_weak"),
      escrow_wrong_form: said(ESCROW_WRONG_FORM),
    }).toEqual({
      pow_required: pow,
      bad_pow: pow,
      mail_unavailable: MAIL_UNAVAILABLE,
      rate_limited: SIGNIN_BACKOFF,
      kdf_too_weak: WEAK_KDF_MESSAGE,
      escrow_wrong_form: ESCROW_WRONG_FORM_TEXT,
    });
  });

  it("a refusal with no line of its own says nothing was changed, and never shows the server's code", () => {
    for (const status of [400, 403, 404, 409, 422]) {
      const text = said("a_code_with_no_line", status);
      expect(text, String(status)).toBe(REFUSED);
      expect(text, String(status)).not.toContain("a_code_with_no_line");
    }
  });
});

const U = "11111111-1111-4111-8111-111111111111";

/** The account state's server: [read] and [put] say how each request ends; a put that is taken stores the state. */
class StateServer {
  sealedState: string | null = null;
  seq = 0;
  taken = 0;
  read: () => void = () => {};
  put: () => void = () => {};
  afterTaken: () => void = () => {};
  async accountState(): Promise<AccountStateResponseV2> {
    this.read();
    return { sealedState: this.sealedState, seq: this.seq };
  }
  async putAccountState(sealedState: string, baseSeq: number): Promise<AccountStateResponseV2> {
    this.put();
    if (baseSeq !== this.seq) throw new ApiError(409, "stale_state", "x");
    this.sealedState = sealedState;
    this.seq++;
    this.taken++;
    this.afterTaken();
    return { sealedState, seq: this.seq };
  }
}

/** The record step's line for one sign-up write over [server] and [storage], through writeSignupRecovery's own road. */
async function recordLineOver(server: StateServer, storage = memoryStorage()): Promise<{ kind: string; line: string; taken: number }> {
  const opened = { userId: U, uvk: randomBytes(32) } as unknown as OpenedAccount;
  let told: StateWrite | null = null;
  const kind = await writeSignupRecovery({ wire: server as unknown as WireApi, storage }, opened, 1_763_164_800_000, undefined, (w) => (told = w));
  return { kind, line: recordStepLine(told), taken: server.taken };
}

describe("the sign-up's record step: each answer of the recovery choice's write has its own line", () => {
  beforeAll(async () => {
    await initSodium();
  });

  it("the write went out and no answer came: the line says andvari can't tell whether it was saved", async () => {
    const server = new StateServer();
    server.put = () => {
      throw new Error("no answer");
    };
    expect(await recordLineOver(server)).toEqual({ kind: "unknown", line: NOT_KNOWN, taken: 0 });
  });

  it("the write went out and the server answered a 5xx: the line says andvari can't tell whether it was saved", async () => {
    const server = new StateServer();
    server.put = () => {
      throw new ApiError(503, "unavailable", "x");
    };
    expect(await recordLineOver(server)).toEqual({ kind: "unknown", line: NOT_KNOWN, taken: 0 });
  });

  it("the server took the write and this browser's storage refused to keep it: the line says it was saved and not stored here", async () => {
    const server = new StateServer();
    const storage = memoryStorage();
    server.afterTaken = () => {
      storage.set = () => {
        throw new Error("QuotaExceededError");
      };
    };
    expect(await recordLineOver(server, storage)).toEqual({ kind: "unknown", line: NOT_KEPT, taken: 1 });
  });

  it("the server refused the write: the line says andvari couldn't save it", async () => {
    const server = new StateServer();
    server.put = () => {
      throw new ApiError(403, "forbidden", "x");
    };
    expect(await recordLineOver(server)).toEqual({ kind: "refused", line: NOT_SAVED, taken: 0 });
  });

  it("the stale answer kept coming back: the line says andvari couldn't save it", async () => {
    const server = new StateServer();
    server.put = () => {
      throw new ApiError(409, "stale_state", "x");
    };
    expect(await recordLineOver(server)).toEqual({ kind: "contended", line: NOT_SAVED, taken: 0 });
  });

  it("the read before the write failed, so nothing was sent: the line says andvari couldn't save it", async () => {
    const server = new StateServer();
    let puts = 0;
    server.read = () => {
      throw new Error("no answer");
    };
    server.put = () => void (puts += 1);
    expect({ ...(await recordLineOver(server)), puts }).toEqual({ kind: "unknown", line: NOT_SAVED, taken: 0, puts: 0 });
  });
});

const cards = vector("instancecard.json");
const BASE: string[] = cards.chains.find((c: { name: string }) => c.name === "base").cards.map((c: { frameB64: string }) => c.frameB64);
const ORIGIN = "https://vault.example.org";
const KDF = { v: 1, alg: "argon2id13", ops: 3, memBytes: 67_108_864 };

/** A kit's wire that counts each call; the commit is answered by [commit]. */
class KitWire implements KitRecoveryWire {
  calls: string[] = [];
  constructor(readonly commit: () => never) {}
  newDevice(name: string): NewDevice {
    return { platform: "web", name, deviceSecret: "A".repeat(43) };
  }
  async recoverySelfVerify(): Promise<never> {
    this.calls.push("verify");
    throw new Error("not on this road");
  }
  async recoverySelfCommit(): Promise<SessionResponseV2> {
    this.calls.push("commit");
    return this.commit();
  }
}

/** A checked kit as the kit check hands it on, with [ticketUntil] and [secret] as the road needs them. */
async function verifiedOn(pins: PinStore, ticketUntil: number, secret: Uint8Array): Promise<KitVerified> {
  return {
    email: "alice@example.com", userId: U, ticket: "BQUF".repeat(10) + "BQU", uvk: randomBytes(32), kitSignSecret: secret,
    endTicket: () => {}, ticketUntil, identityPub: randomBytes(32), pin: pins.pinFor(ORIGIN)!, accountId: "abcd-efgh",
  };
}

describe("the kit recovery's commit: the ticket's end has its own line, the server's refusal keeps the fallback", () => {
  let pins: PinStore;
  beforeAll(async () => {
    await initSodium();
    pins = new PinStore(memoryStorage(), async () => ({ cards: BASE.slice(0, 2), rotations: [] }), null);
    const g = await pins.begin(ORIGIN);
    if (g.kind !== "needs_trust_gate") throw new Error("gate");
    pins.confirmTrustGate(g.ticket);
  });

  const refused = () => {
    throw new Error("nothing may be sent");
  };

  for (const [what, until, secret] of [
    ["the ticket's timer zeroed the held key", () => Date.now() + 60_000, () => new Uint8Array(64)],
    ["the clock is past the ticket's end", () => Date.now() - 1, () => randomBytes(64)],
  ] as const) {
    it(`${what}: nothing is sent, and the line says the recovery took too long`, async () => {
      const wire = new KitWire(refused);
      const v = await verifiedOn(pins, until(), secret());
      const c = await commitKitRecovery({ wire, pins, origin: ORIGIN, verified: v, newPassword: "new horse battery", kdfParams: KDF, deviceName: "x" });
      if (c.kind === "recovered") throw new Error("recovered");
      expect({ kind: c.kind, calls: wire.calls, screen: kitCommitScreen(c) }).toEqual({ kind: "refused", calls: [], screen: { show: "form", err: TOO_LONG, endSession: false } });
    });
  }

  it("the server's own 401 invalid_ticket to a commit that was sent keeps the fallback, never the ticket's end", async () => {
    const wire = new KitWire(() => {
      throw new ApiError(401, "invalid_ticket", "the server's own words");
    });
    const v = await verifiedOn(pins, Date.now() + 60_000, randomBytes(64));
    const c = await commitKitRecovery({ wire, pins, origin: ORIGIN, verified: v, newPassword: "new horse battery", kdfParams: KDF, deviceName: "x" });
    if (c.kind === "recovered") throw new Error("recovered");
    expect({ kind: c.kind, calls: wire.calls, screen: kitCommitScreen(c) }).toEqual({ kind: "refused", calls: ["commit"], screen: { show: "form", err: REFUSED, endSession: false } });
  }, 60_000);
});
