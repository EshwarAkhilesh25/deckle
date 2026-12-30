import "@fontsource-variable/hanken-grotesk";
import "@fontsource-variable/literata";
import "@fontsource-variable/literata/wght-italic.css";
import "quill/dist/quill.core.css";
import { useEffect, useState } from "react";
import { createRoot } from "react-dom/client";
import { call, type Me } from "./api";
import { Editor } from "./pages/Editor";
import { Handbook } from "./pages/Handbook";
import { Library } from "./pages/Library";
import { SignIn } from "./pages/SignIn";
import { go, usePath } from "./router";
import "./style.css";
import { Notes } from "./ui/kit";

function App() {
  const path = usePath();
  // After signing in, people land where they wanted to go, including the key of a share link.
  const [wanted, setWanted] = useState(() => (/^\/(sign-in|register)$/.test(location.pathname) ? "/" : location.pathname + location.search));
  const [me, setMe] = useState<Me | null | undefined>(undefined);
  useEffect(() => {
    call<Me>("GET", "/session").then(setMe, () => setMe(null));
  }, []);
  if (me === undefined) return null;
  if (path === "/handbook") return <Handbook me={me} />;
  if (!me) return <SignIn register={path === "/register"} onEnter={(user) => { go(wanted, true); setMe(user); }} />;
  const document = path.match(/^\/documents\/([0-9a-f-]{36})$/)?.[1];
  return document
    ? <Editor key={document} id={document} me={me} />
    : <Library me={me} onLeave={() => { setWanted("/"); setMe(null); go("/sign-in", true); }} />;
}

createRoot(document.getElementById("root")!).render(<><App /><Notes /></>);
