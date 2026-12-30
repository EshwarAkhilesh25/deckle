import { useEffect, useRef, useState, type AnchorHTMLAttributes, type ButtonHTMLAttributes, type FormEvent, type InputHTMLAttributes, type ReactNode } from "react";
import { Refusal } from "../api";
import { go } from "../router";

/** Colours for people, dark enough for white text on them. */
export const COLORS = ["#c2352b", "#1f5fbf", "#0b7a55", "#a04a00", "#7a3fa8", "#b0246f", "#00707f", "#5b6b00", "#4b4fd0", "#80502a"];
export const colorOf = (number: number) => COLORS[number % COLORS.length];

const relative = new Intl.RelativeTimeFormat("en", { numeric: "auto" });
export function ago(time: string) {
  const seconds = (new Date(time).getTime() - Date.now()) / 1000;
  if (seconds > -45) return "just now";
  for (const [unit, size] of [["day", 86400], ["hour", 3600], ["minute", 60]] as const)
    if (-seconds >= size) return relative.format(Math.round(seconds / size), unit);
  return "a minute ago";
}
export const clock = new Intl.DateTimeFormat("en-IN", { day: "numeric", month: "short", hour: "numeric", minute: "2-digit" });

export function Link({ href, ...props }: AnchorHTMLAttributes<HTMLAnchorElement> & { href: string }) {
  return (
    <a
      href={href}
      onClick={(event) => {
        if (event.metaKey || event.ctrlKey || event.shiftKey || event.button) return;
        event.preventDefault();
        go(href);
      }}
      {...props}
    />
  );
}

export function Initial({ name, color, title }: { name: string; color: string; title?: string }) {
  return (
    <span className="initial" style={{ background: color }} title={title ?? name} role="img" aria-label={title ?? name}>
      {name.slice(0, 1).toUpperCase()}
    </span>
  );
}

/** A button that waits for its action, so it can't be pressed twice. */
export function Button({ onPress, className = "button", ...props }: Omit<ButtonHTMLAttributes<HTMLButtonElement>, "onClick"> & { onPress?: () => unknown }) {
  const [busy, setBusy] = useState(false);
  return (
    <button
      type="button"
      className={className}
      {...props}
      disabled={props.disabled || busy}
      onClick={async () => {
        setBusy(true);
        try {
          await onPress?.();
        } catch (problem) {
          say(problem instanceof Error ? problem.message : "Something went wrong");
        } finally {
          setBusy(false);
        }
      }}
    />
  );
}

export type FieldProps = InputHTMLAttributes<HTMLInputElement> & { label: string; name: string };

export function Form({ fields, action, onSubmit, children }: { fields: FieldProps[]; action: string; onSubmit: (values: Record<string, string>) => Promise<unknown>; children?: ReactNode }) {
  const [problem, setProblem] = useState<Refusal | null>(null);
  const [busy, setBusy] = useState(false);
  const submit = async (event: FormEvent<HTMLFormElement>) => {
    event.preventDefault();
    const form = event.currentTarget;
    setBusy(true);
    setProblem(null);
    try {
      await onSubmit(Object.fromEntries(new FormData(form)) as Record<string, string>);
    } catch (error) {
      setProblem(error instanceof Refusal ? error : new Refusal(0, String(error)));
    } finally {
      setBusy(false);
    }
  };
  return (
    <form className="form" onSubmit={submit} noValidate>
      {fields.map(({ label, ...input }) => (
        <label key={input.name}>
          {label}
          <input {...input} aria-invalid={!!problem?.fields[input.name]} aria-describedby={`${input.name}-problem`} />
          <span id={`${input.name}-problem`} className="wrong">{problem?.fields[input.name]}</span>
        </label>
      ))}
      {children}
      <p className="wrong" role="alert">{problem && !Object.keys(problem.fields).length && problem.message}</p>
      <button className="button" disabled={busy}>{action}</button>
    </form>
  );
}

export function Dialog({ title, onClose, children }: { title: string; onClose: () => void; children: ReactNode }) {
  const ref = useRef<HTMLDialogElement>(null);
  useEffect(() => {
    const dialog = ref.current!;
    if (!dialog.open) dialog.showModal();
  }, []);
  return (
    <dialog ref={ref} onClose={onClose} onClick={(event) => event.target === ref.current && ref.current?.close()} aria-label={title}>
      <header>
        <h2>{title}</h2>
        <button type="button" className="icon" aria-label="Close" onClick={() => ref.current?.close()}>&times;</button>
      </header>
      {children}
    </dialog>
  );
}

type Note = { text: string; action?: { name: string; run: () => unknown } };
let showNote: (note: Note) => void = () => {};
/** A short message at the bottom of the page, optionally with a way to undo what happened. */
export const say = (text: string, action?: Note["action"]) => showNote({ text, action });

export function Notes() {
  const [note, setNote] = useState<Note | null>(null);
  useEffect(() => {
    showNote = setNote;
  }, []);
  useEffect(() => {
    if (!note) return;
    const timer = setTimeout(() => setNote(null), note.action ? 9000 : 5000);
    return () => clearTimeout(timer);
  }, [note]);
  return (
    <div className="note" role="status">
      {note && <p>{note.text}{note.action && <button onClick={() => { note.action!.run(); setNote(null); }}>{note.action.name}</button>}</p>}
    </div>
  );
}
