// node --test. The owner of each shared vault in the switch that says where a new login is saved (toolbar popup and
// options page), in the real worker (testing/bgharness.ts), when another owner names a shared vault to look like one of
// the person's own.
//
// PROVES: the account owns a shared "Family" of its own and writes to "F" + U+0430 + "mily" (a Cyrillic a), whose log
//   is signed by another account. (1) Where the account's own sealed state keeps that owner as a contact under
//   "Robert" + two no-break spaces + "Example", with the very owner key the log names, the look-alike's row carries that
//   label as the shown name makes it, and the rows of the person's own vaults (the personal row and "Family") carry no
//   one's name (the "yours" words where the switch draws them); the look-alike's row and "Family"'s read differently
//   once their names are set aside. (2) Where the state keeps no such contact, and (3) where it keeps one for that user
//   with another key, the look-alike's row carries the fixed words for someone who is not a contact and no label.
//   The rows are the worker's own "saveVaults" answer; the lines are what vaultrows.ts draws (drawnOwnerRows, the seam).
// RED TODAY: the worker reads no contact from the account's state (accountstate.ts decodes only `vaults` and
//   `accepted`), SaveVaultRow carries no owner (messages.ts:51-57), and rowLines draws the name and "Shared vault"
//   with the role (savevault.ts:105-108): the look-alike's row reads "F\u0430mily" / "Shared vault . you can change its
//   items", with no "Robert Example" and no fixed words.
// GREEN WITH: the owner the vault's verified log names, matched by its owner key to the account's own contact record,
//   carried on the row and drawn beside the name; the fixed words where there is no such contact.
import { strict as assert } from "node:assert";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import nacl from "tweetnacl";
import { nameB64, rand, settle, signedFrame, signedInWorld, uuid } from "./testing/bgharness.ts";
import { accountEkFromIdentitySeed, boxKeypairFromSeed, seal, toB64 } from "./crypto.ts";
import { b64Encode, b64Strict, frameHash, PURPOSE_CODES, ZERO_HASH } from "./statement.ts";
import { vkCommit } from "./vaultlogchain.ts";
import { adVkShared } from "./wraps.ts";
import { drawnOwnerRows, NOT_A_CONTACT, shownName, YOURS } from "./sharedVaultOwnerSeam.ts";

const LABEL = "Robert\u00A0\u00A0Example";
const LOOKALIKE = "F\u0430mily";

/** The account that signs every other shared vault's log in the harness: the vectors' first account. */
const vectors = JSON.parse(readFileSync(new URL("../../spec/test-vectors/wrapad.json", import.meta.url), "utf-8"));
const OWNER = { userId: vectors.accounts.alice.userId as string, identityPub: vectors.accounts.alice.identityPubB64 as string, seed: b64Strict(vectors.accounts.alice.seedB64) };

type Acct = {
  userId: string;
  seed: Uint8Array;
  uvk: Uint8Array;
  addSharedVault(o?: object): string;
  vaultNames?: Map<string, string>;
  logs: Map<string, Uint8Array[]>;
  vaultKeys: Map<string, Uint8Array>;
  grants: object[];
  state: { vaults: Record<string, object>; contacts?: Record<string, object> } & Record<string, unknown>;
};
type Row = { vaultId: string; first: string; second: string | null };

/** A shared vault [a] owns: its genesis signed by [a], its owner wrap, and its record in the account's state. */
function addOwnSharedVault(a: Acct): string {
  const vaultId = uuid();
  const vk = rand(32);
  const signer = nacl.sign.keyPair.fromSeed(a.seed);
  const ownerKey = b64Encode(boxKeypairFromSeed(a.seed).publicKey);
  const st = `{"v":2,"purpose":"vault-log","vaultId":"${vaultId}","seq":0,"prev":"${ZERO_HASH}","kind":"genesis","actor":"${a.userId}","at":1763164800000,"ownerKey":"${ownerKey}","vkCommit":"${vkCommit(vk, vaultId)}"}`;
  const genesis = signedFrame(PURPOSE_CODES["vault-log"], signer, new TextEncoder().encode(st));
  const genesisHash = frameHash(genesis);
  a.logs.set(vaultId, [genesis]);
  a.vaultKeys.set(vaultId, vk);
  a.grants.push({ vaultId, userId: a.userId, role: "owner", wrappedVk: toB64(seal(a.uvk, vk, adVkShared(vaultId, a.userId, genesisHash))) });
  a.state.vaults[vaultId] = { genesisHash, seq: 0, hash: genesisHash };
  return vaultId;
}

/** The other owner's contact record as the account's own state keeps it (spec 02 section 9), under [label] and [identityPub]. */
function ownerRecord(label: string, identityPub: string): object {
  return { userId: OWNER.userId, identityPub, label: nameB64(label), method: "link", verifiedAt: 1, compared: true, madeOn: "ffffffff-ffff-4fff-8fff-ffffffffffff", kemKey: b64Encode(accountEkFromIdentitySeed(OWNER.seed)), pqSig: "none" };
}

