// Runtime (value) imports carry the .ts extension so this leaf resolves under `node --test`
// (serverswitch.test.ts imports it); esbuild + tsc (allowImportingTsExtensions) accept the suffix.
import { canonicalizeServerUrl, nsKey, originKeyFor } from "./serverurl.ts";
import { removeByPrefix, type KvArea } from "./trustedkv.ts";

/**
 * Chrome-free seams for the two origin-lifecycle paths in background.ts, extracted so `node --test`
 * drives the REAL enforcement instead of a hand-rolled mirror (the repo's leaf-module discipline —
 * serverurl.ts / locksequence.ts / quickunlock.ts):
 *   - applyServerSwitch: the §4.1 origin-clean server switch (token-clear-on-switch, breaker B1-5).
 *   - purgeServerDataFor: the §4.2 "remove data for this server" handler core (popup-only guard).
 * background.ts wires the chrome-coupled dependencies (doLock, makeApi, storage, purgeOriginNamespace)
 * into these; the security-critical ORDER + guards live HERE, so removing one breaks this module's test.
 */

/** The minimal api surface applyServerSwitch's test needs to prove no Authorization crosses a switch. */
export interface SwitchApi {
  getTokens(): { access: string | null; refresh: string | null };
}

/** Chrome-coupled dependencies of a server switch, injected by background.applyServerChange. */
export interface ServerSwitchDeps<A extends SwitchApi> {
  /** The freshly-persisted target origin (background: getServerUrl()). */
  nextUrl: string;
  /** The origin currently in effect (background: serverUrl). */
  currentUrl: string;
  /** Is a vault session live right now? (background: session !== null). */
  hasSession: boolean;
  /** Invalidate any in-flight quick-unlock redeem — it belongs to the old origin (background: redeemGen++). */
  bumpRedeemGen(): void;
  /** Lock under the OLD origin (background: doLock("manual")). MUST run before the api swaps so an
   *  armed lock stashes the live token pair into the OLD origin's namespace (§4.1, PRESERVED per B2-7). */
  lock(): Promise<void>;
  /** Construct a BRAND-NEW api for [url] (background: makeApi) — a fresh instance holds no tokens. */
  makeApi(url: string): A;
  /** Install the new api as the live one (background: `api = <new>`). */
  installApi(api: A): void;
  /** Adopt the new origin + its namespace key (background: serverUrl / currentOriginKey). */
  setOrigin(url: string): void;
  /** Recompute the dynamic autofill exclusions for the new origin (background: registerAutofillScripts). */
  registerAutofill(): Promise<void>;
}

/**
 * Apply a persisted serverUrl change (§4.1 origin-clean rules). ORDER is the whole enforcement:
 *  1. no-op when the origin did not actually change;
 *  2. bump the redeem generation (an in-flight PIN redeem belongs to the old origin — it self-discards
 *     via background's owns() guard);
 *  3. lock under the OLD origin FIRST — the armed branch stashes the live token pair into the OLD
 *     namespace (an A→B→A round trip keeps A's PIN, B2-7);
 *  4. adopt the new origin, then swap in a BRAND-NEW api for it. AndvariApi has no baseUrl setter, so a
 *     fresh instance is the ONLY way to point at a new origin, and it carries NO tokens: no Authorization
 *     header can cross the change (breaker B1-5);
 *  5. recompute the autofill exclusions for the new origin.
 */
export async function applyServerSwitch<A extends SwitchApi>(deps: ServerSwitchDeps<A>): Promise<void> {
  if (deps.nextUrl === deps.currentUrl) return;
  deps.bumpRedeemGen();
  if (deps.hasSession) await deps.lock(); // still under the OLD originKey — the stash lands in the old namespace
  deps.setOrigin(deps.nextUrl);
  deps.installApi(deps.makeApi(deps.nextUrl)); // FRESH instance — no token crosses the origin change
  await deps.registerAutofill();
}

/**
 * The purgeServerData message handler core (§4.2 — the ONLY destructive per-origin path: the options
 * page's explicit "Remove data for this server"). Extension pages ONLY: the caller computes
 * `untrustedSender` from the sender's URL (an extension-origin URL ⇒ trusted; a content script's
 * sender.url is the WEB page's ⇒ refused). NOT from `sender.tab` — an extension page opened in a tab
 * or a chrome.windows popup HAS a tab (2026-07-18 review Finding 2: the old tab-based check refused
 * the options page, the ONLY legitimate caller). It is not page-reachable today (no
 * externally_connectable, no content→SW relay), but this arbitrary-origin wipe of a quick-unlock record
 * must never gain a page route if a content-script relay is ever added. Then canonicalize (a non-origin
 * string ⇒ no key ⇒ no-op) and hand the derived originKey to [purge]. Returns the handler's { ok }.
 */
export async function purgeServerDataFor(
  origin: string,
  untrustedSender: boolean,
  purge: (originKey: string) => Promise<void>,
): Promise<{ ok: boolean }> {
  if (untrustedSender) return { ok: false }; // page/content sender — refuse before any wipe (defense-in-depth)
  const canonical = canonicalizeServerUrl(origin);
  if (canonical) await purge(originKeyFor(canonical));
  return { ok: canonical !== null };
}

