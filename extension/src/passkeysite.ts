/**
 * A page's passkey request as the worker takes it (spec 08 section 4.3), decided from the request and the
 * browser-set sender alone: nothing here reads the vault, so the answer is the same locked or unlocked.
 *
 * - The site is the host of the browser-set `sender.origin` of the frame that asked, never the page's rpId and never
 *   `sender.url`. A sender with no origin is not taken (Firefox sets it from 126; the build requires 140).
 * - Secure origins only: https, with a host name (no IP address, no opaque "null" origin, no plain http, localhost
 *   over http included).
 * - The page's rpId (or, when it names none, the site) is taken only when it is that host or a registrable suffix of
 *   it: a lower-case ASCII host name, not an IP address, and never a public suffix itself (the extension's PSL),
 *   as Android's CallerOrigin.validRpId.
 * - A create that offers no ES256 is not taken (an authenticator that cannot make that kind declines it).
 * - The person is asked for the master password (verification) unless the site discourages it: "required",
 *   "preferred", no value and any other value alike (WebAuthn's default is "preferred").
 *
 * Chrome-free, so it is node-importable.
 */
import { pslResolve } from "./psl.ts";
import { b64Encode, b64Strict } from "./statement.ts";
import { shownName } from "./itemtext.ts";
import { ALG_ES256, MAX_USER_HANDLE, type PublicKeyCredentialParam } from "./passkey.ts";

/** The browser-set sender fields read here (chrome.runtime.MessageSender). */
export type SenderLike = {
  tab?: { id?: number; url?: string; windowId?: number };
  frameId?: number;
  documentId?: string;
  origin?: string;
};

/** Where a request came from: the browser's own names for the document that asked. */
export type RequestPlace = { tabId: number; frameId: number; documentId: string | null; windowId: number | null; origin: string };

/** A request the worker took. */
export type SiteRequest = {
  kind: "create" | "get";
  /** The browser-set origin of the frame that asked. */
  origin: string;
  /** Its host, in the form the prompt names (PromptCall.site). */
  site: string;
  /** The checked rpId. */
  rpId: string;
  challenge: Uint8Array;
  /** Whether the site asks for verification (anything but "discouraged"). */
  uvWanted: boolean;
  /** How long the request may wait, in milliseconds (the page's timeout, bounded). */
  timeoutMs: number;
  /** clientDataJSON's crossOrigin and topOrigin (topOrigin only for a cross-origin frame whose top is known). */
  crossOrigin: boolean;
  topOrigin: string | null;
  place: RequestPlace;
  create: {
    rpName: string | null;
    userHandle: Uint8Array;
    userName: string;
    userDisplayName: string | null;
    pubKeyCredParams: PublicKeyCredentialParam[];
    excludeCredentials: Uint8Array[];
  } | null;
  get: { allowCredentials: Uint8Array[] } | null;
};

/** The bounds of a request's wait: WebAuthn's timeout is a hint, so it is held inside these. */
export const REQUEST_WAIT_MIN_MS = 30_000;
export const REQUEST_WAIT_MAX_MS = 600_000;
export const REQUEST_WAIT_DEFAULT_MS = 300_000;
/** The most credential ids a request's exclude or allow list may name, and the longest text taken. */
export const MAX_LISTED_IDS = 256;
export const MAX_TEXT = 4096;
export const MAX_CHALLENGE = 4096;

const HOST_CHARS = /^[a-z0-9.-]+$/;

/** Android's CallerOrigin.validRpId: a lower-case ASCII host name, not an IP address, registrable by the PSL. */
export function validRpId(rpId: string): boolean {
  if (rpId === "" || rpId.length > 253 || !HOST_CHARS.test(rpId)) return false;
  const labels = rpId.split(".");
  if (labels.some((l) => l === "" || l.length > 63 || l.startsWith("-") || l.endsWith("-"))) return false;
  if (/^[0-9]+$/.test(labels[labels.length - 1]!)) return false;
  return pslResolve(rpId).kind === "registrable";
}

/** [origin] when it is an https origin with a host name, as the browser sets it, with that host; else null. */
export function secureOrigin(origin: unknown): { origin: string; host: string } | null {
  if (typeof origin !== "string") return null;
  let u: URL;
  try {
    u = new URL(origin);
  } catch {
    return null;
  }
  if (u.protocol !== "https:" || u.origin !== origin || u.username !== "" || u.password !== "") return null;
  const host = u.hostname;
  if (!HOST_CHARS.test(host) || /^[0-9.]+$/.test(host)) return null;
  return { origin, host };
}

/** The web origin of a top frame's address, or null. */
function topOriginOf(url: unknown): string | null {
  if (typeof url !== "string") return null;
  try {
    const u = new URL(url);
    return u.protocol === "https:" || u.protocol === "http:" ? u.origin : null;
  } catch {
    return null;
  }
}

const textOrNull = (v: unknown): string | null | false => (v === null || v === undefined ? null : typeof v === "string" && v.length <= MAX_TEXT ? v : false);

