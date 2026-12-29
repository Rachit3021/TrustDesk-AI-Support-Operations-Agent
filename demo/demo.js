'use strict';

/*
 * Only for the online demo on GitHub Pages, which has no Java and no database behind it. This file answers the page's
 * calls from recording.json, which demo/record.mjs took from the real app. The page itself (app.js) is unchanged.
 * It decides nothing new: it only remembers which recorded step each ticket has reached. The real rules are in Java.
 */
{
  // The public demo tokens from the README. In the demo they only choose which of the two people you are.
  const PEOPLE = [['Enter as agent', 'demo-agent-token-0001'], ['Enter as manager', 'demo-manager-token-0001']];

  // Signing out clears sessionStorage and reloads, and the agent's request must still be there for the manager.
  // So the demo's progress is in localStorage. It never holds a token.
  const PROGRESS = 'trustdesk.demo';
  const realFetch = window.fetch.bind(window);
  const recording = realFetch('recording.json').then((r) => {
    if (!r.ok) throw new Error(`recording.json: ${r.status}`);
    return r.json();
  });
  recording.catch(() => {}); // each call reports it

  const load = () => JSON.parse(localStorage.getItem(PROGRESS) || '{"stage":{},"actions":[],"evaluated":false}');
  const save = (progress) => localStorage.setItem(PROGRESS, JSON.stringify(progress));

  const ok = (body, status = 200) => ({ status, type: 'application/json', body });
  const problem = (status, title, detail) => ({ status, type: 'application/problem+json', body: { status, title, detail } });

  /** The recorded action at this step, with this visitor's names, reasons and times. */
  function toAction(saved, rec) {
    const recorded = rec.tickets[saved.ticket_id].tools[saved.tool_name][saved.status].action;
    const { reason, idempotency_key } = saved.request;
    const action = { ...recorded, ...saved.request, payload: { ...recorded.payload, reason, idempotency_key } };
    if (recorded.approval) action.approval = { ...recorded.approval, ...saved.approval };
    if (recorded.cancellation) action.cancellation = { ...recorded.cancellation, ...saved.cancellation };
    return recorded.executed_by ? { ...action, ...saved.execution } : action;
  }

  function ticketRow(id, rec, progress) {
    const ticket = rec.tickets[id];
    const last = progress.actions.filter((a) => a.ticket_id === id).at(-1);
    return last ? ticket.tools[last.tool_name][last.status].row : ticket[progress.stage[id] || 'start'].row;
  }

  function answer(method, path, body, user, rec) {
    const progress = load();
    const [, , kind, id, verb] = path.split('/').map(decodeURIComponent);
    const now = new Date().toISOString();

    if (path === '/api/me') return ok(user);
    if (path === '/api/tickets') return ok(rec.order.map((t) => ticketRow(t, rec, progress)));

    if (kind === 'tickets' && Object.hasOwn(rec.tickets, id)) {
      const ticket = rec.tickets[id];
      const stage = progress.stage[id] || 'start';
      if (method === 'GET' && !verb) return ok(ticket.detail);
      if (verb === 'agent-runs') return ok(ticket[stage].runs);
      if (verb === 'tool-actions') return ok(progress.actions.filter((a) => a.ticket_id === id).map((a) => toAction(a, rec)).reverse());
      const next = { triage: 'triaged', 'draft-reply': 'drafted' }[verb];
      if (verb === 'draft-reply' && stage === 'start') return ticket.draftTooEarly;
      if (stage === next || stage === 'drafted') {
        return problem(409, 'Already done in this demo', 'The online demo has one recorded answer for each step. Press “Start again” at the top to repeat it.');
      }
      progress.stage[id] = next;
      save(progress);
      return verb === 'triage' ? ticket.triageAnswer : ticket.draftAnswer;
    }

    if (path === '/api/tool-actions' && method === 'POST') {
      const again = progress.actions.find((a) => a.request.idempotency_key === body.idempotency_key);
      if (again) return ok(toAction(again, rec));
      const steps = rec.tickets[body.ticket_id]?.tools[body.tool_name];
      if (!steps) return problem(409, 'Not recorded', 'This action is not part of the online demo.');
      if (!body.reason?.trim()) return problem(400, 'Reason needed', 'Say why this action is needed.');
      const last = progress.actions.filter((a) => a.ticket_id === body.ticket_id).at(-1);
      if (last && !['rejected', 'cancelled'].includes(last.status)) return steps.busyOrder;
      const saved = { ticket_id: body.ticket_id, tool_name: body.tool_name, status: 'approval_required',
        request: { action_id: crypto.randomUUID(), reason: body.reason.trim(), idempotency_key: body.idempotency_key,
          requested_by: user.name, requested_at: now } };
      progress.actions.push(saved);
      save(progress);
      return ok(toAction(saved, rec), 201);
    }

    if (kind === 'tool-actions' && method === 'POST') {
      const saved = progress.actions.find((a) => a.request.action_id === id);
      const [from, to] = { approve: ['approval_required', 'approved'], reject: ['approval_required', 'rejected'],
        cancel: ['approved', 'cancelled'], execute: ['approved', 'executed'] }[verb] || [];
      if (!saved || !to) return problem(404, 'Not Found', 'No such action in this demo.');
      if (saved.status !== from) return problem(409, 'Conflict', `This action is already ${saved.status}.`);
      if (verb !== 'execute') {
        if (user.role !== 'manager' || (verb !== 'cancel' && saved.request.requested_by === user.name)) {
          return problem(403, 'Forbidden', 'Only a manager who did not request the action can decide.');
        }
        if (!body?.reason?.trim()) return problem(400, 'Reason needed', 'Give a reason for this decision.');
      }
      const reason = body?.reason?.trim();
      if (verb === 'cancel') saved.cancellation = { cancelled_by: user.name, cancelled_at: now, reason };
      else if (verb === 'execute') saved.execution = { executed_by: user.name, executed_at: now };
      else saved.approval = { reviewer: user.name, decided_at: now, reason };
      saved.status = to;
      save(progress);
      return ok(toAction(saved, rec));
    }

    if (kind === 'agent-runs' && Object.hasOwn(rec.runs, id)) return ok(rec.runs[id]);
    if (kind === 'documents' && Object.hasOwn(rec.documents, id)) return ok(rec.documents[id]);
    if (kind === 'eval-runs') {
      if (method === 'POST') {
        progress.evaluated = true;
        save(progress);
        return rec.evaluation.started;
      }
      if (id === 'latest' && !progress.evaluated) return rec.noEvalYet;
      return verb === 'report' ? rec.evaluation.report : ok(rec.evaluation.run);
    }
    return problem(404, 'Not Found', 'This is not part of the online demo.');
  }

  /** The page calls fetch as always. Nothing leaves the browser, also not what is typed in the token box. */
  window.fetch = async (path, { method = 'GET', headers = {}, body } = {}) => {
    const rec = await recording;
    await new Promise((done) => setTimeout(done, method === 'GET' ? 0 : 350)); // long enough to see “Running triage…”
    const token = (headers.Authorization || '').replace('Bearer ', '');
    const user = Object.hasOwn(rec.users, token) ? rec.users[token] : null;
    const { status, type, body: data } = user ? answer(method, path, body && JSON.parse(body), user, rec) : rec.unauthorized;
    return new Response(type.includes('json') ? JSON.stringify(data) : data, { status, headers: { 'Content-Type': type } });
  };

  // ---- the banner and the two sign-in buttons are in the page already; build.mjs adds them
  const buttons = document.querySelectorAll('.demo-enter button');
  PEOPLE.forEach(([label, token], i) => {
    buttons[i].textContent = label;
    buttons[i].addEventListener('click', () => {
      document.getElementById('token').value = token;
      document.getElementById('login-form').requestSubmit();
    });
  });
  document.getElementById('demo-reset').addEventListener('click', () => {
    localStorage.removeItem(PROGRESS);
    location.hash = '#/tickets';
    location.reload();
  });
}
