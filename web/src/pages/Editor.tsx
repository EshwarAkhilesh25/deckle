import type Quill from "quill";
import { useCallback, useEffect, useRef, useState, useSyncExternalStore } from "react";
import { call, type Comment, type Lab, type Me, Refusal } from "../api";
import type { Id } from "../engine/text";
import type { Session, View } from "../live/session";
import { isFreshPracticePage, PRACTICE } from "../practice";
import { Paper, type PaperHandle } from "../ui/Paper";
import { Tour, useTour, type Stop } from "../ui/Tour";
import { Toolbar } from "../ui/Toolbar";
import { Button, colorOf, Initial, Link, say } from "../ui/kit";
import { CommentsPanel } from "./CommentsPanel";
import { ConnectionPanel } from "./ConnectionPanel";
import { History } from "./History";
import { ShareDialog } from "./ShareDialog";

const TOUR: Stop[] = [
  { target: ".page", title: "This is your page", text: "Just start typing. Every letter is saved as you go, and others see it right away." },
  { target: ".tools", title: "Make it look right", text: "Headings, lists and links are here. The speech bubble adds a comment to the words you have selected." },
  { target: ".saved", title: "Is it saved?", text: "This always tells you. It also says so when you are offline and your changes are waiting." },
  { target: ".bar > .button", title: "Write with others", text: "Invite people by email or send them a link. You decide whether they can write or only read." },
  { target: ".bar nav button:nth-child(2)", title: "Travel back in time", text: "Watch how the document was written, letter by letter, and bring back any earlier version." },
  { target: ".bar nav button:nth-child(3)", title: "Look behind the scenes", text: "See which server you are connected to, or switch to working offline and keep writing." },
];

type Panel = "comments" | "connection" | null;

export function Editor({ id, me }: { id: string; me: Me }) {
  const [entered, setEntered] = useState(false);
  const [problem, setProblem] = useState("");
  // A share link carries a key. It is used once and then taken out of the address.
  useEffect(() => {
    const key = new URLSearchParams(location.search).get("key");
    (key ? call("POST", `/documents/${id}/visits`, { key }) : Promise.resolve()).then(
      () => {
        if (key) history.replaceState(null, "", `/documents/${id}`);
        setEntered(true);
      },
      (error: Refusal) => setProblem(error.message),
    );
  }, [id]);
  if (problem) return <Closed message={problem} />;
  return entered ? <Workspace id={id} me={me} /> : null;
}

function Closed({ message }: { message: string }) {
  return <main className="closed"><h1>This document is closed to you</h1><p>{message}</p><Link className="button" href="/">Go to your documents</Link></main>;
}

function Workspace({ id, me }: { id: string; me: Me }) {
  const paper = useRef<PaperHandle>(null);
  const [session, setSession] = useState<Session | null>(null);
  const [quill, setQuill] = useState<Quill | null>(null);
  const [panel, setPanel] = useState<Panel>(null);
  const [comments, setComments] = useState<Comment[]>([]);
  const [draft, setDraft] = useState<{ from: Id; to: Id; quote: string } | null>(null);
  const [active, setActive] = useState<string | null>(null);
  const [sharing, setSharing] = useState(false);
  const [past, setPast] = useState(false);
  const [lab, setLab] = useState<Lab | null>(null);

  const [ready, setReady] = useState(false);
  const tour = useTour("page", me.id, ready);

  const loadComments = useCallback(() => { call<Comment[]>("GET", `/documents/${id}/comments`).then(setComments, () => {}); }, [id]);
  useEffect(loadComments, [loadComments]);
  // Only the demo has a laboratory. Elsewhere this answers "not found".
  useEffect(() => { call<Lab>("GET", "/lab").then(setLab, () => {}); }, []);

  const comment = () => {
    const selected = paper.current?.selected();
    if (!selected) return say("Select the words you want to comment on first.");
    setDraft(selected);
    setPanel("comments");
  };

  return (
    <div className={`workspace${panel ? " with-panel" : ""}`}>
      {session && <Bar id={id} session={session} panel={panel} setPanel={setPanel} open={comments.filter((c) => !c.parentId && !c.resolved).length} onShare={() => setSharing(true)} onHistory={() => setPast(true)} />}
      {session && <Tools session={session} quill={quill} onComment={comment} />}
      <div className="desk">
        <Paper ref={paper} id={id} account={me.id} comments={comments} active={active} onReady={(s, q) => { setSession(s); setQuill(q); }} onOpened={() => { if (isFreshPracticePage(id)) paper.current?.restore(PRACTICE); setReady(true); }} onComments={loadComments} onComment={(commentId) => { setActive(commentId); setPanel("comments"); }} />
      </div>
      {panel === "comments" && session && (
        <CommentsPanel id={id} session={session} comments={comments} active={active} draft={draft} setActive={(c) => { setActive(c?.id ?? null); if (c) paper.current?.reveal(c); }} setDraft={setDraft} onChange={loadComments} onClose={() => setPanel(null)} />
      )}
      {panel === "connection" && session && <ConnectionPanel id={id} session={session} lab={lab} setLab={setLab} onClose={() => setPanel(null)} />}
      {tour.running && !past && <Tour stops={TOUR} onEnd={tour.end} />}
      {sharing && <ShareDialog id={id} me={me} onClose={() => setSharing(false)} />}
      {past && session && <History id={id} canRestore={session.view.role !== "VIEWER"} onClose={() => setPast(false)} onRestore={(content) => { paper.current?.restore(content); setPast(false); say("The earlier version is back. Undo brings the newer one back again."); }} />}
    </div>
  );
}

