import { useCallback, useEffect, useState } from "react";
import { call, type Me, type Summary } from "../api";
import { go } from "../router";
import { openPracticePage } from "../practice";
import { ago, Button, colorOf, Dialog, Initial, Link, say } from "../ui/kit";
import { Sheet } from "../ui/Sheet";
import { Tour, useTour, type Stop } from "../ui/Tour";

const TOUR: Stop[] = [
  { target: ".heading .button", title: "Welcome to Deckle", text: "Here you write documents together with others, at the same time. This button starts a new one." },
  { target: ".shelf li, .empty", title: "Your documents", text: "Everything you own or that others share with you appears here. Click a page to open it." },
  { target: ".top input", title: "Find anything", text: "Search looks through titles and through the text of every document." },
  { target: ".welcome", title: "Learn by trying", text: "The practice page has small tasks for you. The handbook explains everything with pictures." },
];

export function Library({ me, onLeave }: { me: Me; onLeave: () => void }) {
  const [search, setSearch] = useState("");
  const [documents, setDocuments] = useState<Summary[] | null>(null);
  const [problem, setProblem] = useState("");
  const tour = useTour("home", me.id, documents !== null);
  const [deleting, setDeleting] = useState<Summary | null>(null);

  const load = useCallback(async () => {
    try {
      const found = await call<Summary[]>("GET", `/documents?search=${encodeURIComponent(search)}`);
      setProblem("");
      setDocuments(found);
    } catch (error) {
      setProblem((error as Error).message);
    }
  }, [search]);

  useEffect(() => {
    document.title = "Documents - Deckle";
    const timer = setTimeout(load, search ? 200 : 0);
    window.addEventListener("focus", load);
    return () => {
      clearTimeout(timer);
      window.removeEventListener("focus", load);
    };
  }, [load, search]);

  const create = async () => {
    const { id } = await call<{ id: string }>("POST", "/documents", { title: "Untitled" });
    go(`/documents/${id}`);
  };
  const remove = async (item: Summary) => {
    setDeleting(null);
    await call("DELETE", `/documents/${item.id}`);
    await load();
    say(`“${item.title}” was deleted.`, {
      name: "Undo",
      run: async () => {
        await call("POST", `/documents/${item.id}/restoration`);
        load();
      },
    });
  };

  return (
    <>
      <header className="top">
        <Link href="/" className="brand">Deckle</Link>
        <input type="search" value={search} onChange={(event) => setSearch(event.target.value)} placeholder="Search titles and text" aria-label="Search titles and text" />
        <Link href="/handbook" className="help">Handbook</Link>
        <span className="account"><Initial name={me.name} color="var(--ink)" /> {me.name}</span>
        <Button className="button quiet" onPress={async () => { await call("DELETE", "/session"); onLeave(); }}>Sign out</Button>
      </header>
      <main className="library">
        <div className="heading">
          <h1>{search ? "Found" : "Documents"}</h1>
          <Button onPress={create}>New document</Button>
        </div>
        {problem && <p className="wrong">{problem} <button className="plain" onClick={load}>Try again</button></p>}
        {documents?.length === 0 && (
          <p className="empty">{search ? `No document contains “${search}”.` : "Nothing here yet. Start with a new document and invite somebody to write with you."}</p>
        )}
        <ul className="shelf">
          {documents?.map((item) => (
            <li key={item.id}>
              <Link href={`/documents/${item.id}`} aria-label={item.title}>
                <Sheet><p className="preview">{item.preview.trim() || <em>Empty</em>}</p></Sheet>
              </Link>
              <div className="caption">
                <div>
                  <h2><Link href={`/documents/${item.id}`}>{item.title}</Link></h2>
                  <p>Changed {ago(item.updatedAt)}{item.role !== "OWNER" && `, shared by ${item.ownerName}`}</p>
                </div>
                <div className="stack">{item.people.length > 1 && item.people.slice(0, 4).map((name, i) => <Initial key={i} name={name} color={colorOf(i)} />)}</div>
                {item.role === "OWNER" && <button className="icon" aria-label={`Delete ${item.title}`} title="Delete" onClick={() => setDeleting(item)}>&times;</button>}
              </div>
            </li>
          ))}
        </ul>
        {!search && (
          <section className="welcome" aria-label="Getting to know Deckle">
            <div>
              <h2>Getting to know Deckle</h2>
              <p>Try everything on a page of your own, or read how it works, step by step and with pictures.</p>
            </div>
            <div className="actions">
              <Button onPress={openPracticePage}>Open a practice page</Button>
              <Link href="/handbook" className="button quiet">Read the handbook</Link>
              <button className="plain" onClick={tour.start}>Take the tour</button>
            </div>
          </section>
        )}
      </main>
      {tour.running && <Tour stops={TOUR} onEnd={tour.end} />}
      {deleting && (
        <Dialog title="Delete this document?" onClose={() => setDeleting(null)}>
          <p>“{deleting.title}” disappears for everyone it is shared with.</p>
          <div className="actions"><Button onPress={() => remove(deleting)}>Delete</Button><Button className="button quiet" onPress={() => setDeleting(null)}>Keep it</Button></div>
        </Dialog>
      )}
    </>
  );
}
