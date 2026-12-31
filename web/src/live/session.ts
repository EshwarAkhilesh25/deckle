import { call, type Role } from "../api";
import { SharedText, type Edit, type Id, type Op, type State } from "../engine/text";
import { join, pack, type Change } from "./outbox";

export type Person = {
  site: number; name: string; color: number; account: string; canEdit: boolean; from?: Id; to?: Id;
};

export type Status = "connecting" | "online" | "offline" | "refused";

/** Everything the page shows about the connection. Replaced as a whole on every change. */
export type View = {
  status: Status;
  /** The person chose to work offline. */
  paused: boolean;
  role: Role;
  title: string;
  server: string;
  people: Person[];
  color: number;
  seq: number;
  waiting: number;
  /** Milliseconds for a message to the server and back, and until a change is safe. */
  roundTrip: number | null;
  receipt: number | null;
  refusal: { reason: string; message: string } | null;
  /** The last comparison with the server's copy. */
  check: { same: boolean; fingerprint: string } | null;
};

type Message =
  | { t: "welcome"; site: number; color: number; received: number; role: Role; server: string; title: string; people: Person[]; seq?: number; state?: State }
  | { t: "changes"; list: { seq: number; site: number; n: number; ops: Op[] }[] }
  | { t: "received"; site: number; n: number }
  | { t: "here" | "left"; person: Person }
  | { t: "role"; role: Role }
  | { t: "title"; title: string }
  | { t: "comments" }
  | { t: "check"; seq: number; fingerprint: string }
  | { t: "pong"; at: number }
  | { t: "refused"; reason: string; message: string };

type Listeners = {
  /** A fresh document to show. */
  onLoad: (text: SharedText) => void;
  /** Changes by others, to be made in the editor as well. */
  onEdits: (edits: Edit[]) => void;
  onComments: () => void;
};

const FLUSH = 30;
const PING = 4000;

/**
 * Keeps one document in step with the servers.
 *
 * Typing changes the local copy at once and is sent afterwards. A change counts as delivered when it
 * comes back, because the server repeats it only after saving it. Until then it is also kept in the
 * browser's storage: if the tab closes too early, the next tab delivers it.
 */
export class Session {
  text = new SharedText();
  site = -1;
  view: View = {
    status: "connecting", paused: false, role: "VIEWER", title: "", server: "", people: [], color: 0, seq: 0,
    waiting: 0, roundTrip: null, receipt: null, refusal: null, check: null,
  };

  private socket: WebSocket | null = null;
  private watchers = new Set<() => void>();
  private typed: Op[] = [];
  private pending: (Change & { sentAt: number })[] = [];
  private lastN = 0;
  private flushTimer = 0;
  private retryTimer = 0;
  private retries = 0;
  private attempt = 0;
  private lastHeard = 0;
  private pinger: number;
  private arrived: Extract<Message, { t: "changes" }>["list"] = [];
  private takeInTimer = 0;
  private closed = false;
  private release: (() => void) | null = null;
  /** Work of closed tabs that we are delivering: the storage key and last change of each. */
  private rescued = new Map<number, { key: string; n: number }>();

  constructor(private id: string, private account: string, private listeners: Listeners) {
    this.pinger = window.setInterval(() => this.ping(), PING);
    window.addEventListener("online", this.retryNow);
    window.addEventListener("pagehide", this.flush);
    this.connect();
  }

  subscribe = (watcher: () => void) => {
    this.watchers.add(watcher);
    return () => this.watchers.delete(watcher);
  };

  private show(change: Partial<View>) {
    this.view = { ...this.view, ...change };
    this.watchers.forEach((watcher) => watcher());
  }

  close() {
    this.flush();
    this.closed = true;
    clearInterval(this.pinger);
    clearTimeout(this.retryTimer);
    window.removeEventListener("online", this.retryNow);
    window.removeEventListener("pagehide", this.flush);
    this.socket?.close();
    this.release?.();
  }

  // ---------- connection ----------

