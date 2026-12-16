// node --test. The lock after the fifth wrong answer, and master password only, never rest on a store that fails with no
// word: with a store whose writes fail, the fifth wrong answer still locks and leaves master password only; a record
// that cannot be read, or reads as no record at all, is master password only; a missing record is not.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import { ASK_LOCK_AFTER, AskWorker, askRecordKey, type AskStore } from "./askagain.ts";

const ACCOUNT = "acct-fault";

function worker(store: AskStore) {
  let locks = 0;
  const w = new AskWorker({
    store,
    monoNow: () => 0,
    check: async () => "wrong",
    lockVault: async () => {
      locks += 1;
    },
  });
  return { w, locks: () => locks };
}

const turn = () => new Promise<void>((resolve) => setImmediate(resolve));

const failingWrites: AskStore = {
  read: async () => undefined,
  write: async () => {
    throw new Error("the store cannot be written");
  },
};

test("with a store whose writes fail, every wrong answer is counted and the fifth locks with master password only", async () => {
  const { w, locks } = worker(failingWrites);
  const asked = w.pass(ACCOUNT, "show", "item-1");
  await turn();
  for (let i = 1; i < ASK_LOCK_AFTER; i++) {
    assert.equal(await w.answer(ACCOUNT, "not it"), "wrong");
    assert.equal((await w.state(ACCOUNT)).ask?.wrongTries, i, `wrong answer ${i} was not counted`);
  }
  assert.equal(locks(), 0, "the vault locked before the fifth wrong answer");
  assert.equal(await w.answer(ACCOUNT, "not it"), "wrong");
  assert.equal(locks(), 1, "the fifth wrong answer did not lock the vault");
  assert.equal(await asked, false, "the show went on after the lock");
  assert.equal(await w.masterPasswordOnly(ACCOUNT), true, "the lock left a quick unlock open");
  const locked = await w.state(null);
  assert.equal(locked.notice, "ask-locked-after-wrong-answers", "the lock screen has no notice");
  assert.equal(locked.masterPasswordOnly, true);
  await w.clearAfterPasswordUnlock(ACCOUNT);
  assert.equal(await w.masterPasswordOnly(ACCOUNT), false, "a master-password unlock did not clear what was kept in memory");
});

test("a record that cannot be read is master password only", async () => {
  const { w } = worker({
    read: async () => {
      throw new Error("the store cannot be read");
    },
    write: async () => {},
  });
  assert.equal(await w.masterPasswordOnly(ACCOUNT), true);
});

test("a record that reads as no record at all is master password only; a missing one is not", async () => {
  const kept = new Map<string, unknown>([[askRecordKey(ACCOUNT), "not a record"]]);
  const { w } = worker({ read: async (key) => kept.get(key), write: async () => {} });
  assert.equal(await w.masterPasswordOnly(ACCOUNT), true, "a record that does not read let a quick unlock in");
  assert.equal(await w.masterPasswordOnly("acct-other"), false, "a missing record shut out a quick unlock");
});
