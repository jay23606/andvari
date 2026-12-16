/**
 * The passkey page script's logic. passkey-page.ts runs it in the page's own world (registered with world "MAIN",
 * document_start, before any of the page's scripts), and only when the build's passkey switch is on (passkeyflag.ts).
 *
 * It wraps navigator.credentials.create and .get on CredentialsContainer.prototype, keeping the browser's own
 * functions. A request with a publicKey member and no other kind (no password, federated, otp, identity or digital) and
 * without mediation "conditional" is asked of the extension through the relay (passkey-relay.ts); everything else
 * goes to the browser's own function at once, with `this` and the arguments untouched.
 *
 * The options of a request that goes to the relay are read once each, on this side (the members a passkey request
 * needs, nothing else), and sent as text: the worker never reads the page's objects, and a getter the page wrote runs
 * at most once here. The page's signal is read once too.
 *
 * The answers: "taken" (andvari's own prompt has the request: the page script stops its own wait and waits for the
 * end), a credential (built on the page's own PublicKeyCredential and response prototypes), a refusal (a DOMException,
 * NotAllowedError or InvalidStateError, nothing handed on), or "not mine". "Not mine", any other answer, an error, or no
 * first answer within RELAY_TIMEOUT_MS end the same way: the browser's own function is called with the original `this`
 * and arguments (the page's signal included), and its promise is the page's (with no first answer in time, the relay is
 * told first, as for an abort, so the extension opens no prompt for it); after "taken" that hand-on first waits,
 * a short bounded while, for the page's document to have the focus back (andvari's window had it). A late answer after
 * the end is dropped. An abort of the page's signal rejects the request with the signal's reason, hands nothing on and
 * tells the relay, which ends the request in the worker.
 *
 * The channel to the relay is a MessageChannel whose far port is handed over once, at document_start, in a cancelable
 * event the relay takes (it cancels it and stops it there): no page script has run yet, so none can listen, and the
 * port that answers the page script is held by the relay alone. A port the page offers later is not taken, and the
 * page script reads nothing from the window. If the relay did not take the port, the page script wraps nothing.
 * Everything the wrapper needs (the channel's post, the timers, Reflect.apply, Promise, the byte and object helpers) is
 * taken at install, so a page that replaces them later does not reach the channel. The wrappers carry no own property
 * but their name and length: what stays detectable is said in spec 08 section 4.3.
 */

import { PORT_EVENT, RELAY_TIMEOUT_MS, type PasskeyAsk, type WireCreateOptions, type WireGetOptions } from "./passkeywire.ts";

export { PORT_EVENT };

/** Members of CredentialCreationOptions / CredentialRequestOptions that name a credential kind other than publicKey. */
const OTHER_KINDS = ["password", "federated", "otp", "identity", "digital"] as const;

/** How long a hand-on after "taken" waits for the page's document to have the focus back. */
export const FOCUS_WAIT_MS = 1000;
const FOCUS_STEP_MS = 50;

/** The publicKey member of [options] when it is a publicKey request the extension may be asked about, else null.
 *  Each member is read once. */
function publicKeyOf(options: unknown): Record<string, unknown> | null {
  if (options === null || typeof options !== "object") return null;
  const o = options as Record<string, unknown>;
  const publicKey = o.publicKey;
  if (publicKey === null || typeof publicKey !== "object") return null;
  for (const k of OTHER_KINDS) if (o[k] !== undefined) return null;
  return o.mediation === "conditional" ? null : (publicKey as Record<string, unknown>);
}

/** True when [options] is a publicKey request the extension may be asked about. */
export function routesToRelay(options: unknown): boolean {
  return publicKeyOf(options) !== null;
}

