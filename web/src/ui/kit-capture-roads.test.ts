import { readdirSync, readFileSync } from "node:fs";
import { join, relative } from "node:path";
import { fileURLToPath } from "node:url";
import ts from "typescript";
import { describe, expect, it } from "vitest";

/**
 * A guard on App.tsx as written: every function that ends, switches or locks a session, or takes the tab out of the
 * vault phase, calls endKitCaptures before the first such step and before its first await, as a statement of its own
 * directly in its body (not under an if). A kit capture's entry still running is then reached while it can stop at its
 * hand-over (vault/kitcapture.ts). A road added later without the call, or with the call after a step, an await or under
 * a condition, fails here. A second guard reads every other main source of web/src: a step outside App.tsx sits only
 * where the list below says why. Both read the sources with the TypeScript parser (functions, calls, names and values as
 * the language reads them, never as text). Each hole a looser guard had is shown with a sample at the end.
 */
const SRC = fileURLToPath(new URL("..", import.meta.url));
const appText = readFileSync(new URL("./App.tsx", import.meta.url), "utf8");

type FnNode = ts.FunctionDeclaration | ts.FunctionExpression | ts.ArrowFunction | ts.MethodDeclaration | ts.GetAccessorDeclaration | ts.SetAccessorDeclaration | ts.ConstructorDeclaration;
type Fn = { name: string; node: FnNode; bodyStart: number; bodyEnd: number };
/** A road: its steps sit in [from, to); an end counts from [endsFrom]. [head]: the function's own part (its parameters included). */
type Unit = { name: string; from: number; to: number; fn: Fn; head: boolean; endsFrom: number };
/** The TypeScript API name of a program's type info, written once. */
type TypeInfo = ts.TypeChecker;
/** The type view of a source that is part of a program: the program's own parse of it, its type info. */
type Typed = { sf: ts.SourceFile; typeInfo: TypeInfo };
type Verdict = { name: string; unit: Unit; steps: { at: number; step: string }[]; ends: number[]; awaits: number[]; returns: number[] };

/**
 * A step that ends, switches or locks a session here: the session record cleared or removed, a pair revoked or dropped, an
 * end entered. Each is called by its name, an alias of it, `.call` or `.apply`, a property named by a string, or an
 * optional call.
 */
