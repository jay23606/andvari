/**
 * Passkeys for sites, per build: switched ON in the Chrome and Firefox builds. build.mjs defines
 * __ANDVARI_PASSKEYS_ENABLED__ true for those targets and false for Safari, whose passkeys go through the andvari app.
 * With it off the worker registers no page script and no relay (background.ts gates the registration on the define
 * itself, so esbuild drops it), and build.mjs does not even build passkey-page.js and passkey-relay.js:
 * navigator.credentials is never touched.
 *
 * Anything that loads the source unbundled (node --test, tsc) sees it off, unless a test sets the global itself to try
 * the switched-on worker.
 *
 * With it on, two content scripts go on the autofill road (same granted hosts, same excluded vault origins), both at
 * document_start in every frame: passkey-relay.js in the content-script world first, then passkey-page.js in the page's
 * own world. The page script wraps navigator.credentials.create and .get for publicKey requests only; see
 * passkey-page.ts and passkey-relay.ts.
 *
 * LEAF module: no chrome import.
 */
declare const __ANDVARI_PASSKEYS_ENABLED__: boolean | undefined;

export const PASSKEYS_ENABLED: boolean = typeof __ANDVARI_PASSKEYS_ENABLED__ === "boolean" ? __ANDVARI_PASSKEYS_ENABLED__ : false;

export const PASSKEY_RELAY_SCRIPT_ID = "passkey-relay";
export const PASSKEY_PAGE_SCRIPT_ID = "passkey-page";

/** The two registrations, relay first, bounded exactly as the autofill script is ([matches], [excludeMatches]). */
export function passkeyScripts(matches: string[], excludeMatches: string[]): chrome.scripting.RegisteredContentScript[] {
  const common = { matches, excludeMatches, runAt: "document_start" as const, allFrames: true, persistAcrossSessions: true };
  return [
    { id: PASSKEY_RELAY_SCRIPT_ID, js: ["passkey-relay.js"], ...common },
    { id: PASSKEY_PAGE_SCRIPT_ID, js: ["passkey-page.js"], world: "MAIN", ...common },
  ];
}
