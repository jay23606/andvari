// A vault someone shares with this account, in the browser. The sender is a contact current here, but the comparison
// codes were never compared with them on this account: whoever answered the link first may be on the other end. The
// owner's side never shares with such a contact without a warning; the invitation must say it too. It says so for an
// uncompared sender and not for a compared one; accepting stays the person's choice, from an invitation that said it;
// and it follows this account's own contact record as it is now, never the sender's side or anything the server serves.
// Driven through the real VaultStore, SharedLogSession and VaultLogStore against a fake server, and the invitation drawn
// by the real SharedPrompts over the same session.
import { createElement } from "react";
import { renderToStaticMarkup } from "react-dom/server";
import { beforeAll, describe, expect, it } from "vitest";
import { initSodium } from "../crypto/sodium";
import { SharedPrompts } from "../ui/SharedPrompts";
import { ALICE, BOB, browser, type Browser, contact, FakeSyncServer, freshDb, listed, person } from "./fakesyncserver.testkit";
import { askSaysUncompared, DRAWN_MARK } from "./incomingUncomparedSeam";
import type { SharedAsk } from "./sharedlogs";
import { LogActionError } from "./store";

/**
 * Alice and Bob, each in a browser of their own. Alice's record of Bob says [aliceComparedBob], Bob's record of Alice says
 * [bobComparedAlice]. With [share], Alice creates "Family" and adds Bob as a writer, and Bob's browser syncs.
 */
async function pair(opts: { bobComparedAlice: boolean; aliceComparedBob?: boolean; share?: boolean }) {
  freshDb();
  const server = new FakeSyncServer();
  const a = person(ALICE);
  const b = person(BOB);
  const alice = await browser(server, a, [{ ...contact(b, "Bob"), compared: opts.aliceComparedBob ?? true }]);
  const bob = await browser(server, b, [{ ...contact(a, "Alice"), compared: opts.bobComparedAlice }]);
  const v = await alice.store.createSharedVault("Family");
  if (opts.share !== false) {
    await alice.store.addVaultMember(v, BOB, "writer");
    await bob.store.sync();
  }
  return { server, alice, bob, v };
}

const askOf = (who: Browser, vaultId: string): SharedAsk | undefined => who.shared.pendingAsks().find((x) => x.vaultId === vaultId);

/** The prompts above the vault list, as [who]'s page draws them. */
const drawn = (who: Browser): string => renderToStaticMarkup(createElement(SharedPrompts, { shared: who.shared, onChanged: () => {} }));

/**
 * [who]'s record of [userId] replaced by one with the same key and [compared] as given, as another device of the account
 * leaves it: compared, after its own typed match; not compared, after the contact was removed and made again through a new
 * link that answered under the same key.
 */
async function recordSays(who: Browser, userId: string, compared: boolean): Promise<void> {
  await who.shared.accountState.update((doc) => {
    const rec = doc.contacts.get(userId)!;
    return { ...doc, contacts: new Map([...doc.contacts, [userId, { ...rec, compared }]]) };
  });
  expect(who.shared.accountState.local().contacts.get(userId)?.compared).toBe(compared);
}

