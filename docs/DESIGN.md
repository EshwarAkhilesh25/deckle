# Design

## The problem

Two people type in the same paragraph at the same time. Each sees their own letters at once, long before the other's arrive. How do both end up with the same text, without anybody's words disappearing?

Sending positions doesn't work: "insert at 14" means something else as soon as somebody inserts at 3.

## The merging algorithm

Every character gets an id that never changes: a counter, and the number of the browser tab that typed it. An insertion says *after which character* it goes. A deletion leaves the character in place as an invisible marker, so others can still refer to it. This is a **replicated growable array (RGA)**, one of the conflict-free replicated data types (CRDTs).

**When two people insert at the same place**, both insertions name the same neighbour. The rule: starting at that neighbour, skip everything with a larger id, then insert. Counters are always larger than anything the writer had seen. Whatever is skipped is therefore either a competing insertion with a larger id, or text that was attached to one. So everybody skips the same things and arrives at the same order, and a word typed in one go stays in one piece.

**Formatting** is stored per character, and the latest change wins. Heading, list and quote belong to the line break that ends the line.

**What follows from this:** operations can arrive in any order that respects what they build on, and arriving twice does no harm. The rest of the system relies on both.

**Cost.** One object per character would be far too heavy. Characters typed in a row share one *run* and are only cut apart when somebody edits inside.

**Two implementations.** The browser can't wait for the server, so it needs the algorithm too. The Java tests record 40 random sessions with their results, and the TypeScript tests must reproduce them exactly. A checksum of the whole document, the *fingerprint*, lets a running browser compare itself with the server at any time.

### Why not operational transformation?

Operational transformation (OT) changes incoming positions to account for what happened meanwhile. It needs less memory, and Google Docs is known for using it. But it needs a server that orders and transforms every operation, and the transformation rules grow with each pair of operation types. Here, offline work and moving to another server come for free, because operations stay valid wherever and whenever they are applied.

## The change log

The document *is* its list of changes, numbered 1, 2, 3 … in PostgreSQL. Everything else is derived from it: the open document in memory, snapshots, the text for searching, and the history.

**Numbering.** Each change needs the next number, across all servers. Locking the document's row does that: whoever holds it reads what others have added, checks the new changes against exactly this state, and appends them. Different documents never wait for each other.

**Why number them, if the order doesn't matter for merging?** Because "I have everything up to 512" is a very simple way to say what you're missing. Reconnecting, history and snapshots all become easy.

**Snapshots.** Every 200 changes a full copy is saved. Opening a document reads the last copy and what came after.

## Rooms

On each server, an open document is a *room*: one virtual thread with a queue. Joining, typing, moving a cursor and leaving are all tasks in that queue. Only this thread touches the document, so there are no locks and no races to reason about.

**Bundling.** Tasks that waited together are stored in one transaction. After sending something to everybody, the room pauses for up to 15 ms and collects. A single key press passes without delay, while a crowd's letters travel in bundles.

**Slow readers.** Each connection has its own queue and thread. If a queue overflows, the connection is closed; the browser reconnects and catches up in one go. One bad network never slows down the others.

## Several servers

Servers don't talk about content. After saving, a server sends a signal: "document X has something new". The others read the log.

That makes the signals unimportant for correctness. If all of them get lost, each server still compares its open documents with the log every two seconds. A test runs with a signal system that delivers nothing.

**PostgreSQL or Redis?** PostgreSQL can deliver signals itself, which is enough for a small installation. Cursors move far more often than text changes, so with many people Redis is the better place for them. Both sit behind the same small interface.

**Presence** (who is there, and where their cursors are) is never stored. Servers repeat it every few seconds and forget people they haven't heard about for twelve.

## Nothing gets lost

A change is safe once it is in the log, and a browser keeps it until it knows that.

| What happens | Why nothing is lost or doubled |
|---|---|
| The connection breaks | The browser sends unconfirmed changes again after reconnecting |
| The answer got lost, not the change | Changes are numbered per tab; the server recognises the repetition |
| The server dies | Whatever wasn't in the log is still in the browser, and any other server can take it |
| The tab is closed offline | Unconfirmed changes are also in the browser's storage; the next tab sends them |
| The database refuses | The room disconnects its people, who come back with their changes |

A closed tab's work must not be sent by two tabs, and a living tab's work must not be touched. Each tab holds a browser lock while it lives, so others can tell.

## Trusting nobody

Browsers send operations, not text, and a broken operation would reach everybody. The server therefore applies each one to its own copy first. It refuses ids of other writers, references to characters that don't exist, unknown formats and links that could run code. Only the sender is disconnected.

- Sessions are cookies that scripts can't read, stored in the database so that any server accepts them.
- Requests that change something need a token, and WebSockets are accepted only from Deckle's own pages.
- Rights are checked for every change. Taking them away disconnects people at once, on all servers.
- A document you may not open looks exactly like one that doesn't exist.
- Password attempts are limited and counted before checking, and each connection has a message limit.

## Growing further

- **More documents:** add servers. Documents are independent, and the database can be split by document id.
- **More people in one document:** let the load balancer send everyone in a document to the same server, which then rarely needs to read the log. This would only be faster, not more correct, so it is left out.
- **Millions of readers:** give them the last snapshot from a cache instead of a live connection.
- **Old markers:** once every tab has seen a deletion, its markers could be dropped. That needs a record of who has seen what, and offline tabs make it hard.

## Not used, on purpose

- **A ready-made CRDT library** such as Yjs. It would be the sensible choice for a product. Building this part was the point of the project.
- **Kafka.** The log needs one order per document and a check before every append, which a row lock gives directly.
- **Microservices.** Everything that changes a document belongs in one transaction.
