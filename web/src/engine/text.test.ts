import Delta from "quill-delta";
import { describe, expect, test } from "vitest";
import { join, pack } from "../live/outbox";
import cases from "./cases.json";
import { changeText, editDelta, textDelta, type DeltaOp } from "./delta";
import { Past } from "./replay";
import { SharedText, type Op, type State } from "./text";

/** A small random generator that gives the same numbers on every run. */
function random(seed: number) {
  return (below: number) => {
    seed = (seed * 48271) % 2147483647;
    return seed % below;
  };
}

function randomDelta(length: number, pick: (below: number) => number): DeltaOp[] {
  const at = pick(length);
  const start: DeltaOp[] = at ? [{ retain: at }] : [];
  const kind = pick(5);
  if (kind < 3 || length - at < 2) {
    const insert = ["word ", "x", "\n", "\u{1f4dc}", "नमस्ते"][pick(5)];
    return [...start, pick(3) ? { insert } : { insert, attributes: { bold: true } }];
  }
  const span = 1 + pick(Math.min(6, length - at - 1));
  if (kind === 3) return [...start, { delete: span }];
  return [...start, { retain: span, attributes: [{ italic: true }, { bold: null }, { header: 1 + pick(3) }][pick(3)] }];
}

describe("the engine", () => {
  test("agrees with the server on the recorded cases", () => {
    expect(cases).toHaveLength(40);
    for (const { ops, state, fingerprint } of cases as unknown as { ops: Op[]; state: State; fingerprint: string }[]) {
      const text = new SharedText();
      ops.forEach((op) => text.apply(op));
      expect(text.state()).toEqual(state);
      expect(text.fingerprint()).toBe(fingerprint);
      expect(new SharedText(state).fingerprint()).toBe(fingerprint);
    }
  });

  test("describes every change so that an editor stays equal to the text", () => {
    for (const { ops } of cases as unknown as { ops: Op[] }[]) {
      const text = new SharedText();
      let shown = new Delta(textDelta(text) as never);
      for (const op of ops) for (const edit of text.apply(op)) shown = shown.compose(new Delta(editDelta(edit) as never));
      expect(shown.ops).toEqual(new Delta(textDelta(text) as never).ops.reduce((d, op) => d.push(op), new Delta()).ops);
    }
  });

  test("keeps editors equal while two people type at once", () => {
    for (let seed = 1; seed <= 150; seed++) {
      const pick = random(seed * 7919);
      const people = [1, 2].map((site) => ({ site, text: new SharedText(), shown: new Delta().insert("\n"), sent: [] as Op[] }));
      for (let round = 0; round < 12; round++) {
        for (const person of people) {
          for (let i = pick(4); i > 0; i--) {
            const delta = randomDelta(person.shown.length(), pick);
            person.shown = person.shown.compose(new Delta(delta as never));
            person.sent.push(...changeText(person.text, person.site, delta).ops);
          }
        }
        // Exchange what was typed meanwhile, in the form in which it is really sent.
        const messages = people.map((person) => pack(join(person.sent.splice(0))).flat());
        people.forEach((person, i) => {
          for (const op of messages[1 - i])
            for (const edit of person.text.apply(op)) person.shown = person.shown.compose(new Delta(editDelta(edit) as never));
        });
      }
      const [a, b] = people;
      expect(a.text.fingerprint(), `seed ${seed}`).toBe(b.text.fingerprint());
      expect(a.shown.ops, `seed ${seed}`).toEqual(b.shown.ops);
      expect(a.shown.ops.map((op) => op.insert).join("")).toBe(a.text.toString());
    }
  });

  test("finds characters again after they moved or disappeared", () => {
    const text = new SharedText();
    changeText(text, 1, [{ insert: "hello world" }]);
    const w = text.idAt(6)!;
    changeText(text, 1, [{ insert: "Oh, " }]);
    expect(text.positionOf(w)).toEqual({ at: 10, visible: true });
    changeText(text, 1, [{ retain: 9 }, { delete: 6 }]);
    expect(text.positionOf(w)).toEqual({ at: 9, visible: false });
  });

  test("drops formats that documents can't have", () => {
    const text = new SharedText();
    const { ops, dropped } = changeText(text, 1, [
      { insert: "click", attributes: { link: "javascript:alert(1)", color: "red", bold: true } },
      { insert: { image: "x" } },
    ]);
    expect(dropped).toBe(true);
    expect(ops).toEqual([{ i: [2, 1], a: null, t: "click", m: { bold: true } }]);
  });
});

describe("the replay", () => {
  test("shows a pasted text growing and ends with the real document", () => {
    const text = new SharedText();
    const change = (seq: number, delta: DeltaOp[]) => ({ seq, site: 1, createdAt: "", ops: changeText(text, 1, delta).ops });
    const past = new Past([
      change(1, [{ insert: "A page that was pasted in one go." }, { insert: "\n", attributes: { header: 1 } }]),
      change(2, [{ retain: 2 }, { delete: 5 }]),
      change(3, [{ retain: 2, attributes: { bold: true } }]),
    ]);
    expect(past.length).toBeGreaterThan(15);
    const lengths = Array.from({ length: past.endOf(1) }, (_, step) => past.goTo(step + 1).toString().length);
    expect(lengths).toEqual([...lengths].sort((a, b) => a - b));
    expect(lengths[0]).toBeLessThan(5);
    expect(past.goTo(past.endOf(1)).toString()).toBe("A page that was pasted in one go.\n\n");
    expect(past.goTo(past.length).fingerprint()).toBe(text.fingerprint());
    expect(past.goTo(1).toString()).toBe("A \n");
  });

  test("ends like the server on the recorded cases", () => {
    for (const { ops, fingerprint } of cases as unknown as { ops: Op[]; fingerprint: string }[]) {
      const past = new Past(ops.map((op, i) => ({ seq: i + 1, site: 1, createdAt: "", ops: [op] })));
      past.goTo(past.length);
      past.goTo(Math.floor(past.length / 3));
      expect(past.goTo(past.length).fingerprint()).toBe(fingerprint);
    }
  });
});

describe("the outbox", () => {
  test("joins letters into words and cuts large pastes", () => {
    const text = new SharedText();
    const letters = [..."deckle"].flatMap((letter, i) => changeText(text, 1, [...(i ? [{ retain: i }] : []), { insert: letter }]).ops);
    expect(join(letters)).toEqual([{ i: [2, 1], a: null, t: "deckle" }]);
    const paste = changeText(text, 1, [{ insert: "x".repeat(50_000) }]).ops;
    const messages = pack(paste);
    expect(messages.length).toBeGreaterThan(4);
    const copy = new SharedText();
    [...letters, ...messages.flat()].forEach((op) => copy.apply(op));
    expect(copy.fingerprint()).toBe(text.fingerprint());
  });
});
