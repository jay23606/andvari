// node --test. The public server's line in the first popup's server choice, drawn (testing/popupkit.ts): the text the
// popup puts on the page is, byte for byte, the approved words "Free, best effort, offered in the US, 13+" with a
// middle dot (U+00B7, UTF-8 C2 B7) between the parts.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import * as T from "./copy.ts";
import { drawPopup, lockedStatus, type Answer } from "./testing/popupkit.ts";

/** The approved line's UTF-8 bytes, in hex. */
const APPROVED_HEX =
  "4672656520c2b7206265737420656666" + "6f727420c2b7206f6666657265642069" + "6e2074686520555320c2b7203133" + "2b";

/** A worker with no server chosen yet: the popup draws the server choice. */
const noServer: Answer = (msg) => {
  switch (msg.type) {
    case "serverInfo":
      return { url: null, trustedStore: true, block: { kind: "no_server" } };
    case "status":
      return lockedStatus;
    default:
      return undefined;
  }
};

test("the server choice draws the public server's line as the approved words, byte for byte", async () => {
  const p = await drawPopup(noServer);
  try {
    await p.settle(150);
    assert.deepEqual(p.errors, []);
    assert.equal(p.byId("confirm-server-h").textContent, T.CHOOSE_YOUR_SERVER, "the server choice is drawn");
    const lead = p.byId("confirm-server-lead");
    assert.equal(lead.hidden, false, "the line is shown");
    const drawn = String(lead.textContent);
    assert.equal(Buffer.from(drawn, "utf8").toString("hex"), APPROVED_HEX);
    const dot = String.fromCharCode(0xb7);
    assert.equal(drawn, ["Free", "best effort", "offered in the US", "13+"].join(` ${dot} `));
  } finally {
    p.dispose();
  }
});
