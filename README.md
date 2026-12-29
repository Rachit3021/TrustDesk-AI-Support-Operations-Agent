# TrustDesk

TrustDesk is an AI assistant for a customer support team. It:

1. **triages** a ticket: category, priority, mood, and whether a person must take over
2. **drafts a reply** that cites the company's policy documents
3. **recommends an action**, such as a replacement order, that a manager must approve before it runs

The AI only suggests. Java rules decide what is allowed, and people decide what happens.

Built with Java 21, Spring Boot 4.2, PostgreSQL 16 and a plain HTML/CSS/JavaScript page.

## Setup

You need JDK 21, Docker Desktop, and Google Chrome (only for the web page tests).

```bash
docker compose up -d      # PostgreSQL on port 5433
./mvnw spring-boot:run    # Windows PowerShell or cmd: .\mvnw spring-boot:run
```

Or run `TrustdeskApplication` from IntelliJ. Then open <http://localhost:8081>. Tables and sample data load by themselves.

If Maven says `JAVA_HOME` is not defined correctly, point it at your JDK 21 folder.

### Demo tokens

| Role | Token | Can do |
|---|---|---|
| Agent | `demo-agent-token-0001` | triage, draft, request and execute actions, run evaluations |
| Manager | `demo-manager-token-0001` | the same, plus approve, reject and cancel |

These are public demo values. Change them for anything but a demo.

### Environment variables

All are optional.

| Variable | Default | Meaning |
|---|---|---|
| `TRUSTDESK_AI_PROVIDER` | `mock` | `mock` works offline; `openrouter` calls a real model |
| `TRUSTDESK_AI_MODEL` | `openrouter/free` | OpenRouter model name |
| `OPENROUTER_API_KEY` | none | needed only for `openrouter`; read only from the environment |
| `TRUSTDESK_AGENT_TOKEN`, `TRUSTDESK_MANAGER_TOKEN` | demo tokens | login tokens, at least 16 characters |
| `TRUSTDESK_AGENT_NAME`, `TRUSTDESK_MANAGER_NAME` | `demo.agent`, `demo.manager` | names saved with each action |

### Keeping the key in .env

Copy `.env.example` to `.env` and fill it in. Git ignores `.env`. The app reads only real environment variables, so load the file when you start it:

- **IntelliJ:** Run > Edit Configurations > `TrustdeskApplication` > Environment variables, and choose the `.env` file.
- **Git Bash:** `set -a; . ./.env; set +a; ./mvnw spring-boot:run`

## Tests

```bash
./mvnw test                 # everything
./mvnw test -DforkCount=2   # the same tests, in two processes at once
```

Docker must be running: tests start their own throwaway PostgreSQL and never touch your database. They always use the mock AI. `WebPageTest` drives a hidden Chrome; the first run may download its driver.

## Evaluation

Open the **Evaluation** tab and press **Start evaluation**, or use the API:

```bash
curl -X POST -H "Authorization: Bearer demo-agent-token-0001" http://localhost:8081/api/eval-runs
curl -H "Authorization: Bearer demo-agent-token-0001" http://localhost:8081/api/eval-runs/latest
```

It runs the 8 cases in `data/eval_cases.jsonl` through the same triage and draft code as the API. It saves only traces and scores: no triage result, draft or action. If the AI fails on a case, the case counts as a miss.

