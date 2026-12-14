import type { Prover } from "../api/wireclient";
import type { GateDecision } from "./passwordgate";
import type { PinStore } from "./pinstore";
import { PasswordRuleRefused, reauthDecision, type SessionRef } from "./kitflow";

/** The events that end a kit capture's hold: the vault entered, the capture abandoned, a sign-out, a lock. */
export type CaptureEnd = "used" | "abandon" | "sign_out" | "lock";

/**
 * What the kit capture at sign-in holds between the first kit and the vault's entry (spec 01 §2): a copy of the 64-byte
 * sign secret the typed password proved, for a second rotation without the password, zeroed at every {@link CaptureEnd};
 * and the typed password only until the entry (the quiet re-key reads it) has finished, then the reference is dropped.
 * The hold takes [signCopy] as its own: the caller hands a copy and keeps no other reference to it.
 */
export class KitCaptureHold {
  private pw: string | null;
  private done: CaptureEnd | null = null;
  private readonly ends = new Set<(event: CaptureEnd) => void>();
  /**
   * True while the entry runs; [handed] once it gave the keys; [stoppedBy] the end (a sign-out, a lock, the capture
   * abandoned) that landed before that; [stop] the entry's signal, aborted by that end.
   */
  private entering = false;
  private handed = false;
  private stoppedBy: Exclude<CaptureEnd, "used"> | null = null;
  private stop: AbortController | null = null;

  constructor(
    password: string,
    private readonly signCopy: Uint8Array,
    readonly userId: string,
    readonly origin: string,
  ) {
    this.pw = password;
    standing.add(this);
  }

  /**
   * For a hold made before the proof is derived (with a zero copy of the secret's length): the copy taken from [signSecret]
   * once the derivation is done. After an end nothing is taken and false is answered; the caller zeroes its own.
   */
  take(signSecret: Uint8Array): boolean {
    if (this.done !== null || signSecret.length !== this.signCopy.length) return false;
    this.signCopy.set(signSecret);
    return true;
  }

  /** The typed password while the entry has not finished; null after it and after any event. */
  get password(): string | null {
    return this.pw;
  }

  /** The event that ended the hold, or null while it stands. */
  get ended(): CaptureEnd | null {
    return this.done;
  }

  /**
   * A rotation's proof key: the rule asked at [origin] for the session's account, then a fresh copy of the held secret
   * (the call zeroes its copy). After any event, or when the rule does not say proceed, no key is handed.
   */
  prover(pins: PinStore, session: SessionRef): Prover {
    return this.proverFor(() => reauthDecision(pins, session));
  }

  /** [prover] with the rule's decision from [decide]. */
  proverFor(decide: () => GateDecision): Prover {
    if (this.done !== null) throw new Error("the kit capture has ended");
    const d = decide();
    if (d !== "proceed") throw new PasswordRuleRefused(d);
    return { signSecret: this.signCopy.slice(), userId: this.userId, origin: this.origin };
  }

  /**
   * The capture's use: the held copy is zeroed first (no rotation follows), then [run] is handed the password once and
   * [handOver], which [run] calls right before it gives the opened keys to the app; the password reference is dropped
   * when [run] has finished, whether it resolved or threw. Until [run] has finished the hold stays among the standing
   * ones: any end that lands meanwhile (a sign-out, a lock, the capture abandoned: Back or the screen going) aborts
   * [signal] and makes [handOver] answer false (the keys are not given), and once [run] has finished the hold ends at that
   * event (its listeners are told). [run] reads [signal] only where stopping leaves the account whole (before a send that
   * starts a step, before a derivation from the password; spec 01 §2), so the end is honoured at the next such point. An
   * entry that threw before the keys were given did not enter the vault: the hold then ends at "abandon" (or at the end
   * that landed), and the error is handed on. A throw after the keys were given leaves the hold at its entry: the keys
   * are the session's, and no end aborts [signal] after the hand-over.
   */
  async enter(run: (password: string | null, handOver: () => boolean, signal: AbortSignal) => Promise<void>): Promise<void> {
    const pw = this.pw;
    this.signCopy.fill(0);
    const first = this.done === null;
    const stop = new AbortController();
    if (first) {
      this.done = "used";
      this.entering = true;
      this.stop = stop;
      this.tell("used");
    } else {
      standing.delete(this);
      stop.abort();
    }
    const handOver = (): boolean => {
      if (!first || this.stoppedBy !== null || this.done !== "used") return false;
      this.handed = true;
      return true;
    };
    try {
      await run(pw, handOver, stop.signal);
    } catch (e) {
      if (first && !this.handed) this.finish(this.stoppedBy ?? "abandon");
      throw e;
    } finally {
      this.pw = null;
      this.entering = false;
      this.stop = null;
      standing.delete(this);
    }
    if (first && !this.handed && this.stoppedBy !== null) this.finish(this.stoppedBy);
  }

