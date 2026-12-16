/**
 * What the passkey page script (passkey-page.ts, the page's world) and the passkey relay (passkey-relay.ts, the
 * content-script world) say to each other, and the name of the runtime port the relay opens to the worker for each
 * request. LEAF module: no chrome import, nothing runs on import.
 */

/** The cancelable event that hands the page script's port to the relay, once, at document_start. */
export const PORT_EVENT = "andvari-passkey-port";
/** How long the page script waits for the extension's first answer before it calls the browser's own function. */
export const RELAY_TIMEOUT_MS = 2000;
/** The runtime port the relay opens for one request: this prefix and the request's token. */
export const REQUEST_PORT_PREFIX = "andvari-passkey-request.";

/** Bytes are carried as unpadded base64url text, so that every hop (a MessagePort, runtime messaging) copies them. */
export type WireBytes = string;

/** A create's options as the page script read them, each member once. Null where the page gave none. */
export type WireCreateOptions = {
  rpId: string | null;
  rpName: string | null;
  userId: WireBytes;
  userName: string;
  userDisplayName: string | null;
  challenge: WireBytes;
  pubKeyCredParams: { type: string; alg: number }[];
  excludeCredentials: WireBytes[];
  userVerification: string | null;
  timeout: number | null;
};

/** A sign-in's options as the page script read them, each member once. Null where the page gave none. */
export type WireGetOptions = {
  rpId: string | null;
  challenge: WireBytes;
  allowCredentials: WireBytes[];
  userVerification: string | null;
  timeout: number | null;
};

/**
 * Page script -> relay: a request, with the options it read, or the end of one (the page's own signal aborted).
 * Everything here is page-said: the worker takes the site from the browser-set sender, never from this.
 */
export type PasskeyAsk =
  | { id: number; kind: "create"; options: WireCreateOptions }
  | { id: number; kind: "get"; options: WireGetOptions }
  | { id: number; cancel: true };

/** The two refusals a page can be given, as WebAuthn names them. */
export type PasskeyRefusal = "NotAllowedError" | "InvalidStateError";

/**
 * Relay -> page script:
 * - taken: andvari's prompt has the request; the page script stops its own wait and waits for the end;
 * - notMine: the browser's own function, with the page's own this and arguments (a request andvari does not take, or a
 *   deny in the prompt that hands it on);
 * - refused: a DOMException of that name, nothing handed on;
 * - credential: the credential in WebAuthn's JSON form (RegistrationResponseJSON or AuthenticationResponseJSON).
 */
export type PasskeyReply =
  | { id: number; outcome: "taken" }
  | { id: number; outcome: "notMine" }
  | { id: number; outcome: "refused"; name: PasskeyRefusal }
  | { id: number; outcome: "credential"; credential: Record<string, unknown> };
