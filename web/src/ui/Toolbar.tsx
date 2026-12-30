import type Quill from "quill";
import { useEffect, useState, type ReactNode } from "react";
import { Dialog, Form } from "./kit";
import { Refusal } from "../api";

const drawn = (path: string) => <svg viewBox="0 0 20 20" aria-hidden="true"><path d={path} /></svg>;
const ICONS = {
  bullet: drawn("M3 5h.01M3 10h.01M3 15h.01M7 5h10M7 10h10M7 15h10"),
  ordered: drawn("M2.500 3.500 4 3v4M2.500 13.200c.3-1.200 2.300-1 2 .3L2.500 16h2.200M8 5h9M8 10h9M8 15h9"),
  check: drawn("m2.500 5 1.300 1.300L6 3.700M2.500 14l1.300 1.300L6 12.700M9 5h8M9 14h8"),
  quote: drawn("M4 4v12M8 6h9M8 10h9M8 14h6"),
  code: drawn("m7 5-5 5 5 5M13 5l5 5-5 5"),
  link: drawn("M8.500 11.500a3 3 0 0 0 4.300 0l3-3a3 3 0 0 0-4.300-4.300l-1 1M11.500 8.500a3 3 0 0 0-4.300 0l-3 3a3 3 0 0 0 4.300 4.300l1-1"),
  undo: drawn("M7 4 3 8l4 4M3 8h9a4.500 4.500 0 0 1 0 9H9"),
  redo: drawn("m13 4 4 4-4 4M17 8H8a4.500 4.500 0 0 0 0 9h3"),
  comment: drawn("M3 4h14v10H9l-4 3v-3H3z"),
};

export function Toolbar({ quill, onComment }: { quill: Quill; onComment: () => void }) {
  const [formats, setFormats] = useState<Record<string, unknown>>({});
  const [linking, setLinking] = useState<{ index: number; length: number } | null>(null);
  useEffect(() => {
    const update = () => {
      const range = quill.getSelection();
      if (range) setFormats(quill.getFormat(range));
    };
    quill.on("editor-change", update);
    return () => { quill.off("editor-change", update); };
  }, [quill]);

  const apply = (name: string, value: unknown) => {
    quill.focus();
    quill.format(name, value, "user");
  };
  const tool = (label: string, content: ReactNode, active: boolean, press: () => void) => (
    // The editor must keep its selection while a tool is pressed.
    <button type="button" key={label} title={label} aria-label={label} aria-pressed={active} onMouseDown={(event) => event.preventDefault()} onClick={press}>{content}</button>
  );
  const toggle = (name: string, label: string, content: ReactNode, value: unknown = true) =>
    tool(label, content, value === true ? !!formats[name] : formats[name] === value, () => apply(name, (value === true ? formats[name] : formats[name] === value) ? false : value));

  return (
    <div className="tools" role="toolbar" aria-label="Formatting">
      <select aria-label="Text style" value={String(formats.header ?? "")} onChange={(event) => apply("header", Number(event.target.value) || false)}>
        <option value="">Text</option><option value="1">Title</option><option value="2">Heading</option><option value="3">Subheading</option>
      </select>
      <span>
        {toggle("bold", "Bold", <b>B</b>)}
        {toggle("italic", "Italic", <i>I</i>)}
        {toggle("underline", "Underline", <u>U</u>)}
        {toggle("strike", "Strike through", <s>S</s>)}
        {toggle("code", "Code", <code>{"{}"}</code>)}
      </span>
      <span>
        {toggle("list", "Bullet list", ICONS.bullet, "bullet")}
        {toggle("list", "Numbered list", ICONS.ordered, "ordered")}
        {tool("Checklist", ICONS.check, formats.list === "checked" || formats.list === "unchecked", () => apply("list", formats.list === "checked" || formats.list === "unchecked" ? false : "unchecked"))}
        {toggle("blockquote", "Quote", ICONS.quote)}
        {toggle("code-block", "Code block", ICONS.code)}
      </span>
      <span>
        {tool("Link", ICONS.link, !!formats.link, () => {
          const range = quill.getSelection(true);
          if (formats.link) apply("link", false);
          else setLinking(range);
        })}
        {tool("Comment", ICONS.comment, false, onComment)}
      </span>
      <span>
        {tool("Undo", ICONS.undo, false, () => quill.history.undo())}
        {tool("Redo", ICONS.redo, false, () => quill.history.redo())}
      </span>
      {linking && (
        <Dialog title="Add a link" onClose={() => setLinking(null)}>
          <Form
            fields={[{ name: "address", label: "Address", placeholder: "https://", autoFocus: true }]} action="Add link"
            onSubmit={async ({ address }) => {
              const url = /^(https?:\/\/|mailto:)/i.test(address.trim()) ? address.trim() : `https://${address.trim()}`;
              if (!address.trim() || /\s/.test(url)) throw new Refusal(0, "", { address: "Enter a web address" });
              if (linking.length) quill.formatText(linking.index, linking.length, "link", url, "user");
              else quill.insertText(linking.index, url, { link: url }, "user");
              setLinking(null);
            }}
          />
        </Dialog>
      )}
    </div>
  );
}
