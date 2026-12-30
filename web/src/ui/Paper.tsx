import Quill from "quill";
import Delta from "quill-delta";
import { forwardRef, useEffect, useImperativeHandle, useRef } from "react";
import type { Comment } from "../api";
import { changeText, editDelta, textDelta, type DeltaOp } from "../engine/delta";
import type { Id } from "../engine/text";
import { type Person, Session } from "../live/session";
import { COLORS, colorOf } from "./kit";

export const FORMATS = ["bold", "italic", "underline", "strike", "code", "link", "header", "list", "indent", "blockquote", "code-block"];
(Quill.import("formats/link") as { PROTOCOL_WHITELIST: string[] }).PROTOCOL_WHITELIST = ["http", "https", "mailto"];

export type PaperHandle = {
  selected: () => { from: Id; to: Id; quote: string } | null;
  reveal: (comment: Comment) => void;
  restore: (content: DeltaOp[]) => void;
};

type Props = {
  id: string; account: string; comments: Comment[]; active: string | null;
  onReady: (session: Session, quill: Quill) => void; onOpened: () => void; onComments: () => void; onComment: (id: string) => void;
};

/** A range of the page for a range of the text. */
function pageRange(quill: Quill, from: number, to: number): Range | null {
  const [first, start] = quill.getLeaf(from);
  const [last, end] = quill.getLeaf(to);
  if (!first || !last) return null;
  const range = document.createRange();
  try {
    if (first.domNode instanceof Text) range.setStart(first.domNode, start);
    else range.setStartBefore(first.domNode);
    if (last.domNode instanceof Text) range.setEnd(last.domNode, end);
    else range.setEndBefore(last.domNode);
    return range;
  } catch {
    return null;
  }
}

function placeOf(session: Session, comment: Comment) {
  const from = session.text.positionOf([comment.fromCounter, comment.fromSite]);
  const to = session.text.positionOf([comment.toCounter, comment.toSite]);
  if (!from || !to) return null;
  const end = to.at + (to.visible ? 1 : 0);
  return end > from.at ? { from: from.at, to: end } : null;
}

/** Marks ranges without touching the text, so the editor never notices. */
function highlight(name: string, ranges: (Range | null)[]) {
  const found = ranges.filter((range) => range !== null);
  if (!("highlights" in CSS)) return;
  if (found.length) CSS.highlights.set(name, new Highlight(...found));
  else CSS.highlights.delete(name);
}

