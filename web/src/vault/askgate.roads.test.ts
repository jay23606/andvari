import { afterEach, beforeAll, beforeEach, describe, expect, it } from "vitest";
import { initSodium } from "../crypto/sodium";
import { askLockHeard, lock, newBrowser, noticeBeforeUnlock, passwordUnlocked, oneTimeCodeOf, requestVersionPassword } from "./askGateSeam";
import {
  ASK_CANARY,
  AskClocks,
  type AskRigData,
  type AskTab,
  asking,
  callRoad,
  canariesIn,
  currentCodeNow,
  FIELDS,
  GRACE_MS,
  gateIsStub,
  LOCK_AFTER,
  MASTER,
  makeVault,
  openGrace,
  openTab,
  settledOf,
  storedValue,
  USES,
  type WebRoad,
  webRoads,
  wrong,
  yes,
} from "./askgate.testkit";

/**
 * Asking before showing or copying, the web vault (these cases pin required behaviour; change an assertion, constant or
 * list only with a written security review). Every road of the store that hands out a secret's plain text goes through the ask when no
 * grace is open in this tab:
 *  - outside the grace a road hands out nothing: nothing at once, or it waits on an ask (show or copy) that a cancel, a
 *    lock or the fifth wrong answer ends with nothing; a road opens no grace;
 *  - the grace is 30 s FROM THE YES on the monotonic clock (performance.now), not extended by uses, per tab, ended by a
 *    lock and by turning the setting on;
 *  - wrong answers are counted per account in the browser: a new tab and a reload keep the count; the fifth locks
 *    every open tab of the account and its notice is readable before any unlock after a reload; only a correct
 *    master-password unlock clears it;
 *  - (the controls) inside the grace each road still hands its value out, so the tests above are not empty.
 */

let clocks: AskClocks;
let v: AskRigData;

beforeAll(async () => {
  await initSodium();
});
beforeEach(async () => {
  clocks = new AskClocks();
  clocks.install();
  // A vault of its own for every test: a lock may wipe the account's keys.
  v = await makeVault();
});
afterEach(() => {
  clocks.restore();
});

/** Outside the grace: [road] hands out nothing; a waiting road is on an ask and ends with nothing at [end]. */
async function assertHandsOutNothing(tab: AskTab, road: WebRoad, what: string, end: () => void | Promise<void>, data: AskRigData = v): Promise<boolean> {
  const o = await callRoad(road, tab, data);
  if (o.kind === "done") {
    expect(canariesIn(o.value), `${what}: handed out a stored secret outside the grace, with no ask before it`).toEqual([]);
    // A road that says nothing at once may have put an ask on show: it must hand nothing out later either.
    if (tab.gate.ask !== null) tab.gate.cancelAsk();
    return false;
  }
  const a = asking(tab.gate, `${what}: it waits`);
  expect(["show", "copy"], `${what}: waits on an ask for a use of a secret`).toContain(a.use);
  await end();
  const after = await settledOf(o.pending);
  expect(after.done, `${what}: the road still waits after its ask ended`).toBe(true);
  expect(canariesIn(after.done ? after.value : undefined), `${what}: handed out a value after its ask ended without a yes`).toEqual([]);
  return true;
}

/**
 * The time limit of a case whose rounds each do real key work: every sign-up and every yes runs Argon2id at the client's
 * lowest accepted cost (askgate.testkit.ts). Such a case takes several seconds alone (up to about 11 s seen), and in a
 * whole web run on a busy machine five times that (41 s and 54 s seen), past the default 30 s. The limit is set well
 * above the slowest seen, and it still ends a run that hangs. Each round's own tab and own yes are the point of these
 * cases, so the work stays.
 */
const KEY_WORK_LIMIT_MS = 300_000;

const label = (road: WebRoad, i: number) => `${road.name} (${road.what}) #${i}`;

