import { useCallback, useEffect, useState } from "react";
import { call, type Me, type Role, type Sharing } from "../api";
import { Button, colorOf, Dialog, Form, Initial, say } from "../ui/kit";

const ROLES: Record<Role, string> = { OWNER: "Owner", EDITOR: "Can write", VIEWER: "Can read" };

export function ShareDialog({ id, me, onClose }: { id: string; me: Me; onClose: () => void }) {
  const [sharing, setSharing] = useState<Sharing | null>(null);
  const [role, setRole] = useState<Role>("EDITOR");
  const [round, setRound] = useState(0);
  const load = useCallback(() => call<Sharing>("GET", `/documents/${id}/sharing`).then(setSharing, (error: Error) => { say(error.message); onClose(); }), [id, onClose]);
  useEffect(() => { load(); }, [load]);
  if (!sharing) return null;
  const owner = sharing.people.some((person) => person.accountId === me.id && person.role === "OWNER");
  const link = sharing.link && `${location.origin}/documents/${id}?key=${sharing.link.key}`;
  const invite = async (email: string, chosen: Role) => {
    await call("POST", `/documents/${id}/people`, { email, role: chosen });
    await load();
  };
  return (
    <Dialog title="Share" onClose={onClose}>
      {owner && (
        <Form key={round} fields={[{ name: "email", label: "Invite somebody by email", type: "email", autoFocus: true }]} action="Invite" onSubmit={async ({ email }) => { await invite(email, role); setRound(round + 1); }}>
          <RoleChoice value={role} onChange={setRole} />
        </Form>
      )}
      <ul className="people">
        {sharing.people.map((person, i) => (
          <li key={person.accountId}>
            <Initial name={person.name} color={colorOf(i)} />
            <span><b>{person.name}</b><small>{person.email}</small></span>
            {owner && person.role !== "OWNER" ? <RoleChoice value={person.role} onChange={(next) => invite(person.email, next).catch((error: Error) => say(error.message))} /> : <small>{ROLES[person.role]}</small>}
            {owner && person.role !== "OWNER" && <Button className="icon" aria-label={`Remove ${person.name}`} onPress={async () => { await call("DELETE", `/documents/${id}/people/${person.accountId}`); await load(); }}>&times;</Button>}
          </li>
        ))}
      </ul>
      {owner && (
        <div className="by-link">
          <label>Anyone with the link
            <select value={sharing.link?.role ?? ""} onChange={async (event) => { await call("PUT", `/documents/${id}/link`, { role: event.target.value || null }).catch((error: Error) => say(error.message)); load(); }}>
              <option value="">has no access</option><option value="VIEWER">can read</option><option value="EDITOR">can write</option>
            </select>
          </label>
          {link && <Button className="button quiet" onPress={async () => { await navigator.clipboard.writeText(link); say("Link copied."); }}>Copy link</Button>}
        </div>
      )}
    </Dialog>
  );
}

function RoleChoice({ value, onChange }: { value: Role; onChange: (role: Role) => void }) {
  return <select className="role" aria-label="What they can do" value={value} onChange={(event) => onChange(event.target.value as Role)}><option value="EDITOR">Can write</option><option value="VIEWER">Can read</option></select>;
}
