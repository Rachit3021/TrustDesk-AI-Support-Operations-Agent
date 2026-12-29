/*
 * Records the real app's answers for the online demo. GitHub Pages can only host files, so the page there replays
 * this recording instead of calling Java and PostgreSQL.
 *
 *   node demo/record.mjs http://localhost:8081 target/site/recording.json
 *
 * It creates and executes actions, so it needs a throwaway database and stops if any ticket was already worked on.
 */
import { mkdirSync, writeFileSync } from 'node:fs';
import { randomUUID } from 'node:crypto';
import { dirname } from 'node:path';

const [base, output] = process.argv.slice(2);
if (!base || !output) throw new Error('Usage: node demo/record.mjs <app address> <output file>');

// The public demo tokens from the README.
const TOKENS = { agent: 'demo-agent-token-0001', manager: 'demo-manager-token-0001' };
const REQUESTABLE = ['create_replacement_order', 'start_refund_review'];

/** One call. Stops the recording when the answer is not the expected one, so a broken demo is never published. */
async function call(who, method, path, expected = 200, body) {
  const response = await fetch(base + path, {
    method,
    headers: { Authorization: `Bearer ${TOKENS[who]}`, ...(body && { 'Content-Type': 'application/json' }) },
    body: body && JSON.stringify(body),
  });
  const text = await response.text();
  if (response.status !== expected) throw new Error(`${method} ${path}: ${response.status}, expected ${expected}. ${text}`);
  const type = response.headers.get('Content-Type') || '';
  return { status: response.status, type, body: type.includes('json') ? JSON.parse(text) : text };
}
const get = async (path) => (await call('agent', 'GET', path)).body;
const row = async (id) => (await get('/api/tickets')).find((t) => t.ticket_id === id);

const tickets = await get('/api/tickets');
if (tickets.some((t) => t.stage !== 'needs_triage')) {
  throw new Error('This database was already used. Record from a new, empty one: recording creates and executes actions.');
}

const recording = { users: {}, order: tickets.map((t) => t.ticket_id), tickets: {}, runs: {}, documents: {} };
for (const who of ['agent', 'manager']) recording.users[TOKENS[who]] = (await call(who, 'GET', '/api/me')).body;
recording.unauthorized = await call('nobody', 'GET', '/api/me', 401);
recording.noEvalYet = await call('agent', 'GET', '/api/eval-runs/latest', 404);

/** What the page reads for one ticket at this moment. */
async function snapshot(id) {
  const path = `/api/tickets/${id}`;
  return { row: await row(id), runs: await get(`${path}/agent-runs`) };
}

for (const id of recording.order) {
  const path = `/api/tickets/${id}`;
  const t = recording.tickets[id] = { detail: await get(path), start: await snapshot(id), tools: {} };
  t.draftTooEarly = await call('agent', 'POST', `${path}/draft-reply`, 409);
  t.triageAnswer = await call('agent', 'POST', `${path}/triage`);
  t.triaged = await snapshot(id);
  t.draftAnswer = await call('agent', 'POST', `${path}/draft-reply`);
  t.drafted = await snapshot(id);

  for (const { run } of t.drafted.runs) recording.runs[run.run_id] = await get(`/api/agent-runs/${run.run_id}`);

  const suggested = t.drafted.runs.find((r) => r.draft).draft.recommended_actions
    .map((a) => a.tool_name).filter((name) => REQUESTABLE.includes(name));
  // An executed action blocks its order for good, so a second action could not be recorded after it
  if (suggested.length > 1) throw new Error(`${id} suggests ${suggested.length} actions. The recorder supports one for each ticket.`);
  for (const tool of suggested) {
    const seen = t.tools[tool] = {};
    const request = (status) => call('agent', 'POST', '/api/tool-actions', status,
      { ticket_id: id, tool_name: tool, reason: 'Recorded for the demo', idempotency_key: `demo-${randomUUID()}` });
    const keep = async (answer) => {
      seen[answer.body.status] = { action: answer.body, row: await row(id) };
      return answer.body.action_id;
    };
    const step = async (actionId, verb) => keep(await call('manager', 'POST', `/api/tool-actions/${actionId}/${verb}`, 200,
      verb === 'execute' ? undefined : { reason: 'Recorded for the demo' }));

    await step(await keep(await request(201)), 'reject');
    const cancelled = await keep(await request(201));
    await step(cancelled, 'approve');
    await step(cancelled, 'cancel');
    const executed = await keep(await request(201));
    await step(executed, 'approve');
    seen.busyOrder = await request(409);
    await step(executed, 'execute');
  }
}

const started = await call('agent', 'POST', '/api/eval-runs', 202);
const evalPath = `/api/eval-runs/${started.body.eval_run_id}`;
let run = await get(evalPath);
for (let i = 0; run.status === 'running' && i < 60; i++) {
  await new Promise((done) => setTimeout(done, 1000));
  run = await get(evalPath);
}
if (run.status === 'running' || run.status === 'failed') throw new Error(`The evaluation ended as ${run.status}`);
recording.evaluation = { started, run, report: await call('agent', 'GET', `${evalPath}/report`) };

// Every policy document a draft can cite or a trace can show, trusted ones only (the API refuses the others).
const ids = new Set(JSON.stringify(recording).match(/KB-[A-Z]+(?:-[A-Z]+)*-\d+/g));
for (const id of ids) {
  const response = await fetch(`${base}/api/documents/${id}`, { headers: { Authorization: `Bearer ${TOKENS.agent}` } });
  if (response.ok) recording.documents[id] = await response.json();
  else if (response.status !== 404) throw new Error(`Document ${id}: ${response.status}`);
}

mkdirSync(dirname(output), { recursive: true });
writeFileSync(output, JSON.stringify(recording));
console.log(`Recorded ${recording.order.length} tickets, ${Object.keys(recording.runs).length} traces, `
  + `${Object.keys(recording.documents).length} documents and one evaluation.`);