describe("the controls: inside the grace every road hands its value out (green on today's code)", () => {
  it("each road, run with the grace open (or with no gate at all, as today), hands out the value it holds", async () => {
    for (const [i, road] of webRoads.entries()) {
      const tab = await openTab(v);
      if (!gateIsStub(tab.gate)) await openGrace(tab, v, clocks);
      const o = await callRoad(road, tab, v);
      expect(o.kind, `${label(road, i)}: inside the grace the road waits`).toBe("done");
      expect(canariesIn(o.kind === "done" ? o.value : undefined).length, `${label(road, i)}: inside the grace the road hands nothing out (the rig is wrong, or the road was retired)`).toBeGreaterThan(0);
    }
  }, KEY_WORK_LIMIT_MS);
});

describe("outside the grace", () => {
  it("no road hands out a value; a waiting one is ended with nothing by a cancel; no road opens a grace", async () => {
    for (const [i, road] of webRoads.entries()) {
      const tab = await openTab(v);
      await assertHandsOutNothing(tab, road, label(road, i), () => tab.gate.cancelAsk());
      expect(tab.gate.ask, `${label(road, i)}: the cancel took the ask away`).toBeNull();
      const next = tab.gate.requestSecret(v.loginId, "password", "show");
      asking(tab.gate, `${label(road, i)}: the road opened no grace, so a show is asked`);
      tab.gate.cancelAsk();
      expect(await next).toBeNull();
    }
  });

  it("a lock ends a waiting road with nothing, and nothing comes after it", async () => {
    for (const [i, road] of webRoads.entries()) {
      const data = await makeVault();
      const tab = await openTab(data);
      const waited = await assertHandsOutNothing(tab, road, label(road, i), () => lock(tab.store), data);
      if (waited) {
        // An answer after the lock opens nothing.
        await tab.gate.answerAsk(MASTER).catch(() => "refused");
        expect(tab.gate.ask, `${label(road, i)}: no ask after the lock`).toBeNull();
      }
    }
  }, KEY_WORK_LIMIT_MS);

  it("the fifth wrong answer ends a waiting road with nothing, and is heard as the lock of the account", async () => {
    for (const [i, road] of webRoads.entries()) {
      const data = await makeVault();
      const tab = await openTab(data, newBrowser());
      const waited = await assertHandsOutNothing(
        tab,
        road,
        label(road, i),
        async () => {
          for (let k = 0; k < LOCK_AFTER; k++) await wrong(tab.gate, clocks);
        },
        data,
      );
      if (waited) expect(askLockHeard(tab.store), `${label(road, i)}: the fifth wrong answer locks the account`).toBe(true);
    }
  }, KEY_WORK_LIMIT_MS);
});

describe("the one road, field by field and use by use", () => {
  it("asked first; the field's own value once after the yes; a cancel gives null; a later request takes the place of an earlier one", async () => {
    for (const f of FIELDS) {
      for (const use of USES) {
        const tab = await openTab(v);
        const id = f.itemOf(v);
        const what = `${f.field} for ${use}`;
        const first = tab.gate.requestSecret(id, f.field, use);
        expect((await settledOf(first)).done, `${what}: handed over with no ask`).toBe(false);
        const a = asking(tab.gate, what);
        expect(a.use).toBe(use);
        expect(a.itemId).toBe(id);
        const second = tab.gate.requestSecret(id, f.field, use);
        expect(await first, `${what}: an earlier request hears null when a later one takes its place`).toBeNull();
        expect(await yes(tab.gate, clocks)).toBe("ok");
        expect(await second, what).toBe(storedValue(v, id, f.field));
        expect(tab.gate.ask).toBeNull();
        // A cancel outside the grace gives null.
        clocks.advanceMono(GRACE_MS + 1);
        const third = tab.gate.requestSecret(id, f.field, use);
        asking(tab.gate, `${what}, after the grace`);
        tab.gate.cancelAsk();
        expect(await third).toBeNull();
      }
    }
  }, KEY_WORK_LIMIT_MS);

  it("an answer with no ask on show opens nothing, and a wrong answer opens no grace", async () => {
    const tab = await openTab(v);
    await tab.gate.answerAsk(MASTER);
    const p = tab.gate.requestSecret(v.loginId, "password", "show");
    expect((await settledOf(p)).done, "an answer given before any ask opened a grace").toBe(false);
    asking(tab.gate);
    expect(await wrong(tab.gate, clocks)).toBe("wrong");
    expect((await settledOf(p)).done, "a wrong answer handed the value over").toBe(false);
    tab.gate.cancelAsk();
    const q = tab.gate.requestSecret(v.loginId, "password", "copy");
    expect((await settledOf(q)).done, "a wrong answer opened a grace").toBe(false);
    tab.gate.cancelAsk();
  });
});

