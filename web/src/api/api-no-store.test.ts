import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { afterEach, describe, expect, it, vi } from "vitest";
import { ApiClient } from "./client";
import { WireApi } from "./wireclient";

/**
 * The web vault asks the browser to keep no copy of any API answer: every request the one transport sends carries
 * `cache: "no-store"`. The server says the same on its answers; this is the client's half, so that an answer of a
 * server that does not say it (an older one, or one behind a proxy that drops the header) never lands in the
 * browser's HTTP cache on disk either, where a sign-out does not reach it.
 */

const here = (p: string) => fileURLToPath(new URL(p, import.meta.url));

/** What the transport handed to the network: the URL, the method and the cache mode it asked for. */
type Sent = { readonly url: string; readonly method: string; readonly cache: RequestCache | undefined };

/**
 * A server double for every route the calls below reach: a stale access token is refused once (so the transport renews
 * the pair through the refresh route), and every other request is answered `200` with an empty JSON object, which the
 * strict decoders may refuse; only what was sent matters here.
 */
function stubServer(): Sent[] {
  const sent: Sent[] = [];
  vi.stubGlobal("fetch", async (url: string | URL, init?: RequestInit) => {
    const u = String(url);
    sent.push({ url: u, method: init?.method ?? "GET", cache: init?.cache });
    const auth = new Headers(init?.headers).get("Authorization");
    const json = (status: number, body: unknown) => new Response(JSON.stringify(body), { status, headers: { "Content-Type": "application/json" } });
    if (u.endsWith("/api/v1/auth/refresh")) return json(200, { accessToken: "fresh", refreshToken: "next" });
    if (auth === "Bearer stale") return json(401, { error: "invalid_credentials", message: "expired" });
    return json(200, {});
  });
  return sent;
}

const ID = crypto.randomUUID();

describe("every API request of the web vault asks the browser to keep no copy", () => {
  afterEach(() => {
    vi.unstubAllGlobals();
  });

  it("each request the transport sends, signed in or not, JSON or bytes, renewing or signing out, says no-store", async () => {
    const sent = stubServer();
    const client = new ApiClient("https://vault.example.org", { accessToken: "stale", refreshToken: "kept" });
    const wire = new WireApi(client);
    const quiet = <T>(p: Promise<T>) => p.then(() => undefined, () => undefined);
    await quiet(client.clientPolicy());
    await quiet(client.prelogin("member@example.com"));
    await quiet(client.accountKeys()); // refused once with the stale token: the refresh, then the same call again
    await quiet(wire.sync(0));
    await quiet(wire.accountState());
    await quiet(wire.itemVersions(ID));
    await quiet(wire.devices());
    await quiet(wire.usage());
    await quiet(wire.deletePreview());
    await quiet(wire.downloadAttachment(ID));
    await quiet(wire.uploadAttachment(ID, ID, ID, new Uint8Array(40)));
    await quiet(client.hibpRange("ABCDE"));
    await quiet(client.deleteAccount({ confirmEmail: "member@example.com", currentAuthKey: "key", leaves: [] } as never));
    await quiet(client.logout());
    await quiet(client.endSession());

    // The rig reached the routes that carry the account, its tokens and its sealed data.
    const paths = sent.map((s) => `${s.method} ${new URL(s.url).pathname}`);
    for (const p of [
      "POST /api/v1/auth/refresh",
      "GET /api/v1/account/keys",
      "GET /api/v1/sync",
      "GET /api/v1/account/state",
      `GET /api/v1/items/${ID}/versions`,
      `GET /api/v1/attachments/${ID}`,
      `POST /api/v1/attachments/${ID}`,
      "POST /api/v1/account/delete",
      "POST /api/v1/auth/logout",
    ]) {
      expect(paths, p).toContain(p);
    }
    const apiRequests = sent.filter((s) => new URL(s.url).pathname.startsWith("/api/"));
    expect(apiRequests.length).toBeGreaterThanOrEqual(14);

    const kept = apiRequests.filter((s) => s.cache !== "no-store").map((s) => `${s.method} ${new URL(s.url).pathname}: cache ${String(s.cache)}`);
    expect(kept, "requests that let the browser keep the answer").toEqual([]);
  });

  it("the one fetch of the transport sets no-store after the caller's options, so that no caller can ask for a kept copy", () => {
    const client = readFileSync(here("./client.ts"), "utf8");
    const start = client.indexOf("private async send(");
    expect(start, "ApiClient.send moved: point this test at the one fetch").toBeGreaterThan(-1);
    const end = client.indexOf("\n  }\n", start);
    const send = client.slice(start, end);
    const calls = send.match(/(?<![\w.])fetch\(/g) ?? [];
    expect(calls, "the transport's one fetch").toHaveLength(1);
    const lastSpread = send.lastIndexOf("...init");
    const noStore = send.indexOf('cache: "no-store"');
    expect(noStore, 'the fetch options carry cache: "no-store"').toBeGreaterThan(-1);
    expect(noStore, "set after the caller's options, so that they cannot change it").toBeGreaterThan(lastSpread);
  });
});