type Fn = (...args: unknown[]) => unknown;
/** What the page script takes from the page's world: globalThis in a browser, a stand-in in the tests. */
export type PageGlobals = {
  window: { dispatchEvent(e: Event): boolean };
  CredentialsContainer?: { prototype: object };
  MessageChannel: typeof MessageChannel;
  MessageEvent: typeof MessageEvent;
  setTimeout: (f: () => void, ms: number) => unknown;
  clearTimeout: (t: never) => void;
  PublicKeyCredential?: { prototype: object };
  AuthenticatorAttestationResponse?: { prototype: object };
  AuthenticatorAssertionResponse?: { prototype: object };
  DOMException?: typeof DOMException;
  document?: { hasFocus?: () => boolean };
};

const B64URL = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_";

/** The helpers the wrapper uses, taken once at install. */
type Kit = {
  U8: Uint8ArrayConstructor;
  AB: ArrayBufferConstructor;
  isView: (v: unknown) => boolean;
  isArray: (v: unknown) => boolean;
  create: (proto: object | null) => object;
  define: (o: object, k: PropertyKey, d: PropertyDescriptor) => object;
  parse: (s: string) => unknown;
  stringify: (v: unknown) => string;
};

function kitNow(): Kit {
  return {
    U8: Uint8Array,
    AB: ArrayBuffer,
    isView: ArrayBuffer.isView,
    isArray: Array.isArray,
    create: Object.create,
    define: Object.defineProperty,
    parse: JSON.parse,
    stringify: JSON.stringify,
  };
}

/** A copy of the bytes of [v] (an ArrayBuffer or a view of one), or null. */
function bytesOf(v: unknown, k: Kit): Uint8Array | null {
  if (v instanceof k.AB) return new k.U8(v as ArrayBuffer).slice();
  if (k.isView(v)) {
    const view = v as ArrayBufferView;
    return new k.U8(view.buffer, view.byteOffset, view.byteLength).slice();
  }
  return null;
}

/** Unpadded base64url of [bytes]. */
function b64u(bytes: Uint8Array): string {
  let out = "";
  let i = 0;
  for (; i + 2 < bytes.length; i += 3) {
    const n = (bytes[i]! << 16) | (bytes[i + 1]! << 8) | bytes[i + 2]!;
    out += B64URL[(n >> 18) & 63]! + B64URL[(n >> 12) & 63]! + B64URL[(n >> 6) & 63]! + B64URL[n & 63]!;
  }
  const rest = bytes.length - i;
  if (rest === 1) {
    const n = bytes[i]! << 16;
    out += B64URL[(n >> 18) & 63]! + B64URL[(n >> 12) & 63]!;
  } else if (rest === 2) {
    const n = (bytes[i]! << 16) | (bytes[i + 1]! << 8);
    out += B64URL[(n >> 18) & 63]! + B64URL[(n >> 12) & 63]! + B64URL[(n >> 6) & 63]!;
  }
  return out;
}

/** The bytes of unpadded base64url [text], as a fresh ArrayBuffer, or null. */
function fromB64u(text: unknown, k: Kit): ArrayBuffer | null {
  if (typeof text !== "string") return null;
  const out = new k.U8(Math.floor((text.length * 6) / 8));
  let acc = 0;
  let bits = 0;
  let n = 0;
  for (let i = 0; i < text.length; i++) {
    const v = B64URL.indexOf(text[i]!);
    if (v < 0) return null;
    acc = ((acc << 6) | v) & 0xffffff;
    bits += 6;
    if (bits >= 8) {
      bits -= 8;
      out[n++] = (acc >> bits) & 0xff;
    }
  }
  return out.buffer as ArrayBuffer;
}

const str = (v: unknown): string | null => (typeof v === "string" ? v : null);
const num = (v: unknown): number | null => (typeof v === "number" && Number.isFinite(v) ? v : null);

