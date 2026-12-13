// node --test. The banner that offers to update a saved login's password says which kind of vault the login lives in
// from the vault's id against the session's personal vault id, never from the vault's name: a member of a shared vault
// who renames it to look like the personal vault cannot make an update there read as one into the personal vault. The
// personal vault is always named by the name andvari writes. The real background.ts, driven through testing/bgharness.ts.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import { settle, signedInWorld } from "./testing/bgharness.ts";
import * as T from "./copy.ts";
import * as E from "./errors.ts";
import * as S from "./saveoffer.ts";
import * as V from "./vaultname.ts";

const SITE = "https://shop.example";
const TAB = 6;
/** A Cyrillic small a in place of the Latin one. */
const LOOKALIKE = "Person" + String.fromCharCode(0x0430) + "l";
/** A zero-width space at the end. */
const HIDDEN_MARK = T.VAULT_ROW_PERSONAL + String.fromCharCode(0x200b);
/** The approved words of the notice and of the refusal at the press (these cases are about these sentences). */
const NOTICE_NAMED = "This login is in the shared vault “{0}”, and andvari can't change it from this browser.";
const NOTICE_UNNAMED = "This login is in a shared vault, and andvari can't change it from this browser.";
const REFUSED_AT_PRESS = "A shared vault won't take this change from this browser.";

const fill = (t: string, ...v: string[]) => String(t).replace(/\{(\d+)\}/g, (_, i: string) => v[Number(i)]!);
const banner = (p: any): string => S.saveOfferCopy(p).parts.map((x) => x.text).join("");
const kindOf = (...a: unknown[]): any => (V as Record<string, any>).updateOfferVault?.(...a);

/** A saved login "shop" for [SITE] with username [user] in a shared vault named [name] (role [role]), or, with
 *  [personalName], in the personal vault under that stored name. */
async function worldWithLogin(opts: { name?: string; role?: "writer" | "reader"; personalName?: string; user?: string }) {
  const v: Record<string, string> = {};
  const made: any = await signedInWorld({
    setup: ({ acct }: { acct: any }) => {
      const user = opts.user ?? "neo";
      const login = { type: "login", name: "shop", login: { username: user, password: "old-p1", uris: [SITE] } };
      acct.vaultNames = new Map();
      if (opts.personalName !== undefined) {
        acct.vaultNames.set(acct.personalVaultId, opts.personalName);
        v.vault = acct.personalVaultId;
      } else {
        v.vault = acct.addSharedVault({ role: opts.role ?? "writer" });
        acct.vaultNames.set(v.vault, opts.name);
      }
      acct.addItem(v.vault, login);
    },
  });
  await settle(80);
  made.world.tabs.set(TAB, { id: TAB, url: `${SITE}/login`, active: true });
  return { ...made, v };
}

/** A changed password caught on [SITE] for [user]: the offer the worker answers with. */
async function changed(w: any, user = "neo") {
  const caught = await w.page({ type: "capturedCredential", username: user, password: "new-p1" }, TAB, SITE);
  assert.equal(caught.ok, true);
  assert.ok(caught.pending?.updatesItemId, "the capture is an update of the saved login");
  assert.equal("updatesVaultId" in caught.pending, false, "the vault id stays in the worker; only its kind rides the offer");
  return caught.pending;
}

for (const [label, name] of [
  ["a Cyrillic letter", LOOKALIKE],
] as const) {
  test(`an update in a shared vault renamed Personal with ${label} says the shared vault and its name`, async () => {
    const { w } = await worldWithLogin({ name });
    const p = await changed(w);
    assert.equal(banner(p), fill(T.UPDATE_PASSWORD_OFFER_USER_AT_IN_SHARED, "shop", "neo", "shop.example", name));
    assert.equal(S.saveOfferCopy(p).primary, T.UPDATE);
  });
}

for (const [label, name] of [
  ["exactly Personal", T.VAULT_ROW_PERSONAL],
  ["only spaces", "   "],
  // Drawn without its unseen characters, this name reads as the personal row's.
  ["Personal with a zero-width space", HIDDEN_MARK],
  // A combining grapheme joiner draws as nothing, so this name reads as the personal row's too.
  ["a combining grapheme joiner", T.VAULT_ROW_PERSONAL + String.fromCharCode(0x034f)],
] as const) {
  test(`an update in a shared vault named ${label} says a shared vault, with no name`, async () => {
    const { w } = await worldWithLogin({ name });
    const p = await changed(w);
    assert.equal(banner(p), fill(T.UPDATE_PASSWORD_OFFER_USER_AT_IN_SHARED_UNNAMED, "shop", "neo", "shop.example"));
    assert.equal(S.saveOfferCopy(p).primary, T.UPDATE);
  });
}

test("an update with no username in a shared vault named exactly Personal says a shared vault, with no name", async () => {
  const { w } = await worldWithLogin({ name: T.VAULT_ROW_PERSONAL, user: "" });
  const p = await changed(w, "");
  assert.equal(banner(p), fill(T.UPDATE_PASSWORD_OFFER_AT_IN_SHARED_UNNAMED, "shop", "shop.example"));
});

