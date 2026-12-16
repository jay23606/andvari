// A record this browser keeps at rest for itself (Account.sealLocalRecord): sealed under the account's UVK with the
// account and the purpose in the associated data, so it opens only for the same account and the same purpose.
import { beforeAll, describe, expect, it } from "vitest";
import { randomBytes } from "../crypto/provider";
import { initSodium } from "../crypto/sodium";
import { Account } from "./account";
import { accountIdOfSeed } from "./accountopen";
import { ALICE, BOB, type Person, person } from "./fakesyncserver.testkit";

beforeAll(async () => {
  await initSodium();
});

/** An unlocked account of [p], as a session opens it; [userId] in place of p's own where given (the same keys). */
async function accountOf(p: Person, userId = p.userId): Promise<Account> {
  return Account.fromOpened(
    { userId, uvk: p.uvk, identity: p.identity, signing: p.signing, genesis: null as never, personalVaultId: crypto.randomUUID(), personalVk: randomBytes(32), accountId: await accountIdOfSeed(p.seed) },
    null,
  );
}

const PLAIN = Uint8Array.from({ length: 300 }, (_, i) => (i * 7 + 3) & 0xff);

describe("a record kept at rest for this browser", () => {
  it("opens to what was sealed, for the same account and purpose, and holds none of it in the clear", async () => {
    const alice = await accountOf(person(ALICE));
    const sealed = alice.sealLocalRecord("conflict-copy", PLAIN);
    expect(alice.openLocalRecord("conflict-copy", sealed)).toEqual(PLAIN);
    const head = PLAIN.subarray(0, 32);
    const holds = sealed.some((_, i) => i + head.length <= sealed.length && head.every((x, j) => sealed[i + j] === x));
    expect(holds, "no window of the plaintext in the sealed record").toBe(false);
  });

  it("a record sealed for one purpose does not open under another", async () => {
    const alice = await accountOf(person(ALICE));
    const sealed = alice.sealLocalRecord("conflict-copy", PLAIN);
    expect(alice.openLocalRecord("upload-bodies", sealed)).toBeNull();
    expect(alice.openLocalRecord("conflict-copy-body", sealed)).toBeNull();
  });

  it("a record sealed for one account does not open under another, nor under another account holding the same keys", async () => {
    const p = person(ALICE);
    const alice = await accountOf(p);
    const sealed = alice.sealLocalRecord("conflict-copy", PLAIN);
    expect((await accountOf(person(BOB))).openLocalRecord("conflict-copy", sealed), "another account's keys").toBeNull();
    expect((await accountOf(p, BOB)).openLocalRecord("conflict-copy", sealed), "the same keys under another account").toBeNull();
  });

  it("a record changed or cut does not open, and a purpose that is not letters and dashes is refused", async () => {
    const alice = await accountOf(person(ALICE));
    const sealed = alice.sealLocalRecord("conflict-copy", PLAIN);
    const changed = sealed.slice();
    changed[changed.length - 1] = (changed[changed.length - 1] ?? 0) ^ 1;
    expect(alice.openLocalRecord("conflict-copy", changed)).toBeNull();
    expect(alice.openLocalRecord("conflict-copy", sealed.subarray(0, 20))).toBeNull();
    expect(() => alice.sealLocalRecord("conflict|copy", PLAIN)).toThrow();
  });
});