/** The sheet people write on: the editor, connected to a session, with everybody's cursors. */
export const Paper = forwardRef<PaperHandle, Props>(function Paper({ id, account, comments, active, onReady, onOpened, onComments, onComment }, handle) {
  const holder = useRef<HTMLDivElement>(null);
  const carets = useRef<HTMLDivElement>(null);
  const parts = useRef<{ quill: Quill; session: Session } | null>(null);
  const shown = useRef({ comments, active });
  const redraw = useRef(() => {});
  const calls = useRef({ onOpened, onComments, onComment });
  calls.current = { onOpened, onComments, onComment };

  useEffect(() => {
    shown.current = { comments, active };
    redraw.current();
  }, [comments, active]);

  useEffect(() => {
    const element = document.createElement("div");
    holder.current!.append(element);
    const quill = new Quill(element, {
      formats: FORMATS,
      placeholder: "Start writing",
      modules: { history: { userOnly: true, delay: 700 } },
      readOnly: true,
    });
    quill.root.setAttribute("aria-label", "Document");
    quill.root.spellcheck = false;
    for (const level of [4, 5, 6]) {
      quill.clipboard.addMatcher(`h${level}`, (_, delta) => delta.compose(new Delta().retain(delta.length(), { header: 3 })));
    }
    const correct = () => quill.setContents(new Delta(textDelta(session.text) as never), "api");

    const session = new Session(id, account, {
      onLoad: () => {
        correct();
        quill.history.clear();
        schedule();
      },
      onEdits: (edits) => {
        let delta = new Delta();
        for (const edit of edits) delta = delta.compose(new Delta(editDelta(edit) as never));
        quill.updateContents(delta, "api");
        schedule();
      },
      onComments: () => calls.current.onComments(),
    });
    parts.current = { quill, session };

    quill.on("text-change", (delta, _, source) => {
      if (source !== "user") return;
      const { ops, dropped } = changeText(session.text, session.site, delta.ops as DeltaOp[]);
      session.submit(ops);
      if (dropped) correct();
      point();
      schedule();
    });

    // ---------- cursors ----------

    let pointing = 0;
    const point = () => {
      pointing ||= window.setTimeout(() => {
        pointing = 0;
        const range = quill.getSelection();
        if (range) session.point(session.text.idAt(range.index), session.text.idAt(range.index + range.length));
        else session.point(null, null);
      }, 90);
    };
    quill.on("selection-change", (range) => {
      point();
      if (!range || range.length) return;
      const hit = shown.current.comments.find((comment) => {
        const place = !comment.parentId && !comment.resolved && placeOf(session, comment);
        return place && place.from <= range.index && range.index < place.to;
      });
      if (hit) calls.current.onComment(hit.id);
    });

    let frame = 0;
    const schedule = () => { frame ||= requestAnimationFrame(draw); };
    const flags = new Map<number, HTMLElement>();
    const draw = () => {
      frame = 0;
      const selections = new Map<number, (Range | null)[]>();
      const present = new Set<number>();
      for (const person of session.view.people) {
        const from = person.from && session.text.positionOf(person.from);
        const to = person.to && session.text.positionOf(person.to);
        if (!from || !to) continue;
        const bounds = quill.getBounds(to.at);
        if (!bounds) continue;
        present.add(person.site);
        const flag = flags.get(person.site) ?? addFlag(person);
        const place = `translate(${bounds.left}px, ${bounds.top}px)`;
        if (flag.style.transform !== place) {
          flag.style.transform = place;
          flag.style.height = `${bounds.height}px`;
          // The name shows for a moment whenever somebody moves.
          flag.classList.add("moving");
          clearTimeout(Number(flag.dataset.timer));
          flag.dataset.timer = String(setTimeout(() => flag.classList.remove("moving"), 1600));
        }
        if (from.at !== to.at) {
          const color = person.color % COLORS.length;
          selections.set(color, [...(selections.get(color) ?? []), pageRange(quill, Math.min(from.at, to.at), Math.max(from.at, to.at))]);
        }
      }
      for (const [site, flag] of flags) if (!present.has(site)) { flag.remove(); flags.delete(site); }
      COLORS.forEach((_, i) => highlight(`person-${i}`, selections.get(i) ?? []));
      const ranges = (wanted: (comment: Comment) => boolean) =>
        shown.current.comments.filter((c) => !c.parentId && !c.resolved && wanted(c)).map((c) => {
          const place = placeOf(session, c);
          return place && pageRange(quill, place.from, place.to);
        });
      highlight("comment", ranges((c) => c.id !== shown.current.active));
      highlight("comment-active", ranges((c) => c.id === shown.current.active));
    };
    const addFlag = (person: Person) => {
      const flag = document.createElement("div");
      flag.className = "caret";
      flag.style.setProperty("--person", colorOf(person.color));
      const name = document.createElement("span");
      name.textContent = person.name;
      flag.append(name);
      carets.current!.append(flag);
      flags.set(person.site, flag);
      return flag;
    };
    redraw.current = schedule;

    let mayWrite = false;
    let opened = false;
    const stopWatching = session.subscribe(() => {
      const { role, status, seq } = session.view;
      // Writing goes on while the connection is away, but not before the document is there.
      const write = role !== "VIEWER" && status !== "refused" && session.site >= 0;
      if (write !== mayWrite) {
        mayWrite = write;
        quill.enable(write);
        if (write && seq === 0) quill.focus();
      }
      schedule();
      if (!opened && session.site >= 0) {
        opened = true;
        // The text itself arrives right after the state of the connection.
        setTimeout(() => calls.current.onOpened());
      }
    });
    const resized = new ResizeObserver(schedule);
    resized.observe(quill.root);
    onReady(session, quill);

    return () => {
      stopWatching();
      resized.disconnect();
      cancelAnimationFrame(frame);
      clearTimeout(pointing);
      session.close();
      flags.forEach((flag) => flag.remove());
      element.remove();
      redraw.current = () => {};
      ["comment", "comment-active", ...COLORS.map((_, i) => `person-${i}`)].forEach((name) => highlight(name, []));
    };
    // The page is keyed by document, so none of these ever change while it is shown.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  useImperativeHandle(handle, () => ({
    selected() {
      const { quill, session } = parts.current!;
      const range = quill.getSelection();
      if (!range?.length) return null;
      const quote = quill.getText(range.index, range.length).trim();
      const from = session.text.idAt(range.index);
      const to = session.text.idAt(range.index + range.length - 1);
      return from && to && quote ? { from, to, quote: quote.slice(0, 200) } : null;
    },
    reveal(comment) {
      const { quill, session } = parts.current!;
      const place = placeOf(session, comment);
      const range = place && pageRange(quill, place.from, place.to);
      range?.startContainer.parentElement?.scrollIntoView({ block: "center", behavior: "smooth" });
    },
    restore(content) {
      const { quill } = parts.current!;
      quill.updateContents(quill.getContents().diff(new Delta(content as never)), "user");
    },
  }), []);

  return (
    <div className="page">
      <div ref={holder} />
      <div ref={carets} className="carets" aria-hidden="true" />
    </div>
  );
});
