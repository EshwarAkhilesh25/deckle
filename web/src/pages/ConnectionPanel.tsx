import { useEffect, useState } from "react";
import { call, type Lab } from "../api";
import type { Session } from "../live/session";
import { Button } from "../ui/kit";
import { useView } from "./Editor";

const milliseconds = (value: number | null) => (value === null ? "–" : value < 10 ? `${value.toFixed(1)} ms` : `${Math.round(value)} ms`);

export function ConnectionPanel({ id, session, lab, setLab, onClose }: { id: string; session: Session; lab: Lab | null; setLab: (lab: Lab) => void; onClose: () => void }) {
  const view = useView(session);
  useEffect(() => {
    session.check();
    const timer = setInterval(() => session.check(), 2000);
    return () => clearInterval(timer);
  }, [session]);
  const online = view.status === "online";
  return (
    <aside className="panel" aria-label="Connection">
      <header><h2>Connection</h2><button className="icon" aria-label="Close" onClick={onClose}>&times;</button></header>
      <dl className="facts">
        <div><dt>Connected to</dt><dd>{online ? view.server : "Nobody"}</dd></div>
        <div><dt>There and back</dt><dd>{milliseconds(view.roundTrip)}</dd></div>
        <div><dt>Typed until safely stored</dt><dd>{milliseconds(view.receipt)}</dd></div>
        <div><dt>Changes so far</dt><dd>{view.seq.toLocaleString("en-IN")}</dd></div>
        <div><dt>Waiting to be sent</dt><dd>{view.waiting}</dd></div>
      </dl>
      <p className={`compare${online && view.check ? (view.check.same ? " same" : " different") : ""}`}>
        {!online ? "Your copy will be compared with the server's when you are back." : !view.check ? "Comparing your copy with the server's." : view.check.same ? <>Your copy and the server's are identical. Fingerprint <b>{view.check.fingerprint}</b></> : "Your copy differs from the server's. Reload the page."}
      </p>
      <label className="switch">
        <input type="checkbox" role="switch" checked={view.paused} onChange={(event) => session.pause(event.target.checked)} />
        <span><b>Work offline</b> Keep writing without a connection. Everything is merged when you return.</span>
      </label>
      {lab && <Laboratory id={id} lab={lab} setLab={setLab} current={online ? view.server : ""} />}
    </aside>
  );
}

function Laboratory({ id, lab, setLab, current }: { id: string; lab: Lab; setLab: (lab: Lab) => void; current: string }) {
  const [robots, setRobots] = useState(30);
  useEffect(() => {
    const timer = setInterval(() => call<Lab>("GET", "/lab").then(setLab, () => {}), 600);
    return () => clearInterval(timer);
  }, [setLab]);
  const running = lab.servers.filter((server) => server.running).length;
  const report = lab.robots;
  return (
    <>
      <h3>Servers</h3>
      <p className="soft">Stop the one you are connected to and keep typing.</p>
      <ul className="servers">
        {lab.servers.map((server, i) => (
          <li key={server.name} className={server.running ? "on" : ""}>
            <span><b>{server.name}</b> {server.name === current ? "you are here" : server.running ? "running" : "stopped"}</span>
            <Button className="button small quiet" disabled={server.running && running === 1} onPress={() => call("PUT", `/lab/servers/${i}`, { running: !server.running })}>{server.running ? "Crash" : "Start"}</Button>
          </li>
        ))}
      </ul>
      <h3>Robots</h3>
      <p className="soft">They connect like people and all write at the end of this document at once. This computer plays them all, so many robots also slow it down.</p>
      <div className="robots">
        <label>How many <input type="number" min={2} max={200} value={robots} onChange={(event) => setRobots(Number(event.target.value))} /></label>
        <Button className="button small" disabled={report?.running} onPress={() => call("POST", "/lab/robots", { document: id, robots })}>{report?.running ? "They are writing" : "Send them in"}</Button>
      </div>
      {report && (
        <>
          <dl className="facts">
            <div><dt>Changes by robots</dt><dd>{report.edits.toLocaleString("en-IN")}</dd></div>
            <div><dt>Changes per second</dt><dd>{Math.round(report.edits / Math.max(0.1, report.seconds))}</dd></div>
            <div><dt>Half seen by all within</dt><dd>{milliseconds(report.p50)}</dd></div>
            <div><dt>99% within</dt><dd>{milliseconds(report.p99)}</dd></div>
            <div><dt>Reconnected</dt><dd>{report.reconnects}</dd></div>
          </dl>
          {report.problem && <p className="compare different">{report.problem}</p>}
          {report.identical !== null && (
            <p className={`compare ${report.identical === report.robots && !report.lost ? "same" : "different"}`}>
              {report.identical} of {report.robots} copies are identical and {report.lost} changes were lost. Fingerprint <b>{report.fingerprint}</b>
            </p>
          )}
        </>
      )}
    </>
  );
}