test("an update with no username in a shared vault with a lookalike name says the shared vault and its name", async () => {
  const { w } = await worldWithLogin({ name: LOOKALIKE, user: "" });
  const p = await changed(w, "");
  assert.equal(banner(p), fill(T.UPDATE_PASSWORD_OFFER_AT_IN_SHARED, "shop", "shop.example", LOOKALIKE));
});

test("an update in the personal vault names it by andvari's own row name, whatever its stored name", async () => {
  const { w } = await worldWithLogin({ personalName: "Mine" });
  const p = await changed(w);
  assert.equal(banner(p), fill(T.UPDATE_PASSWORD_OFFER_USER_AT_IN, "shop", "neo", "shop.example", T.VAULT_ROW_PERSONAL));
  const { w: w2 } = await worldWithLogin({ personalName: "Mine", user: "" });
  const p2 = await changed(w2, "");
  assert.equal(banner(p2), fill(T.UPDATE_PASSWORD_OFFER_AT_IN, "shop", "shop.example", T.VAULT_ROW_PERSONAL));
});

test("a login in a shared vault the person can only read is the notice with its name, and has no Update press", async () => {
  const { w } = await worldWithLogin({ name: "Team", role: "reader" });
  const p = await changed(w);
  assert.equal(S.sharedLoginNotice(p), true);
  assert.equal(banner(p), fill(NOTICE_NAMED, "Team"));
  assert.equal(S.saveOfferCopy(p).primary, T.OK);
});

test("a login in a read-only shared vault named Personal is the notice with no name", async () => {
  const { w } = await worldWithLogin({ name: T.VAULT_ROW_PERSONAL, role: "reader" });
  const p = await changed(w);
  assert.equal(S.sharedLoginNotice(p), true);
  assert.equal(banner(p), NOTICE_UNNAMED);
  assert.equal(S.saveOfferCopy(p).primary, T.OK);
});

test("a press that the shared vault refuses writes nothing there and says the refusal's words", async () => {
  const { w, server, v } = await worldWithLogin({ name: "Team", role: "reader" });
  await changed(w);
  const pushed = server.pushes.length;
  const res = await w.page({ type: "resolvePendingSave", action: "save" }, TAB, SITE);
  assert.equal(res.code, "shared_vault");
  for (const p of server.pushes.slice(pushed)) for (const m of p.mutations) assert.notEqual(m.vaultId, v.vault);
  assert.equal(E.saveErrorCopy(res.code), REFUSED_AT_PRESS);
});

test("the kind of an update's vault comes from its id; with no id known it is a shared vault with no name", () => {
  const P = "00000000-0000-4000-8000-0000000000a1";
  const X = "00000000-0000-4000-8000-0000000000b5";
  // The personal vault: andvari's row name, never the stored one.
  assert.deepEqual(kindOf(P, undefined, P, "Mine"), { updatesPersonal: true, vaultName: T.VAULT_ROW_PERSONAL });
  // A shared vault, even one named as the personal row: shared, its name folded away.
  assert.deepEqual(kindOf(X, undefined, P, T.VAULT_ROW_PERSONAL), { updatesPersonal: false, vaultName: null });
  assert.deepEqual(kindOf(X, undefined, P, "Team"), { updatesPersonal: false, vaultName: "Team" });
  // A pending kept by an older worker carries no vault id: never the personal vault, and no name.
  assert.deepEqual(kindOf(undefined, undefined, P, "Mine"), { updatesPersonal: false, vaultName: null });
  assert.deepEqual(kindOf(null, undefined, P, "Mine"), { updatesPersonal: false, vaultName: null });
  // No personal vault in force: nothing is personal.
  assert.deepEqual(kindOf(X, undefined, "", "Team"), { updatesPersonal: false, vaultName: "Team" });
  // No session to compare with and no kind kept at the capture: a shared vault with no name.
  assert.deepEqual(kindOf(P, undefined, undefined, "Mine"), { updatesPersonal: false, vaultName: null });
  // The kind kept at the capture counts.
  assert.deepEqual(kindOf(P, true, undefined, "Mine"), { updatesPersonal: true, vaultName: T.VAULT_ROW_PERSONAL });
  // The banner, given an update with no kind, never names the personal vault.
  const OLD = { host: "shop.example", username: "neo", updatesItemId: "x", updatesItemName: "shop", vaultShared: false };
  assert.equal(banner({ ...OLD, updatesItemUsername: "neo", vaultName: null }), fill(T.UPDATE_PASSWORD_OFFER_USER_AT_IN_SHARED_UNNAMED, "shop", "neo", "shop.example"));
  assert.equal(banner({ ...OLD, updatesItemUsername: null, vaultName: "Mine" }), fill(T.UPDATE_PASSWORD_OFFER_AT_IN_SHARED, "shop", "shop.example", "Mine"));
  assert.equal(banner({ ...OLD, updatesItemUsername: null, vaultName: "Mine", updatesPersonal: true }), fill(T.UPDATE_PASSWORD_OFFER_AT_IN, "shop", "shop.example", T.VAULT_ROW_PERSONAL));
});
