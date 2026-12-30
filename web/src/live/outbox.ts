import type { Id, Op, Span } from "../engine/text";

export type Change = { n: number; ops: Op[] };

const MOST_TEXT = 8000;
const MOST_SPANS = 500;

/** Typing arrives letter by letter. Letters that belong together become one insertion again. */
export function join(ops: Op[]): Op[] {
  const joined: Op[] = [];
  for (const op of ops) {
    const last = joined[joined.length - 1];
    if (
      last && "t" in last && "t" in op && op.a &&
      op.i[1] === last.i[1] &&
      op.i[0] === last.i[0] + last.t.length &&
      op.a[1] === op.i[1] && op.a[0] === op.i[0] - 1 &&
      JSON.stringify(op.m) === JSON.stringify(last.m)
    ) {
      joined[joined.length - 1] = { ...last, t: last.t + op.t };
    } else {
      joined.push(op);
    }
  }
  return joined;
}

/** Cuts a large paste into messages the server accepts. */
export function pack(ops: Op[]): Op[][] {
  const messages: Op[][] = [[]];
  let weight = 0;
  for (const op of ops.flatMap(cut)) {
    const size = "t" in op ? op.t.length + 40 : 20 * ("d" in op ? op.d : op.f).length + 40;
    if (weight + size > MOST_TEXT + 2100 && messages[messages.length - 1].length) {
      messages.push([]);
      weight = 0;
    }
    messages[messages.length - 1].push(op);
    weight += size;
  }
  return messages.filter((message) => message.length);
}

function cut(op: Op): Op[] {
  if ("t" in op) {
    const parts: Op[] = [];
    for (let from = 0; from < op.t.length; from += MOST_TEXT) {
      const [counter, site] = op.i;
      const after: Id | null | undefined = from ? [counter + from - 1, site] : op.a;
      parts.push({ ...op, i: [counter + from, site], a: after, t: op.t.slice(from, from + MOST_TEXT) });
    }
    return parts;
  }
  const spans = "d" in op ? op.d : op.f;
  const parts: Span[][] = [];
  for (let from = 0; from < spans.length; from += MOST_SPANS) parts.push(spans.slice(from, from + MOST_SPANS));
  return parts.map((part) => ("d" in op ? { d: part } : { ...op, f: part }));
}
