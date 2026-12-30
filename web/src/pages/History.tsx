import Quill from "quill";
import Delta from "quill-delta";
import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { call, type Writer, type WritingSession } from "../api";
import { textDelta, type DeltaOp } from "../engine/delta";
import { SharedText, type Marks, type Op, type State } from "../engine/text";
import { Button, clock, colorOf, COLORS } from "../ui/kit";
import { FORMATS } from "../ui/Paper";

type PastChange = { seq: number; site: number; createdAt: string; ops: Op[] };

const Parchment = Quill.import("parchment") as typeof import("parchment");
Quill.register(new Parchment.ClassAttributor("author", "author", { scope: Parchment.Scope.INLINE }), true);

/** Steps between saved copies, so that going back doesn't replay everything. */
const STEP = 250;

/** Rebuilds any moment of the past from the same changes that built the document. */
class Past {
  private copies: State[] = [new SharedText().state()];
  private text = new SharedText();
  private at = 0;
  constructor(readonly changes: PastChange[]) {}

  goTo(count: number) {
    const copy = Math.min(this.copies.length - 1, Math.floor(count / STEP));
    if (count < this.at || copy * STEP > this.at) {
      this.text = new SharedText(this.copies[copy]);
      this.at = copy * STEP;
    }
    while (this.at < count) {
      this.changes[this.at++].ops.forEach((op) => this.text.apply(op));
      if (this.at === this.copies.length * STEP) this.copies.push(this.text.state());
    }
    return this.text;
  }
}

/** Shows how a document came to be, letter by letter, with a colour for each writer. */
export function History({ id, canRestore, onClose, onRestore }: { id: string; canRestore: boolean; onClose: () => void; onRestore: (content: DeltaOp[]) => void }) {
  const holder = useRef<HTMLDivElement>(null);
  const quill = useRef<Quill | null>(null);
  const leave = useRef(onClose);
  leave.current = onClose;
  const [past, setPast] = useState<Past | null>(null);
  const [writers, setWriters] = useState<Writer[]>([]);
  const [sessions, setSessions] = useState<WritingSession[]>([]);
  const [position, setPosition] = useState(0);
  const [playing, setPlaying] = useState(false);
  const [problem, setProblem] = useState("");
  const total = past?.changes.length ?? 0;

  useEffect(() => {
    let current = true;
    const load = async () => {
      const changes: PastChange[] = [];
      for (;;) {
        const page = await call<PastChange[]>("GET", `/documents/${id}/changes?after=${changes.at(-1)?.seq ?? 0}`);
        changes.push(...page);
        if (page.length < 2000) break;
      }
      const [who, when] = await Promise.all([call<Writer[]>("GET", `/documents/${id}/writers`), call<WritingSession[]>("GET", `/documents/${id}/sessions`)]);
      if (!current) return;
      setWriters(who);
      setSessions(when);
      setPast(new Past(changes));
      setPosition(changes.length);
    };
    load().catch((error: Error) => current && setProblem(error.message));
    return () => { current = false; };
  }, [id]);

  useEffect(() => {
    const element = document.createElement("div");
    holder.current!.append(element);
    quill.current = new Quill(element, { readOnly: true, formats: [...FORMATS, "author"] });
    const escape = (event: KeyboardEvent) => event.key === "Escape" && leave.current();
    addEventListener("keydown", escape);
    return () => {
      removeEventListener("keydown", escape);
      element.remove();
    };
  }, []);

  const colors = useMemo(() => new Map(writers.map((writer) => [writer.site, writer.color % COLORS.length])), [writers]);
  useEffect(() => {
    if (!past) return;
    const content = textDelta(past.goTo(position), (site): Marks => (colors.has(site) ? { author: String(colors.get(site)) } : {}));
    quill.current!.setContents(new Delta(content as never), "api");
  }, [past, position, colors]);

  // However long the document, playing it takes about fifteen seconds at most.
  useEffect(() => {
    if (!playing) return;
    const perSecond = Math.max(12, total / 15);
    const start = performance.now();
    const from = position >= total ? 0 : position;
    let frame = requestAnimationFrame(function step(now) {
      const next = Math.min(total, from + Math.floor(((now - start) / 1000) * perSecond));
      setPosition(next);
      if (next < total) frame = requestAnimationFrame(step);
      else setPlaying(false);
    });
    return () => cancelAnimationFrame(frame);
    // Position is only the place to start from.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [playing, total]);

  const restore = useCallback(() => onRestore(textDelta(past!.goTo(position))), [past, position, onRestore]);
  const moment = past?.changes[Math.max(0, position - 1)];
  const names = [...new Map(writers.map((writer) => [writer.name, writer])).values()];

  return (
    <div className="history" role="dialog" aria-modal="true" aria-label="History">
      <header>
        <h2>History</h2>
        <button className="button" autoFocus disabled={!total} onClick={() => setPlaying(!playing)}>{playing ? "Pause" : "Play"}</button>
        <input type="range" min={0} max={total} value={position} aria-label="Moment" aria-valuetext={moment && clock.format(new Date(moment.createdAt))} onChange={(event) => { setPlaying(false); setPosition(Number(event.target.value)); }} />
        <span className="moment">{moment && total ? clock.format(new Date(moment.createdAt)) : ""}</span>
        {canRestore && <Button className="button quiet" disabled={!total || position === total} onPress={restore}>Restore this version</Button>}
        <button className="button quiet" onClick={onClose}>Back to writing</button>
      </header>
      <div className="then">
        <div className="page" ref={holder}>{problem && <p className="wrong">{problem}</p>}</div>
        <aside>
          <h3>Writers</h3>
          <ul className="legend">{names.map((writer) => <li key={writer.site}><i style={{ background: colorOf(writer.color) }} />{writer.name}</li>)}</ul>
          <h3>Sessions</h3>
          <ul className="sessions">
            {sessions.map((session) => (
              <li key={session.firstSeq}><button aria-current={position >= session.firstSeq && position <= session.lastSeq} onClick={() => { setPlaying(false); setPosition(session.lastSeq); }}><b>{clock.format(new Date(session.endedAt))}</b>{session.people.join(", ")}</button></li>
            ))}
          </ul>
          {total === 0 && past && <p className="soft">Nobody has written anything yet.</p>}
        </aside>
      </div>
    </div>
  );
}