function bytes(v: unknown, max: number): Uint8Array | null {
  if (typeof v !== "string") return null;
  const b = b64Strict(v);
  return b === null || b.length < 1 || b.length > max ? null : b;
}

function idList(v: unknown): Uint8Array[] | null {
  if (!Array.isArray(v) || v.length > MAX_LISTED_IDS) return null;
  const out: Uint8Array[] = [];
  for (const x of v) {
    const b = bytes(x, 1023);
    if (b === null) return null;
    out.push(b);
  }
  return out;
}

function waitOf(t: unknown): number {
  if (typeof t !== "number" || !Number.isFinite(t) || t <= 0) return REQUEST_WAIT_DEFAULT_MS;
  return Math.min(REQUEST_WAIT_MAX_MS, Math.max(REQUEST_WAIT_MIN_MS, Math.floor(t)));
}

/**
 * The request the worker takes, or null when it is not taken (it then goes on to the browser's own function): a
 * sender with no tab, frame or origin, an origin that is not secure, an rpId that is not the site's, options that are
 * not a request, or a create with no ES256.
 */
export function siteRequestOf(kind: unknown, options: unknown, sender: SenderLike | undefined): SiteRequest | null {
  if (kind !== "create" && kind !== "get") return null;
  const tabId = sender?.tab?.id;
  const frameId = sender?.frameId;
  if (typeof tabId !== "number" || typeof frameId !== "number") return null;
  const so = secureOrigin(sender?.origin);
  if (so === null) return null;
  if (options === null || typeof options !== "object" || Array.isArray(options)) return null;
  const o = options as Record<string, unknown>;
  const named = textOrNull(o.rpId);
  if (named === false) return null;
  const rpId = named ?? so.host;
  if (!validRpId(rpId) || !(so.host === rpId || so.host.endsWith("." + rpId))) return null;
  const challenge = bytes(o.challenge, MAX_CHALLENGE);
  if (challenge === null) return null;
  const uv = textOrNull(o.userVerification);
  if (uv === false) return null;
  const top = frameId === 0 ? so.origin : topOriginOf(sender?.tab?.url);
  const crossOrigin = frameId !== 0 && top !== so.origin;
  const documentId = typeof sender?.documentId === "string" && sender.documentId !== "" ? sender.documentId : null;
  const windowId = typeof sender?.tab?.windowId === "number" ? sender.tab.windowId : null;
  const base = {
    kind,
    origin: so.origin,
    site: so.host,
    rpId,
    challenge,
    uvWanted: uv !== "discouraged",
    timeoutMs: waitOf(o.timeout),
    crossOrigin,
    topOrigin: crossOrigin ? top : null,
    place: { tabId, frameId, documentId, windowId, origin: so.origin },
  } as const;
  if (kind === "get") {
    const allowCredentials = idList(o.allowCredentials ?? []);
    if (allowCredentials === null) return null;
    return { ...base, create: null, get: { allowCredentials } };
  }
  const rpName = textOrNull(o.rpName);
  const userName = o.userName;
  const userDisplayName = textOrNull(o.userDisplayName);
  const userHandle = bytes(o.userId, MAX_USER_HANDLE);
  const excludeCredentials = idList(o.excludeCredentials ?? []);
  if (rpName === false || userDisplayName === false || typeof userName !== "string" || userName.length > MAX_TEXT) return null;
  if (userHandle === null || excludeCredentials === null || !Array.isArray(o.pubKeyCredParams) || o.pubKeyCredParams.length > 64) return null;
  const pubKeyCredParams: PublicKeyCredentialParam[] = [];
  for (const p of o.pubKeyCredParams as unknown[]) {
    if (p === null || typeof p !== "object") return null;
    const { type, alg } = p as Record<string, unknown>;
    if (typeof type !== "string" || typeof alg !== "number") return null;
    pubKeyCredParams.push({ type, alg });
  }
  if (!pubKeyCredParams.some((p) => p.type === "public-key" && p.alg === ALG_ES256)) return null;
  return { ...base, create: { rpName, userHandle, userName, userDisplayName, pubKeyCredParams, excludeCredentials }, get: null };
}

/** The exact clientDataJSON bytes of [req] (WebAuthn's member order); the credential's hash is of these bytes. */
export function clientDataJsonOf(req: SiteRequest): Uint8Array {
  const cd: Record<string, unknown> = {
    type: req.kind === "create" ? "webauthn.create" : "webauthn.get",
    challenge: b64Encode(req.challenge),
    origin: req.origin,
    crossOrigin: req.crossOrigin,
  };
  if (req.topOrigin !== null) cd.topOrigin = req.topOrigin;
  return new TextEncoder().encode(JSON.stringify(cd));
}

/** A name the page or a stored passkey gave, as the prompt draws it: one safe line of its NFKC fold. */
export function promptLine(raw: string): string {
  return shownName(raw.normalize("NFKC"));
}
