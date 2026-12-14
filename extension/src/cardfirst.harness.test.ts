// node --test. Design 2026-11-15 §4.4 and §4.6 step 2: at a pinned address, nothing that carries a credential (a
// bearer, a refresh token, a sign-in's values) goes before the server's identity card verified in this worker life. A
// second server behind the pinned address (another card, an empty chain, or no card at all) gets the anonymous card
// read and nothing else; the copy, the pin and the session's pair are kept, and the real server, once back, gets the
// requests. Driven through the real background.ts (testing/bgharness.ts), and the client alone.
import { strict as assert } from "node:assert";
import { afterEach, test } from "node:test";
import { AndvariApi } from "./api.ts";
import { Chain, signedInWorld } from "./testing/bgharness.ts";
import { nsKey, originKeyFor } from "./serverurl.ts";
import { PIN_KEY } from "./pinstore.ts";

const pinKey = (origin: string) => nsKey(originKeyFor(origin), PIN_KEY);

const realFetch = globalThis.fetch;
afterEach(() => {
  globalThis.fetch = realFetch;
});

const json = (status: number, b: unknown) => new Response(JSON.stringify(b), { status, headers: { "content-type": "application/json" } });
const refusedHere = () => json(401, { error: "unauthorized", message: "unknown" });

type Logged = { origin: string; method: string; path: string; body?: Record<string, unknown>; headers: Record<string, string> };

/** Whether [l] carries anything a second server could use: a bearer, a sign-in proof, a refresh token, a sign-in's values. */
function carried(l: Logged): boolean {
  const b = l.body ?? {};
  return l.headers["authorization"] !== undefined || l.headers["X-Andvari-Proof"] !== undefined || "refreshToken" in b || "authKey" in b || l.path === "/api/v1/auth/prelogin" || l.path === "/api/v1/auth/login";
}

const PIN = "Tq7#kw2pZ";
const SITE = "https://site.example";
const PAN = "4242424242424242";

test("after a worker restart, a server at the pinned address with another card gets the card read and no bearer", async () => {
  const { world, server, w } = await signedInWorld();
  const A = server.origin;
  await w.popup({ type: "status" });
  server.chain = new Chain({ origin: A }); // a second server behind the pinned address: another card 0
  const before = world.log.length;
  const w2 = await world.start(); // a new worker life: the session comes back from its snapshot
  assert.equal((await w2.popup({ type: "status" })).unlocked, true);
  world.tabs.set(3, { id: 3, url: `${SITE}/pay`, active: true });
  await w2.page({ type: "captureCard", fields: { number: PAN } }, 3, SITE);
  await w2.page({ type: "resolvePendingCardSave", action: "save" }, 3, SITE);
  await w2.alarm("resync");
  const sent = (world.log.slice(before) as Logged[]).filter((l) => l.origin === A);
  assert.deepEqual(sent.filter(carried).map((l) => `${l.method} ${l.path}`), [], "nothing that carries a credential went");
  assert.equal(server.pushes.length, 0, "no save reached it");
  assert.deepEqual((await w2.popup({ type: "serverInfo" })).block, { kind: "fork", origin: A }, "the card read found the fork");
  assert.equal((await w2.popup({ type: "status" })).unlocked, true, "the copy stays readable");
});

