import "@fontsource-variable/hanken-grotesk";
import "@fontsource-variable/literata";
import "@fontsource-variable/literata/wght-italic.css";
import "quill/dist/quill.core.css";
import { useEffect, useState } from "react";
import { createRoot } from "react-dom/client";
import { call, Refusal, type Me } from "./api";
import { Editor } from "./pages/Editor";
import { Handbook } from "./pages/Handbook";
import { Library } from "./pages/Library";
import { SignIn } from "./pages/SignIn";
import { go, usePath } from "./router";
import "./style.css";
import { Notes } from "./ui/kit";

/** index.html shows the same, until this program has arrived. */
function Loading() {
  const [slow, setSlow] = useState(false);
  useEffect(() => { const timer = setTimeout(() => setSlow(true), 3500); return () => clearTimeout(timer); }, []);
  return <div className="loading" role="status"><b>Opening Deckle…</b><p>{slow ? "The server is waking up. The first visit can take a minute or two." : "This only takes a moment."}</p><i /></div>;
}

function App() {
  const path = usePath();
  // After signing in, people land where they wanted to go, including the key of a share link.
  const [wanted, setWanted] = useState(() => (/^\/(sign-in|register)$/.test(location.pathname) ? "/" : location.pathname + location.search));
  const [me, setMe] = useState<Me | null | undefined>(undefined);
  useEffect(() => {
    let timer = 0;
    // Only a clear "no" means that nobody is signed in. Otherwise the server may just be waking up.
    const ask = () => call<Me>("GET", "/session").then(setMe, (problem) => {
      if (problem instanceof Refusal && problem.status === 401) setMe(null);
      else timer = window.setTimeout(ask, 1500);
    });
    ask();
    return () => clearTimeout(timer);
  }, []);
  if (me === undefined) return <Loading />;
  if (path === "/handbook") return <Handbook me={me} />;
  if (!me) return <SignIn register={path === "/register"} onEnter={(user) => { go(wanted, true); setMe(user); }} />;
  const document = path.match(/^\/documents\/([0-9a-f-]{36})$/)?.[1];
  return document
    ? <Editor key={document} id={document} me={me} />
    : <Library me={me} onLeave={() => { setWanted("/"); setMe(null); go("/sign-in", true); }} />;
}

createRoot(document.getElementById("root")!).render(<><App /><Notes /></>);
