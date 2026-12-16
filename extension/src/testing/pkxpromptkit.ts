// The passkey prompt window (passkeyprompt.ts) drawn against a stand-in DOM, driven as a person drives it: a press (a
// pointer down or a key down, then a click), a key, a field filled. A test clock stands for performance.now and the
// window's timers, so the too-soon guard is read at exact times. The stand-in keeps what the prompt sets on each element
// (text, hidden, attributes, focus) so a test reads the window as drawn.
//
// This file runs under Node's type stripping: no enums, no parameter properties, no namespaces.
import { passkeyPrompt, type PasskeyPrompt, type PasskeyPromptAnswer, type PasskeyPromptCall, type PromptAccount, type PromptUnlockReply } from "../passkeyprompt.ts";

type Listener = (e: Record<string, unknown>) => unknown;

export class FakeElement {
  tagName: string;
  doc: FakeDocument;
  className = "";
  id = "";
  hidden = false;
  value = "";
  type = "";
  tabIndex = 0;
  dir = "";
  htmlFor = "";
  inputMode = "";
  autocomplete = "";
  children: FakeElement[] = [];
  attrs = new Map<string, string>();
  listeners: Record<string, Listener[]> = {};
  ownText = "";
  selected = 0;
  constructor(doc: FakeDocument, tag: string) {
    this.doc = doc;
    this.tagName = tag.toUpperCase();
  }
  get ownerDocument(): FakeDocument {
    return this.doc;
  }
  get textContent(): string {
    return this.ownText + this.children.map((c) => c.textContent).join("");
  }
  set textContent(t: string) {
    this.ownText = t;
    this.children = [];
  }
  setAttribute(n: string, v: unknown): void {
    this.attrs.set(n, String(v));
  }
  getAttribute(n: string): string | null {
    return this.attrs.get(n) ?? null;
  }
  hasAttribute(n: string): boolean {
    return this.attrs.has(n);
  }
  removeAttribute(n: string): void {
    this.attrs.delete(n);
  }
  addEventListener(type: string, fn: Listener): void {
    (this.listeners[type] ??= []).push(fn);
  }
  removeEventListener(): void {}
  append(...n: FakeElement[]): void {
    this.children.push(...n);
  }
  appendChild(n: FakeElement): FakeElement {
    this.children.push(n);
    return n;
  }
  replaceChildren(...n: FakeElement[]): void {
    this.ownText = "";
    this.children = [...n];
  }
  focus(): void {
    this.doc.activeElement = this;
  }
  select(): void {
    this.selected++;
  }
  /** Fires [type] on this element with [props] on the event, as the browser would; says whether a listener prevented it. */
  fire(type: string, props: Record<string, unknown> = {}): boolean {
    let prevented = false;
    const e = { target: this, preventDefault: () => void (prevented = true), stopPropagation: () => undefined, ...props };
    for (const fn of this.listeners[type] ?? []) fn(e);
    if (type === "keydown") for (const fn of this.doc.listeners[type] ?? []) fn(e);
    return prevented;
  }
  click(): void {
    this.fire("click");
  }
  /** Every element under this one (itself included), in document order. */
  all(): FakeElement[] {
    return [this, ...this.children.flatMap((c) => c.all())];
  }
  /** Whether this element or one above it under [root] is hidden. */
  shownUnder(root: FakeElement): boolean {
    const path = (at: FakeElement): FakeElement[] | null => {
      if (at === this) return [at];
      for (const c of at.children) {
        const p = path(c);
        if (p !== null) return [at, ...p];
      }
      return null;
    };
    const p = path(root);
    return p !== null && p.every((e) => !e.hidden);
  }
  hasClass(c: string): boolean {
    return this.className.split(/\s+/).includes(c);
  }
}

export class FakeDocument {
  activeElement: FakeElement | null = null;
  listeners: Record<string, Listener[]> = {};
  createElement(tag: string): FakeElement {
    return new FakeElement(this, tag);
  }
  addEventListener(type: string, fn: Listener): void {
    (this.listeners[type] ??= []).push(fn);
  }
}

export const ACCOUNT: PromptAccount = { email: "lee@example.com", serverName: null, serverOrigin: "https://vault.example.com" };