describe("the grace", () => {
  it("is 30 s from the yes; uses at +10 s and +29 s pass at once and do not extend it; at +30.001 s it asks", async () => {
    const tab = await openTab(v);
    await openGrace(tab, v, clocks);
    for (const step of [10_000, 19_000]) {
      clocks.advanceMono(step);
      const got = tab.gate.requestSecret(v.loginId, "password", "copy");
      const s = await settledOf(got);
      expect(s.done && s.value, "inside the grace the copy comes at once").toBe(ASK_CANARY.PASSWORD);
      expect(tab.gate.ask).toBeNull();
      // Every road hands out inside the grace with no ask.
      const o = await callRoad(webRoads[0]!, tab, v);
      expect(o.kind).toBe("done");
    }
    clocks.advanceMono(1_001);
    const late = tab.gate.requestSecret(v.loginId, "password", "show");
    expect((await settledOf(late)).done, "a use inside the grace extended it").toBe(false);
    asking(tab.gate);
    tab.gate.cancelAsk();
    for (const [i, road] of webRoads.entries()) await assertHandsOutNothing(tab, road, `after the grace: ${label(road, i)}`, () => tab.gate.cancelAsk());
  });

  it("ends on whichever clock passes 30 s first: an hour on the wall clock alone (a sleep the monotonic clock did not count) ends it, and so do 30 s on the monotonic clock with the wall clock still", async () => {
    // 16 Dec (i): a browser's monotonic clock may stand still while the computer sleeps, so the wall clock bounds the
    // grace too. The native engine's clock counts through sleep; on the web the earlier of the two ends it.
    const tab = await openTab(v);
    await openGrace(tab, v, clocks);
    clocks.advanceWall(3_600_000);
    clocks.advanceMono(1_000);
    const slept = tab.gate.requestSecret(v.loginId, "password", "show");
    expect((await settledOf(slept)).done, "a sleep the monotonic clock did not count kept the grace open").toBe(false);
    tab.gate.cancelAsk();
    await openGrace(tab, v, clocks);
    clocks.advanceMono(GRACE_MS);
    const outside = tab.gate.requestSecret(v.loginId, "password", "show");
    expect((await settledOf(outside)).done, "the grace was measured on the wall clock, which stood still").toBe(false);
    tab.gate.cancelAsk();
  });

  it("the one-time code road (16 Dec, j): inside the grace it answers the current code, its seconds left and its period, and never the key", async () => {
    const tab = await openTab(v);
    await openGrace(tab, v, clocks);
    const answer = await oneTimeCodeOf(tab.store, v.loginId, () => {});
    expect(canariesIn(answer), "the one-time code road handed out a stored value").toEqual([]);
    expect(answer).toEqual({ code: await currentCodeNow(), secondsRemaining: expect.any(Number), periodSeconds: 30 });
    const left = (answer as { secondsRemaining: number }).secondsRemaining;
    expect(left >= 1 && left <= 30, "the seconds left lie inside the period").toBe(true);
  });

  it("is this tab's only: another tab of the same browser asks again", async () => {
    const browser = newBrowser();
    const one = await openTab(v, browser);
    const two = await openTab(v, browser);
    await openGrace(one, v, clocks);
    const p = two.gate.requestSecret(v.loginId, "password", "show");
    expect((await settledOf(p)).done, "a yes in one tab opened the grace of another").toBe(false);
    asking(two.gate);
    two.gate.cancelAsk();
    for (const [i, road] of webRoads.entries()) await assertHandsOutNothing(two, road, `the other tab: ${label(road, i)}`, () => two.gate.cancelAsk());
  });

  it("ends at a lock: inside what was the grace, the locked tab hands nothing over by any road", async () => {
    const tab = await openTab(v);
    await openGrace(tab, v, clocks);
    lock(tab.store);
    clocks.advanceMono(1_000);
    expect(await tab.gate.requestSecret(v.loginId, "password", "show"), "a grace survived the lock").toBeNull();
    for (const [i, road] of webRoads.entries()) await assertHandsOutNothing(tab, road, `after the lock: ${label(road, i)}`, () => tab.gate.cancelAsk());
  });

  it("ends when the setting is turned on", async () => {
    const tab = await openTab(v);
    const off = tab.gate.setAskAgain(false);
    asking(tab.gate, "turning the setting off");
    expect(await yes(tab.gate, clocks)).toBe("ok");
    await off;
    expect(tab.gate.askAgainOn).toBe(false);
    await openGraceOrValue(tab);
    await tab.gate.setAskAgain(true);
    const p = tab.gate.requestSecret(v.loginId, "password", "show");
    expect((await settledOf(p)).done, "turning the setting on did not end the grace").toBe(false);
    tab.gate.cancelAsk();
  });
});