export const useView = (session: Session): View => useSyncExternalStore(session.subscribe, () => session.view);

function Tools({ session, quill, onComment }: { session: Session; quill: Quill | null; onComment: () => void }) {
  const { role } = useView(session);
  return role === "VIEWER" || !quill ? null : <Toolbar quill={quill} onComment={onComment} />;
}

function saved(view: View) {
  if (view.status === "refused") return "Not connected";
  const waiting = `${view.waiting} ${view.waiting === 1 ? "change" : "changes"} waiting`;
  if (view.paused) return view.waiting ? `Working offline, ${waiting}` : "Working offline";
  if (view.status !== "online") return view.waiting ? `Reconnecting, ${waiting}` : view.seq ? "Reconnecting" : "Opening";
  if (view.role === "VIEWER") return "You can read this";
  return view.waiting ? "Saving" : "Saved";
}

function Bar({ id, session, panel, setPanel, open, onShare, onHistory }: { id: string; session: Session; panel: Panel; setPanel: (panel: Panel) => void; open: number; onShare: () => void; onHistory: () => void }) {
  const view = useView(session);
  const [title, setTitle] = useState<string | null>(null);
  useEffect(() => { document.title = `${view.title || "Document"} - Deckle`; }, [view.title]);
  const rename = async () => {
    const name = title?.trim();
    setTitle(null);
    if (name && name !== view.title) await call("PUT", `/documents/${id}/title`, { title: name }).catch((error: Error) => say(error.message));
  };
  const toggle = (name: Panel) => () => setPanel(panel === name ? null : name);
  // One face per person, however many tabs they have open.
  const faces = [...new Map(view.people.map((person) => [person.account, person])).values()];
  if (view.refusal) {
    return (
      <div className="refusal" role="alert">
        <div>
          <h2>{view.refusal.reason === "no-access" ? "This document is closed to you" : "Your last change wasn't accepted"}</h2>
          <p>{view.refusal.message}.</p>
          <div className="actions">
            {view.refusal.reason !== "no-access" && <Button onPress={() => location.reload()}>Reload the document</Button>}
            <Link className="button quiet" href="/">Go to your documents</Link>
          </div>
        </div>
      </div>
    );
  }
  return (
    <header className="top bar">
      <Link href="/" className="brand" aria-label="Your documents">Deckle</Link>
      <input
        className="title" aria-label="Title" value={title ?? view.title} readOnly={view.role === "VIEWER"} maxLength={200}
        onFocus={(event) => { setTitle(view.title); if (view.title === "Untitled") event.target.select(); }}
        onChange={(event) => setTitle(event.target.value)} onBlur={rename}
        onKeyDown={(event) => { if (event.key === "Enter") event.currentTarget.blur(); if (event.key === "Escape") { setTitle(null); } }}
      />
      <span className={`saved ${view.status}`} role="status">{saved(view)}</span>
      <div className="stack" aria-label="Also here">{faces.slice(0, 7).map((person) => <Initial key={person.account} name={person.name} color={colorOf(person.color)} />)}{faces.length > 7 && <span className="more">+{faces.length - 7}</span>}</div>
      <nav>
        <button aria-pressed={panel === "comments"} onClick={toggle("comments")}>Comments{open > 0 && <b>{open}</b>}</button>
        <button onClick={onHistory}>History</button>
        <button aria-pressed={panel === "connection"} onClick={toggle("connection")}>Connection</button>
      </nav>
      <button className="button" onClick={onShare}>Share</button>
    </header>
  );
}
