// node --test. The passkey relay, switched on: what the site and the window are told once a new passkey's put was sent.
// - A put the server took is kept: the window says saved or replaced and the site gets its passkey, whatever the steps
//   on this device after the server's answer do.
// - A put that replaces a held passkey and whose answer was lost: andvari cannot tell whether the server holds the new
//   passkey. The site is refused with NotAllowedError, and the window is told it cannot tell (cannotTell).
// The REAL page script, relay and worker, through testing/pkxrig.ts.
import "./testing/pkxon.ts";
import { strict as assert } from "node:assert";
import { test } from "node:test";
import { reached } from "./testing/bgharness.ts";
import * as seam from "./testing/pkxseam.ts";
import { PkxRig, createOptions, gotCredential, rand, siteReads } from "./testing/pkxrig.ts";

const settled = (c: any, what: string) => reached(() => c.settled, what);
/** The last states andvari told its prompt windows, in order. */
const endsTold = async (rig: PkxRig): Promise<string[]> => ((await rig.bg()) as any).passkeyEndsTold().map((e: { end: string }) => e.end);

/** The push route: a put carrying a passkey is applied by the server as usual (the rig's own route), and then [after]
 *  decides what reaches this browser. Every other request is answered as before. */
function pushThen(rig: PkxRig, after: (applied: Response, body: any) => Promise<Response>): void {
  const route = rig.server.override;
  rig.server.override = (method: string, path: string, body: any, ...rest: unknown[]) => {
    const r = route?.(method, path, body, ...rest) ?? null;
    if (method !== "POST" || path !== "/api/v1/sync/push" || !body?.mutations?.some((m: unknown) => rig.carriesPasskey(m))) return r;
    return Promise.resolve(r).then((applied: Response) => after(applied, body));
  };
}

/** The server took the put, and its answer says so (a conflict: it applied ours and hands back the version it
 *  displaced), but that version carries a time this browser cannot read. Making its conflict copy then throws on this
 *  device, after the put landed. */
async function landedThenLocalThrow(applied: Response, body: any): Promise<Response> {
  const j = await applied.json();
  const results = j.results.map((row: any, i: number) => {
    const m = body.mutations[i];
    return { ...row, status: "conflict", serverItem: { itemId: m.itemId, vaultId: m.vaultId, rev: row.newItemRev, deleted: false, formatVersion: m.item.formatVersion, blob: m.item.blob, updatedAt: "not a time" } };
  });
  return new Response(JSON.stringify({ ...j, results }), { status: 200, headers: { "content-type": "application/json" } });
}

// PROVES: on the replace road, a put the server applied whose answer never reached the browser: the site is refused with
//   NotAllowedError and gets no passkey, and the window is told andvari cannot tell whether it was saved (cannotTell),
//   not that it was not saved. The server does hold the new passkey.
test("a replacing put whose answer was lost: the site is refused, and the window is told andvari cannot tell", async () => {
  const userHandle = rand(16);
  const rig = await PkxRig.make({ passkeys: [{ rpId: "example.com", userName: "sam@example.com", userHandle }] });
  try {
    pushThen(rig, async () => {
      throw new TypeError("fetch failed");
    });
    const f = await rig.frame({ url: "https://login.example.com/join" });
    const c = f.call("create", createOptions({ rpId: "example.com", userName: "sam@example.com", userId: userHandle }));
    const p = await rig.desk.nth(1, "andvari's prompt for the create");
    p.answer({ kind: "allow", choice: null });
    await settled(c, "the site is answered");
    assert.equal((await endsTold(rig)).at(-1), "cannotTell", "the window is told andvari cannot tell whether it was saved");
    assert.ok(!gotCredential(c), "the site gets no passkey");
    assert.equal(c.error?.name, "NotAllowedError", "the site is refused");
    const sent = rig.newPasskeysSent();
    assert.equal(sent.length >= 1, true, "the new passkey was sent");
    assert.ok(rig.serverHolds(sent[0]!.credentialId), "the server holds it: only its answer was lost");
  } finally {
    rig.close();
  }
});

// PROVES: a put the server took is kept whatever the steps on this device after its answer do: with the conflict copy
//   throwing after the put landed, a new passkey is said saved and a replacing one replaced, and the site gets exactly
//   the passkey the server holds.
test("a put the server took is saved or replaced even when a step on this device after the answer throws", async () => {
  for (const road of ["new", "replace"] as const) {
    const userHandle = rand(16);
    const rig = await PkxRig.make({ passkeys: road === "replace" ? [{ rpId: "example.com", userName: "sam@example.com", userHandle }] : [] });
    try {
      pushThen(rig, landedThenLocalThrow);
      const f = await rig.frame({ url: "https://login.example.com/join" });
      const c = f.call("create", createOptions({ rpId: "example.com", userName: "sam@example.com", userId: userHandle }));
      const p = await rig.desk.nth(1, `${road}: andvari's prompt for the create`);
      p.answer({ kind: "allow", choice: null });
      await settled(c, `${road}: the site is answered`);
      assert.ok(gotCredential(c), `${road}: the site gets its passkey: ${c.how} ${String(c.error?.name ?? "")}`);
      const id = siteReads(c.value).id;
      assert.ok(rig.serverHolds(id), `${road}: the passkey the site has is the one the server holds`);
      const word = road === "new" ? "saved" : "replaced";
      assert.equal(await seam.shownFor(rig, id), word, `${road}: said ${word}`);
      assert.equal((await endsTold(rig)).at(-1), word, `${road}: the window is told ${word}`);
    } finally {
      rig.close();
    }
  }
});