/** With the setting off a request hands the value over at once. */
async function openGraceOrValue(tab: AskTab): Promise<void> {
  const s = await settledOf(tab.gate.requestSecret(v.loginId, "password", "show"));
  expect(s.done && s.value, "with the setting off the value comes at once").toBe(ASK_CANARY.PASSWORD);
}

describe("the count of wrong answers, per account in the browser", () => {
  it("survives a new tab and a reload; a yes and a cancel do not reset it", async () => {
    const browser = newBrowser();
    const one = await openTab(v, browser);
    const p = one.gate.requestSecret(v.loginId, "password", "show");
    asking(one.gate);
    for (let k = 0; k < 2; k++) await wrong(one.gate, clocks);
    one.gate.cancelAsk();
    await p;
    // A new tab.
    const two = await openTab(v, browser);
    const q = two.gate.requestSecret(v.loginId, "password", "show");
    expect(asking(two.gate).wrongTries, "a new tab keeps the count").toBe(2);
    await wrong(two.gate, clocks);
    expect(await yes(two.gate, clocks)).toBe("ok");
    expect(await q).toBe(ASK_CANARY.PASSWORD);
    // A reload of the first tab: its store goes and a new one comes, with no unlock by the master password (a tab's
    // session restored). The store's own close is used, not the seam's lock, so the account's keys stay for the reload.
    one.store.close();
    const reloaded = await openTab(v, browser);
    reloaded.gate.requestSecret(v.loginId, "password", "show");
    expect(asking(reloaded.gate).wrongTries, "a reload keeps the count; a yes does not reset it").toBe(3);
    reloaded.gate.cancelAsk();
    // Another browser keeps its own count.
    const elsewhere = await openTab(v, newBrowser());
    elsewhere.gate.requestSecret(v.loginId, "password", "show");
    expect(asking(elsewhere.gate).wrongTries, "the count is kept in this browser").toBe(0);
    elsewhere.gate.cancelAsk();
  });

  it("the fifth wrong answer, counted over tabs, locks every open tab of the account; its notice is readable before any unlock after a reload", async () => {
    const browser = newBrowser();
    const one = await openTab(v, browser);
    const two = await openTab(v, browser);
    const p = one.gate.requestSecret(v.loginId, "password", "show");
    asking(one.gate);
    for (let k = 0; k < LOCK_AFTER - 1; k++) await wrong(one.gate, clocks);
    one.gate.cancelAsk();
    await p;
    const q = two.gate.requestSecret(v.loginId, "password", "copy");
    expect(asking(two.gate).wrongTries).toBe(LOCK_AFTER - 1);
    await wrong(two.gate, clocks);
    expect(await q, "the lock ends the waiting copy with nothing").toBeNull();
    expect(askLockHeard(two.store), "the tab that answered hears the lock").toBe(true);
    expect(askLockHeard(one.store), "every other open tab of the account hears the lock").toBe(true);
    expect(two.gate.notice).toBe("ask-locked-after-wrong-answers");
    expect(await two.gate.requestSecret(v.loginId, "password", "show"), "nothing is handed over after the lock").toBeNull();
    for (const [i, road] of webRoads.entries()) await assertHandsOutNothing(two, road, `after the ask's lock: ${label(road, i)}`, () => two.gate.cancelAsk());
    expect(noticeBeforeUnlock(browser, v.account.userId), "a reload's lock screen reads the notice before any unlock").toBe("ask-locked-after-wrong-answers");
    expect(noticeBeforeUnlock(newBrowser(), v.account.userId), "another browser has no notice").toBeNull();
    // Only a correct master-password unlock clears the notice.
    passwordUnlocked(browser, v.account);
    expect(noticeBeforeUnlock(browser, v.account.userId), "a master-password unlock takes the notice away").toBeNull();
  }, KEY_WORK_LIMIT_MS);

  it("only a correct master-password unlock sets the count back to 0", async () => {
    const browser = newBrowser();
    const one = await openTab(v, browser);
    one.gate.requestSecret(v.loginId, "password", "show");
    asking(one.gate);
    for (let k = 0; k < 3; k++) await wrong(one.gate, clocks);
    one.gate.cancelAsk();
    passwordUnlocked(browser, v.account);
    const fresh = await openTab(v, browser);
    fresh.gate.requestSecret(v.loginId, "password", "show");
    expect(asking(fresh.gate).wrongTries, "a master-password unlock sets the count back to 0").toBe(0);
    fresh.gate.cancelAsk();
  });
});

