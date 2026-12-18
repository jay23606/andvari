// Test support (not a test file, not bundled; tsconfig excludes src/testing). What the extension's check-fix rows of the
// per-item counter (itemcounter.check.harness.test.ts) add to testing/itemcounterkit.ts, which is imported here and never
// changed:
// - the server's versions route, `GET /api/v1/items/{itemId}/versions` (spec 03 section 4: the item's archived
//   versions, newest first), serving the versions a test seals here, or giving no answer, or answering with a fault,
//   while a test says so; it is laid over whatever answers the other routes (the kit's counter server);
// - archived versions sealed here at the counter a test chooses, that open as the item or open nowhere;
// - a second press of the save the page still offers.
// Nothing here asks background.ts to seal, open or judge anything.
import { SITE, TAB, sealWithCounter } from "./itemcounterkit.ts";

const json = (status, body) => new Response(JSON.stringify(body), { status, headers: { "content-type": "application/json" } });

const VERSIONS = /^\/api\/v1\/items\/([0-9a-f-]{36})\/versions(?:\?.*)?$/;

/**
 * Lays the versions route over [server]'s current answers (install the kit's counter server first). Answers the
 * controller: [versions] (itemId -> the archived versions served for it, newest first; none set: an empty list), [fail]
 * (null, "no-answer": the request gets no answer at all, or "fault": a 503), and [asked] (how many times it was asked).
 */
export function versionsRoute(server) {
  const c = { versions: new Map(), fail: null, asked: 0 };
  const inner = server.override;
  server.override = (method, path, body, headers) => {
    const m = VERSIONS.exec(path);
    if (method === "GET" && m) {
      c.asked++;
      if (c.fail === "no-answer") throw new TypeError("fetch failed");
      if (c.fail === "fault") return json(503, { error: "unavailable" });
      return json(200, { itemId: m[1], versions: c.versions.get(m[1]) ?? [] });
    }
    return inner ? inner(method, path, body, headers) : null;
  };
  return c;
}

/** An archived version at [rev], as the versions route serves it: [doc] sealed here under [vk] for ([vaultId], [itemId]) at counter [k]. */
export const archived = (vk, vaultId, itemId, doc, k, rev) => ({ rev, blob: sealWithCounter(vk, vaultId, itemId, doc, String(k)), formatVersion: 1, archivedAt: rev });

/**
 * Two archived versions served for [itemId] that open nowhere as that item, each carrying a counter far above any other:
 * one sealed under the vault key [vk] for another item (99), one sealed for the item under a key that is not the vault's
 * (98).
 */
export const versionsThatDoNotOpen = (vk, vaultId, itemId, doc, revFrom) => [
  archived(vk, vaultId, crypto.randomUUID(), doc, 99, revFrom + 1),
  archived(crypto.getRandomValues(new Uint8Array(32)), vaultId, itemId, doc, 98, revFrom + 2),
];

/** The save the page on SITE still offers (its banner's pending save, without its password), or undefined. */
export const offered = async (w) => (await w.page({ type: "pendingSave" }, TAB, SITE)).pending;

/** The save the page still offers, pressed again: the save's answer. */
export async function pressSaveAgain(w) {
  const offerSeq = (await offered(w))?.offerSeq;
  return w.page({ type: "resolvePendingSave", action: "save", offerSeq }, TAB, SITE);
}

/** The ways a request fails, for a test that runs once for each. */
export const FAILURES = ["no-answer", "fault"];