  private connect() {
    clearTimeout(this.retryTimer);
    if (this.closed || this.view.paused || this.view.refusal) return;
    if (this.view.status !== "connecting") this.show({ status: "connecting" });
    const { VITE_LIVE_URL: elsewhere } = import.meta.env;
    if (!elsewhere) return this.reach(`${location.protocol === "https:" ? "wss" : "ws"}://${location.host}/live`);
    // The browser doesn't send our cookie to another address, so we bring a ticket.
    const attempt = ++this.attempt;
    const current = (action: () => void) => !this.closed && !this.view.paused && !this.socket && attempt === this.attempt && action();
    call<{ ticket: string }>("GET", "/session/ticket").then(({ ticket }) => current(() => this.reach(`${elsewhere}?ticket=${ticket}`)), () => current(() => this.lost()));
  }

  private reach(url: string) {
    const socket = new WebSocket(url);
    this.socket = socket;
    this.lastHeard = Date.now();
    socket.onopen = () =>
      socket.send(JSON.stringify({ t: "open", document: this.id, ...(this.site >= 0 && { site: this.site, since: this.view.seq }) }));
    socket.onmessage = (event) => {
      if (socket !== this.socket) return;
      this.lastHeard = Date.now();
      this.receive(JSON.parse(event.data));
    };
    socket.onclose = () => socket === this.socket && this.lost();
  }

  private lost() {
    this.takeIn();
    this.socket = null;
    if (this.closed || this.view.refusal) return;
    this.show({ status: "offline", people: [], roundTrip: null, check: null });
    if (this.view.paused) return;
    // Waits a little longer each time, and never exactly as long as everybody else.
    const wait = Math.min(5000, 150 * 2 ** this.retries++) * (0.5 + Math.random());
    this.retryTimer = window.setTimeout(() => this.connect(), wait);
  }

  private retryNow = () => {
    if (!this.socket) this.connect();
  };

  pause(paused: boolean) {
    this.show({ paused });
    if (paused) {
      const socket = this.socket;
      this.lost();
      socket?.close();
    } else {
      this.connect();
    }
  }

  private send(message: object) {
    if (this.socket?.readyState === WebSocket.OPEN) this.socket.send(JSON.stringify(message));
  }

  private ping() {
    if (!this.socket) return;
    if (Date.now() - this.lastHeard > 2.5 * PING) {
      const socket = this.socket;
      this.lost();
      socket.close();
    } else {
      this.send({ t: "ping", at: performance.now() });
    }
  }

  check() {
    this.send({ t: "check" });
  }

  // ---------- messages ----------

  private receive(message: Message) {
    if (message.t === "changes") {
      this.arrived.push(...message.list);
      // In a busy document hundreds of changes arrive per second. The page is drawn far less often,
      // so all changes since the last drawing are taken in together. Hidden pages are never drawn.
      this.takeInTimer ||= document.hidden ? window.setTimeout(this.takeIn, 50) : requestAnimationFrame(this.takeIn);
      return;
    }
    // Everything else must see the document as it was when the server sent it.
    this.takeIn();
    switch (message.t) {
      case "welcome":
        this.welcome(message);
        break;
      case "received":
        this.delivered(message.site, message.n);
        this.show({ waiting: this.pending.length });
        break;
      case "here":
        this.show({ people: [...this.view.people.filter((p) => p.site !== message.person.site), message.person].sort((a, b) => a.site - b.site) });
        break;
      case "left":
        this.show({ people: this.view.people.filter((p) => p.site !== message.person.site) });
        break;
      case "role":
        this.show({ role: message.role });
        break;
      case "title":
        this.show({ title: message.title });
        break;
      case "comments":
        this.listeners.onComments();
        break;
      case "check":
        if (message.seq === this.view.seq && !this.pending.length && !this.typed.length) {
          const fingerprint = this.text.fingerprint();
          this.show({ check: { same: fingerprint === message.fingerprint, fingerprint } });
        }
        break;
      case "pong":
        this.show({ roundTrip: performance.now() - message.at });
        break;
      case "refused":
        this.rescued.forEach(({ key }) => localStorage.removeItem(key));
        this.show({ status: "refused", refusal: { reason: message.reason, message: message.message } });
        break;
    }
  }

