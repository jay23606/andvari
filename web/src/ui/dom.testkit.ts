import { Window } from "happy-dom";
import { act, type ReactElement } from "react";
import { beforeEach } from "vitest";

/**
 * Drawing a screen inside a test: a page (happy-dom) is put in place as this test's `window` and `document`, the component
 * is drawn into it by React itself, and the person's acts are made as a browser makes them. The page's own names that Node
 * lacks are added for the test and taken away by {@link closePage}; Node's own (its URL, fetch, storage of the test) stay.
 * happy-dom leaves a key's default action to the browser, so {@link pressEnter} does what the HTML standard has a browser
 * do with Enter: a focused button is activated (clicked), and in a text field of a form the form's default button (its
 * first submit button) is clicked, or the form is submitted where it has none.
 */
const g = globalThis as Record<string, unknown>;
let page: Window | null = null;
let added: string[] = [];

/**
 * Puts a page in place for this test file (before anything is drawn). The page is 1000 × 768, narrower than the vault's
 * two panes (1024 px and wider), so a screen is drawn in the one column these tests were written for; a test of the wide
 * or the phone layout sets its own size (`openPage().happyDOM.setViewport`).
 */
export function openPage(url = "https://vault.example.org/"): Window {
  if (page) return page;
  page = new Window({ url, width: 1000, height: 768 });
  added = [];
  for (const k of [...Object.getOwnPropertyNames(page), "window", "document"]) {
    if (k in g && k !== "window" && k !== "document") continue;
    try {
      g[k] = k === "window" ? page : (page as unknown as Record<string, unknown>)[k];
      added.push(k);
    } catch {
      /* a name the page does not let be read outside itself */
    }
  }
  g.IS_REACT_ACT_ENVIRONMENT = true;
  return page;
}

/** Takes the page and every name it added away again. */
export async function closePage(): Promise<void> {
  if (!page) return;
  for (const k of added) delete g[k];
  delete g.IS_REACT_ACT_ENVIRONMENT;
  await page.happyDOM.close();
  page = null;
}

const win = (): Window => {
  if (!page) throw new Error("openPage() first");
  return page;
};

export type Drawn = { readonly page: HTMLElement; unmount(): Promise<void> };

export async function draw(el: ReactElement): Promise<Drawn> {
  // React's page code reads the page's names when it is loaded: loaded once the page is in place.
  const { createRoot } = await import("react-dom/client");
  const page = win().document.createElement("div") as unknown as HTMLElement;
  win().document.body.appendChild(page as never);
  const root = createRoot(page);
  await act(async () => root.render(el));
  return {
    page,
    unmount: async () => {
      await act(async () => root.unmount());
      page.remove();
    },
  };
}

/**
 * Work a test cannot see from its turns: IndexedDB requests (fake-indexeddb answers on its own `setImmediate` chain) and
 * `crypto.subtle` calls (Node runs them on its thread pool). Each one is counted from its start until it has answered, so
 * {@link settle} waits for the work itself and not for a number of timer turns that a loaded machine may not give it.
 * The count lives on the global object: every test file's copy of this module shares one wrapping of the same objects.
 * Each test starts its own count: work an earlier test left behind (a request its fake clock never let answer) is not
 * this test's work.
 */
type InFlight = {
  n: number;
  /** Counted jobs of this test that completed (answered or ended; a request that waits on another connection has not):
   *  each completion restarts {@link settle}'s bound. */
  done: number;
  test: number;
  wrapped: WeakSet<object>;
  queues: WeakMap<object, Map<string, (() => void)[]>>;
  /** The connections the store opened and that are not closed yet, by store and database name. */
  open: WeakMap<object, Map<string, Set<object>>>;
  /** The store each of those connections belongs to. */
  storeOf: WeakMap<object, object>;
  /** Requests that fired `blocked`, by store and database name: each one starts counting again once it can run. */
  held: WeakMap<object, Map<string, Set<() => void>>>;
};
const IN_FLIGHT = Symbol.for("andvari.test.inFlight");
const shared = globalThis as unknown as Record<symbol, InFlight | undefined>;
const inFlight: InFlight = (shared[IN_FLIGHT] ??= {
  n: 0,
  done: 0,
  test: 0,
  wrapped: new WeakSet(),
  queues: new WeakMap(),
  open: new WeakMap(),
  storeOf: new WeakMap(),
  held: new WeakMap(),
});
beforeEach(() => {
  inFlight.test++;
  inFlight.n = 0;
  // A test file may put its crypto or its IndexedDB in place after this module loaded: wrapped before its first test.
  watchCrypto();
  watchIdb();
});