/** A call with the fields a test does not name at their unlocked create's value. */
export function call(over: Partial<PasskeyPromptCall> = {}): PasskeyPromptCall {
  return { site: "login.example.com", rpId: "example.com", kind: "create", accountName: "lee", candidates: [], excluded: false, verify: false, locked: false, ...over };
}

export type Kit = {
  doc: FakeDocument;
  root: FakeElement;
  prompt: PasskeyPrompt;
  /** The test clock (ms): what the window reads as performance.now. */
  now(): number;
  /** Moves the clock on by [ms], running every timer that falls due. */
  advance(ms: number): void;
  unlocks: { email: string; password: string }[];
  codes: string[];
  cancels: number;
  closes: number;
  /** What the window's unlock answers next (default: ok). */
  unlockReply: PromptUnlockReply[];
  codeReply: PromptUnlockReply[];
  /** The answers given so far, in order. */
  answers: PasskeyPromptAnswer[];
  /** Asks [c] and records its answer. */
  ask(c: PasskeyPromptCall, account?: PromptAccount): Promise<PasskeyPromptAnswer>;
  /** Lets the window's awaited replies run. */
  settle(): Promise<void>;
  /** The first shown element under the root that has class [c]; fails when none. */
  one(c: string): FakeElement;
  /** Every shown element under the root that has class [c]. */
  each(c: string): FakeElement[];
  /** A press on [b]: a pointer down at the clock's time, then the click; then any answer is recorded. */
  press(b: FakeElement): Promise<void>;
  /** Enter on [b]: a key down ([repeat] for a held key's repeat), then the click the browser makes of it. */
  enter(b: FakeElement, repeat?: boolean): Promise<void>;
  /** A key down on [e] with [props] (key, repeat), then any answer is recorded. */
  key(e: FakeElement, props: Record<string, unknown>): Promise<void>;
  /** A click with no press (assistive technology), then any answer is recorded. */
  click(e: FakeElement): Promise<void>;
};

export function kit(): Kit {
  const doc = new FakeDocument();
  const root = doc.createElement("div");
  let t = 10_000;
  const timers: { at: number; fn: () => void }[] = [];
  const k: Kit = {
    doc,
    root,
    prompt: undefined as unknown as PasskeyPrompt,
    now: () => t,
    advance(ms) {
      const until = t + ms;
      for (;;) {
        timers.sort((a, b) => a.at - b.at);
        const next = timers[0];
        if (next === undefined || next.at > until) break;
        timers.shift();
        t = next.at;
        next.fn();
      }
      t = until;
    },
    unlocks: [],
    codes: [],
    cancels: 0,
    closes: 0,
    unlockReply: [],
    codeReply: [],
    answers: [],
    ask(c, account = ACCOUNT) {
      const p = k.prompt.ask(c, account);
      void p.then((a) => k.answers.push(a));
      return p;
    },
    async settle() {
      for (let i = 0; i < 10; i++) await Promise.resolve();
    },
    one(c) {
      const found = k.each(c);
      if (found.length === 0) throw new Error(`nothing shown has class ${c}`);
      return found[0]!;
    },
    each(c) {
      return root.all().filter((e) => e.hasClass(c) && e.shownUnder(root));
    },
    async press(b) {
      b.fire("pointerdown");
      b.click();
      await k.settle();
    },
    async enter(b, repeat = false) {
      b.fire("keydown", { key: "Enter", repeat });
      b.click();
      await k.settle();
    },
    async key(e, props) {
      e.fire("keydown", props);
      await k.settle();
    },
    async click(e) {
      e.click();
      await k.settle();
    },
  };
  k.prompt = passkeyPrompt({
    doc: doc as unknown as Document,
    root: root as unknown as HTMLElement,
    now: () => t,
    later: (fn, ms) => void timers.push({ at: t + ms, fn }),
    unlock: async (email, password) => {
      k.unlocks.push({ email, password });
      return k.unlockReply.shift() ?? { ok: true };
    },
    unlockCode: async (code) => {
      k.codes.push(code);
      return k.codeReply.shift() ?? { ok: true };
    },
    cancelCode: async () => void k.cancels++,
    close: () => void k.closes++,
    stillHere: () => undefined,
  });
  return k;
}
