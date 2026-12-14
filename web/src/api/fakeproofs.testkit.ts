import { LOGIN, NONCE_BYTES, PROOF_HEADER, proofMessage, RECOVERY_COMMIT, RECOVERY_VERIFY } from "../crypto/authproof";
import { emailNorm } from "../crypto/trust/grammar";
import { fromB64, toB64, utf8 } from "../crypto/bytes";
import { authSignKeypair, type KdfParams, masterKey } from "../crypto/keys";
import { randomBytes, signDetached, signVerifyDetached } from "../crypto/provider";

/**
 * The server's side of a signed proof, for every fake server of the web tests (the twin of the shared code's fake
 * proofs): row 94 hands out single-use nonces per purpose; a proved call is checked the way the server checks it, over
 * the exact bytes sent, against the public key the account holds; and a body naming an old sign-in key at any depth is
 * refused before anything else. Nothing here is a product path.
 */

/** The old sign-in key fields a body may never carry, null included. */
export const OLD_KEY_FIELDS: readonly string[] = ["authKey", "newAuthKey", "recoveryAuthKey", "currentAuthKey"];

/** True when [v] names one of {@link OLD_KEY_FIELDS} at any depth, whatever its value. */
export function namesOldKey(v: unknown): boolean {
  if (Array.isArray(v)) return v.some(namesOldKey);
  if (v === null || typeof v !== "object") return false;
  return Object.entries(v as Record<string, unknown>).some(([k, x]) => OLD_KEY_FIELDS.includes(k) || namesOldKey(x));
}

/** The public sign-in key the account holds for [password] under [kdfSalt] and [kdfParams]. */
export async function signPubFor(password: string, kdfSalt: string, kdfParams: KdfParams): Promise<Uint8Array> {
  const mk = masterKey(password, fromB64(kdfSalt), kdfParams);
  try {
    const kp = await authSignKeypair(mk);
    kp.privateKey.fill(0);
    return kp.publicKey;
  } finally {
    mk.fill(0);
  }
}

/**
 * For a fake that is handed the proof key itself (a stand-in for the wire, below the HTTP layer): whether
 * [signSecret] signs for [pub]. A zeroed or malformed secret signs for nothing.
 */
export function signsFor(signSecret: Uint8Array, pub: Uint8Array): boolean {
  const m = utf8("fake proof check");
  try {
    return signVerifyDetached(pub, signDetached(signSecret, m), m);
  } catch {
    return false;
  }
}

export type ProofVerdict = { readonly ok: true } | { readonly ok: false; readonly status: number; readonly error: string };

const headerOf = (init: RequestInit, name: string): string | undefined => {
  const h = init.headers;
  if (h === undefined) return undefined;
  if (h instanceof Headers) return h.get(name) ?? undefined;
  if (Array.isArray(h)) return h.find(([k]) => k.toLowerCase() === name.toLowerCase())?.[1];
  const rec = h as Record<string, string>;
  return Object.entries(rec).find(([k]) => k.toLowerCase() === name.toLowerCase())?.[1];
};

export class FakeProofs {
  /** Every purpose a nonce was asked for, in order. */
  readonly issued: string[] = [];
  /** Every proof that verified, by purpose, in order. */
  readonly accepted: string[] = [];
  private readonly live = new Map<string, string>();

  constructor(
    readonly origin: string,
    readonly subject: string,
    /** The account's public sign-in key; a password change sets the new one. */
    public pub: Uint8Array,
  ) {}

  /** Row 94: a fresh 32-byte nonce for the body's purpose, single use. */
  challenge(init: RequestInit): Response {
    const body = typeof init.body === "string" ? (JSON.parse(init.body) as { purpose?: unknown }) : null;
    if (body === null || typeof body.purpose !== "string") return json(400, { error: "bad_request", message: "no" });
    const nonce = toB64(randomBytes(NONCE_BYTES));
    this.live.set(nonce, body.purpose);
    this.issued.push(body.purpose);
    return json(200, { nonce, expiresAt: 4_102_444_800_000 });
  }