function byName<T>(map: WeakMap<object, Map<string, Set<T>>>, store: object, name: string): Set<T> {
  let names = map.get(store);
  if (!names) map.set(store, (names = new Map()));
  let set = names.get(name);
  if (!set) names.set(name, (set = new Set()));
  return set;
}

/**
 * Counts one job from now. [done] is handed `end`, called once the job has answered (a completion, which restarts
 * {@link settle}'s bound), and `pause`, called when it stops to wait on something that is not its own work (no
 * completion). Whichever comes first stops this count; a later call does nothing.
 */
function countUntil(done: (end: () => void, pause: () => void) => void): void {
  const test = inFlight.test;
  let ended = false;
  inFlight.n++;
  const stop = (completed: boolean): void => {
    if (ended) return;
    ended = true;
    if (inFlight.test !== test) return;
    inFlight.n--;
    if (completed) inFlight.done++;
  };
  done(
    () => stop(true),
    () => stop(false),
  );
}

function watchCrypto(): void {
  const subtle = (g.crypto as Crypto | undefined)?.subtle as unknown as Record<string, unknown> | undefined;
  if (!subtle || inFlight.wrapped.has(subtle)) return;
  inFlight.wrapped.add(subtle);
  for (const name of ["encrypt", "decrypt", "sign", "verify", "digest", "generateKey", "deriveKey", "deriveBits", "importKey", "exportKey", "wrapKey", "unwrapKey"]) {
    const real = subtle[name];
    if (typeof real !== "function") continue;
    subtle[name] = (...args: unknown[]): unknown => {
      const out = (real as (...a: unknown[]) => Promise<unknown>).apply(subtle, args);
      countUntil((end) => void out.then(end, end));
      return out;
    };
  }
}

/**
 * The store takes the opens and deletions of one database one at a time, in the order they were asked (its connection
 * queue). A request is counted from the moment it is first in that queue, so the store has started it: one queued behind
 * a deletion or an upgrade that another connection holds up waits on that connection, not on work of its own. It is
 * counted until it answers. When it fires `blocked` while another connection to that database is still open, it waits on
 * that connection and is not counted; it is counted again from the moment the last such connection closes, when the
 * store goes on with it. Its answer lets the next request in the queue start, and that one is counted from then on.
 */
function inQueue(factory: object, name: string, req: EventTarget, opens: boolean): void {
  let names = inFlight.queues.get(factory);
  if (!names) inFlight.queues.set(factory, (names = new Map()));
  const queue = names.get(name) ?? [];
  names.set(name, queue);
  let end = (): void => {};
  let pause = (): void => {};
  let answered = false;
  const held = byName(inFlight.held, factory, name);
  const count = (e: () => void, p: () => void): void => {
    end = e;
    pause = p;
  };
  const resume = (): void => {
    held.delete(resume);
    if (!answered) countUntil(count);
  };
  const start = (): void => {
    countUntil(count);
    req.addEventListener("blocked", () => {
      // The store fires `blocked` a task after it found a connection open; one closed in between holds nothing up.
      if (answered || byName(inFlight.open, factory, name).size === 0) return;
      // It now waits on that connection, not on work of its own: not a completion.
      pause();
      held.add(resume);
    });
  };
  const onAnswer = (ev: Event): void => {
    if (answered) return;
    answered = true;
    held.delete(resume);
    end();
    if (opens && ev.type === "success") {
      const conn = (req as unknown as { result: object }).result;
      inFlight.storeOf.set(conn, factory);
      byName(inFlight.open, factory, name).add(conn);
      (conn as EventTarget).addEventListener("close", () => closed(conn, name));
    }
    const at = queue.indexOf(start);
    if (at >= 0) queue.splice(at, 1);
    if (at === 0) queue[0]?.();
  };
  for (const ev of ["success", "error"]) req.addEventListener(ev, onAnswer);
  queue.push(start);
  if (queue.length === 1) start();
}