  /**
   * Ends the hold at [event]: the copy zeroed and the password reference dropped. A second event changes nothing. Any
   * end while an entry runs and has not given the keys yet is kept for that entry and stops it (see [enter]).
   */
  end(event: CaptureEnd): void {
    if (this.entering && !this.handed && event !== "used") {
      if (this.stoppedBy === null) this.stoppedBy = event;
      this.pw = null;
      this.stop?.abort();
      return;
    }
    this.zero(event);
    this.pw = null;
  }

  /**
   * Tells [listener] the event that ends the hold, once, when it comes: at once where the hold has ended already at any
   * event but "used" (an entry that then ends without giving the keys is told its end). Hands back the listener's removal.
   */
  onEnd(listener: (event: CaptureEnd) => void): () => void {
    if (this.done !== null && this.done !== "used") {
      listener(this.done);
      return () => {};
    }
    this.ends.add(listener);
    return () => {
      this.ends.delete(listener);
    };
  }

  private zero(event: CaptureEnd): void {
    this.signCopy.fill(0);
    if (!this.entering) standing.delete(this);
    if (this.done !== null) return;
    this.done = event;
    this.tell(event);
  }

  /** An entry that did not give the keys ends the hold at [event]: its listeners are told. */
  private finish(event: Exclude<CaptureEnd, "used">): void {
    if (this.done !== "used") return;
    this.done = event;
    this.tell(event);
  }

  /** Every listener is told [event]; after any event but "used" none is kept (no second end follows). */
  private tell(event: CaptureEnd): void {
    const all = [...this.ends];
    if (event !== "used") this.ends.clear();
    for (const l of all) l(event);
  }
}

/** The holds not yet ended in this tab: a sign-out or a lock ends each wherever its screen is. */
const standing = new Set<KitCaptureHold>();

/** A sign-out or a lock of this browser: every standing hold is ended at [event] (its copy zeroed, its password dropped). */
export function endKitCaptures(event: "sign_out" | "lock"): void {
  for (const hold of [...standing]) hold.end(event);
}

/** A capture whose hold ended while its proof was being derived: no kit is made and nothing is kept. */
export class CaptureEndedError extends Error {
  constructor() {
    super("capture_ended");
    this.name = "CaptureEndedError";
  }
}

/**
 * The first kit of a capture, taken only by a screen still mounted: when [mounted] says the screen went away while the
 * kit was being made, the hold is ended at once (abandon) and null is handed back, so nothing is kept for a gate that
 * will never mount. A failed first kit hands its error on (the capture ends its own hold then).
 */
export async function captureWhileMounted<T extends { hold: KitCaptureHold }>(pending: Promise<T>, mounted: () => boolean): Promise<T | null> {
  let got: T;
  try {
    got = await pending;
  } catch (e) {
    // An end that landed while the proof was derived: the hold has ended already, nothing was made.
    if (e instanceof CaptureEndedError) return null;
    throw e;
  }
  if (mounted()) return got;
  got.hold.end("abandon");
  return null;
}
