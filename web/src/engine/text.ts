/**
 * A text that many people can change at once without a referee.
 *
 * The same algorithm as SharedText.java on the server, where it is explained. The browser needs its
 * own copy so that typing never has to wait for the network. text.test.ts compares the two.
 */

/** [counter, site] names one character forever. */
export type Id = [number, number];
/** [counter, site, length]: characters one tab typed in a row. */
export type Span = [number, number, number];
export type Value = string | number | boolean | null;
export type Marks = Record<string, Value>;

export type Insert = { i: Id; a?: Id | null; t: string; m?: Marks };
export type Delete = { d: Span[] };
export type Format = { i: Id; f: Span[]; m: Marks };
export type Op = Insert | Delete | Format;

/** A mark and the id of the operation that set it. */
type SetMarks = Record<string, [Value, number, number]>;
export type State = ([number, number, string | number] | [number, number, string | number, SetMarks])[];

/** What an operation did to the visible text, in positions. */
export type Edit =
  | { at: number; insert: string; marks: Marks }
  | { at: number; delete: number }
  | { at: number; length: number; marks: Marks };

type Run = { counter: number; site: number; length: number; text: string | null; marks: SetMarks; next: Run | null };

const LONGEST_RUN = 4000;

const compare = (a: Id, b: Id) => a[0] - b[0] || a[1] - b[1];
const isEnd = (run: Run) => run.counter === 1 && run.site === 0;

function sameMarks(a: SetMarks, b: SetMarks) {
  if (a === b) return true;
  const names = Object.keys(a);
  return (
    names.length === Object.keys(b).length &&
    names.every((name) => b[name] !== undefined && a[name].every((part, i) => part === b[name][i]))
  );
}

function values(marks: SetMarks): Marks {
  const plain: Marks = {};
  for (const name in marks) if (marks[name][0] !== null) plain[name] = marks[name][0];
  return plain;
}

export class SharedText {
  private head: Run = { counter: 0, site: 0, length: 0, text: null, marks: {}, next: null };
  private bySite = new Map<number, Run[]>();
  /** The largest counter in use. New operations start one above it. */
  clock = 0;

  constructor(state: State = [[1, 0, "\n"]]) {
    let last = this.head;
    for (const [counter, site, content, marks = {}] of state) {
      const text = typeof content === "string" ? content : null;
      const run: Run = { counter, site, length: text?.length ?? (content as number), text, marks, next: null };
      last.next = run;
      last = run;
      this.index(run);
      this.clock = Math.max(this.clock, counter + run.length - 1);
      for (const name in marks) this.clock = Math.max(this.clock, marks[name][1]);
    }
  }

  // ---------- changes ----------

  /** Applies an operation. Applying it a second time changes nothing. */
  apply(op: Op): Edit[] {
    if ("d" in op) {
      return op.d.flatMap((span) =>
        this.eachRun(span, (run) => {
          if (run.text === null || isEnd(run)) return [];
          const at = this.position(run);
          run.text = null;
          run.marks = {};
          return [{ at, delete: run.length }];
        }),
      );
    }
    this.clock = Math.max(this.clock, op.i[0]);
    if ("f" in op) {
      return op.f.flatMap((span) =>
        this.eachRun(span, (run) => {
          if (run.text === null) return [];
          const marks = { ...run.marks };
          const changed: Marks = {};
          for (const name in op.m) {
            const current = marks[name];
            if (!current || compare([current[1], current[2]], op.i) < 0) {
              marks[name] = [op.m[name], ...op.i];
              changed[name] = op.m[name];
            }
          }
          run.marks = marks;
          return Object.keys(changed).length ? [{ at: this.position(run), length: run.length, marks: changed }] : [];
        }),
      );
    }
    return this.insert(op);
  }

  private insert(op: Insert): Edit[] {
    const [counter, site] = op.i;
    if (this.find(op.i)) return [];
    let left = op.a ? this.endingWith(op.a) : this.head;
    let continues = left.site === site && left.counter + left.length === counter;
    // Whatever follows with a larger id was typed at the same place by someone else, or belongs to
    // such text. Everyone skips it the same way, so everyone ends up with the same order.
    while (left.next && compare([left.next.counter, left.next.site], op.i) > 0) {
      left = left.next;
      continues = false;
    }
    // Set by nobody in particular, so every later formatting wins over it.
    const marks: SetMarks = {};
    for (const name in op.m) marks[name] = [op.m[name], 0, 0];
    const length = op.t.length;
    let at = this.position(left) + (left.text?.length ?? 0);
    if (continues && left.text !== null && left.length + length <= LONGEST_RUN && sameMarks(left.marks, marks)) {
      left.text += op.t;
      left.length += length;
    } else {
      const run: Run = { counter, site, length, text: op.t, marks, next: left.next };
      left.next = run;
      this.index(run);
    }
    this.clock = Math.max(this.clock, counter + length - 1);
    return [{ at, insert: op.t, marks: values(marks) }];
  }

  // ---------- finding things ----------

  private index(run: Run) {
    let runs = this.bySite.get(run.site);
    if (!runs) this.bySite.set(run.site, (runs = []));
    if (!runs.length || runs[runs.length - 1].counter < run.counter) runs.push(run);
    else runs.splice(this.lastUpTo(runs, run.counter) + 1, 0, run);
  }