describe("the invitation to a vault from a contact whose codes were not compared says so", () => {
  beforeAll(async () => {
    await initSodium();
  });

  it("an uncompared sender: the ask says it, and the drawn invitation shows it before its buttons", async () => {
    // Alice compared Bob on her side; Bob never compared Alice.
    const { bob, v } = await pair({ bobComparedAlice: false });
    const ask = askOf(bob, v);
    expect(ask, "the invitation stands").toBeDefined();
    expect(listed(bob.store, v), "never taken in unasked").toBe(false);
    expect(askSaysUncompared(ask!), "the ask says Alice's codes were not compared").toBe(true);
    const html = drawn(bob);
    expect(html).toContain("Family");
    expect(DRAWN_MARK, "the invitation draws the state").not.toBeNull();
    expect(DRAWN_MARK!.length).toBeGreaterThan(0);
    const at = html.indexOf(DRAWN_MARK!);
    expect(at, html).toBeGreaterThanOrEqual(0);
    const button = html.indexOf("<button");
    expect(button, html).toBeGreaterThan(at);
  });

  it("control: a compared sender's ask says nothing of it, and the drawn invitation does not show it", async () => {
    const { bob, v } = await pair({ bobComparedAlice: true });
    const ask = askOf(bob, v);
    expect(ask, "the invitation stands").toBeDefined();
    expect(askSaysUncompared(ask!)).toBe(false);
    const html = drawn(bob);
    expect(html).toContain("Family");
    if (DRAWN_MARK !== null) expect(html).not.toContain(DRAWN_MARK);
  });

  it("control: accepting an uncompared sender's vault stays the person's choice", async () => {
    const { bob, v } = await pair({ bobComparedAlice: false });
    const ask = askOf(bob, v)!;
    expect((await bob.shared.answer(ask, true)).kind).toBe("adopted");
    await bob.store.sync();
    expect(listed(bob.store, v)).toBe(true);
  });

  it("control: the sender's own record does not decide it: Alice's record of Bob not compared, Bob's of Alice compared, says nothing", async () => {
    // Alice's side cannot share with an uncompared contact from the store (the owner's refusal, the control below), so her
    // record of Bob is not compared only after the share is signed: what Bob's browser shows then is unchanged.
    const { alice, bob, v } = await pair({ bobComparedAlice: true });
    await recordSays(alice, BOB, false);
    await bob.store.sync();
    const ask = askOf(bob, v);
    expect(ask, "the invitation stands").toBeDefined();
    expect(askSaysUncompared(ask!)).toBe(false);
  });

  it("a sender compared after the invitation was raised: the invitation now on show says nothing of it, and accepts", async () => {
    const { bob, v } = await pair({ bobComparedAlice: false });
    const first = askOf(bob, v)!;
    expect(askSaysUncompared(first), "raised while Alice is not compared: it says so").toBe(true);
    await recordSays(bob, ALICE, true);
    await bob.store.sync();
    const now = askOf(bob, v);
    expect(now, "the invitation still stands").toBeDefined();
    expect(askSaysUncompared(now!)).toBe(false);
    if (DRAWN_MARK !== null) expect(drawn(bob)).not.toContain(DRAWN_MARK);
    expect((await bob.shared.answer(now!, true)).kind).toBe("adopted");
  });

  it("an invitation raised while the sender was compared accepts nothing once this account's record says they are not; the one now on show says it, and accepts", async () => {
    const { bob, v } = await pair({ bobComparedAlice: true });
    const earlier = askOf(bob, v)!;
    expect(askSaysUncompared(earlier), "the bed: raised while Alice is compared").toBe(false);
    await recordSays(bob, ALICE, false);
    await bob.store.sync();
    const now = askOf(bob, v);
    expect(now, "an invitation still stands").toBeDefined();
    expect(askSaysUncompared(now!), "the invitation on show says Alice is not compared").toBe(true);

    const out = await bob.shared.answer(earlier, true);
    expect(out.kind, "the earlier invitation accepts nothing").not.toBe("adopted");
    await bob.store.sync();
    expect(listed(bob.store, v), "nothing taken in from it").toBe(false);
    const still = askOf(bob, v);
    expect(still, "the invitation stands to be answered").toBeDefined();
    expect(askSaysUncompared(still!)).toBe(true);
    expect((await bob.shared.answer(still!, true)).kind).toBe("adopted");
    await bob.store.sync();
    expect(listed(bob.store, v)).toBe(true);
  });

  it("control: the owner's side still refuses to add a contact whose codes were not compared, and nothing is offered", async () => {
    const { server, alice, bob, v } = await pair({ bobComparedAlice: true, aliceComparedBob: false, share: false });
    let refused: unknown = null;
    try {
      await alice.store.addVaultMember(v, BOB, "writer");
    } catch (e) {
      refused = e;
    }
    expect(refused instanceof LogActionError && refused.outcome.kind === "not_allowed" && refused.outcome.reason === "not_compared", String(refused)).toBe(true);
    expect(server.logs.get(v)?.length, "nothing signed beyond the genesis").toBe(1);
    await bob.store.sync();
    expect(askOf(bob, v)).toBeUndefined();
  });
});