/** The ids of a list of credential descriptors ({ id, type }), each id read once; null when it is not one. */
function idsOf(list: unknown, k: Kit): string[] | null {
  if (list === undefined || list === null) return [];
  if (!k.isArray(list)) return null;
  const a = list as unknown[];
  const out: string[] = [];
  for (let i = 0; i < a.length; i++) {
    const d = a[i];
    if (d === null || typeof d !== "object") return null;
    const id = bytesOf((d as Record<string, unknown>).id, k);
    if (id === null) return null;
    out[out.length] = b64u(id);
  }
  return out;
}

/** A create's options read once each, or null when they are not a request the browser itself would take. */
function createOptionsOf(pk: Record<string, unknown>, k: Kit): WireCreateOptions | null {
  const rp = pk.rp;
  const user = pk.user;
  const challenge = bytesOf(pk.challenge, k);
  const params = pk.pubKeyCredParams;
  const excluded = idsOf(pk.excludeCredentials, k);
  const selection = pk.authenticatorSelection;
  const timeout = num(pk.timeout);
  if (rp === null || typeof rp !== "object" || user === null || typeof user !== "object" || challenge === null || excluded === null) return null;
  const r = rp as Record<string, unknown>;
  const u = user as Record<string, unknown>;
  const rpId = str(r.id);
  const rpName = str(r.name);
  const userId = bytesOf(u.id, k);
  const userName = str(u.name);
  const userDisplayName = str(u.displayName);
  if (userId === null || userName === null || !k.isArray(params)) return null;
  const list = params as unknown[];
  const pubKeyCredParams: { type: string; alg: number }[] = [];
  for (let i = 0; i < list.length; i++) {
    const p = list[i];
    if (p === null || typeof p !== "object") return null;
    const type = str((p as Record<string, unknown>).type);
    const alg = num((p as Record<string, unknown>).alg);
    if (type === null || alg === null) return null;
    pubKeyCredParams[pubKeyCredParams.length] = { type, alg };
  }
  const userVerification = selection !== null && typeof selection === "object" ? str((selection as Record<string, unknown>).userVerification) : null;
  return { rpId, rpName, userId: b64u(userId), userName, userDisplayName, challenge: b64u(challenge), pubKeyCredParams, excludeCredentials: excluded, userVerification, timeout };
}

/** A sign-in's options read once each, or null when they are not a request the browser itself would take. */
function getOptionsOf(pk: Record<string, unknown>, k: Kit): WireGetOptions | null {
  const rpId = pk.rpId;
  const challenge = bytesOf(pk.challenge, k);
  const allowed = idsOf(pk.allowCredentials, k);
  const userVerification = str(pk.userVerification);
  const timeout = num(pk.timeout);
  if ((rpId !== undefined && typeof rpId !== "string") || challenge === null || allowed === null) return null;
  return { rpId: typeof rpId === "string" ? rpId : null, challenge: b64u(challenge), allowCredentials: allowed, userVerification, timeout };
}

/** An object on [proto] (the page's own prototype where it has one) holding [values] as its own read-only members. */
function made(k: Kit, proto: object | undefined, values: Record<string, unknown>): Record<string, unknown> {
  const o = k.create(proto ?? Object.prototype) as Record<string, unknown>;
  for (const name of Object.keys(values)) k.define(o, name, { value: values[name], enumerable: true, writable: false, configurable: true });
  return o;
}

