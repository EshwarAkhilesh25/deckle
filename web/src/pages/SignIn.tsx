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
    <main className="enter">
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
        <p className="below">Curious first? <Link href="/handbook">Read the handbook</Link></p>
      </div>
      <div className="demo" aria-hidden="true">
        <Sheet>
          <h2>Launch day</h2>
          <p>We open the doors at <s>nine</s> <mark className="a">half past eight<i>Asha</i></mark>, before the first train arrives.</p>
          <p>Coffee is ready for everyone who helped to carry <mark className="b">chairs<i>Ravi</i></mark></p>
        </Sheet>
      </div>
    </main>
  );
}