/** The switch's rows in a worker whose account owns "Family" and writes to the look-alike; [contact]: the owner's record kept, or none. */
async function switchRows(contact: object | null): Promise<{ personal: Row; own: Row; theirs: Row }> {
  let own = "";
  let theirs = "";
  let personal = "";
  const made = await signedInWorld({
    setup: ({ acct }: { acct: Acct }) => {
      theirs = acct.addSharedVault({ role: "writer" });
      own = addOwnSharedVault(acct);
      acct.vaultNames = new Map([[theirs, LOOKALIKE], [own, "Family"]]);
      if (contact !== null) acct.state.contacts = { [OWNER.userId]: contact };
      personal = (acct as unknown as { personalVaultId: string }).personalVaultId;
    },
  });
  await settle(80);
  const w = made.w as unknown as { popup(m: { type: string }): Promise<any> };
  const answer = await w.popup({ type: "saveVaults" });
  // The rig: the switch is offered, and the personal vault and both shared vaults have a row.
  assert.equal(answer?.locked, false, JSON.stringify(answer));
  const lines = drawnOwnerRows(answer.rows);
  const row = (id: string, what: string) => {
    const r = lines.find((l) => l.vaultId === id);
    assert.ok(r !== undefined, `the rig: a row for ${what}: ${JSON.stringify(answer.rows)}`);
    return r;
  };
  const got = { personal: row(personal, "the personal vault"), own: row(own, "Family"), theirs: row(theirs, "the look-alike") };
  assert.ok(got.theirs.first.includes(LOOKALIKE) && got.own.first.includes("Family"), `the rig: each row by its name: ${JSON.stringify(lines)}`);
  return got;
}

const text = (r: Row) => `${r.first} ${r.second ?? ""}`;
const reads = (s: string) => s.replace(/[\p{Cc}\p{Cf}\u2028\u2029]/gu, "").replace(/\s+/gu, " ").trim();

test("the look-alike's row carries the account's label for its owner; the person's own rows carry no one's name", async () => {
  const rows = await switchRows(ownerRecord(LABEL, OWNER.identityPub));
  const label = shownName(LABEL);
  const mine = [rows.personal, rows.own].map(text);
  const found = {
    "the look-alike carries the label": text(rows.theirs).includes(label),
    "the own rows carry no one's name": mine.every((t) => !t.includes(label) && !t.includes(NOT_A_CONTACT)),
    "the own rows carry the words for the person's own": mine.every((t) => YOURS === null || t.includes(YOURS)),
    "the look-alike is not called the person's own": YOURS === null || !text(rows.theirs).includes(YOURS),
    "the look-alike and Family read differently": reads(text(rows.own).replace("Family", "")) !== reads(text(rows.theirs).replace(LOOKALIKE, "")),
  };
  assert.deepEqual(found, Object.fromEntries(Object.keys(found).map((k) => [k, true])), JSON.stringify(rows));
});

test("an owner the account keeps no contact for is shown by the fixed words, never a label", async () => {
  const rows = await switchRows(null);
  assert.deepEqual({ fixed: text(rows.theirs).includes(NOT_A_CONTACT) }, { fixed: true }, JSON.stringify(rows));
});

test("an owner whose contact record names another key is shown by the fixed words, never its label", async () => {
  const rows = await switchRows(ownerRecord(LABEL, b64Encode(boxKeypairFromSeed(rand(32)).publicKey)));
  const t = text(rows.theirs);
  assert.deepEqual({ fixed: t.includes(NOT_A_CONTACT), label: t.includes(shownName(LABEL)) }, { fixed: true, label: false }, JSON.stringify(rows));
});

// PROVES (names that read as the person's own in other ways): beside the account's own "Family", the other owner's
//   vaults "Family (1 of 2 with this name)" (the form a same-name rule may give the real one), "Family" + U+2800 (a
//   braille blank) and "Fam" + U+16FE4 + "ily" (a filler), all logs signed by that owner, whom the account keeps as a
//   contact with the log's owner key: each of their rows carries the label as the shown name makes it, "Family"'s row
//   carries no one's name, and the literal one's row and "Family"'s never read alike.
// RED TODAY: the rows draw the name and "Shared vault" with the role only (savevault.ts:105-108), no label.
const NAMES = ["Family (1 of 2 with this name)", "Family\u2800", "Fam\uD81B\uDFE4ily"] as const;

test("vaults named to read as the person's own in other ways carry their owner's label; the own vault carries none", async () => {
  const ids: string[] = [];
  let own = "";
  const made = await signedInWorld({
    setup: ({ acct }: { acct: Acct }) => {
      for (const _ of NAMES) ids.push(acct.addSharedVault({ role: "writer" }));
      own = addOwnSharedVault(acct);
      acct.vaultNames = new Map([...ids.map((id, i) => [id, NAMES[i]!] as [string, string]), [own, "Family"]]);
      acct.state.contacts = { [OWNER.userId]: ownerRecord(LABEL, OWNER.identityPub) };
    },
  });
  await settle(80);
  const w = made.w as unknown as { popup(m: { type: string }): Promise<any> };
  const answer = await w.popup({ type: "saveVaults" });
  assert.equal(answer?.locked, false, JSON.stringify(answer));
  const lines = drawnOwnerRows(answer.rows);
  const row = (id: string) => {
    const r = lines.find((l) => l.vaultId === id);
    assert.ok(r !== undefined, `the rig: a row for ${id}: ${JSON.stringify(answer.rows)}`);
    return text(r);
  };
  const theirs = ids.map(row);
  const mine = row(own);
  assert.ok(NAMES.every((n, i) => theirs[i]!.includes(n)) && mine.includes("Family"), `the rig: each row by its name: ${JSON.stringify(lines)}`);
  const label = shownName(LABEL);
  const found = {
    "each of the other owner's rows carries the label": theirs.every((t) => t.includes(label)),
    "the own vault's row carries no one's name": !mine.includes(label) && !mine.includes(NOT_A_CONTACT),
    "the literal one and Family never read alike": reads(mine) !== reads(theirs[0]!),
  };
  assert.deepEqual(found, Object.fromEntries(Object.keys(found).map((k) => [k, true])), JSON.stringify(lines));
});