/** The page's PublicKeyCredential for the credential in WebAuthn's JSON form [j]. Throws when [j] is not one. */
function credentialOf(j: Record<string, unknown>, g: PageGlobals, k: Kit): unknown {
  const r = j.response as Record<string, unknown> | undefined;
  if (r === null || typeof r !== "object") throw new TypeError("no response");
  const need = (v: unknown): ArrayBuffer => {
    const b = fromB64u(v, k);
    if (b === null) throw new TypeError("not base64url");
    return b;
  };
  const rawId = need(j.rawId);
  const clientDataJSON = need(r.clientDataJSON);
  let response: Record<string, unknown>;
  if (typeof r.attestationObject === "string") {
    const attestationObject = need(r.attestationObject);
    const authenticatorData = need(r.authenticatorData);
    const publicKey = typeof r.publicKey === "string" ? need(r.publicKey) : null;
    const alg = num(r.publicKeyAlgorithm) ?? -7;
    const transports = k.isArray(r.transports) ? k.stringify(r.transports) : "[]";
    response = made(k, g.AuthenticatorAttestationResponse?.prototype, { clientDataJSON, attestationObject });
    k.define(response, "getAuthenticatorData", { value: () => authenticatorData.slice(0), configurable: true, writable: true });
    k.define(response, "getPublicKey", { value: () => (publicKey === null ? null : publicKey.slice(0)), configurable: true, writable: true });
    k.define(response, "getPublicKeyAlgorithm", { value: () => alg, configurable: true, writable: true });
    k.define(response, "getTransports", { value: () => k.parse(transports), configurable: true, writable: true });
  } else {
    response = made(k, g.AuthenticatorAssertionResponse?.prototype, {
      clientDataJSON,
      authenticatorData: need(r.authenticatorData),
      signature: need(r.signature),
      userHandle: typeof r.userHandle === "string" ? need(r.userHandle) : null,
    });
  }
  const extensions = k.stringify(j.clientExtensionResults ?? {});
  const whole = k.stringify(j);
  const cred = made(k, g.PublicKeyCredential?.prototype, {
    id: str(j.id) ?? "",
    rawId,
    type: "public-key",
    authenticatorAttachment: str(j.authenticatorAttachment),
    response,
  });
  k.define(cred, "getClientExtensionResults", { value: () => k.parse(extensions), configurable: true, writable: true });
  k.define(cred, "toJSON", { value: () => k.parse(whole), configurable: true, writable: true });
  return cred;
}

// The DOMExceptions made here carry their name and an empty message: no words of andvari's reach a page. (An abort
// rejects with the page's own signal reason, the browser's error, whenever the signal has one.)
const NOT_ALLOWED_TEXT = "";
const INVALID_STATE_TEXT = "";
const ABORT_TEXT = "";

