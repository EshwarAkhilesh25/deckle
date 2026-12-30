import { call } from "./api";
import type { DeltaOp } from "./engine/delta";
import { go } from "./router";

const KEY = "deckle.practice";

/** Creates a page to try things on. Its text is typed in when the page opens. */
export async function openPracticePage() {
  const { id } = await call<{ id: string }>("POST", "/documents", { title: "Practice page" });
  sessionStorage.setItem(KEY, id);
  go(`/documents/${id}`);
}

/** True once, for the page that was just created. */
export function isFreshPracticePage(id: string) {
  if (sessionStorage.getItem(KEY) !== id) return false;
  sessionStorage.removeItem(KEY);
  return true;
}

const line = (text: string, attributes?: Record<string, unknown>): DeltaOp[] => [{ insert: text }, attributes ? { insert: "\n", attributes } : { insert: "\n" }];
const task = (text: string) => line(text, { list: "unchecked" });

export const PRACTICE: DeltaOp[] = [
  ...line("Welcome to your practice page", { header: 1 }),
  ...line("Nobody else can see this page until you share it. Change anything you like, and tick off what you have tried."),
  ...line("Writing", { header: 2 }),
  ...task("Select a word and make it bold"),
  ...task("Select a sentence and add a comment to it"),
  ...task("Press Undo twice, then Redo"),
  ...line("Together", { header: 2 }),
  ...task("Press Share and copy a link that lets others write"),
  ...task("Open the link in a private window, as somebody else, and type in both"),
  ...line("The clever parts", { header: 2 }),
  ...task("Open Connection, work offline for a moment, and come back"),
  ...task("Open History and press Play to see how this page was written"),
];