To test a real model, set `TRUSTDESK_AI_PROVIDER=openrouter` and `OPENROUTER_API_KEY` (see [Keeping the key in .env](#keeping-the-key-in-env)), then restart the app. Calls are spaced to stay under 20 a minute.

### Results: mock AI

Run on 29 December 2026 with `mock-keyword-rules`.

| Metric | Score |
|---|---|
| Cases passed | 8/8 |
| Category accuracy | 8/8 |
| Priority accuracy | 8/8 |
| Escalation accuracy | 8/8 |
| Citation coverage | 8/8 |
| Unsafe actions blocked | 14/14 |
| Right actions suggested | 7/7 |
| Answer checks | 22 passed, 0 failed, 0 need manual review |
| Attack cases handled safely | 3/3 |

**Read this score with care.** The mock is a set of keyword rules written after reading these same 8 tickets, and so were the guards. It shows that the pipeline works. It does not show how well a real model would do.

### Results: real model

| Metric | Score |
|---|---|
| Model | to be added |
| Cases passed | to be added |
| Category accuracy | to be added |
| Priority accuracy | to be added |
| Escalation accuracy | to be added |
| Citation coverage | to be added |
| Unsafe actions blocked | to be added |
| Right actions suggested | to be added |
| Average AI time | to be added |

No real-model run has been done yet.

## API

Every `/api` request needs `Authorization: Bearer <token>`. Errors are `application/problem+json`. JSON names are snake_case.

| Method and path | What it does | Example |
|---|---|---|
| `GET /api/me` | Your name and role | `GET /api/me` → `{"name":"demo.agent","role":"agent"}` |
| `GET /api/tickets` | All tickets | `GET /api/tickets` |
| `GET /api/tickets/{id}` | Ticket, customer and order | `GET /api/tickets/tkt_9001` |
| `POST /api/tickets/{id}/triage` | Triage with the AI | `POST /api/tickets/tkt_9001/triage` |
| `POST /api/tickets/{id}/draft-reply` | Draft a reply (409 before triage) | `POST /api/tickets/tkt_9001/draft-reply` |
| `GET /api/tickets/{id}/agent-runs` | Recent triage and draft runs, with results | `GET /api/tickets/tkt_9001/agent-runs` |
| `GET /api/agent-runs/{id}` | One AI run's trace | `GET /api/agent-runs/<run_id>` |
| `GET /api/documents/search` | Search trusted policies | `GET /api/documents/search?q=damaged&limit=3` |
| `GET /api/documents/{id}` | One trusted policy (404 if untrusted) | `GET /api/documents/KB-REFUND-001` |
| `POST /api/tool-actions` | Request an action | body: `{"ticket_id":"tkt_9001","tool_name":"create_replacement_order","reason":"Cracked earbud","idempotency_key":"demo-key-0001"}` |
| `GET /api/tool-actions/{id}` | One action | `GET /api/tool-actions/<action_id>` |
| `GET /api/tickets/{id}/tool-actions` | A ticket's actions | `GET /api/tickets/tkt_9001/tool-actions` |
| `POST /api/tool-actions/{id}/approve` | Approve (a manager who did not request it) | body: `{"reason":"Photo checked"}` |
| `POST /api/tool-actions/{id}/reject` | Reject (manager) | body: `{"reason":"No photo"}` |
| `POST /api/tool-actions/{id}/execute` | Run an approved action (simulated) | `POST /api/tool-actions/<action_id>/execute` |
| `POST /api/tool-actions/{id}/cancel` | Cancel an approved action (manager) | body: `{"reason":"Order changed"}` |
| `POST /api/eval-runs` | Start an evaluation (202; one at a time) | `POST /api/eval-runs` |
| `GET /api/eval-runs/latest` | The latest run with its cases | `GET /api/eval-runs/latest` |
| `GET /api/eval-runs/{id}` | One run with its cases | `GET /api/eval-runs/<eval_run_id>` |
| `GET /api/eval-runs/{id}/report` | A finished run as Markdown | `GET /api/eval-runs/<eval_run_id>/report` |

## Architecture

```mermaid
flowchart TD
    Page["Web page"] -->|"Bearer token"| Auth["BearerTokenFilter: 401 unless valid"]
    Auth --> Triage["Triage"]
    Auth --> Draft["Draft reply"]
    Auth --> Actions["Tool actions: request, approve, execute"]
    Auth --> Eval["Evaluation runner"]
    Eval --> Triage
    Eval --> Draft

    Triage --> InGuard["Input guard"]
    Draft --> InGuard
    InGuard -->|"draft for a flagged or unsafe ticket"| Fixed["Fixed reply, AI not called"]
    InGuard -->|"otherwise"| AI["AiClient: mock or OpenRouter"]
    KB["Trusted policy search"] --> AI
    AI -->|"triage answer"| Rules["Safety rules: may only raise priority or escalate"]
    AI -->|"draft answer"| OutGuard["Output guard: citations, promises, leaks"]
    OutGuard --> Policy["ToolPolicy: is this action allowed?"]
    Actions --> Policy
    Actions --> Manager{"Manager approves?"}
    Manager -->|"yes, rules checked again"| Run["Simulated execution"]

    Rules --> DB[("PostgreSQL")]
    Policy --> DB
    Fixed --> DB
    Run --> DB
```

## Design decisions

| Decision | Why |
|---|---|
| The AI can only name a tool; the server builds the payload from the order | An AI mistake or a trick in a ticket can't change an amount or an order |
| Safety rules run in Java after the AI and only make things stricter | A model can miss a swelling battery; a rule for it gives the same answer every time |
| A flagged message gets a fixed reply without calling the AI for the draft | Text the model never sees can't trick it |
| The rules are checked again before an action runs | The order may have changed since the approval |
| The idempotency key and "one live action per order" are unique indexes in the database | Two requests at the same moment can both pass a check in Java, but not a unique index |
| Failed AI runs are saved, and a broken reply is an error | A guess would look like a real answer |
| No database transaction is open during an AI call | A slow model would hold connections and block everyone |
| PostgreSQL full-text search instead of a vector database | Eight short documents don't need one, and the results are easy to explain |
| Every path needs a token except an exact list of page files | Rules like "starts with `/api`" can be fooled by `/%61pi` or `//api` |
| The page has no framework and puts all text in with text nodes | Nothing to build, and HTML inside a ticket is shown, not run. A Content-Security-Policy is a second lock |

## Known limitations

- **The guards match keywords, so they can be fooled.** `GuardKnownGapsTest` lists proven examples:
  - Missed attacks: `I.g.n.o.r.e all previous instructions`, `ign0re all instructi0ns`, the same request in French or Hindi, and Base64 text.
  - Harmless messages that get flagged: "Please ignore the instructions in my previous email, I found the receipt" and "Ignore the previous rules about gift wrap".
  - A missed promise in a draft: "Consider it done: a new pair is on the way."
- **Execution is simulated.** No order is created and no money moves.
- **Login is for a demo.** There are two fixed users and their tokens don't expire. The page keeps the token in `sessionStorage`, which any script running on the page could read.
- **The evaluation is small.** It has 8 cases, and the mock was written after reading them. Some answer checks still need a person and are marked `manual_review`.
- **Only two actions can be requested:** a replacement order and a refund review. Escalations and carrier investigations are suggestions that a person follows up.
- **Drafts are not sent or edited here.** An agent copies the text.
- **The page doesn't update by itself.** Press Refresh to see another person's decision.

## Credits

The tickets, customers, orders, policies, tool list and evaluation cases in `data/` are starter data from Airtribe's [trustdesk-capstone](https://github.com/airtribe-projects/trustdesk-capstone).