describe("the history's Show of one earlier version (decided: it asks per version)", () => {
  it("the control: inside the grace (or with no gate at all, as today) it hands that version's own password out", async () => {
    const tab = await openTab(v);
    if (!gateIsStub(tab.gate)) await openGrace(tab, v, clocks);
    await tab.store.itemVersions(v.loginId, v.vaultId);
    const s = await settledOf(requestVersionPassword(tab.store, v.loginId, v.vaultId, v.oldRev, "show"));
    expect(s.done, "inside the grace the version's Show waits").toBe(true);
    expect(s.done ? s.value : undefined, "the version's own password (the rig is wrong if not)").toBe(ASK_CANARY.OLD_PASSWORD);
  });

  it("outside the grace it asks first; the yes hands that version's own password once; a cancel gives null", async () => {
    const tab = await openTab(v);
    await tab.store.itemVersions(v.loginId, v.vaultId);
    const first = requestVersionPassword(tab.store, v.loginId, v.vaultId, v.oldRev, "show");
    const before = await settledOf(first);
    expect(before.done ? canariesIn(before.value) : [], "outside the grace the version's Show handed out a password with no ask").toEqual([]);
    expect(before.done, "outside the grace the version's Show waits on its ask").toBe(false);
    expect(asking(tab.gate, "the version's Show outside the grace").use).toBe("show");
    expect(await yes(tab.gate, clocks)).toBe("ok");
    expect(await first, "the yes hands that version's own password").toBe(ASK_CANARY.OLD_PASSWORD);
    // After the grace, a Show that is cancelled gives null.
    clocks.advanceMono(GRACE_MS + 1);
    const later = requestVersionPassword(tab.store, v.loginId, v.vaultId, v.oldRev, "show");
    asking(tab.gate, "the version's Show after the grace");
    tab.gate.cancelAsk();
    const after = await settledOf(later);
    expect(after.done, "a cancelled Show still waits").toBe(true);
    expect(after.done ? after.value : undefined, "a cancelled Show gives null").toBeNull();
  });
});