/** [v], a held log's stored form, naming the server key [toKey]; anything else as it is (a damaged record stays damaged). */
function heldLogAt(v: unknown, toKey: string): unknown {
  if (v === null || typeof v !== "object" || Array.isArray(v) || typeof (v as { originKey?: unknown }).originKey !== "string") return v;
  return { ...(v as Record<string, unknown>), originKey: toKey };
}

/**
 * Design 2026-11-15 §4.4, "A namespace's trust records move with its pin" (§12.2 rule 6): when a move is followed,
 * every record of [area] under `ns.<fromKey>.` (the pin, the account-state high-water marks and vault records, the item
 * homes, the device records, the personal-wrap cache, and the rest of what this browser keeps per origin) is written
 * under `ns.<toKey>.` in ONE write, so a failure leaves the target as it was. A move never resets a mark: where the
 * target already holds an account-state record with a higher mark, that record is kept. [overrides] (full target keys)
 * ride the same write: the caller's new pin, which must replace the moved copy of the old one. Returns the target keys
 * written, for the caller's rollback; the caller removes the old namespace only once the switch took effect.
 *
 * A shared vault's held log (vaultloghold.ts) names its server's key in its body as well as in its name, and is read
 * only where the two agree: its moved copy names [toKey], in the same write, so every held place and every freeze is
 * read at the new address as it was at the old one.
 */
export async function moveNamespaceRecords(area: KvArea, fromKey: string, toKey: string, overrides: Readonly<Record<string, unknown>> = {}): Promise<string[]> {
  if (!/^[0-9a-f]{16}$/.test(fromKey) || !/^[0-9a-f]{16}$/.test(toKey) || fromKey === toKey) throw new Error("moveNamespaceRecords: not two namespaces");
  const from = nsKey(fromKey, "");
  const all = await area.get(null);
  const mark = (v: unknown): number => {
    const h = v !== null && typeof v === "object" ? (v as { highWater?: unknown }).highWater : undefined;
    return typeof h === "number" ? h : -1;
  };
  const out: Record<string, unknown> = {};
  for (const [k, v] of Object.entries(all)) {
    if (!k.startsWith(from)) continue;
    const name = k.slice(from.length);
    const target = nsKey(toKey, name);
    if (name.startsWith("accountStateMemory:") && target in all && mark(all[target]) > mark(v)) continue;
    out[target] = name.startsWith("vaultLog:") ? heldLogAt(v, toKey) : v;
  }
  for (const [k, v] of Object.entries(overrides)) {
    if (!k.startsWith(nsKey(toKey, ""))) throw new Error("moveNamespaceRecords: an override outside the target namespace");
    out[k] = v;
  }
  if (Object.keys(out).length > 0) await area.set(out);
  return Object.keys(out);
}

/**
 * A15: the store half of "remove data for this server" — every record under that origin's namespace
 * (`ns.<originKey>.`) in each of [areas] (background: the trusted store, storage.local's pre-A15 leftovers,
 * storage.session). By PREFIX, not a fixed key list: the per-user records (`itemHomes:<userId>`,
 * `personalWrap:<userId>`, `personalChange:<userId>`) were missed by the fixed list before A15, although the options
 * copy promises "cached state for that server" is removed. One store failing (IndexedDB unavailable) does not stop the
 * others. Only a 16-hex origin key names a namespace; anything else purges nothing.
 */
export async function purgeOriginRecords(originKey: string, areas: readonly KvArea[], keep: ((name: string) => boolean) | null = null): Promise<void> {
  if (!/^[0-9a-f]{16}$/.test(originKey)) return;
  const prefix = nsKey(originKey, "");
  for (const area of areas) {
    try {
      if (keep === null) await removeByPrefix(area, prefix);
      else {
        const gone = Object.keys(await area.get(null)).filter((k) => k.startsWith(prefix) && !keep(k.slice(prefix.length)));
        if (gone.length > 0) await area.remove(gone);
      }
    } catch {
      /* this store is unavailable — the others are still purged */
    }
  }
}

/**
 * What "Remove data for this server" keeps. It removes cached state (the quick-unlock
 * record, caches, the device secret), never the records this browser decides what to trust by: the card pin (with its
 * fork mark), the session's fork marker, the account-state high-water marks and vault records, the item homes, and the
 * item marks (the per-item counter). "Forget this server" is the only thing that removes a pin.
 */
export function isTrustRecord(name: string): boolean {
  // The records of which account an address is and of each account's key (accountmemory.ts) stay with the server's pin.
  // A shared vault's held log (vaultloghold.ts) stays too: removing it would thaw a frozen vault.
  return name === "cardPin" || name === "forkSeen" || name.startsWith("accountStateMemory:") || name.startsWith("itemHomes:") || name.startsWith("itemVs:") || name.startsWith("selfIdentityByEmail:") || name.startsWith("selfIdentityPub:") || name.startsWith("vaultLog:");
}
