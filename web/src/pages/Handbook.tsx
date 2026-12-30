import { useEffect, type ReactNode } from "react";
import type { Me } from "../api";
import { openPracticePage } from "../practice";
import { Button, Link } from "../ui/kit";

type Chapter = { id: string; title: string; picture: string; alt: string; intro: string; steps: ReactNode[]; tip?: string };

const CHAPTERS: Chapter[] = [
  {
    id: "documents", title: "Find and create documents", picture: "documents",
    alt: "The home page with three documents, a search field and the New document button",
    intro: "Everything you own and everything shared with you is on the home page, with the latest change first.",
    steps: [
      <>Press <b>New document</b>. It opens at once.</>,
      <>Click the title at the top and type a name. Press Enter.</>,
      <>To find something later, type a few words into the search field. It looks in titles and in the text itself.</>,
    ],
    tip: "Deleted something by mistake? Press Undo in the message at the bottom of the page.",
  },
  {
    id: "writing", title: "Write and format", picture: "writing",
    alt: "A document with a word selected and the formatting tools above it",
    intro: "Just type. There is no save button, because every letter is saved as you go.",
    steps: [
      <>Select some words and choose <b>bold</b>, <i>italic</i> or another style from the tools above the page.</>,
      <>Choose <b>Title</b>, <b>Heading</b> or <b>Subheading</b> from the menu on the left to structure the text.</>,
      <>Start a line with a dash and a space for a list, or press the checklist button for tasks.</>,
      <>Check the word next to the title. <b>Saved</b> means that your text is safely stored.</>,
    ],
    tip: "Undo takes back only your own changes, never those of others.",
  },
  {
    id: "sharing", title: "Invite others", picture: "sharing",
    alt: "The Share window with two people and a link for reading",
    intro: "You decide who may read and who may write. Only you, as the owner, can change that.",
    steps: [
      <>Press <b>Share</b> at the top right.</>,
      <>Enter the email address of somebody who has an account, choose what they can do, and press <b>Invite</b>.</>,
      <>Or let anyone with the link in: choose <b>can read</b> or <b>can write</b>, then press <b>Copy link</b>.</>,
      <>To take the rights away again, press the cross next to a name. It works immediately, even if they have the document open.</>,
    ],
  },
  {
    id: "together", title: "Write at the same time", picture: "together",
    alt: "A document with the coloured cursor and selection of another person",
    intro: "Everybody can type at once, even in the same sentence. Nobody has to wait, and nobody's words get lost.",
    steps: [
      <>The circles at the top show who else is here.</>,
      <>Each person has a colour. Their cursor carries their name whenever they move.</>,
      <>Coloured text is what somebody has selected at this moment.</>,
    ],
    tip: "Want to try it alone? Open the document in a private window with a second account.",
  },
  {
    id: "comments", title: "Discuss with comments", picture: "comments",
    alt: "The comments panel next to a document, with a question and an answer",
    intro: "Ask a question without changing the text. A comment stays with its words, wherever they move.",
    steps: [
      <>Select the words you mean and press the speech bubble among the tools.</>,
      <>Write your comment and press <b>Comment</b>. Everybody sees it right away.</>,
      <>Click a yellow passage to open its conversation and reply.</>,
      <>When it is settled, press <b>Mark as resolved</b>. You can still find it at the end of the panel.</>,
    ],
  },
  {
    id: "offline", title: "Keep writing without a connection", picture: "offline",
    alt: "The connection panel while working offline, with one change waiting",
    intro: "On a train or with bad Wi-Fi, simply continue. Deckle merges your text with everybody else's when you are back.",
    steps: [
      <>Open <b>Connection</b> to see how you are connected.</>,
      <>Switch on <b>Work offline</b> to try it, and write something.</>,
      <>The top of the page tells you how many changes are waiting.</>,
      <>Switch it off again. A moment later it says <b>Saved</b>, and everybody has your text.</>,
    ],
    tip: "You can even close the page while offline. Your changes are sent the next time you open the document in the same browser.",
  },
  {
    id: "history", title: "Travel back in time", picture: "history",
    alt: "The history of a document with the text coloured by writer",
    intro: "Deckle remembers every change, so you can see who wrote what and return to any earlier version.",
    steps: [
      <>Press <b>History</b> at the top.</>,
      <>Press <b>Play</b> to watch the document being written, or drag the slider to any moment.</>,
      <>The colours show who wrote each passage.</>,
      <>Press <b>Restore this version</b> to bring an earlier text back. This is an ordinary change, so you can undo it.</>,
    ],
  },
];

export function Handbook({ me }: { me: Me | null }) {
  useEffect(() => { document.title = "Handbook - Deckle"; }, []);
  return (
    <>
      <header className="top">
        <Link href="/" className="brand">Deckle</Link>
        <span className="spring" />
        <Link href="/" className="button quiet">{me ? "Your documents" : "Sign in"}</Link>
      </header>
      <main className="handbook">
        <nav aria-label="Chapters">
          <h2>In this handbook</h2>
          <ul>{CHAPTERS.map((chapter) => <li key={chapter.id}><a href={`#${chapter.id}`}>{chapter.title}</a></li>)}</ul>
        </nav>
        <div>
          <h1>The Deckle handbook</h1>
          <p className="lead">Everything you need to write with others, in seven short chapters. You can read them in any order.</p>
          {me && <p className="actions"><Button onPress={openPracticePage}>Open a practice page</Button><span className="soft">A page with small tasks, only for you.</span></p>}
          {CHAPTERS.map((chapter) => (
            <section key={chapter.id} id={chapter.id}>
              <h2>{chapter.title}</h2>
              <p>{chapter.intro}</p>
              <img src={`/handbook/${chapter.picture}.webp`} width={1200} height={750} loading="lazy" alt={chapter.alt} />
              <ol>{chapter.steps.map((step, i) => <li key={i}>{step}</li>)}</ol>
              {chapter.tip && <p className="tip">{chapter.tip}</p>}
            </section>
          ))}
        </div>
      </main>
    </>
  );
}
