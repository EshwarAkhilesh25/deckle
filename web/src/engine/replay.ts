import { SharedText, type Insert, type Op, type State } from "./text";

export type PastChange = { seq: number; site: number; createdAt: string; ops: Op[] };
type Step = { change: PastChange; ops: Op[] };

const LETTERS = 2;
const MOST_PIECES = 150;
/** Steps between saved copies, so that going back doesn't replay everything. */
const COPY_EVERY = 250;

/** A pasted text is one change. To show it growing, it is inserted piece by piece. */
function pieces(op: Insert): Insert[] {
  const size = Math.max(LETTERS, Math.ceil(op.t.length / MOST_PIECES));
  const [counter, site] = op.i;
  const parts: Insert[] = [];
  for (let from = 0; from < op.t.length; from += size)
    parts.push({ ...op, i: [counter + from, site], a: from ? [counter + from - 1, site] : op.a, t: op.t.slice(from, from + size) });
  return parts;
}

/** Rebuilds any moment of the past from the same changes that built the document. */
export class Past {
  private steps: Step[] = [];
  private copies: State[] = [new SharedText().state()];
  private text = new SharedText();
  private at = 0;

  constructor(changes: PastChange[]) {
    for (const change of changes) {
      for (const op of change.ops) {
        if ("t" in op) for (const part of pieces(op)) this.steps.push({ change, ops: [part] });
        else this.steps.push({ change, ops: [op] });
      }
    }
  }

  get length() {
    return this.steps.length;
  }

  /** The change that a step belongs to. */
  changeAt(step: number): PastChange | undefined {
    return this.steps[Math.max(0, step - 1)]?.change;
  }

  /** The step after which a change is complete. */
  endOf(seq: number) {
    return this.steps.findLastIndex((step) => step.change.seq <= seq) + 1;
  }

  goTo(step: number) {
    const copy = Math.min(this.copies.length - 1, Math.floor(step / COPY_EVERY));
    if (step < this.at || copy * COPY_EVERY > this.at) {
      this.text = new SharedText(this.copies[copy]);
      this.at = copy * COPY_EVERY;
    }
    while (this.at < step) {
      this.steps[this.at++].ops.forEach((op) => this.text.apply(op));
      if (this.at === this.copies.length * COPY_EVERY) this.copies.push(this.text.state());
    }
    return this.text;
  }
}
