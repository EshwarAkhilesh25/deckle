import { useState } from "react";
import { call, type Comment } from "../api";
import type { Id } from "../engine/text";
import type { Session } from "../live/session";
import { ago, Button } from "../ui/kit";
import { useView } from "./Editor";

type Draft = { from: Id; to: Id; quote: string };

export function CommentsPanel({ id, session, comments, active, draft, setActive, setDraft, onChange, onClose }: {
  id: string; session: Session; comments: Comment[]; active: string | null; draft: Draft | null;
  setActive: (comment: Comment | null) => void; setDraft: (draft: Draft | null) => void; onChange: () => void; onClose: () => void;
}) {
  const [resolved, setResolved] = useState(false);
  const canWrite = useView(session).role !== "VIEWER";
  const threads = comments.filter((comment) => !comment.parentId && comment.resolved === resolved);
  const old = comments.filter((comment) => !comment.parentId && comment.resolved).length;
  const send = async (path: string, body: object, method = "POST") => {
    await call(method, `/documents/${id}/comments${path}`, body);
    onChange();
  };
  return (
    <aside className="panel" aria-label="Comments">
      <header><h2>Comments</h2><button className="icon" aria-label="Close" onClick={onClose}>&times;</button></header>
      {draft && (
        <article className="thread active">
          <blockquote>{draft.quote}</blockquote>
          <Writer action="Comment" onSend={async (body) => {
            const [from, to] = [draft.from, draft.to].map(([counter, site]) => ({ counter, site }));
            await send("", { body, quote: draft.quote, from, to });
            setDraft(null);
          }} onCancel={() => setDraft(null)} />
        </article>
      )}
      {!draft && threads.length === 0 && <p className="soft">{resolved ? "Nothing has been resolved yet." : canWrite ? "Select some words and press the comment button to start a conversation." : "No comments."}</p>}
      {threads.map((thread) => {
        const gone = !session.text.positionOf([thread.fromCounter, thread.fromSite])?.visible && !session.text.positionOf([thread.toCounter, thread.toSite])?.visible;
        return (
          <article key={thread.id} className={`thread${active === thread.id ? " active" : ""}`} onClick={() => active !== thread.id && setActive(thread)}>
            <blockquote>{thread.quote}{gone && <em> (deleted since)</em>}</blockquote>
            {[thread, ...comments.filter((reply) => reply.parentId === thread.id)].map((comment) => (
              <div key={comment.id}><p className="by"><b>{comment.author}</b> {ago(comment.createdAt)}</p><p className="said">{comment.body}</p></div>
            ))}
            {canWrite && active === thread.id && !resolved && <Writer action="Reply" onSend={(body) => send(`/${thread.id}/replies`, { body })} />}
            {canWrite && <Button className="plain" onPress={() => send(`/${thread.id}/resolution`, { resolved: !resolved }, "PUT")}>{resolved ? "Open again" : "Mark as resolved"}</Button>}
          </article>
        );
      })}
      {(old > 0 || resolved) && <button className="plain" onClick={() => setResolved(!resolved)}>{resolved ? "Show open comments" : `Show ${old} resolved`}</button>}
    </aside>
  );
}

function Writer({ action, onSend, onCancel }: { action: string; onSend: (body: string) => Promise<void>; onCancel?: () => void }) {
  const [body, setBody] = useState("");
  return (
    <div className="writer">
      <textarea rows={3} value={body} maxLength={4000} autoFocus={!!onCancel} aria-label={action} placeholder={action === "Reply" ? "Reply" : "What about it?"} onChange={(event) => setBody(event.target.value)} />
      <div className="actions">
        <Button className="button small" disabled={!body.trim()} onPress={async () => { await onSend(body); setBody(""); }}>{action}</Button>
        {onCancel && <button className="plain" onClick={onCancel}>Cancel</button>}
      </div>
    </div>
  );
}