/** Install the wrappers. Null when there is nothing to wrap or no relay took the channel (then nothing changed). */
export function installPasskeyPage(g: PageGlobals, timeoutMs: number = RELAY_TIMEOUT_MS): { port: MessagePort } | null {
  const proto = g.CredentialsContainer?.prototype as Record<string, unknown> | undefined;
  if (!proto || typeof proto.create !== "function" || typeof proto.get !== "function") return null;
  const channel = new g.MessageChannel();
  let taken = false;
  try {
    taken = !g.window.dispatchEvent(new g.MessageEvent(PORT_EVENT, { cancelable: true, ports: [channel.port2] }));
  } catch {
    taken = false;
  }
  if (!taken) {
    channel.port1.close();
    return null;
  }
  const port = channel.port1;
  const post = port.postMessage.bind(port) as (m: PasskeyAsk) => void;
  const apply = Reflect.apply;
  const P = Promise;
  const later = g.setTimeout;
  const cancel = g.clearTimeout as (t: unknown) => void;
  const k = kitNow();
  const DE: typeof DOMException = g.DOMException ?? DOMException;
  const hasFocus = typeof g.document?.hasFocus === "function" ? (g.document.hasFocus as () => boolean).bind(g.document) : null;
  const pending = new Map<number, (d: Record<string, unknown>) => void>();
  let seq = 0;
  port.onmessage = (e: MessageEvent) => {
    const d = e.data as Record<string, unknown> | null;
    if (d === null || typeof d !== "object" || typeof d.id !== "number") return;
    pending.get(d.id)?.(d);
  };

  /** Runs [go] once the page's document has the focus, or after FOCUS_WAIT_MS. */
  const whenFocused = (go: () => void): void => {
    if (hasFocus === null) return go();
    let waited = 0;
    const step = (): void => {
      let focused = true;
      try {
        focused = hasFocus() !== false;
      } catch {
        focused = true;
      }
      if (focused || waited >= FOCUS_WAIT_MS) return go();
      waited += FOCUS_STEP_MS;
      later(step, FOCUS_STEP_MS);
    };
    step();
  };

  const wrap = (kind: "create" | "get"): void => {
    const own = proto[kind] as Fn;
    const descriptor = Object.getOwnPropertyDescriptor(proto, kind);
    const wrapper = {
      [kind](this: unknown, ...args: unknown[]): unknown {
        let options: WireCreateOptions | WireGetOptions | null = null;
        let signal: unknown = undefined;
        try {
          const pk = publicKeyOf(args[0]);
          if (pk !== null) {
            signal = (args[0] as Record<string, unknown>).signal;
            options = kind === "create" ? createOptionsOf(pk, k) : getOptionsOf(pk, k);
          }
        } catch {
          options = null;
        }
        if (options === null) return apply(own, this, args);
        const self = this;
        const s = signal !== null && typeof signal === "object" ? (signal as AbortSignal) : null;
        let abortedNow = false;
        try {
          abortedNow = s?.aborted === true;
        } catch {
          abortedNow = false;
        }
        if (abortedNow) return P.reject(s!.reason ?? new DE(ABORT_TEXT, "AbortError"));
        return new P((resolve, reject) => {
          const fallback = (): void => {
            try {
              resolve(apply(own, self, args));
            } catch (e) {
              reject(e);
            }
          };
          const id = ++seq;
          let waiting = false;
          let onAbort: (() => void) | null = null;
          const end = (): void => {
            pending.delete(id);
            cancel(timer);
            if (onAbort !== null) {
              try {
                s?.removeEventListener("abort", onAbort);
              } catch {
                /* the page's signal is the page's */
              }
            }
          };
          const timer = later(() => {
            if (!waiting && pending.has(id)) {
              end();
              // The relay is told, as for an abort, so the extension ends the request: the page hands it on.
              try {
                post({ id, cancel: true });
              } catch {
                /* the relay is gone */
              }
              fallback();
            }
          }, timeoutMs);
          pending.set(id, (d) => {
            const outcome = d.outcome;
            if (outcome === "taken") {
              if (!waiting) {
                waiting = true;
                cancel(timer);
              }
              return;
            }
            end();
            if (outcome === "credential" && d.credential !== null && typeof d.credential === "object") {
              try {
                resolve(credentialOf(d.credential as Record<string, unknown>, g, k));
              } catch {
                reject(new DE(NOT_ALLOWED_TEXT, "NotAllowedError"));
              }
              return;
            }
            if (outcome === "refused") {
              reject(d.name === "InvalidStateError" ? new DE(INVALID_STATE_TEXT, "InvalidStateError") : new DE(NOT_ALLOWED_TEXT, "NotAllowedError"));
              return;
            }
            if (waiting) whenFocused(fallback);
            else fallback();
          });
          if (s !== null) {
            onAbort = () => {
              if (!pending.has(id)) return;
              end();
              try {
                post({ id, cancel: true });
              } catch {
                /* the relay is gone */
              }
              let reason: unknown;
              try {
                reason = s.reason;
              } catch {
                reason = undefined;
              }
              reject(reason ?? new DE(ABORT_TEXT, "AbortError"));
            };
            try {
              s.addEventListener("abort", onAbort, { once: true });
            } catch {
              onAbort = null;
            }
          }
          try {
            post(kind === "create" ? { id, kind, options: options as WireCreateOptions } : { id, kind, options: options as WireGetOptions });
          } catch {
            if (pending.has(id)) {
              end();
              fallback();
            }
          }
        });
      },
    }[kind]!;
    Object.defineProperty(proto, kind, { value: wrapper, writable: descriptor?.writable ?? true, enumerable: descriptor?.enumerable ?? true, configurable: descriptor?.configurable ?? true });
  };
  wrap("create");
  wrap("get");
  return { port };
}
