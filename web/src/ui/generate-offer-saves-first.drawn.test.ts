// The generate offer of Health's Staleness tab (after a "Wrong password" verdict) saves the new password first, through
// the screen's own save road, and says that save's outcome as any save's; only a save the server took is followed by the
// site step (now change it on the site). A save that waits says it waits; one that failed says its failure and never
// the site step; without an offline copy, a save that cannot reach the server is said as that save's failure.
// Drawn over the real store, a fake server and the real offline copy; read through the seam (editorLockSeam.testkit.ts).
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import { initSodium } from "../crypto/sodium";
import { ALICE } from "../vault/fakesyncserver.testkit";
import { closePage } from "./dom.testkit";
import { OUTCOME, siteStepMark } from "./editorLockSeam.testkit";
import {
  drawScreen,
  freshProfile,
  GATE_PASSWORD,
  generateSaid,
  pressGenerateOffer,
  type Rig,
  type Screen,
  serverIs,
  type ServerIs,
  serverPassword,
  signedIn,
  toGenerateOffer,
} from "./editorLockRig.testkit";

/** Every password the generator made in this test, in order (the generator itself runs; each value is kept here). */
const made = vi.hoisted(() => [] as string[]);
vi.mock("../crypto/generator", async (real) => {
  const r = await real<typeof import("../crypto/generator")>();
  return {
    ...r,
    generatePassword: (...a: Parameters<typeof r.generatePassword>) => {
      const p = r.generatePassword(...a);
      made.push(p);
      return p;
    },
  };
});

beforeAll(async () => {
  await initSodium();
});
beforeEach(() => {
  freshProfile();
  made.length = 0;
});
afterEach(() => {
  vi.unstubAllGlobals();
});
afterAll(async () => {
  await closePage();
});

/** Alice's vault screen at the generate offer for her login, the server up until the test says otherwise. */
async function atTheOffer(copy: boolean): Promise<{ rig: Rig; screen: Screen }> {
  const rig = await signedIn(ALICE, { copy });
  const screen = await drawScreen(rig.who);
  await toGenerateOffer(screen);
  expect(serverPassword(rig), "the verdict changed no password").toBe(GATE_PASSWORD);
  return { rig, screen };
}

/** Whether the server holds, for the login, a password the generator made in this test. */
const storedGenerated = (rig: Rig): boolean => {
  const pw = serverPassword(rig);
  return pw !== undefined && pw !== GATE_PASSWORD && made.includes(pw);
};

describe("the generate offer saves the new password first", () => {
  it("the server takes the generated password before any site step is drawn; then the outcome is said, and the site step after it", async () => {
    const { rig, screen } = await atTheOffer(false);
    // At each send that reaches the server: whether the page already shows the site step.
    const stepAtSend: boolean[] = [];
    serverIs(rig, "up", () => stepAtSend.push(siteStepMark(screen.page) !== null));
    await pressGenerateOffer(screen);
    const said = generateSaid(screen.page);
    expect({
      storedGenerated: storedGenerated(rig),
      sentAtAll: stepAtSend.length > 0,
      siteStepBeforeASend: stepAtSend.some(Boolean),
      siteStepWithNothingSent: said.siteStep && stepAtSend.length === 0,
      ...said,
    }).toEqual({
      storedGenerated: true,
      sentAtAll: true,
      siteStepBeforeASend: false,
      siteStepWithNothingSent: false,
      outcome: OUTCOME.APPLIED,
      siteStep: true,
      outcomeThenStep: true,
    });
  });

  it("a save the server refuses says its failure, never the site step, and the login keeps its password", async () => {
    const { rig, screen } = await atTheOffer(false);
    serverIs(rig, "refuses-the-login");
    await pressGenerateOffer(screen);
    expect({ ...generateSaid(screen.page), serverPassword: serverPassword(rig) }).toEqual({
      outcome: OUTCOME.FAILED,
      siteStep: false,
      outcomeThenStep: false,
      serverPassword: GATE_PASSWORD,
    });
  });
});

describe("with the offline copy on, the outcome is the save's own", () => {
  it("taken: the site step follows; not sent: it waits, never the saved-first line; a 429 or a 503: it waits, or it failed with no site step", async () => {
    const red: string[] = [];
    const modes: ServerIs[] = ["up", "unreachable", "rate-limited", "server-fault"];
    for (const mode of modes) {
      // Each mode in a browser profile of its own (its own offline copy).
      freshProfile();
      made.length = 0;
      const { rig, screen } = await atTheOffer(true);
      serverIs(rig, mode);
      await pressGenerateOffer(screen);
      const said = generateSaid(screen.page);
      const row = `${mode}: ${JSON.stringify(said)}`;
      if (said.outcome === null) red.push(`${row}: no outcome is said`);
      else if (mode === "up") {
        if (said.outcome !== OUTCOME.APPLIED) red.push(`${row}: a save the server took is said as another kind`);
        if (!said.outcomeThenStep) red.push(`${row}: the site step does not follow the outcome`);
        if (!storedGenerated(rig)) red.push(`${row}: the server does not hold the generated password`);
      } else {
        // Nothing reached the server: the outcome is never "taken", and nothing changed there.
        if (serverPassword(rig) !== GATE_PASSWORD) red.push(`${row}: the server's password changed`);
        const allowed: string[] = mode === "unreachable" ? [OUTCOME.WAITING] : [OUTCOME.WAITING, OUTCOME.FAILED];
        if (!allowed.includes(said.outcome)) red.push(`${row}: said as ${said.outcome}, where ${allowed.join(" or ")} is right`);
        if (said.outcome === OUTCOME.FAILED && said.siteStep) red.push(`${row}: a failed save offers the site step`);
        if (said.outcome === OUTCOME.WAITING && said.siteStep && !said.outcomeThenStep) red.push(`${row}: a site step is drawn before the waiting outcome`);
      }
      await screen.unmount();
    }
    expect(red).toEqual([]);
  }, 120_000);
});

describe("with no offline copy, a save that cannot reach the server", () => {
  it("is said as the save's failure, with no site step and no saved-first line, and the server keeps the old password", async () => {
    const { rig, screen } = await atTheOffer(false);
    serverIs(rig, "unreachable");
    await pressGenerateOffer(screen);
    const said = generateSaid(screen.page);
    expect({
      outcome: said.outcome,
      siteStep: said.siteStep,
      serverPassword: serverPassword(rig),
    }).toEqual({
      outcome: OUTCOME.FAILED,
      siteStep: false,
      serverPassword: GATE_PASSWORD,
    });
  });
});