  /** Where in the list the last run starting at or before a counter is, or -1. */
  private lastUpTo(runs: Run[], counter: number) {
    let low = -1;
    let high = runs.length - 1;
    while (low < high) {
      const middle = (low + high + 1) >> 1;
      if (runs[middle].counter <= counter) low = middle;
      else high = middle - 1;
    }
    return low;
  }

  private find([counter, site]: Id): Run | undefined {
    const runs = this.bySite.get(site);
    const run = runs?.[this.lastUpTo(runs, counter)];
    return run && counter < run.counter + run.length ? run : undefined;
  }

  private known(id: Id): Run {
    const run = this.find(id);
    if (!run) throw new Error(`Unknown character ${id}`);
    return run;
  }

  private endingWith(id: Id): Run {
    const run = this.known(id);
    this.cut(run, id[0] + 1);
    return run;
  }

  /** Shortens the run so that it ends before `counter`; the rest becomes a new run. */
  private cut(run: Run, counter: number) {
    const keep = counter - run.counter;
    if (keep >= run.length) return;
    const rest: Run = {
      counter,
      site: run.site,
      length: run.length - keep,
      text: run.text?.slice(keep) ?? null,
      marks: run.marks,
      next: run.next,
    };
    run.next = rest;
    run.length = keep;
    run.text = run.text?.slice(0, keep) ?? null;
    this.index(rest);
  }

  private eachRun([counter, site, length]: Span, action: (run: Run) => Edit[]): Edit[] {
    const edits: Edit[] = [];
    const end = counter + length;
    for (let at = counter; at < end; ) {
      let run = this.known([at, site]);
      if (run.counter < at) {
        this.cut(run, at);
        run = run.next!;
      }
      this.cut(run, end);
      edits.push(...action(run));
      at = run.counter + run.length;
    }
    return edits;
  }

  /** How many visible characters come before a run. */
  private position(target: Run) {
    let position = 0;
    for (let run: Run | null = this.head; run && run !== target; run = run.next) position += run.text?.length ?? 0;
    return position;
  }

  // ---------- positions and ids ----------

  /** The visible characters from one position to another, by id. */
  spans(from: number, length: number): Span[] {
    const spans: Span[] = [];
    let start = 0;
    for (let run = this.head.next; run && start < from + length; run = run.next) {
      if (run.text === null) continue;
      const first = Math.max(from, start);
      const last = Math.min(from + length, start + run.length);
      if (first < last) {
        const previous = spans[spans.length - 1];
        const counter = run.counter + first - start;
        if (previous && previous[1] === run.site && previous[0] + previous[2] === counter) previous[2] += last - first;
        else spans.push([counter, run.site, last - first]);
      }
      start += run.length;
    }
    return spans;
  }

  idAt(position: number): Id | null {
    const span = this.spans(position, 1)[0];
    return span ? [span[0], span[1]] : null;
  }

  /** Where a character is, or where it was if it has been deleted. */
  positionOf(id: Id): { at: number; visible: boolean } | null {
    const run = this.find(id);
    if (!run) return null;
    const visible = run.text !== null;
    return { at: this.position(run) + (visible ? id[0] - run.counter : 0), visible };
  }

  // ---------- reading ----------

  /** Neighbouring runs that differ only in how they were cut are joined, as on the server. */
  private *joined(): Generator<Run> {
    let open: Run | null = null;
    for (let run = this.head.next; run; run = run.next) {
      if (
        open &&
        open.site === run.site &&
        open.counter + open.length === run.counter &&
        (open.text === null) === (run.text === null) &&
        sameMarks(open.marks, run.marks)
      ) {
        open.length += run.length;
        if (run.text !== null) open.text += run.text;
      } else {
        if (open) yield open;
        open = { ...run };
      }
    }
    if (open) yield open;
  }

  /** Visible pieces with their formatting and the tab that wrote them. */
  *pieces(): Generator<{ text: string; marks: Marks; site: number }> {
    for (const run of this.joined()) {
      if (run.text !== null) yield { text: run.text, marks: values(run.marks), site: run.site };
    }
  }

  toString() {
    return [...this.pieces()].map((piece) => piece.text).join("");
  }

  state(): State {
    return [...this.joined()].map(({ counter, site, length, text, marks }) => {
      const names = Object.keys(marks).sort();
      return names.length
        ? [counter, site, text ?? length, Object.fromEntries(names.map((name) => [name, marks[name]]))]
        : [counter, site, text ?? length];
    });
  }

  /** A short checksum of everything, equal in Java and in the browser for equal documents. */
  fingerprint() {
    let hash = 0x811c9dc5;
    const mix = (text: string) => {
      for (let i = 0; i < text.length; i++) hash = Math.imul(hash ^ text.charCodeAt(i), 0x01000193);
    };
    for (const { counter, site, length, text, marks } of this.joined()) {
      mix(`${counter}:${site}:`);
      mix(text ?? `-${length}`);
      for (const name of Object.keys(marks).sort()) mix(`|${name}=${marks[name][0]}@${marks[name][1]}.${marks[name][2]}`);
      mix("\n");
    }
    return (hash >>> 0).toString(16).padStart(8, "0");
  }
}