/** A connection closed (by the page, or by the store itself): once none to that database is left open, the requests that
 *  waited on them run, and each is counted again. */
function closed(conn: object, name: string): void {
  const factory = inFlight.storeOf.get(conn);
  if (!factory) return;
  const open = byName(inFlight.open, factory, name);
  open.delete(conn);
  if (open.size > 0) return;
  for (const resume of [...byName(inFlight.held, factory, name)]) resume();
}

function watchIdb(): void {
  const factory = g.IDBFactory as { prototype: Record<string, unknown> } | undefined;
  const database = g.IDBDatabase as { prototype: Record<string, unknown> } | undefined;
  if (factory && !inFlight.wrapped.has(factory.prototype)) {
    inFlight.wrapped.add(factory.prototype);
    for (const name of ["open", "deleteDatabase"]) {
      const real = factory.prototype[name] as (...a: unknown[]) => EventTarget;
      factory.prototype[name] = function (this: object, ...args: unknown[]): EventTarget {
        const req = real.apply(this, args);
        inQueue(this, String(args[0]), req, name === "open");
        return req;
      };
    }
  }
  if (database && !inFlight.wrapped.has(database.prototype)) {
    inFlight.wrapped.add(database.prototype);
    const realClose = database.prototype.close as (this: unknown) => void;
    database.prototype.close = function (this: { name: string }): void {
      realClose.call(this);
      closed(this, this.name);
    };
    const real = database.prototype.transaction as (...a: unknown[]) => EventTarget;
    database.prototype.transaction = function (this: unknown, ...args: unknown[]): EventTarget {
      const tx = real.apply(this, args);
      // Made on a connection that is open, so no deletion or upgrade queues it: it waits at most for the database's
      // earlier transactions over the same stores, which are counted themselves and end once their requests are done.
      countUntil((end) => {
        for (const ev of ["complete", "abort"]) tx.addEventListener(ev, end);
      });
      return tx;
    };
  }
}
// A test file that sets up its IndexedDB before this module may keep the store's own methods before any settle runs
// (a wrapping factory binds them); wrapping them now lets the queue above see every open and deletion of that file.
// The crypto is wrapped now too, so a seal the file's first act starts before any settle is counted.
watchIdb();
watchCrypto();

/** How long {@link settle} and {@link drawnWhen} wait before they fail: a bound for a broken test, never a pace. In
 *  {@link settle} it is the longest stretch with no counted job completing. */
export const SETTLE_BOUND_MS = 10_000;

/** The longest {@link settle} waits in all after its first turns, however often counted jobs complete (a code that
 *  recomputes every second never ends): under the suite's 30 s limit for one test, so a settle that never ends fails with
 *  its own message, not at the cut-off. A bound for a broken test, never a pace. */
export const SETTLE_TOTAL_MS = 25_000;

/**
 * Lets awaited work (a count, a fake server's answer, a storage read, a seal) settle and React draw what it set: turns
 * of the event loop, at least [times] of them, and then on until {@link QUIET_TURNS} turns in a row ended with no IndexedDB
 * request and no `crypto.subtle` call in flight. Periodic work (a code that redraws every second) may start between the
 * turns; it only has to pause for that short run, not for [times] turns. When {@link SETTLE_BOUND_MS} passes after the
 * [times] turns with work still running and no counted job completed in it, the test fails with a message: work that is
 * stuck fails, and a long run that keeps completing jobs (a run of seals on a loaded host) does not. Only completions of
 * counted jobs restart the bound, never turns or timers. However often they complete, a settle still running
 * {@link SETTLE_TOTAL_MS} after its first turns fails with its own message.
 */