const STEP_NAMES = [
  "clearSession", "revokeForSignOut", "lockTabTokens", "dropHeldPair", "dropHeldPairLeavingRecord", "dropOnSignOutElsewhere", "clearTabTokens", "wipeLocalAccountState",
  "setTokens", "signOut", "endByServer", "endByClient", "endSession", "onRevoked", "stepDeletion", "setPhase", "lsRemove", "removeItem",
];
/** The roads that end the captures as their own first statement, or hand straight to one that does (checked below). */
const ENTRY = /^(signOut|endByServer|endByClient|endSession|onRevoked)\($/;
/** Calls that are a step only with the session record's key: a removal, an overwrite. A storage's clear() is one too. */
const RECORD_CALLS = new Set(["lsRemove", "removeItem", "remove", "setItem"]);
/** The session record's own key: the name session.ts gives it, its export, or its text. */
const RECORD_KEY_NAMES = new Set(["KEY", "SESSION_STORAGE_KEY"]);
const RECORD_KEY_TEXT = "andvari.session";

const isFn = (n: ts.Node): n is FnNode =>
  ts.isFunctionDeclaration(n) || ts.isFunctionExpression(n) || ts.isArrowFunction(n) || ts.isMethodDeclaration(n) || ts.isGetAccessorDeclaration(n) || ts.isSetAccessorDeclaration(n) || ts.isConstructorDeclaration(n);

/** [e] without the brackets, casts and non-null marks around it, which change nothing about the value. */
function bare(e: ts.Expression): ts.Expression {
  for (;;) {
    if (ts.isParenthesizedExpression(e) || ts.isAsExpression(e) || ts.isNonNullExpression(e) || ts.isTypeAssertionExpression(e) || ts.isSatisfiesExpression(e)) e = e.expression;
    else return e;
  }
}

const isText = (e: ts.Node): e is ts.StringLiteral | ts.NoSubstitutionTemplateLiteral => ts.isStringLiteral(e) || ts.isNoSubstitutionTemplateLiteral(e);
const LOGICAL = new Set([ts.SyntaxKind.QuestionQuestionToken, ts.SyntaxKind.BarBarToken, ts.SyntaxKind.AmpersandAmpersandToken, ts.SyntaxKind.CommaToken]);

function walk(n: ts.Node, visit: (n: ts.Node) => void): void {
  visit(n);
  n.forEachChild((c) => walk(c, visit));
}

/** A name a declaration or a property gives, as written: an identifier, a #private name, or a quoted name. */
function nameText(n: ts.Node | undefined): string | null {
  if (n === undefined) return null;
  if (ts.isIdentifier(n) || ts.isPrivateIdentifier(n) || isText(n)) return n.text;
  return null;
}

/** One source parsed: its functions, the values its variables are given, and the verdicts of its steps. */
class Source {
  readonly sf: ts.SourceFile;
  /** The function nodes, named and ordered only when the first guard asks for them (the second guard needs none). */
  private readonly fnNodes: FnNode[] = [];
  private fnList: Fn[] | null = null;
  private byNode: Map<ts.Node, Fn> | null = null;
  /** Every value each plain variable name is given here: declarations with a value, and assignments. */
  private readonly values = new Map<string, ts.Expression[]>();
  /** The variable name each of those values is given to, as written there (for type info to tell same-named variables apart). */
  private readonly givenAt = new Map<ts.Expression, ts.Identifier>();
  /** The names declared as variables here, given a value or not. */
  private readonly declared = new Set<string>();
  private readonly destructured: { from: string; to: string }[] = [];
  private readonly calls: ts.CallExpression[] = [];
  private readonly aliasCache = new Map<string, Set<string>>();

  constructor(readonly text: string, fileName = "sample.ts", readonly typed: Typed | null = null) {
    this.sf = typed?.sf ?? ts.createSourceFile(fileName, text, ts.ScriptTarget.Latest, true, fileName.endsWith(".tsx") ? ts.ScriptKind.TSX : ts.ScriptKind.TS);
    walk(this.sf, (n) => {
      if (isFn(n) && n.body !== undefined) this.fnNodes.push(n);
      if (ts.isCallExpression(n)) this.calls.push(n);
      if (ts.isVariableDeclaration(n)) {
        if (ts.isIdentifier(n.name)) {
          this.declared.add(n.name.text);
          if (n.initializer !== undefined) this.give(n.name, n.initializer);
        } else if (ts.isObjectBindingPattern(n.name)) {
          for (const b of n.name.elements) {
            if (!ts.isIdentifier(b.name)) continue;
            this.declared.add(b.name.text);
            const from = nameText(b.propertyName) ?? b.name.text;
            this.destructured.push({ from, to: b.name.text });
          }
        }
      }
      if (ts.isBinaryExpression(n) && n.operatorToken.kind === ts.SyntaxKind.EqualsToken && ts.isIdentifier(n.left)) this.give(n.left, n.right);
      // An import under another name is an alias too.
      if (ts.isImportSpecifier(n) && n.propertyName !== undefined) this.destructured.push({ from: n.propertyName.text, to: n.name.text });
    });
  }

  /** Every function with a body: each its own road. */
  get fns(): Fn[] {
    if (this.fnList !== null) return this.fnList;
    const fns: Fn[] = this.fnNodes.map((n) => ({ name: this.fnName(n), node: n, bodyStart: n.body!.getStart(this.sf), bodyEnd: n.body!.getEnd() }));
    // In the order an older guard listed them: arrows, then functions declared or as expressions, then methods.
    const rank = (f: Fn) => (ts.isArrowFunction(f.node) ? 0 : ts.isFunctionDeclaration(f.node) || ts.isFunctionExpression(f.node) ? 1 : 2);
    this.fnList = fns.sort((a, b) => rank(a) - rank(b) || a.node.getStart(this.sf) - b.node.getStart(this.sf));
    return this.fnList;
  }

  private give(target: ts.Identifier, value: ts.Expression): void {
    const list = this.values.get(target.text) ?? [];
    list.push(value);
    this.values.set(target.text, list);
    this.givenAt.set(value, target);
  }

  /**
   * With type info: the values given to the very variable [id] stands for (its declaration's value and the
   * assignments to it, across files for an import), not to every variable of that name in the file. Null where [id] is no
   * variable (a parameter, a destructured name): its value is its caller's, read as a name only (as without type info).
   */
  private givenTo(id: ts.Identifier): ts.Expression[] | null {
    const { typeInfo } = this.typed!;
    let s = typeInfo.getSymbolAtLocation(id);
    if (s !== undefined && s.flags & ts.SymbolFlags.Alias) s = typeInfo.getAliasedSymbol(s);
    const d = s?.valueDeclaration;
    if (s === undefined || d === undefined || !ts.isVariableDeclaration(d) || !ts.isIdentifier(d.name)) return null;
    const out = d.initializer !== undefined ? [d.initializer] : [];
    for (const [v, t] of this.givenAt) if (t !== d.name && typeInfo.getSymbolAtLocation(t) === s) out.push(v);
    return out;
  }

  lineOf(at: number): [number, number] {
    const s = this.text.lastIndexOf("\n", at - 1) + 1;
    const e = this.text.indexOf("\n", at);
    return [s, e < 0 ? this.text.length : e];
  }

  /** A function's name for the reader: the line it starts on, with the line before where it starts with its parameters. */
  nameAt(at: number): string {
    const [s, e] = this.lineOf(at);
    const line = this.text.slice(s, e).trim();
    if (!line.startsWith("(") && !line.startsWith("async")) return line;
    const [ps, pe] = this.lineOf(s - 1);
    return `${this.text.slice(ps, pe).trim()} ${line}`;
  }

  private token(n: ts.Node, kind: ts.SyntaxKind): ts.Node | undefined {
    return n.getChildren(this.sf).find((c) => c.kind === kind);
  }

  private fnName(n: FnNode): string {
    if (ts.isFunctionDeclaration(n) || ts.isFunctionExpression(n)) {
      if (n.name !== undefined) return `function ${n.name.text}`;
      return this.nameAt(this.token(n, ts.SyntaxKind.FunctionKeyword)!.getStart(this.sf));
    }
    if (ts.isArrowFunction(n)) {
      const open = this.token(n, ts.SyntaxKind.OpenParenToken);
      return this.nameAt(open !== undefined ? open.getStart(this.sf) : n.parameters[0]!.getStart(this.sf));
    }
    const head = ts.isConstructorDeclaration(n) ? this.token(n, ts.SyntaxKind.ConstructorKeyword)! : n.name;
    return `method ${ts.isConstructorDeclaration(n) ? "constructor" : (nameText(n.name) ?? n.name.getText(this.sf))}: ${this.nameAt(head.getStart(this.sf))}`;
  }

  /** The innermost function [n] sits in (its body, or its parameters), or null at the top of the file. */
  ownerOf(n: ts.Node): Fn | null {
    if (this.byNode === null) this.byNode = new Map(this.fns.map((f) => [f.node as ts.Node, f]));
    for (let p = n.parent; p !== undefined; p = p.parent) if (isFn(p)) return this.byNode.get(p) ?? null;
    return null;
  }

  /**
   * The names a step takes here besides its own, followed until nothing new is found: a variable given a step's function
   * as a value (`.bind` included, either side of a condition, at its declaration or by a later assignment), and a name
   * destructured from a step's property. A call of one is a step whatever its argument.
   */
  aliases(names: readonly string[]): Set<string> {
    const key = names.join(",");
    const cached = this.aliasCache.get(key);
    if (cached !== undefined) return cached;
    const base = new Set(names);
    const all = new Set(names);
    for (let grew = true; grew; ) {
      grew = false;
      const add = (n: string) => {
        if (all.has(n)) return;
        all.add(n);
        grew = true;
      };
      for (const [name, vals] of this.values) if (vals.some((v) => this.refers(v).some((r) => all.has(r)))) add(name);
      for (const d of this.destructured) if (all.has(d.from)) add(d.to);
    }
    // With type info: every name here that resolves to a step, across files (a re-export, an import under another
    // name, a variable given the step in another file).
    if (this.typed !== null) {
      const t = this.typed;
      walk(this.sf, (n) => {
        if (ts.isIdentifier(n) && !all.has(n.text) && base.has(resolvedName(t.typeInfo, n) ?? "")) all.add(n.text);
      });
    }
    const out = new Set([...all].filter((n) => !base.has(n)));
    this.aliasCache.set(key, out);
    return out;
  }

  /** The names of the functions the value [e] may be: a name, a property (named or by a string), `.bind` of one, a pick. */
  refers(e: ts.Expression): string[] {
    const b = bare(e);
    if (ts.isIdentifier(b)) return [b.text];
    if (ts.isPropertyAccessExpression(b)) return [b.name.text];
    if (ts.isElementAccessExpression(b)) return isText(b.argumentExpression) ? [b.argumentExpression.text] : [];
    if (ts.isConditionalExpression(b)) return [...this.refers(b.whenTrue), ...this.refers(b.whenFalse)];
    if (ts.isBinaryExpression(b) && LOGICAL.has(b.operatorToken.kind)) return [...this.refers(b.left), ...this.refers(b.right)];
    if (ts.isCallExpression(b) && ts.isPropertyAccessExpression(bare(b.expression)) && (bare(b.expression) as ts.PropertyAccessExpression).name.text === "bind") {
      return this.refers((bare(b.expression) as ts.PropertyAccessExpression).expression);
    }
    return [];
  }

  /** True when [e] may be null: null itself (cast or not), a branch or side that may be, or a variable given one. */
  mayBeNull(e: ts.Expression | undefined, seen = new Set<string>()): boolean {
    // With type info a missing pair is an undefined one, and any value whose type admits null or undefined counts.
    if (e === undefined) return this.typed !== null;
    if (this.typed !== null && admitsNull(this.typed.typeInfo.getTypeAtLocation(e))) return true;
    const b = bare(e);
    if (b.kind === ts.SyntaxKind.NullKeyword) return true;
    if (ts.isConditionalExpression(b)) return this.mayBeNull(b.whenTrue, seen) || this.mayBeNull(b.whenFalse, seen);
    if (ts.isBinaryExpression(b) && LOGICAL.has(b.operatorToken.kind)) return this.mayBeNull(b.left, seen) || this.mayBeNull(b.right, seen);
    if (ts.isIdentifier(b) && !seen.has(b.text)) {
      seen.add(b.text);
      // With type info, only the values of the variable this name stands for (a parameter's type is read above).
      const vals = this.typed !== null ? (this.givenTo(b) ?? []) : (this.values.get(b.text) ?? []);
      return vals.some((v) => this.mayBeNull(v, seen));
    }
    return false;
  }

  /** True when [e] may be the session record's key: its text, its names (where this file declares no variable of that name), or a variable given one. */
  isRecordKey(e: ts.Expression | undefined, seen = new Set<string>()): boolean {
    if (e === undefined) return false;
    const b = bare(e);
    if (this.typed !== null) {
      // The key's type: the record's text as a literal type (a name imported under another one), or a text built here
      // (a call, a concatenation, a template) whose value cannot be told.
      const t = this.typed.typeInfo.getTypeAtLocation(b);
      if (t.isStringLiteral() && t.value === RECORD_KEY_TEXT) return true;
      if ((ts.isCallExpression(b) || ts.isBinaryExpression(b) || ts.isTemplateExpression(b)) && !t.isStringLiteral()) return builtMayBeRecord(this.typed.typeInfo, b);
    }
    if (isText(b)) return b.text === RECORD_KEY_TEXT;
    if (ts.isPropertyAccessExpression(b)) return RECORD_KEY_NAMES.has(b.name.text);
    if (ts.isConditionalExpression(b)) return this.isRecordKey(b.whenTrue, seen) || this.isRecordKey(b.whenFalse, seen);
    if (ts.isIdentifier(b)) {
      // With type info, only the values of the variable this name stands for; a parameter is read by its name.
      const own = this.typed !== null ? this.givenTo(b) : this.declared.has(b.text) ? (this.values.get(b.text) ?? []) : null;
      if (own === null) return RECORD_KEY_NAMES.has(b.text);
      if (seen.has(b.text)) return false;
      seen.add(b.text);
      return own.some((v) => this.isRecordKey(v, seen));
    }
    return false;
  }

  /**
   * The step the call [c] makes, or null where it makes none, against [names] and their [aliases]. A pair counts only
   * where it may be null; a removal or overwrite only with the record's key; a storage's clear() always. A setPhase
   * counts unless it sets the vault phase by a literal, or is an update whose every result is the phase it was given, as
   * is or spread with no kind of its own (a notice added, a flag set). A phase in a variable counts: its kind cannot be
   * read here. A call of an alias counts whatever its argument.
   */
  stepOf(c: ts.CallExpression, names: ReadonlySet<string>, aliases: ReadonlySet<string>): string | null {
    let callee = bare(c.expression);
    let args: readonly (ts.Expression | undefined)[] = c.arguments;
    let unknownArgs = false;
    if (ts.isPropertyAccessExpression(callee) && (callee.name.text === "call" || callee.name.text === "apply")) {
      const how = callee.name.text;
      callee = bare(callee.expression);
      if (how === "call") args = c.arguments.slice(1);
      else {
        const list = c.arguments[1] === undefined ? undefined : bare(c.arguments[1]);
        if (list !== undefined && ts.isArrayLiteralExpression(list)) args = list.elements;
        else {
          args = [];
          unknownArgs = list !== undefined;
        }
      }
    } else if (ts.isCallExpression(callee) && ts.isPropertyAccessExpression(bare(callee.expression)) && (bare(callee.expression) as ts.PropertyAccessExpression).name.text === "bind") {
      args = [...callee.arguments.slice(1), ...c.arguments];
    }
    const receiver = ts.isPropertyAccessExpression(callee) || ts.isElementAccessExpression(callee) ? callee.expression : null;
    for (const name of this.refers(callee)) {
      if (aliases.has(name) && !names.has(name)) return `${name}(`;
      if (name === "setTokens") {
        if (unknownArgs || this.mayBeNull(args[0])) return "setTokens(null)";
        continue;
      }
      if (RECORD_CALLS.has(name)) {
        if (unknownArgs || this.isRecordKey(args[0])) return `${name}(`;
        continue;
      }
      if (name === "clear") {
        if (receiver !== null && this.refers(receiver).some((r) => r === "localStorage" || r === "sessionStorage")) return "clear(";
        if (receiver !== null && this.typed !== null && this.typed.typeInfo.getTypeAtLocation(receiver).getSymbol()?.name === "Storage") return "clear(";
        continue;
      }
      if (!names.has(name)) continue;
      if (name === "setPhase") {
        const a = args[0];
        if (a !== undefined && (vaultLiteral(a) || keepsKind(a))) continue;
      }
      return `${name}(`;
    }
    return null;
  }

  /** The calls of [name] by its own name in [f]'s own body (not inside a function within it), by where each starts. */
  callsNamed(f: Fn, name: string): number[] {
    return this.calls.filter((c) => ts.isIdentifier(c.expression) && c.expression.text === name && this.ownerOf(c) === f).map((c) => c.getStart(this.sf));
  }

  /** Each function with a step, split at the cases of a switch in its own body (each case of the storage verdict is a road). */
  units(): Unit[] {
    const switches = new Map<Fn, ts.SwitchStatement[]>();
    walk(this.sf, (n) => {
      if (!ts.isSwitchStatement(n)) return;
      const f = this.ownerOf(n);
      if (f !== null) switches.set(f, [...(switches.get(f) ?? []), n]);
    });
    const all: Unit[] = [];
    for (const f of this.fns) {
      // The function's own part starts at its parameters (a step in a parameter default runs before the body).
      const start = f.node.getStart(this.sf);
      const list = (switches.get(f) ?? []).sort((a, b) => a.getStart(this.sf) - b.getStart(this.sf));
      let from = start;
      let head = true;
      for (const sw of list) {
        all.push({ name: head ? f.name : `${f.name} / after switch`, from, to: sw.caseBlock.getStart(this.sf), fn: f, head, endsFrom: head ? from : start });
        // Each case ends at its own break, return, throw or continue (falling through into the next case until one).
        const clauses = sw.caseBlock.clauses;
        clauses.forEach((c, k) => {
          let last = k;
          while (last + 1 < clauses.length && !endsCase(clauses[last]!)) last++;
          const at = c.getStart(this.sf);
          const name = `${f.name} / ${this.text.slice(at, this.text.indexOf(":", at) + 1)}`;
          all.push({ name, from: at, to: clauses[last]!.getEnd(), fn: f, head: false, endsFrom: at });
        });
        // Code after the switch is a unit of its own; an end before the switch in the function's own body counts for it.
        from = sw.getEnd();
        head = false;
      }
      all.push({ name: head ? f.name : `${f.name} / after switch`, from, to: f.bodyEnd, fn: f, head, endsFrom: head ? from : start });
    }
    return all;
  }

  /**
   * An end that runs whatever happens: `endKitCaptures(...)` as an expression statement directly in the unit's own body
   * (the function's body, or the statements of its case), not inside a condition, a block or another expression.
   */
  private endStatement(u: Unit, s: ts.Node): boolean {
    if (!ts.isExpressionStatement(s) || !ts.isCallExpression(s.expression)) return false;
    const callee = s.expression.expression;
    if (!ts.isIdentifier(callee) || callee.text !== "endKitCaptures") return false;
    if (!this.isCase(u)) return s.parent === u.fn.node.body;
    return ts.isCaseClause(s.parent) && s.parent.getStart(this.sf) === u.from;
  }

  private isCase(u: Unit): boolean {
    return !u.head && /^(case|default)\b/.test(this.text.slice(u.from, u.from + 8));
  }

  verdicts(names: readonly string[] = STEP_NAMES): Verdict[] {
    const named = new Set(names);
    const aliases = this.aliases(names);
    const own = new Map<Fn, { calls: ts.CallExpression[]; ends: number[]; awaits: number[]; returns: number[] }>();
    const of = (f: Fn) => {
      let o = own.get(f);
      if (o === undefined) own.set(f, (o = { calls: [], ends: [], awaits: [], returns: [] }));
      return o;
    };
    const units = this.units();
    walk(this.sf, (n) => {
      const f = this.ownerOf(n);
      if (f === null) return;
      const at = n.getStart(this.sf);
      if (ts.isCallExpression(n)) of(f).calls.push(n);
      else if (ts.isAwaitExpression(n) || (ts.isForOfStatement(n) && n.awaitModifier !== undefined)) of(f).awaits.push(at);
      else if (ts.isReturnStatement(n)) of(f).returns.push(at);
      if (ts.isExpressionStatement(n) && units.some((u) => u.fn === f && at >= u.from && at < u.to && this.endStatement(u, n))) of(f).ends.push(n.expression.getStart(this.sf));
    });
    const out: Verdict[] = [];
    for (const u of units) {
      const o = own.get(u.fn);
      if (o === undefined) continue;
      const inUnit = (at: number) => at >= u.from && at < u.to;
      const steps = o.calls
        .map((c) => ({ at: c.getStart(this.sf), step: this.stepOf(c, named, aliases) }))
        .filter((s): s is { at: number; step: string } => s.step !== null && inUnit(s.at))
        .sort((a, b) => a.at - b.at);
      if (steps.length === 0) continue;
      const sorted = (xs: number[]) => xs.filter(inUnit).sort((a, b) => a - b);
      // An end counts for this unit where it is this unit's own statement: in its case, or in the function's own body from [endsFrom].
      const ends = o.ends.filter((at) => at >= u.endsFrom && at < u.to && units.some((w) => w.fn === u.fn && this.isCase(w) === this.isCase(u) && at >= w.from && at < w.to)).sort((a, b) => a - b);
      out.push({ name: u.name, unit: u, steps, ends, awaits: sorted(o.awaits), returns: sorted(o.returns) });
    }
    return out;
  }

  /** Every opening and closing bracket token as the parser read it: the depth at the end (0 when they balance). */
  bracketDepth(): number {
    let depth = 0;
    const visit = (n: ts.Node) => {
      const kids = n.getChildren(this.sf);
      if (kids.length === 0) {
        if (n.kind === ts.SyntaxKind.OpenBraceToken || n.kind === ts.SyntaxKind.OpenParenToken || n.kind === ts.SyntaxKind.OpenBracketToken) depth++;
        if (n.kind === ts.SyntaxKind.CloseBraceToken || n.kind === ts.SyntaxKind.CloseParenToken || n.kind === ts.SyntaxKind.CloseBracketToken) depth--;
      }
      for (const k of kids) visit(k);
    };
    visit(this.sf);
    return depth;
  }

  /** The syntax errors the parser found (none for a file read whole). */
  syntaxErrors(): number {
    return ((this.sf as unknown as { parseDiagnostics?: readonly unknown[] }).parseDiagnostics ?? []).length;
  }

  /** The names this file exports. */
  exported(): string[] {
    const out: string[] = [];
    for (const s of this.sf.statements) {
      const mods = ts.canHaveModifiers(s) ? (ts.getModifiers(s) ?? []) : [];
      if (!mods.some((m) => m.kind === ts.SyntaxKind.ExportKeyword)) continue;
      if ((ts.isFunctionDeclaration(s) || ts.isClassDeclaration(s)) && s.name !== undefined) out.push(s.name.text);
      if (ts.isVariableStatement(s)) for (const d of s.declarationList.declarations) out.push(d.name.getText(this.sf));
    }
    return out;
  }

  /**
   * Where the call [c] sits for the second guard: the top-level declaration that holds it (a function, a variable, a
   * class), and inside a class the member (not the constructor).
   */
  siteOf(c: ts.Node): string {
    let top: ts.Node = c;
    let member = "";
    while (top.parent !== undefined && top.parent !== this.sf) {
      if (ts.isClassLike(top.parent) && (ts.isMethodDeclaration(top) || ts.isPropertyDeclaration(top) || ts.isGetAccessorDeclaration(top) || ts.isSetAccessorDeclaration(top))) {
        member = nameText(top.name) ?? "";
      }
      top = top.parent;
    }
    if (ts.isFunctionDeclaration(top)) return top.name?.text ?? "";
    if (ts.isClassDeclaration(top)) return `${top.name?.text ?? ""}${member ? `.${member}` : ""}`;
    if (ts.isVariableStatement(top)) {
      const d = top.declarationList.declarations.find((x) => c.getStart(this.sf) >= x.getStart(this.sf) && c.getEnd() <= x.getEnd());
      return d !== undefined && ts.isIdentifier(d.name) ? d.name.text : "";
    }
    return "";
  }

  /** The text of each step call against [names] whose site ([siteOf]) is [site]. */
  stepCallsAt(names: readonly string[], site: string): string[] {
    const named = new Set(names);
    const aliases = this.aliases(names);
    return this.calls.filter((c) => this.stepOf(c, named, aliases) !== null && this.siteOf(c) === site).map((c) => c.getText(this.sf));
  }

  /** The second guard's sites: each call that is a step against [names] (and their aliases), by [siteOf]. */
  stepSites(names: readonly string[]): string[] {
    const named = new Set(names);
    const aliases = this.aliases(names);
    return this.calls.filter((c) => this.stepOf(c, named, aliases) !== null).map((c) => this.siteOf(c));
  }
}

/** A phase set by a literal whose first member is the vault kind. */
function vaultLiteral(a: ts.Expression): boolean {
  if (!ts.isObjectLiteralExpression(a)) return false;
  const first = a.properties[0];
  return first !== undefined && ts.isPropertyAssignment(first) && nameText(first.name) === "kind" && isText(first.initializer) && first.initializer.text === "vault";
}

/** True when anything in [n] names a member `kind`: a key, a shorthand, a method or a type member. */
function namesKind(n: ts.Node): boolean {
  let found = false;
  walk(n, (x) => {
    if ((ts.isPropertyAssignment(x) || ts.isShorthandPropertyAssignment(x) || ts.isMethodDeclaration(x) || ts.isPropertySignature(x)) && nameText(x.name) === "kind") found = true;
  });
  return found;
}

/**
 * A setPhase update `(p) => c ? A : B` (or `(p) => A`) whose results are each `p` or `{ ...p, ... }` whose other members
 * are plain named keys, none of them `kind`: a further spread (another phase's kind may ride in it), a computed key or a
 * quoted key may set the kind, so any of them makes the update a step.
 */
function keepsKind(arg: ts.Expression): boolean {
  if (!ts.isArrowFunction(arg) && !ts.isFunctionExpression(arg)) return false;
  const param = arg.parameters[0];
  if (arg.parameters.length !== 1 || param === undefined || !ts.isIdentifier(param.name) || ts.isBlock(arg.body)) return false;
  if (namesKind(arg.body)) return false;
  const v = param.name.text;
  const same = (r: ts.Expression) => {
    const s = bare(r);
    if (ts.isIdentifier(s)) return s.text === v;
    if (!ts.isObjectLiteralExpression(s)) return false;
    const [first, ...rest] = s.properties;
    if (first === undefined || !ts.isSpreadAssignment(first) || !ts.isIdentifier(first.expression) || first.expression.text !== v) return false;
    return rest.every((m) => (ts.isPropertyAssignment(m) || ts.isShorthandPropertyAssignment(m) || ts.isMethodDeclaration(m)) && ts.isIdentifier(m.name));
  };
  const body = bare(arg.body);
  return ts.isConditionalExpression(body) ? same(body.whenTrue) && same(body.whenFalse) : same(body);
}

/** A case whose last statement leaves it: break, return, throw or continue (a block ending so included). */
function endsCase(c: ts.CaseOrDefaultClause): boolean {
  let s: ts.Statement | undefined = c.statements[c.statements.length - 1];
  while (s !== undefined && ts.isBlock(s)) s = s.statements[s.statements.length - 1];
  return s !== undefined && (ts.isBreakStatement(s) || ts.isReturnStatement(s) || ts.isThrowStatement(s) || ts.isContinueStatement(s));
}

/**
 * The name of the declaration [n] stands for, as type info resolves it: through imports and re-exports under any
 * name, and through a variable given another name's value (`.bind` included). Null where it is not declared in a source.
 */
function resolvedName(typeInfo: TypeInfo, n: ts.Node, depth = 0): string | null {
  let s = ts.isShorthandPropertyAssignment(n.parent) && n.parent.name === n ? typeInfo.getShorthandAssignmentValueSymbol(n.parent) : typeInfo.getSymbolAtLocation(n);
  if (s === undefined || depth > 8) return null;
  if (s.flags & ts.SymbolFlags.Alias) s = typeInfo.getAliasedSymbol(s);
  const d = s.declarations?.[0];
  if (d === undefined || d.getSourceFile().isDeclarationFile) return null;
  if (ts.isVariableDeclaration(d) && d.initializer !== undefined && ts.isIdentifier(d.name)) {
    let v = bare(d.initializer);
    if (ts.isCallExpression(v) && ts.isPropertyAccessExpression(v.expression) && v.expression.name.text === "bind") v = bare(v.expression.expression);
    const at = ts.isPropertyAccessExpression(v) ? v.name : ts.isIdentifier(v) ? v : null;
    const r = at === null ? null : resolvedName(typeInfo, at, depth + 1);
    if (r !== null) return r;
  }
  return s.name;
}

/**
 * The text [e] is known to start with, and whether that is all of it: a literal, a name whose type is one literal text (a
 * constant such as a key's prefix), and the known start of a template or a concatenation of those.
 */
function leadOf(typeInfo: TypeInfo, e: ts.Expression): { text: string; whole: boolean } {
  const b = bare(e);
  if (isText(b)) return { text: b.text, whole: true };
  const t = typeInfo.getTypeAtLocation(b);
  if (t.isStringLiteral()) return { text: t.value, whole: true };
  if (ts.isTemplateExpression(b)) {
    let text = b.head.text;
    for (const span of b.templateSpans) {
      const part = leadOf(typeInfo, span.expression);
      text += part.text;
      if (!part.whole) return { text, whole: false };
      text += span.literal.text;
    }
    return { text, whole: true };
  }
  if (ts.isBinaryExpression(b) && b.operatorToken.kind === ts.SyntaxKind.PlusToken) {
    const left = leadOf(typeInfo, b.left);
    if (!left.whole) return left;
    const right = leadOf(typeInfo, b.right);
    return { text: left.text + right.text, whole: right.whole };
  }
  return { text: "", whole: false };
}

/**
 * Whether a key built here ([e]: a concatenation, a template, or a call) may be the session record's text: false only where
 * its known start shows it cannot (the text starts with something the record's text does not, a constant's literal type
 * included), for a call read from the expression its function returns (one level, either side of a condition; a null
 * there is no key). Anything else built cannot be told, and counts.
 */
function builtMayBeRecord(typeInfo: TypeInfo, e: ts.Expression, depth = 0): boolean {
  const b = bare(e);
  const could = (lead: string) => lead === "" || RECORD_KEY_TEXT.startsWith(lead) || lead.startsWith(RECORD_KEY_TEXT);
  if (isText(b)) return b.text === RECORD_KEY_TEXT;
  if (b.kind === ts.SyntaxKind.NullKeyword) return false;
  if (ts.isConditionalExpression(b)) return builtMayBeRecord(typeInfo, b.whenTrue, depth) || builtMayBeRecord(typeInfo, b.whenFalse, depth);
  if (ts.isTemplateExpression(b) || (ts.isBinaryExpression(b) && b.operatorToken.kind === ts.SyntaxKind.PlusToken)) {
    const lead = leadOf(typeInfo, b);
    return lead.whole ? lead.text === RECORD_KEY_TEXT : could(lead.text);
  }
  if (ts.isCallExpression(b) && depth === 0) {
    const callee = bare(b.expression);
    const s = typeInfo.getSymbolAtLocation(ts.isPropertyAccessExpression(callee) ? callee.name : callee);
    let d: ts.Node | undefined = s?.declarations?.[0];
    if (d !== undefined && ts.isVariableDeclaration(d) && d.initializer !== undefined) d = bare(d.initializer);
    if (d !== undefined && (ts.isArrowFunction(d) || ts.isFunctionDeclaration(d) || ts.isMethodDeclaration(d) || ts.isFunctionExpression(d)) && d.body !== undefined) {
      if (!ts.isBlock(d.body)) return builtMayBeRecord(typeInfo, d.body, depth + 1);
      const ret = d.body.statements.filter(ts.isReturnStatement);
      if (ret.length > 0 && ret.every((r) => r.expression !== undefined)) return ret.some((r) => builtMayBeRecord(typeInfo, r.expression!, depth + 1));
    }
  }
  return true;
}

/** True when [t] admits null or undefined: a union holding either, or any, unknown, never or void. */
function admitsNull(t: ts.Type): boolean {
  const loose = ts.TypeFlags.Null | ts.TypeFlags.Undefined | ts.TypeFlags.Any | ts.TypeFlags.Unknown | ts.TypeFlags.Never | ts.TypeFlags.Void;
  return t.isUnion() ? t.types.some(admitsNull) : (t.flags & loose) !== 0;
}

/** A React hook's list of what it depends on (`useCallback(f, [signOut])`): a name there is compared, never run. */
function isDeps(a: ts.ArrayLiteralExpression): boolean {
  const c = a.parent;
  return ts.isCallExpression(c) && c.arguments[1] === a && ts.isIdentifier(c.expression) && /^use(Callback|Effect|LayoutEffect|Memo)$/.test(c.expression.text);
}

const COMPILER: ts.CompilerOptions = {
  target: ts.ScriptTarget.ES2022, module: ts.ModuleKind.ESNext, moduleResolution: ts.ModuleResolutionKind.Bundler, jsx: ts.JsxEmit.ReactJSX,
  lib: ["lib.es2022.d.ts", "lib.dom.d.ts", "lib.dom.iterable.d.ts"], types: [], strict: true, noUncheckedIndexedAccess: true, skipLibCheck: true, noEmit: true, allowImportingTsExtensions: true,
};
/** The library files parsed once for every program here. */
const libCache = new Map<string, ts.SourceFile>();

/** A program over [files] ([path relative to [root], text]), read from memory, with type info; every source typed. */
function typedSources(root: string, files: [string, string][]): Map<string, Source> {
  const mem = new Map(files.map(([f, t]) => [join(root, f), t] as const));
  const host = ts.createCompilerHost(COMPILER, true);
  const base = { getSourceFile: host.getSourceFile.bind(host), fileExists: host.fileExists.bind(host), readFile: host.readFile.bind(host) };
  const dirExists = host.directoryExists?.bind(host);
  host.directoryExists = (d) => [...mem.keys()].some((k) => k.startsWith(d.endsWith("/") ? d : `${d}/`)) || (dirExists?.(d) ?? false);
  host.fileExists = (f) => mem.has(f) || base.fileExists(f);
  host.readFile = (f) => mem.get(f) ?? base.readFile(f);
  host.getSourceFile = (f, v) => {
    const t = mem.get(f);
    if (t !== undefined) return ts.createSourceFile(f, t, v, true, f.endsWith(".tsx") ? ts.ScriptKind.TSX : ts.ScriptKind.TS);
    let s = libCache.get(f);
    if (s === undefined && (s = base.getSourceFile(f, v)) !== undefined) libCache.set(f, s);
    return s;
  };
  const program = ts.createProgram([...mem.keys()], COMPILER, host);
  const typeInfo = program.getTypeChecker();
  const out = new Map<string, Source>();
  for (const [f, t] of files) out.set(f, new Source(t, f, { sf: program.getSourceFile(join(root, f))!, typeInfo }));
  return out;
}

/** Rule (iii) of the typed guard: the step sites of [files], every source typed, none skipped by its words. */
function typedStepSites(sources: Map<string, Source>, names: string[]): string[] {
  const sites = new Set<string>();
  for (const [file, src] of sources) for (const site of src.stepSites(names)) sites.add(`${file} :: ${site}`);
  return [...sites].sort();
}

/**
 * Forms the guard cannot follow, refused outright unless listed: a computed property access on the client or a storage
 * object (`client[k]`, `localStorage[k]`), and a step passed as a value rather than called (to then, setTimeout, a prop,
 * an object, a return). Each as "file :: site :: form text". A value that is one of [firstEnders] (the declarations of
 * App's roads the first guard proves end the captures as their own first statement, see firstEnderDecls) is not refused:
 * whoever calls it, the captures are ended before any step of it.
 */
function refusals(sources: Map<string, Source>, names: readonly string[], firstEnders: ReadonlySet<ts.Node> = new Set()): string[] {
  const steps = new Set(names);
  const out = new Set<string>();
  for (const [file, src] of sources) {
    const { typeInfo, sf } = src.typed!;
    walk(sf, (n) => {
      if (ts.isElementAccessExpression(n) && !isText(bare(n.argumentExpression))) {
        const t = typeInfo.getTypeAtLocation(n.expression);
        if (t.getProperty("setTokens") !== undefined || t.getProperty("removeItem") !== undefined || (t.getProperty("remove") !== undefined && t.getProperty("set") !== undefined && t.getProperty("get") !== undefined)) {
          out.add(`${file} :: ${src.siteOf(n)} :: computed ${n.getText(sf)}`);
        }
      }
      const name = ts.isIdentifier(n) && !ts.isPropertyAccessExpression(n.parent) ? n : ts.isPropertyAccessExpression(n) ? n.name : null;
      if (name === null || !steps.has(resolvedName(typeInfo, name) ?? "")) return;
      const e: ts.Node = ts.isPropertyAccessExpression(n) ? n : name;
      const p = e.parent;
      const asValue =
        (ts.isCallExpression(p) && p.arguments.includes(e as ts.Expression)) || ts.isJsxExpression(p) || ts.isShorthandPropertyAssignment(p) ||
        (ts.isPropertyAssignment(p) && p.initializer === e) || (ts.isArrayLiteralExpression(p) && !isDeps(p)) || (ts.isReturnStatement(p) && p.expression === e) || (ts.isArrowFunction(p) && p.body === e);
      if (!asValue) return;
      let s = typeInfo.getSymbolAtLocation(name);
      if (s !== undefined && s.flags & ts.SymbolFlags.Alias) s = typeInfo.getAliasedSymbol(s);
      if (s?.valueDeclaration !== undefined && firstEnders.has(s.valueDeclaration)) return;
      out.add(`${file} :: ${src.siteOf(e)} :: value ${e.getText(sf)}`);
    });
  }
  return [...out].sort();
}

/**
 * The declarations of [app]'s roads that end the captures first in every unit with a step (endsFirst), each a function
 * declared by its name or a variable given the function (directly or through useCallback): passed as a value, such a road
 * still ends the captures before its first step.
 */
function firstEnderDecls(app: Source, names: readonly string[]): Set<ts.Node> {
  const vs = app.verdicts(names);
  const out = new Set<ts.Node>();
  for (const fn of new Set(vs.map((v) => v.unit.fn))) {
    if (!vs.filter((v) => v.unit.fn === fn).every(endsFirst)) continue;
    let n: ts.Node = fn.node;
    if (ts.isFunctionDeclaration(n)) {
      out.add(n);
      continue;
    }
    const p = n.parent;
    if (ts.isCallExpression(p) && ts.isIdentifier(p.expression) && p.expression.text === "useCallback" && p.arguments[0] === n) n = p;
    if (ts.isVariableDeclaration(n.parent) && n.parent.initializer === n) out.add(n.parent);
  }
  return out;
}

const endsFirst = (v: Verdict) => {
  const end = v.ends[0];
  return end !== undefined && end < v.steps[0]!.at && (v.awaits[0] === undefined || end < v.awaits[0]);
};

/**
 * The deliberate exceptions, each with its reason. "delegates": its first step is a call of a road that ends the captures
 * first (ENTRY), with nothing awaited before it and no return before it unless the exception says why. "no capture": the
 * function runs only where no kit capture can stand.
 */
type Exception = { name: string; kind: "delegates" | "no capture"; why: string; earlyReturn?: string };
const EXCEPTIONS: Exception[] = [
  { name: "useEffect(() => { (async () => {", kind: "no capture", why: "the first screen after loading: no kit capture stands before any screen is drawn" },
  { name: "const onUnlocked = (account: Account", kind: "no capture", why: "the vault opening: a capture there has handed its keys over; session_start only clears an idle deletion watch" },
  { name: "const onAccountDeleted = useCallback(", kind: "no capture", why: "reached only from the open vault and the deletion card, where no kit capture stands" },
  {
    name: "const onDeletionTrack = useCallback(",
    kind: "no capture",
    why: "the deletion card in the open vault reports its request; an end it releases goes to endSession or signOut, and a session end that came meanwhile ended the captures in onRevoked",
  },
  { name: "deletionHoldTimerRef.current = setTimeout(() => {", kind: "no capture", why: "the deletion hold's time limit, as onDeletionTrack above" },
  { name: "onSignIn={() => setPhase(", kind: "no capture", why: "the deletion card's way to the sign-in form: no kit capture stands there" },
  { name: "case \"adopt\":", kind: "no capture", why: "the same account's pair rotated in another tab: the session goes on, nothing ends, locks or switches" },
  { name: "const endSession = useCallback(", kind: "delegates", why: "endByServer" },
  {
    name: "const applyDeletionAction = useCallback(",
    kind: "delegates",
    why: "endSession (endByServer) or signOut, after it found which end applies",
    earlyReturn: "an action for no account live in this tab is dropped; a session end has already ended the captures in onRevoked, before the watch could hold or drop it (checked below)",
  },
  { name: "onRefreshRefusedRef.current = (why) =>", kind: "delegates", why: "onRevoked, for the transport's refused refresh" },
  { name: "onSessionEnded={() => onRevoked(", kind: "delegates", why: "onRevoked, for the unlock card's ended session" },
  { name: "return pins.onPinned((pin) => {", kind: "delegates", why: "endByClient, for a card that names this account as the operator" },
  { name: "onForget={(notice?: string) => {", kind: "delegates", why: "endByClient or signOut; its setPhase only adds the notice to the card on show" },
];

/** The roads named in re-checks 7 and 8, and the kind each ends the captures with. */
const ROADS: { name: string; kind: "sign_out" | "lock" }[] = [
  { name: "const signOut = useCallback(", kind: "sign_out" },
  { name: "const lockPerTab = useCallback(", kind: "lock" },
  { name: "const lockLocal = useCallback(", kind: "lock" },
  { name: "const endByServer = useCallback(", kind: "sign_out" },
  { name: "const endByClient = useCallback(", kind: "sign_out" },
  { name: "/ case \"signedOutElsewhere\":", kind: "sign_out" },
  { name: "/ case \"endedElsewhere\":", kind: "sign_out" },
  { name: "endedInAnotherTabRef.current = () => {", kind: "sign_out" },
  { name: "const onRevoked = useCallback(", kind: "sign_out" },
];

const failedOf = (src: Source, exceptions: Exception[], names: readonly string[] = STEP_NAMES) =>
  src
    .verdicts(names)
    .filter((v) => !exceptions.some((x) => v.name.includes(x.name)) && !endsFirst(v))
    .map((v) => v.name);

describe("App: every road that ends, switches or locks a session ends the kit captures first", () => {
  const app = new Source(appText, "App.tsx");
  const all = app.verdicts();
  const one = (name: string) => {
    const found = all.filter((v) => v.name.includes(name));
    expect(found.map((v) => v.name), name).toHaveLength(1);
    return found[0]!;
  };

  it("reads the file whole: the brackets balance and every road named is found", () => {
    expect(app.bracketDepth()).toBe(0);
    expect(app.syntaxErrors()).toBe(0);
    for (const r of ROADS) one(r.name);
    for (const x of EXCEPTIONS) one(x.name);
  });

  it("every function with such a step calls endKitCaptures, unconditionally, before its first step and its first await", () => {
    expect(failedOf(app, EXCEPTIONS)).toEqual([]);
  });

  it("each road ends the captures with its kind: sign_out at a session end, lock at a lock", () => {
    for (const r of ROADS) {
      const v = one(r.name);
      const at = v.ends[0];
      expect(at, r.name).toBeDefined();
      expect(appText.slice(at!, at! + 40), r.name).toMatch(new RegExp(`^endKitCaptures\\("${r.kind}"\\)`));
    }
  });

  it("each exception is as its reason says", () => {
    for (const x of EXCEPTIONS) {
      const v = one(x.name);
      expect(endsFirst(v), `${x.name} needs no exception`).toBe(false);
      if (x.kind !== "delegates") continue;
      expect(v.steps[0]!.step, x.name).toMatch(ENTRY);
      expect(v.awaits.filter((a) => a < v.steps[0]!.at), x.name).toEqual([]);
      // A return before the step means the delegation may not happen: only an exception that says why may have one.
      expect(v.returns.some((r) => r < v.steps[0]!.at), `${x.name}: an early return ${x.earlyReturn === undefined ? "with no reason" : "named but not found"}`).toBe(x.earlyReturn !== undefined);
    }
    for (const entry of ["const signOut = useCallback(", "const endByServer = useCallback(", "const endByClient = useCallback(", "const onRevoked = useCallback("]) expect(endsFirst(one(entry)), entry).toBe(true);
    expect(one("const endSession = useCallback(").steps[0]!.step).toBe("endByServer(");
  });

  it("a session end through the deletion watch ends the captures before the watch can hold or drop it", () => {
    const f = app.fns.find((x) => x.name.startsWith("const onRevoked = useCallback("));
    expect(f, "onRevoked").toBeDefined();
    const end = app.callsNamed(f!, "endKitCaptures")[0];
    const watch = app.callsNamed(f!, "stepDeletion")[0];
    expect(end, "endKitCaptures in onRevoked").toBeDefined();
    expect(watch, "stepDeletion in onRevoked").toBeDefined();
    expect(appText.slice(end!, end! + 40)).toMatch(/^endKitCaptures\("sign_out"\)/);
    expect(end! < watch!).toBe(true);
  });

  it("App's own roads cannot be called from outside it: App.tsx exports App only", () => {
    expect(app.exported()).toEqual(["App"]);
  });
});

/**
 * The second guard: every other main source of web/src (not a test, not a test kit), read line by line. A step there (the
 * session record or the tab's pair cleared, a pair revoked or dropped, the account's local state wiped) sits only in the
 * declarations listed, each with why no kit capture is left standing by it. A listed "helper" is called by name, so a call
 * of it anywhere is a step too (followed until nothing new is found); App.tsx's own calls of them are checked above.
 */
const OUTSIDE_STEP = ["clearSession", "revokeForSignOut", "lockTabTokens", "dropHeldPair", "dropHeldPairLeavingRecord", "dropOnSignOutElsewhere", "clearTabTokens", "wipeLocalAccountState"];
type Outside = { at: string; kind: "helper" | "transport" | "own cleanup" | "record write" | "no capture"; why: string };
const OUTSIDE: Outside[] = [
  { at: "api/client.ts :: ApiClient.endElsewhere", kind: "transport", why: "another tab ended the shared session: the pair goes and App hears it through onEndedElsewhere (endedInAnotherTabRef ends the captures first)" },
  { at: "api/client.ts :: ApiClient.noTryLeft", kind: "transport", why: "a refresh with no try left: the pair goes and onRefreshRefused calls App's onRevoked, which ends the captures first" },
  {
    at: "api/client.ts :: ApiClient.refreshNow",
    kind: "transport",
    why: "adopts the pair another tab already rotated: its variable is given a null fallback, so the guard counts the call, but it runs only under if (persisted && ...), so no pair is dropped and nothing ends",
  },
  { at: "api/client.ts :: ApiClient.refreshSend", kind: "transport", why: "a refused refresh: the pair goes and onRefreshRefused calls App's onRevoked, which ends the captures first" },
  { at: "journeys/browser.ts :: Browser.signOut", kind: "no capture", why: "the journey driver's own sign-out between journeys" },
  { at: "ui/Welcome.tsx :: PinSettled", kind: "no capture", why: "the damaged-record card's Forget, shown in place of any sign-in form" },
  { at: "ui/Welcome.tsx :: PinStop", kind: "no capture", why: "the pin stop card's Forget, shown in place of any sign-in form" },
  { at: "ui/Welcome.tsx :: dropSession", kind: "no capture", why: "called nowhere" },
  {
    at: "ui/Welcome.tsx :: endOperatorHold",
    kind: "no capture",
    why: "the unlock card of the account the stored card names as the operator ends its held session once when drawn, in place of any unlock or sign-in form, and never while a capture stands on that card",
  },
  { at: "ui/Welcome.tsx :: forgetHeldSession", kind: "no capture", why: "the held-session cards' Forget (HeldWithoutPin, PinStop), shown in place of any sign-in form" },
  { at: "ui/Welcome.tsx :: putRecordBack", kind: "own cleanup", why: "a stopped entry puts the session record back as it was (useEnter, after handOver answered false)" },
  { at: "ui/session.ts :: claimTabTokens", kind: "no capture", why: "the boot's claim of this tab's own pair (a duplicated tab), before any screen is drawn" },
  { at: "ui/session.ts :: clearSession", kind: "helper", why: "the record and the tab slot cleared: every caller is a step too" },
  { at: "ui/session.ts :: dropEarlierAccount", kind: "no capture", why: "an earlier account under an address a newer sign-in took: its slot goes only where it names that earlier account" },
  { at: "ui/session.ts :: removeStoppedCopy", kind: "no capture", why: "a stopped copy removed from its own card (StoppedCopyWayOut, forgetHeldSession): the pair it drops is its caller's" },
  { at: "ui/session.ts :: saveSession", kind: "record write", why: "a session record written moves the pair between the shared record and the tab slot; nothing ends" },
  { at: "ui/session.ts :: wipeLocalAccountState", kind: "helper", why: "the account's local state wiped: every caller is a step too" },
  { at: "ui/sessionend.ts :: dropPair", kind: "helper", why: "the pair dropped at a server end: every caller is a step too" },
  { at: "ui/sessionend.ts :: endByClientDecision", kind: "helper", why: "a client end decided and its pair dropped: every caller is a step too" },
  { at: "ui/sessionend.ts :: endSessionByServer", kind: "helper", why: "a server end applied: every caller is a step too" },
  { at: "ui/tabsession.ts :: abandonSignIn", kind: "own cleanup", why: "a kit capture's own end: the flow client's pair goes after its session is ended, once per flow" },
  { at: "ui/tabsession.ts :: dropHeldPair", kind: "helper", why: "the held pair dropped: every caller is a step too" },
  { at: "ui/tabsession.ts :: dropHeldPairLeavingRecord", kind: "helper", why: "the held pair dropped, the record left: every caller is a step too" },
  { at: "ui/tabsession.ts :: dropOnSignOutElsewhere", kind: "helper", why: "the pair dropped at a sign-out elsewhere: every caller is a step too" },
  { at: "ui/tabsession.ts :: endAndDrop", kind: "own cleanup", why: "the tail of abandonSignIn" },
  { at: "ui/tabsession.ts :: lockTabTokens", kind: "helper", why: "the tab's pair locked away: every caller is a step too" },
  {
    at: "webCacheSeam.ts :: deleteAccountHere",
    kind: "no capture",
    why: "a test seam: only the browser-cache tests import webCacheSeam.ts, no main source does, so it is never in the app; the road it mirrors, App's onAccountDeleted, is listed above with its own reason",
  },
  {
    at: "webCacheSeam.ts :: signOutHere",
    kind: "no capture",
    why: "a test seam: only the browser-cache tests import webCacheSeam.ts, no main source does, so it is never in the app; the road it mirrors, App's signOut, ends the captures first (checked above)",
  },
];

/** Every main source under [root], as [path relative to root, text]. */
function mainSources(root: string): [string, string][] {
  const out: [string, string][] = [];
  const walk = (dir: string) => {
    for (const e of readdirSync(dir, { withFileTypes: true })) {
      const p = join(dir, e.name);
      if (e.isDirectory()) walk(p);
      else if (/\.tsx?$/.test(e.name) && !/\.(test|testkit|drawn\.test)\.tsx?$/.test(e.name) && !e.name.endsWith(".d.ts")) out.push([relative(root, p), readFileSync(p, "utf8")]);
    }
  };
  walk(root);
  return out.filter(([f]) => f !== join("ui", "App.tsx"));
}

/** Each source parsed once: the second guard reads every main source again while it follows the helpers' names. */
const parsed = new Map<string, Source>();
function sourceOf(file: string, text: string): Source {
  const key = `${file}\n${text}`;
  let s = parsed.get(key);
  if (s === undefined) parsed.set(key, (s = new Source(text, file)));
  return s;
}

/** Where each step call of [names] sits in [files]: "file :: declaration" or "file :: Class.member". */
function stepSites(files: [string, string][], names: string[]): string[] {
  const sites = new Set<string>();
  // A step the parser can find needs these words in the source, each whole: a step's name or setTokens (as a name, an
  // alias's source, or a string); a removal or overwrite with the record key's name or text (or .apply, whose arguments
  // are not read); a clear() on localStorage or sessionStorage. A source without them has no step, and is not parsed.
  const word = (ws: readonly string[]) => new RegExp(`\\b(?:${ws.join("|")})\\b`);
  const stepWords = word([...names, "setTokens"]);
  const recordWords = word([...RECORD_CALLS]);
  const keyWords = new RegExp(`\\b(?:${[...RECORD_KEY_NAMES, "apply"].join("|")})\\b|${RECORD_KEY_TEXT.replace(".", "\\.")}`);
  const clearWords = word(["clear"]);
  const storageWords = word(["localStorage", "sessionStorage"]);
  const mayStep = (t: string) => stepWords.test(t) || (recordWords.test(t) && keyWords.test(t)) || (clearWords.test(t) && storageWords.test(t));
  for (const [file, text] of files) {
    if (!mayStep(text)) continue;
    for (const site of sourceOf(file, text).stepSites(names)) sites.add(`${file} :: ${site}`);
  }
  return [...sites].sort();
}

/** The sites of every step, with the listed helpers' names followed until nothing new is found. */
function allSites(files: [string, string][], list: Outside[]): { sites: string[]; names: string[] } {
  let names = [...OUTSIDE_STEP];
  for (;;) {
    const sites = stepSites(files, names);
    const helpers = list.filter((o) => o.kind === "helper" && sites.includes(o.at)).map((o) => o.at.split(" :: ")[1]!.split(".").pop()!);
    const more = [...new Set([...names, ...helpers])];
    if (more.length === names.length) return { sites, names };
    names = more;
  }
}

describe("web/src outside App.tsx: a step sits only where the list says why", () => {
  // Every main source of web/src read and parsed in one body: 2.7 s alone, 37 s in a whole web run on a busy machine.
  // The body never yields, so vitest checks this limit only once it has ended (a run that passed but ended late fails
  // on it, as the typed guard's below); the limit is set well above the slowest seen.
  it("every step's site is listed, and every listed site still has a step", () => {
    expect(allSites(mainSources(SRC), OUTSIDE).sites).toEqual(OUTSIDE.map((o) => o.at).sort());
  }, 300_000);

  it("App's own calls of the listed helpers end the captures first too", () => {
    const { names } = allSites(mainSources(SRC), OUTSIDE);
    expect(names.length).toBeGreaterThan(OUTSIDE_STEP.length);
    expect(failedOf(new Source(appText, "App.tsx"), EXCEPTIONS, [...STEP_NAMES, ...names])).toEqual([]);
  });
});

describe("the holes a looser guard had, each shown with a sample", () => {
  const failed = (src: string, ex: Exception[] = []) => failedOf(new Source(src), ex);

  it("(a) each step added counts: the account wiped, the pair set to null, the revoked and server ends, the deletion watch, a phase in a variable", () => {
    for (const s of ["wipeLocalAccountState(u)", "clientRef.current?.setTokens(null)", 'onRevoked("expired")', 'endSession("expired")', 'stepDeletion({ kind: "session_end" })', "setPhase(next)"]) {
      expect(failed(`const road = () => {\n  ${s};\n};\n`), s).toEqual(["const road = () => {"]);
    }
    expect(failed(`const ok = () => {\n  setPhase({ kind: "vault", account });\n  setPhase((p) => (p.kind === "unlock" ? { ...p, notice } : p));\n  client.setTokens(pair);\n};\n`)).toEqual([]);
  });

  it("(b) a function expression and a method shorthand are functions of their own, never merged into an excepted parent", () => {
    const ex: Exception[] = [{ name: "const boot = () => {", kind: "no capture", why: "sample" }];
    const src = `const boot = () => {\n  clearSession();\n  const g = function () {\n    clearSession();\n  };\n  const o = {\n    m() {\n      clearSession();\n    },\n  };\n};\n`;
    expect(failed(src, ex)).toEqual(["const g = function () {", "method m: m() {"]);
  });

  it("(c) a step in another source is found, and so is a call of a listed helper", () => {
    expect(stepSites([["ui/x.ts", "export function sneaky(): void {\n  clearSession();\n}\n"]], OUTSIDE_STEP)).toEqual(["ui/x.ts :: sneaky"]);
    const files: [string, string][] = [["ui/x.ts", "export function helper(): void {\n  clearTabTokens();\n}\nexport function caller(): void {\n  helper();\n}\n"]];
    expect(allSites(files, [{ at: "ui/x.ts :: helper", kind: "helper", why: "sample" }]).sites).toEqual(["ui/x.ts :: caller", "ui/x.ts :: helper"]);
  });

  it("(d) an end under a condition does not count; an end as its own statement does", () => {
    expect(failed(`const road = () => {\n  if (x) endKitCaptures("lock");\n  clearSession();\n};\n`)).toEqual(["const road = () => {"]);
    expect(failed(`const road = () => {\n  x && endKitCaptures("lock");\n  clearSession();\n};\n`)).toEqual(["const road = () => {"]);
    expect(failed(`const road = () => {\n  if (x) {\n    endKitCaptures("lock");\n  }\n  clearSession();\n};\n`)).toEqual(["const road = () => {"]);
    expect(failed(`const road = () => {\n  endKitCaptures("lock");\n  clearSession();\n};\n`)).toEqual([]);
  });

  it("(e) a method shorthand with a return type is a function of its own", () => {
    expect(failed(`const o = {\n  m(): Promise<void> {\n    clearSession();\n  },\n  n(): { a: number } {\n    clearSession();\n  },\n};\n`)).toEqual(["method m: m(): Promise<void> {", "method n: n(): { a: number } {"]);
  });

  it("(f) a class method behind access, readonly or override modifiers is a function of its own", () => {
    const src = `class C {\n  private m() {\n    clearSession();\n  }\n  protected override n() {\n    clearSession();\n  }\n  public static async o() {\n    clearSession();\n  }\n  readonly p() {\n    clearSession();\n  }\n}\n`;
    expect(failed(src)).toEqual(["method m: private m() {", "method n: protected override n() {", "method o: public static async o() {", "method p: readonly p() {"]);
  });

  it("(g) a setPhase that spreads a phase value, sets a computed key or a quoted kind counts; a literal vault kind does not", () => {
    for (const s of ["setPhase((p) => ({ ...p, ...welcomePhase }))", "setPhase((p) => ({ ...p, [key]: value }))", 'setPhase((p) => ({ ...p, "kind": "welcome" }))', "setPhase((p) => (c ? { ...p, ...next } : p))"]) {
      expect(failed(`const road = () => {\n  ${s};\n};\n`), s).toEqual(["const road = () => {"]);
    }
    expect(failed(`const ok = () => {\n  setPhase({ kind: "vault", account });\n  setPhase((p) => (c ? { ...p, notice } : p));\n};\n`)).toEqual([]);
  });

  it("(h) an alias of setPhase or setTokens, an optional call, and a null pair with a cast each count", () => {
    for (const s of ["const go = setPhase;\n  go(next)", "const drop = client.setTokens.bind(client);\n  drop(pair)", "setPhase?.(next)", "client.setTokens?.(null)", "client.setTokens(null as null)", "client.setTokens(null as unknown as Tokens)", "clearSession?.()"]) {
      expect(failed(`const road = () => {\n  ${s};\n};\n`), s).toEqual(["const road = () => {"]);
    }
    expect(failed(`const go = setPhase;\nconst road = () => {\n  go(next);\n};\n`)).toEqual(["const road = () => {"]);
    expect(failed(`const ok = () => {\n  client.setTokens(pair);\n  client.setTokens?.(pair);\n};\n`)).toEqual([]);
  });

  it("(i) the second guard reads a one-line function body, and a // inside a string does not hide the step after it", () => {
    expect(stepSites([["ui/x.ts", "export function f(): void { clearSession(); }\n"]], OUTSIDE_STEP)).toEqual(["ui/x.ts :: f"]);
    expect(stepSites([["ui/x.ts", 'export function g(): void {\n  void fetch("https://x"); clearSession();\n}\n']], OUTSIDE_STEP)).toEqual(["ui/x.ts :: g"]);
    expect(stepSites([["ui/x.ts", "export function clearSession(): void {\n  return;\n}\n"]], OUTSIDE_STEP)).toEqual([]);
  });

  it("(j) the session record removed directly counts, in App and outside it; another key does not", () => {
    for (const s of ["lsRemove(KEY)", "localStorage.removeItem(SESSION_STORAGE_KEY)", 'localStorage.removeItem("andvari.session")', "lsRemove(SESSION_STORAGE_KEY)"]) {
      expect(failed(`const road = () => {\n  ${s};\n};\n`), s).toEqual(["const road = () => {"]);
      expect(stepSites([["ui/x.ts", `export function h(): void {\n  ${s};\n}\n`]], OUTSIDE_STEP), s).toEqual(["ui/x.ts :: h"]);
    }
    expect(failed(`const ok = () => {\n  localStorage.removeItem("andvari.theme");\n  lsRemove(THEME_KEY);\n};\n`)).toEqual([]);
    expect(stepSites([["ui/x.ts", 'export function k(): void {\n  localStorage.removeItem("andvari.theme");\n}\n']], OUTSIDE_STEP)).toEqual([]);
  });

  it("(k) a generic function or method is a function of its own, and an object return type is not taken for the body", () => {
    expect(failed("const o = {\n  m<T>(x: T): void {\n    clearSession();\n  },\n};\n")).toEqual(["method m: m<T>(x: T): void {"]);
    expect(failed("function f<T>() {\n  clearSession();\n}\n")).toEqual(["function f"]);
    expect(failed("function g(): { a: number } {\n  clearSession();\n  return { a: 1 };\n}\n")).toEqual(["function g"]);
    expect(failed("class C {\n  n<T extends object>(x: T): { a: T } {\n    clearSession();\n    return { a: x };\n  }\n}\n")).toEqual(["method n: n<T extends object>(x: T): { a: T } {"]);
  });

  it("(l) a generator method, an async generator and a private #name method are functions of their own", () => {
    const src = "class C {\n  *g() {\n    clearSession();\n  }\n  private async *h() {\n    clearSession();\n  }\n  #p() {\n    clearSession();\n  }\n  get q() {\n    clearSession();\n    return 1;\n  }\n}\n";
    expect(failed(src)).toEqual(["method g: *g() {", "method h: private async *h() {", "method #p: #p() {", "method q: get q() {"]);
  });

  it("(m) a phase update with a shorthand kind member sets the kind: it counts", () => {
    expect(failed("const road = () => {\n  setPhase((p) => ({ ...p, kind }));\n};\n")).toEqual(["const road = () => {"]);
    expect(failed("const road = () => {\n  setPhase((p) => (c ? { ...p, notice } : { ...p, kind }));\n};\n")).toEqual(["const road = () => {"]);
  });

  it("(n) a destructured alias, a ternary pick, a later assignment, .call and .apply, a step named by a string, and a null pair held in a variable or a condition each count", () => {
    for (const s of [
      "const { setPhase: go } = ui;\n  go(next)",
      "const pick = c ? setPhase : other;\n  pick(next)",
      "let later = other;\n  later = client.setTokens;\n  later(pair)",
      "clearSession.call(null)",
      "client.setTokens.call(client, null)",
      "client.setTokens.apply(client, [null])",
      'client["setTokens"](null)',
      "client?.[\"setTokens\"]?.(null)",
      "const none = null;\n  client.setTokens(none)",
      "client.setTokens(c ? pair : null)",
      "client.setTokens(pair ?? null)",
    ]) {
      expect(failed(`const road = () => {\n  ${s};\n};\n`), s).toEqual(["const road = () => {"]);
    }
    expect(failed('const ok = () => {\n  client.setTokens.call(client, pair);\n  client["setTokens"](pair);\n  client.setTokens(c ? pair : other);\n};\n')).toEqual([]);
    expect(stepSites([["ui/x.ts", "export function h(): void {\n  const none = null;\n  client.setTokens(none);\n}\n"]], OUTSIDE_STEP)).toEqual(["ui/x.ts :: h"]);
    expect(stepSites([["ui/x.ts", "export function h(): void {\n  const { clearSession: c } = api;\n  c();\n}\n"]], OUTSIDE_STEP)).toEqual(["ui/x.ts :: h"]);
  });

  it("(o) a regular expression literal that holds a comment or quote opener hides no step after it", () => {
    const src = 'const road = () => {\n  const r = /[/*]/;\n  clearSession();\n  const t = "*/";\n};\n';
    expect(failed(src)).toEqual(["const road = () => {"]);
    expect(stepSites([["ui/x.ts", 'export function h(): void {\n  const r = /[/*]/;\n  clearSession();\n  const t = "*/";\n}\n']], OUTSIDE_STEP)).toEqual(["ui/x.ts :: h"]);
  });

  it("(p) the record wiped, removed through a key-value store, overwritten, or removed by a key held in a variable counts; another key does not", () => {
    for (const s of ["localStorage.clear()", "storage.remove(KEY)", "localStorage.setItem(KEY, text)", "const k = SESSION_STORAGE_KEY;\n  localStorage.removeItem(k)", 'const k = "andvari.session";\n  storage.remove(k)']) {
      expect(failed(`const road = () => {\n  ${s};\n};\n`), s).toEqual(["const road = () => {"]);
      expect(stepSites([["ui/x.ts", `export function h(): void {\n  ${s};\n}\n`]], OUTSIDE_STEP), s).toEqual(["ui/x.ts :: h"]);
    }
    expect(failed('const ok = () => {\n  storage.remove(THEME_KEY);\n  localStorage.setItem("andvari.theme", text);\n  const k = "andvari.theme";\n  localStorage.removeItem(k);\n};\n')).toEqual([]);
  });
});

/** A refused form (rule ii) that stays, with why no kit capture is left standing by it. */
type Refused = { at: string; why: string };
const REFUSED: Refused[] = [
  {
    at: "ui/session.ts :: dropUnconfirmedRefresh :: value lsRemove",
    why: "rides [lsGet, lsSet, lsRemove] and is called only as remove(UNCONFIRMED_REFRESH_KEY), a record call read with its key: never the session record",
  },
];
/** A listed site whose step is allowed only as this one call: the smallest span the reason covers. */
const NARROWED: { at: string; call: string; why: string }[] = [
  { at: "api/client.ts :: ApiClient.refreshNow", call: "this.setTokens(persisted)", why: "adopts the pair another tab already rotated, under if (persisted && ...): never a null pair" },
];

/** The listed helpers' names followed until nothing new is found, over typed sources. */
function typedAllSites(sources: Map<string, Source>, list: Outside[]): { sites: string[]; names: string[] } {
  let names = [...OUTSIDE_STEP];
  for (;;) {
    const sites = typedStepSites(sources, names);
    const helpers = list.filter((o) => o.kind === "helper" && sites.includes(o.at)).map((o) => o.at.split(" :: ")[1]!.split(".").pop()!);
    const more = [...new Set([...names, ...helpers])];
    if (more.length === names.length) return { sites, names };
    names = more;
  }
}

describe("the typed guard: TypeScript type info over every main source of web/src", () => {
  const APP = join("ui", "App.tsx");
  // One program over the whole tree: 13 to 16 s alone, and 133 s and 340 s in whole web runs on a busy machine. The body
  // never yields, so vitest checks this limit only once it has ended, and only a run that passed but ended late fails
  // on it; the limit is set well above the slowest seen.
  it("every step site is listed, App's roads end the captures first, every refused form is listed, and each narrowed site holds only its one call", () => {
    const sources = typedSources(SRC, [...mainSources(SRC), [APP, appText]]);
    const app = sources.get(APP)!;
    const outside = new Map([...sources].filter(([f]) => f !== APP));
    const { sites, names } = typedAllSites(outside, OUTSIDE);
    const all = [...STEP_NAMES, ...names];
    expect({
      sites,
      app: failedOf(app, EXCEPTIONS, all),
      refused: refusals(sources, all, firstEnderDecls(app, all)),
      narrowed: NARROWED.map((x) => outside.get(x.at.split(" :: ")[0]!)!.stepCallsAt(names, x.at.split(" :: ")[1]!)),
    }).toEqual({ sites: OUTSIDE.map((o) => o.at).sort(), app: [], refused: REFUSED.map((r) => r.at).sort(), narrowed: NARROWED.map((x) => [x.call]) });
  }, 1_200_000);
});

describe("the typed guard's holes closed, each shown with a sample (re-check 11 (a)-(f))", () => {
  const typed = (files: [string, string][]) => typedSources("/sample", files);
  const failed = (src: string) => failedOf(typed([["sample.tsx", src]]).get("sample.tsx")!, []);
  const road = (s: string) => `const road = () => {\n  ${s};\n};\n`;
  const STEPS = [...STEP_NAMES, ...OUTSIDE_STEP];

  it("(a) a step re-exported or given to a variable in another file, and called there under its new name, counts", () => {
    const files: [string, string][] = [
      ["ui/a.ts", "export function clearSession(): void {}\n"],
      ["ui/b.ts", 'export { clearSession as forget } from "./a";\nimport { clearSession } from "./a";\nexport const drop = clearSession;\n'],
      ["ui/c.ts", 'import { forget, drop } from "./b";\nexport function road(): void {\n  forget();\n}\nexport function road2(): void {\n  drop();\n}\n'],
    ];
    expect(typedStepSites(typed(files), OUTSIDE_STEP)).toEqual(["ui/c.ts :: road", "ui/c.ts :: road2"]);
  }, 30_000);

  it("(b) a step passed as a value (to then, setTimeout, a prop) is refused", () => {
    const src = 'declare function clearSession(): void;\ndeclare function clearTabTokens(): void;\ndeclare function dropHeldPair(): void;\ndeclare const p: Promise<void>;\ndeclare function X(props: { onX: () => void }): null;\nexport function h(): void {\n  void p.then(clearTabTokens);\n  setTimeout(clearSession);\n}\nexport const v = <X onX={dropHeldPair} />;\n';
    expect(refusals(typed([["ui/x.tsx", src]]), STEPS)).toEqual(["ui/x.tsx :: h :: value clearSession", "ui/x.tsx :: h :: value clearTabTokens", "ui/x.tsx :: v :: value dropHeldPair"]);
  }, 30_000);

  it("(c) a computed name on the client or a storage object is refused; a quoted name is read as before", () => {
    const src = 'declare const client: { setTokens(t: string | null): void };\ndeclare const k: "setTokens";\nexport function h(): void {\n  client[k](null);\n  client["set" + "Tokens"](null);\n  localStorage[k];\n}\n';
    expect(refusals(typed([["ui/x.ts", src]]), STEPS)).toEqual(['ui/x.ts :: h :: computed client["set" + "Tokens"]', "ui/x.ts :: h :: computed client[k]", "ui/x.ts :: h :: computed localStorage[k]"]);
  }, 30_000);

  it("(d) a pair whose type admits null or undefined counts: a parameter, a property, a call's result, a cast to never; a pair that cannot be null does not", () => {
    const decl = "type Tokens = { a: string };\ndeclare const client: { setTokens(t: Tokens | null): void };\n";
    expect(failed(`${decl}function road(t: Tokens | null) {\n  client.setTokens(t);\n}\n`)).toEqual(["function road"]);
    for (const s of ["client.setTokens(holder.pair)", "client.setTokens(get())", "client.setTokens(undefined as never)"]) {
      expect(failed(`${decl}declare const holder: { pair?: Tokens };\ndeclare function get(): Tokens | undefined;\n${road(s)}`), s).toEqual(["const road = () => {"]);
    }
    expect(failed(`${decl}declare const pair: Tokens;\nconst ok = () => {\n  client.setTokens(pair);\n};\n`)).toEqual([]);
  }, 30_000);

  it("(e) the record key imported under another name or built by a concatenation, and a storage held in a variable cleared, count", () => {
    const files: [string, string][] = [
      ["ui/session.ts", 'export const SESSION_STORAGE_KEY = "andvari.session";\n'],
      ["ui/x.ts", 'import { SESSION_STORAGE_KEY as K } from "./session";\nexport function a(): void {\n  localStorage.removeItem(K);\n}\nexport function b(): void {\n  localStorage.removeItem("andvari." + "session");\n}\nexport function c(): void {\n  const s = localStorage;\n  s.clear();\n}\nexport function ok(): void {\n  localStorage.removeItem("andvari.theme");\n}\n'],
    ];
    expect(typedStepSites(typed(files), OUTSIDE_STEP)).toEqual(["ui/x.ts :: a", "ui/x.ts :: b", "ui/x.ts :: c"]);
  }, 30_000);

  it("(f) code after a switch is a unit of its own, a case ends at its own break, and a step in a parameter default counts", () => {
    const after = 'declare function endKitCaptures(k: string): void;\ndeclare function clearSession(): void;\nconst road = (x: string) => {\n  switch (x) {\n    case "a":\n      endKitCaptures("lock");\n      break;\n  }\n  clearSession();\n};\n';
    expect(failed(after)).toEqual(["const road = (x: string) => { / after switch"]);
    const before = after.replace("const road = (x: string) => {\n", 'const road = (x: string) => {\n  endKitCaptures("lock");\n');
    expect(failed(before)).toEqual([]);
    const fallsIn = 'declare function endKitCaptures(k: string): void;\ndeclare function clearSession(): void;\nconst road = (x: string) => {\n  switch (x) {\n    case "a":\n      endKitCaptures("lock");\n    case "b":\n      clearSession();\n      break;\n  }\n};\n';
    expect(failed(fallsIn)).toEqual(['const road = (x: string) => { / case "b":']);
    expect(failed('declare function endKitCaptures(k: string): void;\ndeclare function clearSession(): void;\nconst road = (a = clearSession()) => {\n  endKitCaptures("lock");\n};\n')).toEqual(["const road = (a = clearSession()) => {"]);
  }, 30_000);

  it("(g) a built key is read by its known start, a prefix constant and a key function's condition included: another key does not count, one that may be the record does", () => {
    const src = [
      'const P = "andvari.wipeOwed.";',
      'const Q = "andvari.";',
      'const R = "andvari.session";',
      'const BY = "andvari.selfIdentityByEmail.";',
      "const keyOf = (id: string): string => P + id;",
      "const wide = (id: string): string => Q + id;",
      'function bindingKey(s: string): string | null {\n  return s === "" ? null : BY + s;\n}',
      'function wideBinding(s: string): string | null {\n  return s === "" ? null : Q + s;\n}',
      "export function a(id: string): void {\n  localStorage.removeItem(P + id);\n}",
      'export function b(id: string): void {\n  localStorage.setItem(`${P}${id}`, "1");\n}',
      "export function c(id: string): void {\n  localStorage.removeItem(keyOf(id));\n}",
      "export function d(s: string): void {\n  const k = bindingKey(s);\n  if (k !== null) localStorage.removeItem(k);\n}",
      "export function e1(id: string): void {\n  localStorage.removeItem(Q + id);\n}",
      'export function e2(id: string): void {\n  localStorage.setItem(`${Q}${id}`, "1");\n}',
      "export function e3(id: string): void {\n  localStorage.removeItem(wide(id));\n}",
      "export function e4(s: string): void {\n  const k = wideBinding(s);\n  if (k !== null) localStorage.removeItem(k);\n}",
      "export function e5(): void {\n  localStorage.removeItem(`${R}`);\n}",
    ].join("\n");
    expect(typedStepSites(typed([["ui/x.ts", `${src}\n`]]), OUTSIDE_STEP)).toEqual(["ui/x.ts :: e1", "ui/x.ts :: e2", "ui/x.ts :: e3", "ui/x.ts :: e4", "ui/x.ts :: e5"]);
  }, 30_000);

  it("(h) a name is read by the variable it stands for: a parameter is not taken for a same-named variable elsewhere in the file, which still counts", () => {
    const src = [
      "type Tokens = { a: string };",
      "declare const client: { setTokens(t: Tokens | null): void };",
      "declare const KEYS: string[];",
      "export function put(k: string, v: string): void {\n  localStorage.setItem(k, v);\n}",
      "export function adopt(tokens: Tokens): void {\n  client.setTokens(tokens);\n}",
      'export function road(): void {\n  const k = KEYS[0] + "x";\n  localStorage.removeItem(k);\n}',
      "export function road2(): void {\n  const tokens = null as unknown as Tokens;\n  client.setTokens(tokens);\n}",
    ].join("\n");
    expect(typedStepSites(typed([["ui/x.ts", `${src}\n`]]), OUTSIDE_STEP)).toEqual(["ui/x.ts :: road", "ui/x.ts :: road2"]);
  }, 30_000);

  it("(i) a road passed as a value is not refused where every unit of it ends the captures first; one that does not, or ends them after a step, still is", () => {
    const src = [
      "declare function endKitCaptures(k: string): void;",
      "declare function useCallback<T>(f: T, d: unknown[]): T;",
      "declare function stepDeletion(x: unknown): void;",
      "declare function V(props: { a: (k: string) => void; b: (k: string) => void; c: () => void }): null;",
      "export function App() {",
      '  const onRevoked = useCallback((k: string) => {\n    endKitCaptures("sign_out");\n    stepDeletion(k);\n  }, []);',
      "  const endSession = useCallback((k: string) => {\n    stepDeletion(k);\n  }, []);",
      '  const signOut = () => {\n    stepDeletion(1);\n    endKitCaptures("sign_out");\n  };',
      "  return <V a={onRevoked} b={endSession} c={signOut} />;",
      "}",
    ].join("\n");
    const sources = typed([["ui/App.tsx", `${src}\n`]]);
    const late = ["ui/App.tsx :: App :: value endSession", "ui/App.tsx :: App :: value signOut"];
    expect(refusals(sources, STEPS, firstEnderDecls(sources.get("ui/App.tsx")!, STEPS))).toEqual(late);
    expect(refusals(sources, STEPS)).toEqual([...late, "ui/App.tsx :: App :: value onRevoked"].sort());
  }, 30_000);
});