  private takeIn = () => {
    this.takeInTimer = 0;
    if (!this.arrived.length) return;
    const changes = this.arrived.splice(0);
    const edits: Edit[] = [];
    for (const change of changes) {
      // Applying our own changes again does nothing, and tells us they are safe.
      for (const op of change.ops) edits.push(...this.text.apply(op));
      this.delivered(change.site, change.n);
    }
    this.show({ seq: changes[changes.length - 1].seq, waiting: this.pending.length });
    if (edits.length) this.listeners.onEdits(edits);
  };

  private welcome(message: Extract<Message, { t: "welcome" }>) {
    this.retries = 0;
    const fresh = message.state !== undefined;
    if (fresh) {
      this.text = new SharedText(message.state);
      this.pending = [];
      this.lastN = message.received;
      this.site = message.site;
      this.claim();
    }
    this.delivered(message.site, message.received);
    this.show({
      status: "online", role: message.role, title: message.title, server: message.server, people: message.people,
      color: message.color, waiting: this.pending.length, ...(message.seq !== undefined && { seq: message.seq }),
    });
    if (fresh) {
      this.listeners.onLoad(this.text);
      void this.rescue();
    }
    for (const change of this.pending) {
      change.sentAt = performance.now();
      this.send({ t: "change", site: this.site, n: change.n, ops: change.ops });
    }
    this.ping();
  }

  private delivered(site: number, n: number) {
    if (site === this.site) {
      const done = this.pending.filter((change) => change.n <= n);
      if (done.length) {
        this.pending = this.pending.filter((change) => change.n > n);
        this.view.receipt = performance.now() - done[done.length - 1].sentAt;
        this.store();
      }
    }
    const work = this.rescued.get(site);
    if (work && n >= work.n) {
      localStorage.removeItem(work.key);
      this.rescued.delete(site);
    }
  }

  // ---------- writing ----------

  /** Takes operations that are already part of the local copy. */
  submit(ops: Op[]) {
    if (!ops.length) return;
    this.typed.push(...ops);
    this.flushTimer ||= window.setTimeout(this.flush, FLUSH);
  }

  private flush = () => {
    clearTimeout(this.flushTimer);
    this.flushTimer = 0;
    if (!this.typed.length) return;
    for (const ops of pack(join(this.typed.splice(0)))) {
      const change = { n: ++this.lastN, ops, sentAt: performance.now() };
      this.pending.push(change);
      if (this.view.status === "online") this.send({ t: "change", site: this.site, n: change.n, ops });
    }
    this.store();
    this.show({ waiting: this.pending.length });
  };

  point(from: Id | null, to: Id | null) {
    // The cursor may stand on letters that the server hasn't received yet.
    this.flush();
    if (this.view.status === "online") this.send({ t: "cursor", from, to });
  }

  // ---------- surviving a closed tab ----------

  private key = (site: number) => `deckle.unsent.${this.account}.${this.id}.${site}`;

  private store() {
    try {
      if (this.pending.length) localStorage.setItem(this.key(this.site), JSON.stringify(this.pending.map(({ n, ops }) => ({ n, ops }))));
      else localStorage.removeItem(this.key(this.site));
    } catch {
      // Storage may be full or forbidden. The changes are still in memory.
    }
  }

  /** While this tab lives, it holds a lock that tells other tabs to leave its work alone. */
  private claim() {
    this.release?.();
    navigator.locks?.request(this.key(this.site), () => new Promise<void>((release) => (this.release = release)));
  }

  private async rescue() {
    if (!navigator.locks) return;
    const prefix = this.key(0).slice(0, -1);
    for (const key of Object.keys(localStorage).filter((name) => name.startsWith(prefix))) {
      const site = Number(key.slice(prefix.length));
      if (site === this.site) continue;
      await navigator.locks.request(key, { ifAvailable: true }, async (lock) => {
        const changes: Change[] = lock ? JSON.parse(localStorage.getItem(key) ?? "[]") : [];
        if (!changes.length) return;
        this.rescued.set(site, { key, n: changes[changes.length - 1].n });
        for (const { n, ops } of changes) this.send({ t: "change", site, n, ops });
      });
    }
  }
}
