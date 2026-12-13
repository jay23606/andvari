import { createServer, type IncomingMessage, type ServerResponse } from "node:http";
import type { AddressInfo } from "node:net";
import { afterAll, beforeAll, describe, expect, it } from "vitest";
import { ApiClient, LOGOUT_TIMEOUT_MS } from "../api/client";
import { lockTabTokens, revokeForSignOut } from "../ui/tabsession";
import { JOURNEY_REVOKE_WAIT_MS, withJourneyRevokeWait } from "./browser";

/**
 * The journeys read a sign-out's revocation and a session's end with a wait for the server's answer of their own
 * (browser.ts withJourneyRevokeWait, JOURNEY_REVOKE_WAIT_MS), not the product's 5 s, which a loaded test machine misses. Here a
 * server on the loopback answers those two routes only after SLOW_MS, well past the product's bound: the product's own
 * reading gives up first, and the journeys' reading waits for the answer and reads it.
 */

/** How late the server answers: more than twice the product's bound. */
const SLOW_MS = 12_000;
/** A pair the slow server takes without reading it. */
const PAIR = { accessToken: "a-1", refreshToken: "r-1" };

const realTimeout = AbortSignal.timeout;
const realSetTimeout = globalThis.setTimeout;

let origin = "";
const heard: string[] = [];
const pending = new Set<ReturnType<typeof setTimeout>>();
const server = createServer((req: IncomingMessage, res: ServerResponse) => {
  res.on("error", () => {});
  req.resume();
  req.on("end", () => {
    const path = req.url ?? "";
    heard.push(`${req.method} ${path}`);
    if (!path.endsWith("/auth/logout") && !path.endsWith("/auth/end-session")) {
      res.writeHead(404, { "Content-Type": "application/json" }).end(JSON.stringify({ error: "not_found", message: "not here" }));
      return;
    }
    const t = setTimeout(() => {
      pending.delete(t);
      if (!res.destroyed && !res.writableEnded) res.writeHead(200, { "Content-Type": "application/json" }).end("{}");
    }, SLOW_MS);
    pending.add(t);
  });
});

beforeAll(async () => {
  await new Promise<void>((r) => server.listen(0, "127.0.0.1", r));
  origin = `http://127.0.0.1:${(server.address() as AddressInfo).port}`;
});

afterAll(async () => {
  for (const t of pending) clearTimeout(t);
  server.closeAllConnections();
  await new Promise<void>((r) => server.close(() => r()));
});

describe("the journeys' wait for a revocation's answer", () => {
  it("is longer than the server's slow answer, which is longer than the product's bound", () => {
    expect(SLOW_MS).toBeGreaterThan(2 * LOGOUT_TIMEOUT_MS);
    expect(JOURNEY_REVOKE_WAIT_MS).toBeGreaterThan(SLOW_MS);
  });

  it("the product's own reading gives up before the slow answer comes (the slow server bites)", async () => {
    const started = Date.now();
    expect(await revokeForSignOut(new ApiClient(origin, { ...PAIR }), null)).toBe(false);
    expect(Date.now() - started).toBeLessThan(SLOW_MS);
  }, 60_000);

  it("a sign-out's revocation and a lock's end, as the journeys read them, wait for the answer and read it", async () => {
    heard.length = 0;
    const started = Date.now();
    const signOut = withJourneyRevokeWait(() => revokeForSignOut(new ApiClient(origin, { ...PAIR }), null));
    const lock = withJourneyRevokeWait(() => lockTabTokens(new ApiClient(origin, { ...PAIR }), { flush: null, flushWaitMs: 0, revoke: true }));
    const { revoked } = await lock;
    const [signedOut, ended] = await Promise.all([signOut, revoked]);
    const waited = Date.now() - started;
    expect(signedOut, "the sign-out's revocation").toBe(true);
    expect(ended, "the lock's end of the tab's session").toBe(true);
    expect(waited, "waited for the slow answer").toBeGreaterThanOrEqual(SLOW_MS);
    expect([...heard].sort()).toEqual(["POST /api/v1/auth/end-session", "POST /api/v1/auth/logout"]);
  }, 60_000);

  it("gives the platform's timers back when the call returns or throws", () => {
    expect(withJourneyRevokeWait(() => 7)).toBe(7);
    expect(() => withJourneyRevokeWait(() => { throw new Error("thrown"); })).toThrow("thrown");
    expect(AbortSignal.timeout).toBe(realTimeout);
    expect(globalThis.setTimeout).toBe(realSetTimeout);
  });
});