for (const [what, instance] of [
  ["no card at all (404)", () => json(404, { error: "not_found", message: "not_found" })],
  ["an empty chain", () => json(200, { cards: [] })],
] as const) {
  test(`a resync whose card read finds ${what} sends no bearer and no refresh; the session and the pin stay, and the real server syncs after`, async () => {
    const { world, server, w } = await signedInWorld();
    const A = server.origin;
    const pinBefore = JSON.stringify(world.trusted().get(pinKey(A)));
    server.override = (_m: string, path: string) => (path === "/api/v1/instance" ? instance() : refusedHere());
    const before = world.log.length;
    await w.alarm("resync");
    await w.alarm("resync");
    // The card verified at the sign-in holds for this worker life until a card read does not verify (a request of the
    // socket may go before the resync's read); from that read on, nothing that carries a credential goes.
    const all = (world.log.slice(before) as Logged[]).filter((l) => l.origin === A);
    const sent = all.slice(all.findIndex((l) => l.path === "/api/v1/instance"));
    assert.ok(sent.length > 0 && sent.every((l) => l.path === "/api/v1/instance"), `only the card was read: ${sent.map((l) => l.path).join(", ")}`);
    assert.ok(!sent.some(carried), "and it carried nothing");
    assert.ok(!all.some((l) => l.path.startsWith("/api/v1/sync") || l.path === "/api/v1/auth/refresh"), "no pull, no refresh");
    const st = await w.popup({ type: "status" });
    assert.deepEqual([st.unlocked, st.serverEnded], [true, false], "the session stands, not ended");
    assert.equal(JSON.stringify(world.trusted().get(pinKey(A))), pinBefore, "the pin is kept");
    // The real server back: the card verifies, then the session's pull goes with the pair it kept.
    server.override = null;
    const back = world.log.length;
    await w.alarm("resync");
    const after = (world.log.slice(back) as Logged[]).map((l) => `${l.method} ${l.path.split("?")[0]}`);
    assert.equal(after[0], "GET /api/v1/instance", "the card first");
    assert.ok(after.includes("GET /api/v1/sync"), `then the pull: ${after.join(", ")}`);
    assert.ok(!after.includes("POST /api/v1/auth/refresh"), "on the kept access token");
  });
}

test("an empty chain at the pinned address: a sign-in sends nothing derived from the password", async () => {
  const { world, server, acct, w } = await signedInWorld({ signIn: false });
  server.override = (_m: string, path: string) => (path === "/api/v1/instance" ? json(200, { cards: [] }) : null);
  const before = world.log.length;
  const r = await w.popup({ type: "unlock", email: acct.email, password: acct.password });
  assert.equal(r.ok, false);
  const sent = world.log.slice(before) as Logged[];
  assert.deepEqual(sent.map((l) => `${l.method} ${l.path}`), ["GET /api/v1/instance"], "only the card read");
  server.override = null;
  assert.equal((await w.popup({ type: "unlock", email: acct.email, password: acct.password })).ok, true, "the real server signs in");
});

test("an empty chain at the pinned address: a quick unlock spends no refresh token and keeps its record", async () => {
  const { world, server, w } = await signedInWorld();
  assert.equal((await w.popup({ type: "enrollQuickUnlock", pin: PIN })).ok, true);
  await w.popup({ type: "lock" });
  server.override = (_m: string, path: string) => (path === "/api/v1/instance" ? json(200, { cards: [] }) : refusedHere());
  const before = world.log.length;
  const r = await w.popup({ type: "unlockWithPin", pin: PIN });
  assert.equal(r.ok, false);
  const sent = world.log.slice(before) as Logged[];
  assert.ok(!sent.some(carried), `nothing that carries a credential: ${sent.map((l) => l.path).join(", ")}`);
  assert.equal((await w.popup({ type: "status" })).quickUnlock.enrolled, true, "the record is kept");
  // The real server back (this bed's server serves no refresh route, so its answer is not the point): the card verifies,
  // then the refresh goes.
  server.override = null;
  const back = world.log.length;
  await w.popup({ type: "unlockWithPin", pin: PIN });
  assert.deepEqual((world.log.slice(back) as Logged[]).slice(0, 2).map((l) => `${l.method} ${l.path}`), ["GET /api/v1/instance", "POST /api/v1/auth/refresh"]);
});

test("the client: while the card gate answers false, no call, refresh, forced refresh or sign-out is sent, and the pair is kept", async () => {
  const sent: string[] = [];
  globalThis.fetch = (async (url: string | URL) => {
    sent.push(String(url));
    return refusedHere();
  }) as typeof fetch;
  const api = new AndvariApi("http://server", "1.0.0");
  api.setTokens("at-a1", "rt-a1");
  let asked = 0;
  (api as unknown as { cardFirst: () => Promise<boolean> }).cardFirst = async () => {
    asked++;
    return false;
  };
  const e = await api.sync(0).then(() => null, (x: unknown) => x as { code?: string });
  assert.equal(e?.code, "confirm_server", "the call is refused before it leaves");
  assert.equal(await api.forceRefresh(), "transient");
  assert.equal(await api.logout(), false);
  await api.prelogin("a@example.com").catch(() => null);
  assert.deepEqual(sent, [], "nothing reached the network");
  assert.ok(asked >= 4, "the gate was asked each time");
  assert.deepEqual(api.getTokens(), { access: "at-a1", refresh: "rt-a1" }, "the pair is kept");
});
