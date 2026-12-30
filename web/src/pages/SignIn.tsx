import { useEffect } from "react";
import { call, type Me } from "../api";
import { go } from "../router";
import { Form, Link, type FieldProps } from "../ui/kit";
import { Sheet } from "../ui/Sheet";

const email: FieldProps = { name: "email", label: "Email", type: "email", autoComplete: "email" };

export function SignIn({ register, onEnter }: { register: boolean; onEnter: (me: Me) => void }) {
  useEffect(() => { document.title = register ? "Create an account - Deckle" : "Sign in - Deckle"; }, [register]);
  const other = register ? "/sign-in" : "/register";
  return (
    <main>
      <div className="enter">
        <div>
          <h1>Write it together, at the same time</h1>
          <p>Everybody types in the same document. Nobody waits, and nothing gets lost, even when the connection does.</p>
          <Form
            key={other}
            action={register ? "Create account" : "Sign in"}
            fields={register
              ? [{ name: "name", label: "Name", autoComplete: "name" }, email, { name: "password", label: "Password, at least 8 characters", type: "password", autoComplete: "new-password" }]
              : [email, { name: "password", label: "Password", type: "password", autoComplete: "current-password" }]}
            onSubmit={async (values) => onEnter(await call<Me>("POST", register ? "/accounts" : "/session", values))}
          />
          <p className="below">
            {register ? "Already have an account? " : "New here? "}
            <a href={other} onClick={(event) => { event.preventDefault(); go(other); }}>{register ? "Sign in" : "Create an account"}</a>
          </p>
          <p className="below"><a href="#why">Why Deckle, when there is Google Docs?</a></p>
          <p className="below">Curious first? <Link href="/handbook">Read the handbook</Link></p>
        </div>
        <div className="demo" aria-hidden="true">
          <Sheet>
            <h2>Launch day</h2>
            <p>We open the doors at <s>nine</s> <mark className="a">half past eight<i>Asha</i></mark>, before the first train arrives.</p>
            <p>Coffee is ready for everyone who helped to carry <mark className="b">chairs<i>Ravi</i></mark></p>
          </Sheet>
        </div>
      </div>
      <Why />
    </main>
  );
}

function Why() {
  return (
    <section className="why" id="why" aria-labelledby="why-title">
      <div>
        <h2 id="why-title">Why Deckle, when there is Google Docs?</h2>
        <p>Google Docs is a finished product, and Deckle doesn't try to replace it. It was built to solve the hard problem behind it, and to show the solution at work:</p>
        <p className="question">How can many people change the same sentence at once, on different servers, without losing a single letter?</p>
        <p>Every copy of a document merges changes by itself, with an algorithm written from scratch for this project.</p>
      </div>
      <dl>
        <div><dt>See it survive a crash</dt><dd>Everyone moves to another server within moments and simply keeps typing. In the demo, you can stop a server yourself.</dd></div>
        <div><dt>Lose your connection, not your words</dt><dd>An open document keeps working offline. Your text is merged when you return, even if you closed the page.</dd></div>
        <div><dt>Watch how it was written</dt><dd>History replays a document letter by letter, in the colour of each writer.</dd></div>
        <div><dt>Check it for yourself</dt><dd>At any moment you can compare your copy with the server's. Usually, all of this stays hidden.</dd></div>
      </dl>
      <p className="maker">Designed and built by Battula Eshwar Akhilesh Chowdary</p>
    </section>
  );
}
