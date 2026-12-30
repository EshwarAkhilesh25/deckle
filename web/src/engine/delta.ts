import type { Edit, Id, Insert, Marks, Op, SharedText, Value } from "./text";

/** The part of Quill's change format that we use: https://quilljs.com/docs/delta */
export type DeltaOp = {
  insert?: string | Record<string, unknown>;
  delete?: number;
  retain?: number | Record<string, unknown>;
  attributes?: Record<string, unknown>;
};

const LINK = /^(https?:\/\/|mailto:)\S{1,2000}$/i;
const ALLOWED: Record<string, (value: unknown) => boolean> = {
  bold: (value) => value === true,
  italic: (value) => value === true,
  underline: (value) => value === true,
  strike: (value) => value === true,
  code: (value) => value === true,
  blockquote: (value) => value === true,
  "code-block": (value) => value === true || value === "plain",
  header: (value) => value === 1 || value === 2 || value === 3,
  indent: (value) => Number.isInteger(value) && (value as number) >= 1 && (value as number) <= 8,
  list: (value) => ["ordered", "bullet", "checked", "unchecked"].includes(value as string),
  link: (value) => typeof value === "string" && LINK.test(value),
};

/** Keeps the formats that documents can have. The server refuses all others. */
function clean(attributes: Record<string, unknown> | undefined, removals: boolean) {
  const marks: Marks = {};
  let dropped = false;
  for (const [name, value] of Object.entries(attributes ?? {})) {
    if (value === null ? removals && name in ALLOWED : ALLOWED[name]?.(value)) marks[name] = value as Value;
    else dropped = true;
  }
  return { marks, dropped };
}

/**
 * Turns something the person did in the editor into operations and applies them to the text.
 * `dropped` says that part of it wasn't allowed, so the editor has to be corrected.
 */
export function changeText(text: SharedText, site: number, delta: DeltaOp[]): { ops: Op[]; dropped: boolean } {
  const ops: Op[] = [];
  let dropped = false;
  let position = 0;
  const run = (op: Op) => {
    text.apply(op);
    ops.push(op);
  };
  const next = (): Id => [text.clock + 1, site];
  for (const step of delta) {
    if (typeof step.insert === "string") {
      const { marks, dropped: some } = clean(step.attributes, false);
      dropped ||= some;
      const op: Insert = { i: next(), a: position ? text.idAt(position - 1) : null, t: step.insert };
      if (Object.keys(marks).length) op.m = marks;
      run(op);
      position += step.insert.length;
    } else if (step.delete) {
      run({ d: text.spans(position, step.delete) });
    } else if (typeof step.retain === "number") {
      if (step.attributes) {
        const { marks, dropped: some } = clean(step.attributes, true);
        dropped ||= some;
        if (Object.keys(marks).length) run({ i: next(), f: text.spans(position, step.retain), m: marks });
      }
      position += step.retain;
    } else {
      dropped = true;
    }
  }
  return { ops, dropped };
}

/** One edit, as a change for the editor. */
export function editDelta(edit: Edit): DeltaOp[] {
  const before: DeltaOp[] = edit.at > 0 ? [{ retain: edit.at }] : [];
  if ("insert" in edit) return [...before, withMarks({ insert: edit.insert }, edit.marks)];
  if ("delete" in edit) return [...before, { delete: edit.delete }];
  return [...before, { retain: edit.length, attributes: edit.marks }];
}

/** The whole text, as content for the editor. */
export function textDelta(text: SharedText, extra?: (site: number) => Marks): DeltaOp[] {
  return [...text.pieces()].map((piece) =>
    withMarks({ insert: piece.text }, extra ? { ...piece.marks, ...extra(piece.site) } : piece.marks),
  );
}

const withMarks = (op: DeltaOp, marks: Marks): DeltaOp =>
  Object.keys(marks).length ? { ...op, attributes: marks } : op;