  /**
   * The server's check of a proved call on [method] [path]: an old key named anywhere in the body is refused as the
   * route refuses it ([oldKeyStatus], `403 reauth_failed` on a re-authenticated route); then the header, its nonce
   * live for `reauth|METHOD|path` and spent, and the signature over M built from the exact bytes sent.
   */
  check(method: string, path: string, init: RequestInit, oldKeyStatus: { status: number; error: string } = { status: 403, error: "reauth_failed" }): ProofVerdict {
    const text = typeof init.body === "string" ? init.body : "";
    let parsed: unknown = null;
    try {
      parsed = text === "" ? null : JSON.parse(text);
    } catch {
      return { ok: false, status: 400, error: "bad_request" };
    }
    if (namesOldKey(parsed)) return { ok: false, ...oldKeyStatus };
    const h = headerOf(init, PROOF_HEADER);
    if (h === undefined) return { ok: false, status: 403, error: "reauth_required" };
    const [n, sig] = h.split(".");
    const purpose = `reauth|${method}|${path}`;
    if (n === undefined || sig === undefined || this.live.get(n) !== purpose) return { ok: false, status: 403, error: "reauth_failed" };
    this.live.delete(n);
    const m = proofMessage(purpose, this.origin, this.subject, fromB64(n), utf8(text));
    if (!signVerifyDetached(this.pub, fromB64(sig), m)) return { ok: false, status: 403, error: "reauth_failed" };
    this.accepted.push(purpose);
    return { ok: true };
  }
}

/**
 * The prelogin nonces a fake hands out, each bound to the purpose it was asked for. As the server's ProofNonces.take, a
 * check takes the nonce out first, whatever purpose it names, and then lets it count only for its own purpose.
 */
class PurposeNonces {
  private readonly live = new Map<string, string>();

  issue(purpose: string): string {
    const nonce = toB64(randomBytes(NONCE_BYTES));
    this.live.set(nonce, purpose);
    return nonce;
  }

  /** Spends [nonce]: true only when it was live and asked for [purpose]. */
  take(nonce: string, purpose: string): boolean {
    const asked = this.live.get(nonce);
    this.live.delete(nonce);
    return asked === purpose;
  }
}

/**
 * The server's side of the signed sign-in, for the stand-in servers of the screen tests: every prelogin answer carries
 * a fresh single-use 32-byte nonce bound to its purpose, and a login is let through only when its proof spends a live
 * nonce asked for a login, names the address the body names, and verifies over the exact bytes sent against the
 * account's public sign-in key.
 */
export class FakeLoginProofs {
  /** Every login whose proof verified, by the address it names, in order. */
  readonly accepted: string[] = [];
  private readonly live = new PurposeNonces();

  constructor(readonly origin: string) {}

  /** [kdf] as a prelogin answers it: with a fresh nonce, live for one check of [purpose] (a login unless named). */
  prelogin<T extends object>(kdf: T, purpose: string = LOGIN): T & { nonce: string; expiresAt: number } {
    return { ...kdf, nonce: this.live.issue(purpose), expiresAt: 4_102_444_800_000 };
  }

  /**
   * The server's check of a login: no old sign-in key at any depth; then the header, its nonce live and spent, and the
   * signature over M (purpose login, the body's address as the subject) against [pub]. A null [pub] (no account to
   * sign for) refuses every login.
   */
  checkLogin(init: RequestInit | undefined, pub: Uint8Array | null): ProofVerdict {
    const text = typeof init?.body === "string" ? init.body : "";
    let parsed: { email?: unknown } | null = null;
    try {
      parsed = text === "" ? null : (JSON.parse(text) as { email?: unknown });
    } catch {
      return { ok: false, status: 400, error: "bad_request" };
    }
    if (parsed === null || namesOldKey(parsed)) return { ok: false, status: 400, error: "bad_request" };
    const subject = typeof parsed.email === "string" ? emailNorm(parsed.email) : null;
    const h = init === undefined ? undefined : headerOf(init, PROOF_HEADER);
    if (subject === null || h === undefined) return { ok: false, status: 401, error: "invalid_credentials" };
    const [n, sig] = h.split(".");
    if (n === undefined || sig === undefined || !this.live.take(n, LOGIN)) return { ok: false, status: 401, error: "invalid_credentials" };
    try {
      if (pub === null || !signVerifyDetached(pub, fromB64(sig), proofMessage(LOGIN, this.origin, subject, fromB64(n), utf8(text)))) {
        return { ok: false, status: 401, error: "invalid_credentials" };
      }
    } catch {
      return { ok: false, status: 401, error: "invalid_credentials" };
    }
    this.accepted.push(subject);
    return { ok: true };
  }
}

