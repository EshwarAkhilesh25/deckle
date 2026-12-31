export class Refusal extends Error {
  constructor(
    readonly status: number,
    message: string,
    readonly fields: Record<string, string> = {},
  ) {
    super(message);
  }
}

const token = () => decodeURIComponent(document.cookie.match(/(?:^|; )XSRF-TOKEN=([^;]*)/)?.[1] ?? "");

export async function call<T = void>(method: string, path: string, body?: unknown): Promise<T> {
  const headers: Record<string, string> = {};
  if (body !== undefined) headers["Content-Type"] = "application/json";
  if (method !== "GET") headers["X-XSRF-TOKEN"] = token();
  let response: Response;
  try {
    response = await fetch(`/api${path}`, { method, headers, body: body === undefined ? undefined : JSON.stringify(body) });
  } catch {
    throw new Refusal(0, "Deckle can't be reached. Check your connection and try again.");
  }
  const text = await response.text();
  const isJson = response.headers.get("Content-Type")?.includes("json");
  // A host may answer in place of a server that is still waking up, with a page of its own.
  if (response.ok && text && !isJson) throw new Refusal(0, "Deckle is still waking up. Try again in a minute.");
  const answer = text && isJson ? JSON.parse(text) : null;
  if (!response.ok) throw new Refusal(response.status, answer?.detail ?? "Something went wrong. Try again.", answer?.fields);
  return answer as T;
}

export type Me = { id: string; email: string; name: string };
export type Guest = { name: string; email: string; password: string };
export type Role = "OWNER" | "EDITOR" | "VIEWER";
export type Summary = {
  id: string; title: string; preview: string; role: Role; ownerName: string; updatedAt: string; people: string[];
};
export type Sharing = {
  people: { accountId: string; name: string; email: string; role: Role }[];
  link: { key: string; role: Role } | null;
};
export type Comment = {
  id: string; parentId: string | null; author: string; body: string; quote: string | null; resolved: boolean; createdAt: string;
  fromCounter: number; fromSite: number; toCounter: number; toSite: number;
};
export type WritingSession = { firstSeq: number; lastSeq: number; startedAt: string; endedAt: string; people: string[] };
export type Writer = { site: number; name: string; color: number };
export type RobotReport = {
  running: boolean; robots: number; edits: number; reconnects: number; seconds: number;
  p50: number; p99: number; identical: number | null; lost: number | null; fingerprint: string | null; problem: string | null;
};
export type Lab = { servers: { name: string; running: boolean }[]; robots: RobotReport | null };