export async function settle(times = 3, totalMs = SETTLE_TOTAL_MS): Promise<void> {
  watchCrypto();
  watchIdb();
  let turns = 0;
  let quiet = 0;
  for (; turns < times; turns++) {
    await act(async () => new Promise((r) => setTimeout(r, 0)));
    quiet = inFlight.n === 0 ? quiet + 1 : 0;
  }
  // A clock that only moves forward: a test may hold Date.now still or move it.
  const began = performance.now();
  let end = began + SETTLE_BOUND_MS;
  let done = inFlight.done;
  while (quiet < QUIET_TURNS) {
    if (inFlight.done !== done) {
      done = inFlight.done;
      end = performance.now() + SETTLE_BOUND_MS;
    }
    if (performance.now() > end) throw new Error(`settle: storage or crypto work still running after ${SETTLE_BOUND_MS} ms (${inFlight.n} in flight)`);
    if (performance.now() > began + totalMs) throw new Error(`settle: storage or crypto work still running after ${totalMs} ms in all, though some of it completes (${inFlight.n} in flight)`);
    await act(async () => new Promise((r) => setTimeout(r, 0)));
    quiet = inFlight.n === 0 ? quiet + 1 : 0;
  }
}

/** How many turns in a row {@link settle} ends with nothing in flight. */
export const QUIET_TURNS = 3;

/** Waits, drawing as it goes, until [done] holds; fails with [what] if it does not within {@link SETTLE_BOUND_MS}. */
export async function drawnWhen(done: () => boolean, what: string): Promise<void> {
  const end = performance.now() + SETTLE_BOUND_MS;
  while (!done()) {
    if (performance.now() > end) throw new Error(`not reached within ${SETTLE_BOUND_MS} ms: ${what}`);
    await act(async () => new Promise((r) => setTimeout(r, 5)));
  }
}

export async function click(el: Element, totalMs = SETTLE_TOTAL_MS): Promise<void> {
  await act(async () => (el as HTMLElement).click());
  await settle(3, totalMs);
}

/** Types [text] into [input] as a person does: the field gets focus, then its value changes with an `input` event. */
export async function type(input: HTMLInputElement, text: string): Promise<void> {
  await act(async () => {
    input.focus();
    const set = Object.getOwnPropertyDescriptor(Object.getPrototypeOf(input), "value")?.set;
    set?.call(input, text);
    input.dispatchEvent(new (win().Event)("input", { bubbles: true }) as unknown as Event);
  });
}

/** The element that has the focus now (the page's body where none has). */
export function focused(): Element | null {
  return win().document.activeElement as unknown as Element | null;
}

/** The Enter key on the focused element (or [at]), with the browser's default action where the page did not cancel it. */
export async function pressEnter(at?: Element): Promise<void> {
  const w = win();
  const target = (at ?? focused() ?? w.document.body) as HTMLElement;
  await act(async () => {
    const down = new w.KeyboardEvent("keydown", { key: "Enter", code: "Enter", bubbles: true, cancelable: true }) as unknown as Event;
    if (!target.dispatchEvent(down)) return;
    if (target instanceof (w.HTMLButtonElement as unknown as typeof HTMLButtonElement)) {
      if (!target.disabled) target.click();
      return;
    }
    if (target instanceof (w.HTMLInputElement as unknown as typeof HTMLInputElement) && target.form) {
      const form = target.form;
      const submitter = [...form.querySelectorAll("button, input[type=submit]")].find((b) => (b as HTMLButtonElement).type === "submit") as HTMLButtonElement | undefined;
      if (submitter) {
        if (!submitter.disabled) submitter.click();
      } else form.requestSubmit();
    }
  });
  await settle();
}

/** The buttons whose text is [text]. */
export function buttonsNamed(page: ParentNode, text: string): HTMLButtonElement[] {
  return [...page.querySelectorAll("button")].filter((b) => b.textContent === text);
}

export function buttonNamed(page: ParentNode, text: string): HTMLButtonElement {
  const all = buttonsNamed(page, text);
  if (all.length !== 1) throw new Error(`${all.length} buttons named ${text}`);
  return all[0] as HTMLButtonElement;
}