/**
 * The server's side of the kit's proofs (rows 32 and 33): a prelogin of purpose `recovery-verify` answers a fresh
 * single-use nonce; the check is let through only when the kit's key signs over it for the body's address; the commit
 * only when the same kit's key signs for the address over the ticket's own 32 bytes, once: the first commit that names
 * a ticket spends it, as the server's ticket store takes it. No old key at any depth.
 */
export class FakeKitProofs {
  /** Every proof that verified, by purpose, in order. */
  readonly accepted: string[] = [];
  private readonly live = new PurposeNonces();
  private readonly spentTickets = new Set<string>();

  constructor(readonly origin: string) {}

  /** [kdf] as a prelogin answers it: with a fresh nonce, live for one check of [purpose] (the kit's unless named). */
  prelogin<T extends object>(kdf: T, purpose: string = RECOVERY_VERIFY): T & { nonce: string; expiresAt: number } {
    return { ...kdf, nonce: this.live.issue(purpose), expiresAt: 4_102_444_800_000 };
  }

  /** Row 32: refused `401 invalid_credentials` unless the kit's [pub] signed a live nonce, asked for the kit's check, for the body's address. */
  checkVerify(init: RequestInit | undefined, pub: Uint8Array | null): ProofVerdict {
    return this.check(init, RECOVERY_VERIFY, pub, (n) => this.live.take(n, RECOVERY_VERIFY), "invalid_credentials", (b) => (typeof b.email === "string" ? emailNorm(b.email) : null));
  }

  /** Row 33: refused `401 invalid_ticket` unless the kit's [pub] signed for [subject] over the body's ticket, not yet spent. */
  checkCommit(init: RequestInit | undefined, subject: string, pub: Uint8Array | null): ProofVerdict {
    let ticket: unknown = null;
    const spend = (n: string): boolean => {
      if (n !== ticket || this.spentTickets.has(n)) return false;
      this.spentTickets.add(n);
      return true;
    };
    return this.check(init, RECOVERY_COMMIT, pub, spend, "invalid_ticket", (b) => {
      ticket = b.recoveryTicket;
      return subject;
    });
  }

  private check(init: RequestInit | undefined, purpose: string, pub: Uint8Array | null, nonceOk: (n: string) => boolean, refusal: string, subjectOf: (b: Record<string, unknown>) => string | null): ProofVerdict {
    const text = typeof init?.body === "string" ? init.body : "";
    let parsed: Record<string, unknown> | null = null;
    try {
      parsed = text === "" ? null : (JSON.parse(text) as Record<string, unknown>);
    } catch {
      return { ok: false, status: 400, error: "bad_request" };
    }
    if (parsed === null || namesOldKey(parsed)) return { ok: false, status: 400, error: "bad_request" };
    const subject = subjectOf(parsed);
    const h = init === undefined ? undefined : headerOf(init, PROOF_HEADER);
    if (subject === null || h === undefined) return { ok: false, status: 401, error: refusal };
    const [n, sig] = h.split(".");
    if (n === undefined || sig === undefined || !nonceOk(n)) return { ok: false, status: 401, error: refusal };
    try {
      if (pub === null || !signVerifyDetached(pub, fromB64(sig), proofMessage(purpose, this.origin, subject, fromB64(n), utf8(text)))) {
        return { ok: false, status: 401, error: refusal };
      }
    } catch {
      return { ok: false, status: 401, error: refusal };
    }
    this.accepted.push(purpose);
    return { ok: true };
  }
}

function json(status: number, body: unknown): Response {
  return new Response(JSON.stringify(body), { status, headers: { "Content-Type": "application/json" } });
}
