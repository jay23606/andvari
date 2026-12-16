// The read of an item's archived versions (spec 03 section 4) goes by the client's existing request rules: the server's
// own origin, nothing sent while no server may be dialed, the session's bearer, no redirect followed, a refusal thrown
// as its own ApiError; and its answer is read strictly, refused whole where it is not the asked item's versions.
import { strict as assert } from "node:assert";
import { afterEach, test } from "node:test";
import { AndvariApi, ApiError } from "./api.ts";

const realFetch = globalThis.fetch;
afterEach(() => {
  globalThis.fetch = realFetch;
});

const ITEM = "0b6b1f0e-5c4e-4f43-9a0e-1d2c3b4a5f60";
const OTHER = "7d3f2a10-2b6c-4e8a-8c1d-9e0f1a2b3c4d";
const BLOB = "AAECAwQFBgcICQ==";
/** 12 MiB of sealed bytes, written in base64. */
const BLOB_CAP_CHARS = 16_777_216;

type Sent = { url: string; method: string; headers: Record<string, string> };

/** Every request answered with [body] at [status]; answers what was sent. */
function serve(body: unknown, status = 200): Sent[] {
  const sent: Sent[] = [];
  globalThis.fetch = (async (url: string, init: { method: string; headers: Record<string, string> }) => {
    sent.push({ url, method: init.method, headers: init.headers });
    return new Response(status >= 300 && status < 400 ? null : JSON.stringify(body), { status, headers: { "content-type": "application/json" } });
  }) as unknown as typeof fetch;
  return sent;
}

function client(): AndvariApi {
  const api = new AndvariApi("https://x", "1.2.3");
  api.setTokens("a1", "r1");
  return api;
}

const v = (rev: number): { rev: number; blob: string; formatVersion: number; archivedAt: number } => ({ rev, blob: BLOB, formatVersion: 1, archivedAt: rev * 10 });

test("the versions read goes to the server's own origin with the session's bearer and the client id, and answers the versions as served", async () => {
  const sent = serve({ itemId: ITEM, versions: [v(9), v(4)] });
  assert.deepEqual(await client().itemVersions(ITEM), [v(9), v(4)]);
  assert.equal(sent.length, 1);
  assert.equal(sent[0]!.url, `https://x/api/v1/items/${ITEM}/versions`);
  assert.equal(sent[0]!.method, "GET");
  assert.equal(sent[0]!.headers.authorization, "Bearer a1");
  assert.equal(sent[0]!.headers["X-Andvari-Client"], "extension/1.2.3");
});

test("a blob in the URL-safe form without padding, as the clients write it, reads as served", async () => {
  const urlSafe = { rev: 3, blob: "_-8AAQIDBA", formatVersion: 2, archivedAt: 30 };
  serve({ itemId: ITEM, versions: [urlSafe] });
  assert.deepEqual(await client().itemVersions(ITEM), [urlSafe]);
});

test("an answer with no version is an empty list", async () => {
  serve({ itemId: ITEM, versions: [] });
  assert.deepEqual(await client().itemVersions(ITEM), []);
});

test("an item id that is not a UUID is refused before anything is sent", async () => {
  const sent = serve({ itemId: ITEM, versions: [] });
  await assert.rejects(client().itemVersions("../sync"), (e: unknown) => e instanceof ApiError && e.code === "bad_request");
  assert.equal(sent.length, 0);
});

test("while no server may be dialed nothing is sent", async () => {
  const sent = serve({ itemId: ITEM, versions: [] });
  const api = client();
  api.mayDial = () => false;
  await assert.rejects(api.itemVersions(ITEM), (e: unknown) => e instanceof ApiError && e.code === "confirm_server");
  assert.equal(sent.length, 0);
});

test("a redirect is refused, and a refusal of the server is thrown as its own ApiError", async () => {
  serve(null, 302);
  await assert.rejects(client().itemVersions(ITEM), (e: unknown) => e instanceof ApiError && e.code === "redirect_refused");
  serve({ error: "not_found", message: "no such item" }, 404);
  await assert.rejects(client().itemVersions(ITEM), (e: unknown) => e instanceof ApiError && e.status === 404 && e.code === "not_found");
});

test("an answer that is not the asked item's versions is refused whole", async () => {
  const bad: [string, unknown][] = [
    ["another item's", { itemId: OTHER, versions: [v(2)] }],
    ["no list", { itemId: ITEM }],
    ["not an object", [v(2)]],
    ["a revision that is not whole", { itemId: ITEM, versions: [{ ...v(2), rev: 2.5 }] }],
    ["a format version that is not a number", { itemId: ITEM, versions: [{ ...v(2), formatVersion: "1" }] }],
    ["an archive time that is not a number", { itemId: ITEM, versions: [{ ...v(2), archivedAt: null }] }],
    ["a blob that is not base64", { itemId: ITEM, versions: [{ ...v(2), blob: "not base64!" }] }],
    ["no blob", { itemId: ITEM, versions: [{ ...v(2), blob: null }] }],
    ["more versions than the server keeps", { itemId: ITEM, versions: Array.from({ length: 11 }, (_, i) => v(20 - i)) }],
    ["a blob over 12 MiB", { itemId: ITEM, versions: [{ ...v(2), blob: "A".repeat(BLOB_CAP_CHARS + 4) }] }],
  ];
  for (const [what, body] of bad) {
    serve(body);
    await assert.rejects(client().itemVersions(ITEM), (e: unknown) => e instanceof ApiError && e.code === "bad_response", what);
  }
});
