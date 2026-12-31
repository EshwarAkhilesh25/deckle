# Deckle

**Live: https://deckle-eshwar.vercel.app** (the free server sleeps when nobody is there, so the first visit can take a minute or two)

A document editor in which many people write at the same time. Everybody's text appears instantly, nobody ever waits for a lock, and nothing is lost when a connection breaks or a server dies in the middle of a sentence.

The merging algorithm is written from scratch, in Java for the servers and in TypeScript for the browser. Around it are Spring Boot 4, PostgreSQL, Redis, WebSockets and React.

![Two people writing, with the connection panel open](docs/editor.png)

## Why, when there is Google Docs?

Deckle doesn't try to replace it. It was built to solve the hard problem behind it: how can many people change the same sentence at once, on different servers, without losing a single letter? And it shows the solution at work, down to crashing a server while you type.

## What it does

- **Merges instead of locking.** Everyone edits their own copy. All copies always end up identical, whatever order the edits arrive in.
- **Runs on several servers.** People in one document can be connected to different ones. Kill a server and its people continue on another within a second.
- **Works offline.** Keep writing without a connection, or even close the tab. Your text is merged when you return.
- **Remembers everything.** The document is its list of changes, so you can replay how it was written, letter by letter, with a colour for each writer.
- **Has what a real editor needs.** Live cursors, comments that stay with their words, sharing by email or link, reading rights, search and personal undo.

![Replaying how a document was written](docs/history.png)

## Try it

You need JDK 21 to 24 and Node.js 22 or later:

```bash
./gradlew bootTestRun     # on Windows, double-click run-demo.bat
```

This starts three servers, a load balancer and a temporary database. Open http://localhost:8090 and sign in as `eshwar@example.com`, and in a private window as `akhilesh@example.com`. The password is `demo-password`.

A short tour starts the first time you open the app. The handbook at http://localhost:8090/handbook explains every feature, with steps and pictures.

**To see what makes it special:** open "How we built the boat" in both windows and write in both. Then open **Connection** and

1. crash the server you are connected to, and keep typing,
2. switch on **Work offline**, write something in both windows, and switch it off again,
3. send in 30 robots, and see that all copies are identical afterwards.

## How it works

```mermaid
flowchart LR
    A([Browser<br/>own copy]) <-->|WebSocket| LB{{Load balancer}}
    B([Browser<br/>own copy]) <-->|WebSocket| LB
    LB <--> S1[Server 1<br/>one room per document]
    LB <--> S2[Server 2<br/>one room per document]
    S1 & S2 -->|1. append changes| DB[(PostgreSQL<br/>change log)]
    S1 & S2 <-->|2. there is something new| R[[Redis or<br/>PostgreSQL signals]]
    DB -->|3. read what is new| S1 & S2
```

1. A key press changes the browser's own copy at once and is sent as an operation, such as "insert *a* after character 81 of tab 4".
2. The server checks it, gives it the next number in the document's log and saves it. Only then does it send it to everybody, including the writer, for whom this is the receipt.
3. The other servers get a signal, read the log and tell their own people.
4. Every browser merges the operation into its copy. The merging rules guarantee the same result everywhere.

The full story, with the alternatives that were considered, is in [docs/DESIGN.md](docs/DESIGN.md).

```text
src/main/java/com/eshwarakhilesh/deckle
├── text        the merging algorithm (start with SharedText)
├── live        connections, rooms, the change log, signals between servers
├── documents   library, sharing, comments, history
├── accounts    sign-in and security rules
└── shared      errors
web/src
├── engine      the same algorithm for the browser, and its link to the editor
├── live        the session: sending, reconnecting, working offline
├── pages, ui   the React app
src/test/.../lab   the demo: cluster, load balancer, robots
```

## Run it with Docker

```bash
cp .env.example .env      # then choose a password
docker compose up --build
```

nginx, three servers, Redis and PostgreSQL start, and Deckle is at http://localhost:8080.

| Variable | Default | Meaning |
|---|---|---|
| `DB_PASSWORD` | required | Database password |
| `DB_URL`, `DB_USERNAME` | `…localhost:5432/deckle`, `deckle` | Database address and user |
| `BUS` | `postgres` | How servers signal each other; `redis` for many people |
| `REDIS_URL` | `redis://localhost:6379` | Used when `BUS` is `redis` |
| `SERVER_NAME` | host name | Must be different for each server |
| `DATABASE_URL` | none | Address, user and password in one, `postgresql://user:password@host/name`. Replaces the three others |
| `DB_SCHEMA` | none | With `DATABASE_URL`: a schema of its own, to share a database with other apps |
| `WEB_URLS` | none | If the page is hosted elsewhere: its addresses, separated by commas |
| `TICKET_SECRET` | random | Signs tickets for the live connection. Needed with `WEB_URLS` and several servers |
| `DEMO_ACCOUNTS` | `false` | Offers accounts that anybody may use, with fresh examples at every start |
| `MAX_DOCUMENT_SIZE` | `1000000` | Characters a document may hold |
| `COOKIE_SECURE` | `false` | Set to `true` when served over HTTPS |

`/actuator/prometheus` offers metrics, only to programs on the same machine. If your load balancer runs there too, let it block this address as [nginx.conf](nginx.conf) does.

## Put it on the internet

The page can live on Vercel, the server on Render and the database on Neon. All three have free plans:

1. **Neon:** create a project in Singapore and copy its connection string.
2. **Render:** choose *New*, then *Blueprint*, and pick this repository. [render.yaml](render.yaml) describes the server. Enter the connection string as `DATABASE_URL`.
3. **Vercel:** import this repository and set the *Root Directory* to `web`. [web/vercel.json](web/vercel.json) does the rest.

Requests go through Vercel, so the session cookie stays with the page. Vercel doesn't pass on WebSockets, so the live connection goes straight to the server, with a signed ticket that is valid for 30 seconds.

## Tests

```bash
./gradlew build
```

46 tests: 38 in Java and 8 in TypeScript. They start real servers with a real PostgreSQL and Redis, and nothing is mocked. Among them:

- 1,500 random editing sessions in which edits arrive in different orders
- 40 recorded sessions that Java and TypeScript must merge to the same result
- nine people typing while their server is killed: every word arrives exactly once
- all signals between servers lost: every change still arrives
- repeated, forged and malformed messages, and rights that change while somebody is writing

## Measured

Three servers, the database, the load balancer and all robots shared one machine with two processor cores. Each robot types about twelve letters per second. "Seen by all" means that the last robot has merged the change.

| Robots in one document | Changes per second | Half seen by all within | 99% within |
|---|---|---|---|
| 20 | 240 | 24 ms | 41 ms |
| 50 | 590 | 111 ms | 291 ms |
| 100 | 1,140 | 4 s | 8 s |

With 100 robots the machine was fully busy, mostly with being the robots. All copies were identical and no change was lost in any run.

## Known limits

- Formatting belongs to letters. Text that somebody inserts into a word while another person makes it bold stays normal.
- Deleted letters leave a small marker behind, so a document can hold about a million letters over its life.
- No pictures or tables.
- To open a document you need a connection. Only an open one keeps working offline.

## License

MIT, see [LICENSE](LICENSE). The editor surface is [Quill](https://quilljs.com) (BSD). The fonts Literata and Hanken Grotesk are under the SIL Open Font License.
