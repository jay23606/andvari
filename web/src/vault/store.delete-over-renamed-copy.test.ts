// A delete over an item renamed elsewhere since: the name is part of what changed, so the delete is refused and said,
// never sent again as a delete beaten only by the same content. Built on deleteduringsync.testkit.ts and the kits it
// builds on, which are imported here and never changed.
import { beforeAll, beforeEach, expect, it } from "vitest";
import { initSodium } from "../crypto/sodium";
import { freshDb } from "./fakesyncserver.testkit";
import { itemAt } from "./itemcounter.testkit";
import { REFUSED_DELETE_KIND, said } from "./deleteDuringSyncSeam";
import { deleteRig, syncs } from "./deleteduringsync.testkit";

const COPY_NAME = "Bank (conflict 2026-12-01)";
const QUIET = 4;

beforeAll(async () => {
  await initSodium();
});
beforeEach(() => {
  freshDb();
});

/*
 * PROVES: a conflict copy renamed elsewhere is a real change. Bob holds X, named as a conflict copy is named; a co-writer
 * renames it "Bank", keeping it, and Bob, who has not seen that, deletes X. The server refuses the delete, which comes
 * from an older base. The name is not left out when the refused delete is judged: the rename is a change, so the delete
 * is not sent again; X stays live as "Bank", and Bob's page says once that the delete was refused.
 * With the name's mark left out, the rename reads as the same content: the delete is sent again from the new revision
 * and taken, and X is gone with nothing said. "The delete is refused and not sent again" fails.
 */
it("a delete over a conflict copy renamed elsewhere is refused and said, never sent again as the same content", async () => {
  const g = await deleteRig();
  const x = await g.itemSeenAt([5], { name: COPY_NAME });
  g.peerWrites(x, itemAt(5, "Bank"), 6);
  const from = g.server.answered.length;
  await g.bob.store.remove(x).catch((e: unknown) => e);
  await syncs(g.bob, QUIET);

  const why = "a conflict copy renamed elsewhere, then deleted from an older base";
  const deletes = g.server.answered.slice(from).filter((a) => a.m.op === "delete" && a.m.itemId === x).map((a) => a.status);
  expect(deletes, `the delete is refused and not sent again (${why})`).toEqual(["conflict"]);
  expect(g.server.items.get(x)?.deleted, `X stays live (${why})`).toBe(false);
  expect(g.openRow(g.server.items.get(x)!).name, `as "Bank" (${why})`).toBe("Bank");
  expect(said(g.bob.store), `Bob's page says once that the delete was refused, and nothing else (${why})`).toEqual([REFUSED_DELETE_KIND]);
});
