import { beforeAll, beforeEach, describe, expect, it } from "vitest";
import type { WireItem } from "../api/types";
import { initSodium } from "../crypto/sodium";
import { freshDb } from "./fakesyncserver.testkit";
import { itemAt, passwordAt, SECOND_PASSWORD, withPassword } from "./itemcounter.testkit";
import { checkRig, triedPutsOf } from "./itemcountercheck.testkit";

/**
 * The flag's clear in the web store: a seal over the row that carries the conflict flag, one above the item's archived
 * versions as the browser read them, sent from the flagged row's rev. A version a co-writer writes after that read makes
 * the server take the clear as a conflict, so that version is kept and never written over by a seal below it. Over the
 * real VaultStore, on the fake server of itemcounter.testkit.ts, which grades puts as the real server grades them.
 */
describe("the flag's clear goes from the flagged row's rev", () => {
  beforeAll(async () => {
    await initSodium();
  });
  beforeEach(() => {
    freshDb();
  });

  // PROVES: the clear of a flagged row goes from that row's rev, sealed one above the versions the browser read (4); a
  //   co-writer's version (9) that reaches the server after that read, just before the clear, makes the server take the
  //   clear as a conflict, not as a seal applied over the version at 9. That version is then kept as a copy, and the
  //   clear taken after it is sealed above it.
  it("a version written after the clear read the item's versions makes the clear a conflict: that version is kept as a copy, and the flag is then cleared above it", async () => {
    const g = await checkRig();
    g.server.grades = true;
    const x = await g.itemSeenAt([1], { by: [g.alice] });
    for (const k of [2, 3, 4]) g.peerWrites(x, itemAt(k), k);
    // An edit made offline over the version at 1 is sent late: it wins as the live row, flagged, and the version at 4
    // goes into the item's history.
    const flagged = g.peerWrites(x, withPassword(itemAt(1), SECOND_PASSWORD), 2, true);
    // A co-writer's version reaches the server after Alice's browser read the item's versions, just before its clear.
    let newer: WireItem | undefined;
    g.server.noAnswerFor = (m) => {
      if (newer === undefined && m.op === "put" && m.itemId === x) newer = g.peerWrites(x, itemAt(9), 9);
      return false;
    };
    const before = g.server.tried.length;
    await g.alice.store.sync();
    const clear = triedPutsOf(g.server, x, before)[0];
    expect(newer, "rig: the co-writer's version reached the server just before the clear").toBeDefined();
    expect(clear?.baseItemRev, "the clear goes from the flagged row's rev").toBe(flagged.rev);
    expect(g.counterOfPut(clear!), "sealed one above the versions the browser read").toBe(5);
    expect(g.server.pushed.get(clear!.mutationId)?.status, "so the server takes it as a conflict over the co-writer's version").toBe("conflict");

    await g.alice.store.sync();
    const applied = triedPutsOf(g.server, x, before).filter((m) => g.server.pushed.get(m.mutationId)?.status === "applied");
    expect(applied.map((m) => g.counterOfPut(m)), "the clear the server took after it is sealed above the co-writer's version").toEqual([10]);
    expect(g.server.items.get(x)!.conflict, "and the flag is cleared").toBe(false);
    expect(
      g.copiesOf(x).map((r) => g.openRow(r).login?.password),
      "the co-writer's version is kept as a copy",
    ).toContain(passwordAt(9));
  });
});
