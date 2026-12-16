// node --test. The page side of the passkey relay, as build.mjs bundles it: on a frame that is not a secure context
// the relay installs no listener, so no port a page offers there is ever taken; and the page script's replaced create
// and get carry no own toString property. A page here is the rig's stand-in window (testing/pkxrig.ts), with a
// worker that answers every request "not mine".
// Change an assertion only with a written security review.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import { PORT_EVENT } from "./passkeywire.ts";
import { PageFrame, sleep } from "./testing/pkxrig.ts";

/** No worker: every request is answered "not mine", and recorded. */
function noWorker() {
  const sent: unknown[] = [];
  return { frames: [] as unknown[], sent, w: { send: async (m: unknown) => (sent.push(m), { outcome: "notMine" }) } };
}

/** A page's own channel, offered in the handover event as the page script offers its own. */
async function offerPort(f: PageFrame) {
  const ch = new MessageChannel();
  ch.port1.unref();
  ch.port2.unref();
  const heard: unknown[] = [];
  ch.port1.onmessage = (e) => heard.push(e.data);
  const notTaken = f.win.dispatchEvent(new MessageEvent(PORT_EVENT, { cancelable: true, ports: Array.of(ch.port2) }));
  ch.port1.postMessage({ id: 1, kind: "get" });
  await sleep(50);
  ch.port1.close();
  ch.port2.close();
  return { notTaken, heard };
}

test("on a frame that is not a secure context the relay leaves no listener: a port offered there is never taken", async () => {
  const rig = noWorker();
  const f = new PageFrame(rig as any, { url: "http://login.example.com/", tabId: 1 });
  assert.equal(f.win.isSecureContext, false);
  await f.loadRelay();
  const { notTaken, heard } = await offerPort(f);
  assert.equal(notTaken, true, "no listener took the handover event");
  assert.deepEqual(heard, [], "nothing answered on the page's port");
  assert.deepEqual(rig.sent, [], "nothing reached the worker");
  f.close();
});

test("control: on a secure frame the relay takes the page script's port, and no port offered later", async () => {
  const rig = noWorker();
  const f = new PageFrame(rig as any, { url: "https://login.example.com/", tabId: 2 });
  await f.load();
  assert.notEqual(f.proto.create, f.own.create, "the page script found the relay and wrapped create");
  const { notTaken, heard } = await offerPort(f);
  assert.equal(notTaken, true, "a port offered after the page script's is not taken");
  assert.deepEqual(heard, []);
  f.close();
});

test("the page script's replaced create and get carry no own toString property", async () => {
  const rig = noWorker();
  const f = new PageFrame(rig as any, { url: "https://login.example.com/", tabId: 3 });
  await f.load();
  for (const name of ["create", "get"]) {
    const fn = Reflect.get(f.proto, name) as object;
    assert.notEqual(fn, Reflect.get(f.own, name), `${name} is replaced`);
    assert.deepEqual(Object.getOwnPropertyNames(fn).filter((p) => p === "toString"), [], `${name}: no own toString property`);
  }
  f.close();
});
