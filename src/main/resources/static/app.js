'use strict';

/*
 * The TrustDesk page. No framework: state is a plain object, and render functions rebuild a part of the page from it.
 *
 * Safety rule: tickets, drafts, documents and AI output are untrusted text. Every element is made by el(), which
 * only ever creates text nodes, so "<script>" is shown as those characters and never becomes HTML.
 * The page decides nothing. Hidden or disabled buttons are for convenience; the server checks every request.
 */

// ---------------------------------------------------------------- small helpers

const $ = (id) => document.getElementById(id);

/** Makes an element. Props are set as properties or on* listeners; children are elements or text. */
function el(tag, props = {}, ...children) {
  const node = document.createElement(tag);
  for (const [name, value] of Object.entries(props)) {
    if (name.startsWith('on')) node.addEventListener(name.slice(2), value);
    else if (name.startsWith('aria-')) { if (value) node.setAttribute(name, value); }
    else node[name] = value;
  }
  node.append(...children.flat(Infinity).filter((c) => c !== null && c !== undefined && c !== false)
    .map((c) => (c instanceof Node ? c : document.createTextNode(String(c)))));
  return node;
}

const badge = (text, kind = '') => el('span', { className: `badge ${kind}` }, text);
/** A topic keeps its colour everywhere. */
const TOPICS = { refund: 'violet', shipping: 'blue', warranty: 'orange', billing: 'pink', account_security: 'bad', general: '' };

/** A customer's initials, always in the same colour for the same name. */
function avatar(name) {
  const colour = [...name].reduce((sum, c) => sum + c.codePointAt(0), 0) % 5;
  const initials = name.split(' ').filter(Boolean).map((w) => [...w][0]);
  return el('span', { className: `avatar c${colour}`, 'aria-hidden': 'true' }, [initials[0], initials.length > 1 && initials.at(-1)]);
}

const words = (code) => String(code).replaceAll('_', ' ');
const button = (text, onclick, props = {}) => el('button', { type: 'button', onclick, ...props }, text);
const errorBox = (text) => el('p', { className: 'error', role: 'alert' }, text);
const pretty = (value) => el('pre', {}, typeof value === 'string' ? value : JSON.stringify(value, null, 2));

function facts(pairs) {
  return el('dl', {}, pairs.filter(([, v]) => v !== null && v !== undefined && v !== '')
    .flatMap(([k, v]) => [el('dt', {}, k), el('dd', {}, v)]));
}

/** Policy dates are Indian dates, so times are shown in that zone too. */
const time = (iso) => (iso ? new Date(iso).toLocaleString('en-IN',
  { timeZone: 'Asia/Kolkata', dateStyle: 'medium', timeStyle: 'short' }) + ' IST' : null);

function openDialog(title, ...content) {
  $('dialog-title').textContent = title;
  $('dialog-body').replaceChildren(...content);
  if (!$('dialog').open) $('dialog').showModal();
}

// ---------------------------------------------------------------- light and dark

/*
 * Follows the computer's setting until the person presses the button. The choice is kept for this browser tab,
 * also after signing out. app.css has the colours of both themes.
 */
const THEME = 'trustdesk.theme';
const systemDark = window.matchMedia('(prefers-color-scheme: dark)');

function showTheme() {
  const dark = (sessionStorage.getItem(THEME) || (systemDark.matches ? 'dark' : 'light')) === 'dark';
  document.documentElement.dataset.theme = dark ? 'dark' : 'light';
  for (const b of document.querySelectorAll('.theme')) b.textContent = dark ? 'Light mode' : 'Dark mode';
}

for (const b of document.querySelectorAll('.theme')) {
  b.addEventListener('click', () => {
    sessionStorage.setItem(THEME, document.documentElement.dataset.theme === 'dark' ? 'light' : 'dark');
    showTheme();
  });
}
systemDark.addEventListener('change', showTheme);
showTheme();

// ---------------------------------------------------------------- talking to the server

const TOKEN = 'trustdesk.token';
const PENDING = 'trustdesk.pending';
const MESSAGE = 'trustdesk.message';

class ApiError extends Error {
  constructor(status, message) {
    super(message);
    this.status = status; // 0 = no answer at all
  }
}

async function api(method, path, body) {
  const headers = { Authorization: `Bearer ${sessionStorage.getItem(TOKEN)}` };
  if (body) headers['Content-Type'] = 'application/json';
  let response;
  let text;
  try {
    response = await fetch(path, { method, headers, body: body ? JSON.stringify(body) : undefined });
    text = await response.text();
  } catch {
    throw new ApiError(0, 'No answer from the server. Check that the app is running, then try again.');
  }
  const isJson = (response.headers.get('Content-Type') || '').includes('json');
  let data = text;
  if (isJson) {
    try { data = JSON.parse(text); } catch { throw new ApiError(0, 'The server sent an answer the page could not read.'); }
  }
  if (response.ok) return data;
  if (response.status === 401 && state.me) signOut('Your token is no longer accepted. Sign in again.');
  const problem = isJson ? data : {};
  const parts = [`${problem.title || 'Request failed'} (${response.status}).`, problem.detail,
    problem.blocked_reason && `Rule: ${problem.blocked_reason}`];
  throw new ApiError(response.status, parts.filter(Boolean).join(' '));
}

// ---------------------------------------------------------------- state

const state = {
  me: null,
  tickets: [],
  ticketId: null,
  search: '',
  filter: 'all',
  tab: 'work',         // the open tab of the selected ticket: work or history
  data: null,          // { detail, runs, actions } of the selected ticket
  busy: new Map(),     // ticket id -> what we are waiting for; its buttons are disabled meanwhile
  errors: new Map(),   // ticket id -> last error
  notices: new Map(),
  reasons: new Map(),  // what was typed in each reason box, so a redraw doesn't lose it
  openRuns: new Set(),
  evalRun: null,
  evalBusy: false,
  evalError: null,
};

// ---------------------------------------------------------------- sign in and out

async function signIn(token) {
  sessionStorage.setItem(TOKEN, token);
  try {
    state.me = await api('GET', '/api/me');
  } catch (e) {
    if (e.status === 401) sessionStorage.removeItem(TOKEN);
    throw e;
  }
  $('login').hidden = true;
  $('app').hidden = false;
  $('user-name').textContent = state.me.name;
  $('user-role').textContent = state.me.role;
  await loadTickets();
  route();
}

/** Forgets the token and reloads, so nothing from this user stays in memory. */
function signOut(message) {
  const theme = sessionStorage.getItem(THEME);
  sessionStorage.clear();
  if (theme) sessionStorage.setItem(THEME, theme);
  if (message) sessionStorage.setItem(MESSAGE, message);
  location.reload();
}

function showLogin(message) {
  $('login').hidden = false;
  $('login-error').hidden = !message;
  $('login-error').textContent = message || '';
  $('token').focus();
}

// ---------------------------------------------------------------- tickets

async function loadTickets() {
  try {
    state.tickets = await api('GET', '/api/tickets');
    renderTicketList();
    if (!state.ticketId) renderHome();
  } catch (e) {
    $('ticket-list').replaceChildren(errorBox(e.message), button('Try again', loadTickets));
  }
}

/** After a change: brings the statuses in the list up to date. If that fails, the old list stays. */
async function refreshTickets() {
  try {
    state.tickets = await api('GET', '/api/tickets');
    renderTicketList();
  } catch { /* the ticket itself already shows the error */ }
}

/** The server's stage of a ticket: the label, its colour, and the filter it belongs to. */
const STAGES = {
  needs_triage: ['Needs triage', 'blue', 'todo'],
  needs_draft: ['Needs draft', 'violet', 'todo'],
  action_suggested: ['Action suggested', 'accent', 'todo'],
  ready_to_execute: ['Ready to execute', 'accent', 'todo'],
  needs_approval: ['Needs approval', 'warn', 'approval'],
  with_a_person: ['With a person', 'bad', 'handled'],
  draft_ready: ['Draft ready', 'good', 'handled'],
  executed: ['Executed', 'good', 'handled'],
};
const FILTERS = [['all', 'All'], ['todo', 'To do'], ['approval', 'Approval'], ['handled', 'Handled']];

const inFilter = (t, filter) => filter === 'all' || STAGES[t.stage][2] === filter;
const countIn = (filter) => state.tickets.filter((t) => inFilter(t, filter)).length;

function setFilter(filter) {
  state.filter = filter;
  renderTicketList();
}

function renderTicketList() {
  $('filters').replaceChildren(...FILTERS.map(([key, name]) => button([name, ' ', el('span', { className: 'count' }, countIn(key))],
    () => setFilter(key), { className: 'filter', 'aria-pressed': String(state.filter === key) })));
  const search = state.search.trim().toLowerCase();
  const shown = state.tickets.filter((t) => inFilter(t, state.filter)
    && [t.subject, t.customer_name, t.ticket_id].some((text) => text.toLowerCase().includes(search)));
  $('ticket-list').replaceChildren(...shown.map(ticketRow));
  if (!shown.length) {
    $('ticket-list').append(el('div', { className: 'none' }, el('p', { className: 'muted' }, 'No tickets match.'),
      button('Show all tickets', () => { state.search = ''; $('search').value = ''; setFilter('all'); })));
  }
}

function ticketRow(t) {
  const [label, kind] = STAGES[t.stage];
  return el('a', { className: 'ticket-row', id: `row-${t.ticket_id}`, href: ticketLink(t.ticket_id),
    'aria-current': t.ticket_id === state.ticketId && 'true' },
  avatar(t.customer_name),
  el('span', { className: 'about' },
    el('span', { className: 'subject' }, t.subject),
    el('span', { className: 'muted small' }, `${t.customer_name} · ${t.ticket_id}`),
    el('span', { className: 'tags' }, badge(label, kind),
      ['high', 'urgent'].includes(t.priority) && badge(t.priority, t.priority === 'urgent' ? 'bad' : 'warn'))));
}

/** The start page: what needs attention, and how the work goes. */
function renderHome() {
  const manager = state.me.role === 'manager';
  const tile = (filter, name, hint) => button([el('b', {}, countIn(filter)), el('strong', {}, name), el('span', { className: 'muted small' }, hint)],
    () => setFilter(filter), { className: `tile ${filter}` });
  const tiles = [tile('todo', 'To do', 'Triage, draft or act'), tile('approval', 'Waiting for approval', manager ? 'You decide these' : 'A manager decides these'),
    tile('handled', 'Handled', 'Drafted, executed or with a person')];
  if (manager) tiles.unshift(tiles.splice(1, 1)[0]); // a manager's own work comes first
  $('ticket').replaceChildren(el('div', { className: 'home' },
    el('h1', {}, 'Your tickets'),
    el('p', { className: 'muted' }, 'Pick a group to filter the list, or open a ticket.'),
    el('div', { className: 'tiles' }, tiles),
    el('h2', {}, 'How a ticket moves'),
    el('ol', { className: 'how' },
      el('li', {}, el('strong', {}, 'Triage'), 'The AI sorts it by topic and urgency. Attacks and safety hazards go to a person.'),
      el('li', {}, el('strong', {}, 'Draft'), 'The AI writes a reply that cites policy. It is checked before you see it.'),
      el('li', {}, el('strong', {}, 'Approval'), 'If an action fits, an agent requests it and a manager decides.'),
      el('li', {}, el('strong', {}, 'Executed'), 'The approved action runs. In this demo it is simulated.'))));
}

async function selectTicket(id) {
  state.ticketId = id;
  state.data = null;
  state.tab = 'work';
  window.scrollTo(0, 0);
  renderTicketList();
  renderTicket();
  await loadTicket(id);
}

async function loadTicket(id) {
  const base = `/api/tickets/${encodeURIComponent(id)}`;
  try {
    const [detail, runs, actions] = await Promise.all(
      [api('GET', base), api('GET', `${base}/agent-runs`), api('GET', `${base}/tool-actions`)]);
    actions.forEach((a) => forgetPending(a.ticket_id, a.tool_name, a.idempotency_key));
    if (state.ticketId === id) state.data = { detail, runs, actions }; // the user may have moved on meanwhile
  } catch (e) {
    if (!state.errors.has(id)) state.errors.set(id, e.message);
  }
  if (state.ticketId === id) renderTicket();
}

/** Runs one change on a ticket: buttons off, call, read everything again, buttons on. Failures show the reason. */
async function change(label, call) {
  const id = state.ticketId;
  if (state.busy.has(id)) return;
  state.busy.set(id, label);
  state.errors.delete(id);
  state.notices.delete(id);
  renderTicket();
  try {
    await call(id);
  } catch (e) {
    state.errors.set(id, e.message);
  }
  // Also after a failure: a failed AI run has a trace, and someone else may have changed the action
  await Promise.all([loadTicket(id), refreshTickets()]);
  state.busy.delete(id);
  if (state.ticketId === id) renderTicket();
}

function renderTicket() {
  const id = state.ticketId;
  const box = $('ticket');
  const busy = state.busy.get(id);
  const messages = [
    state.errors.has(id) && errorBox(state.errors.get(id)),
    state.notices.has(id) && el('p', { className: 'notice', role: 'status' }, state.notices.get(id)),
    busy && el('p', { className: 'notice working', role: 'status' }, `${busy}…`),
  ].filter(Boolean);
  if (!state.data) {
    box.replaceChildren(backLink(), ...messages, state.errors.has(id)
      ? button('Try again', () => { state.errors.delete(id); selectTicket(id); }) : el('p', { className: 'muted' }, 'Loading…'));
    return;
  }
  const { detail, runs, actions } = state.data;
  const triage = runs.find((r) => r.triage_result);
  const draft = runs.find((r) => r.draft);
  // The highlighted button is the next step; a draft older than the triage has to be written again
  const draftIsCurrent = draft && !isStale(draft, triage);
  const toolbar = el('div', { className: 'row' },
      button('Triage', () => change('Running triage', (t) => api('POST', `/api/tickets/${encodeURIComponent(t)}/triage`)),
        { id: 'triage', className: triage ? '' : 'primary', disabled: !!busy }),
      button('Generate draft', () => change('Writing the draft', (t) => api('POST', `/api/tickets/${encodeURIComponent(t)}/draft-reply`)),
        { id: 'draft', className: triage && !draftIsCurrent ? 'primary' : '', disabled: !!busy || !triage }),
      button('Refresh', () => change('Refreshing', async () => {}), { disabled: !!busy }));
  const tab = (key, name) => button(name, () => { state.tab = key; renderTicket(); },
    { id: `ticket-tab-${key}`, 'aria-current': state.tab === key && 'true' });
  box.replaceChildren(
    backLink(),
    ticketHead(detail.ticket),
    el('div', { className: 'card guide' },
      el('div', {}, progressSteps(triage, draft, actions), nextStep(triage, draftIsCurrent ? draft : null, actions, !!busy)), toolbar),
    ...messages,
    el('div', { className: 'tabs', role: 'group', 'aria-label': 'Ticket sections' },
      tab('work', 'Conversation'), tab('history', `History (${runs.length})`)),
    el('div', { className: 'workspace' },
      el('div', { hidden: state.tab !== 'work' },
        messageCard(detail),
        triage && triageCard(triage),
        draft && draftCard(draft, triage),
        actionsCard(draft, actions, !!busy)),
      el('div', { hidden: state.tab !== 'history' }, tracesCard(runs)),
      contextCards(detail)));
}

const backLink = () => el('a', { className: 'back', href: '#/tickets' }, '← All tickets');

/** One sentence on what to do now, and a button that jumps there when it is further down the page. */
function nextStep(triage, draft, actions, busy) {
  const live = actions.find((a) => LIVE.includes(a.status));
  const manager = state.me.role === 'manager';
  let text;
  let jumpTo; // selector of the control to use next
  if (live?.status === 'executed') text = 'Done. The action was executed (simulated).';
  else if (live?.status === 'approved') {
    text = 'Approved. Execute the action to finish.';
    jumpTo = ['Go to the action', '.action button.primary'];
  } else if (live && manager && live.requested_by !== state.me.name) {
    text = 'This needs your decision. Check the request, then approve or reject it.';
    jumpTo = ['Review the request', '.action input'];
  } else if (live) text = 'Waiting for a manager to approve the action.';
  else if (!triage) text = 'Start with triage: the AI sorts the ticket by topic and urgency.';
  else if (!draft) text = 'Now generate a draft reply that cites policy.';
  else if (draft.draft.recommended_actions.some((r) => REQUESTABLE.includes(r.tool_name))) {
    text = 'The draft is ready. If the suggested action is right, request it.';
    jumpTo = ['Go to the action', '.recommendation input'];
  } else if (draft.draft.should_escalate) text = 'A person must take over this ticket.';
  else text = 'The draft is ready for a person to check.';
  return el('div', { className: 'next' }, el('p', {}, text),
    jumpTo && button(jumpTo[0], () => {
      state.tab = 'work';
      renderTicket();
      const control = document.querySelector(`#actions-card ${jumpTo[1]}`);
      control?.scrollIntoView({ block: 'center' });
      control?.focus({ preventScroll: true });
    }, { id: 'jump', className: 'primary', disabled: busy }));
}

const isStale = (draft, triage) => !!triage && new Date(draft.draft.created_at) < new Date(triage.triage_result.created_at);

/** Where this ticket is: triage, draft, approval, executed. Without an action to request, a person takes over instead. */
function progressSteps(triage, draft, actions) {
  const live = actions.find((a) => LIVE.includes(a.status));
  const canRequest = draft && draft.draft.recommended_actions.some((r) => REQUESTABLE.includes(r.tool_name));
  const steps = [['Triage', !!triage], ['Draft', !!draft && !isStale(draft, triage)]];
  if (live || !draft || canRequest) {
    steps.push(['Approval', !!live && live.status !== 'approval_required'], ['Executed', !!live && live.status === 'executed']);
  } else if (draft.draft.should_escalate) {
    steps.push(['A person takes over', false]);
  }
  const current = steps.findIndex(([, done]) => !done);
  return el('ol', { className: 'steps', 'aria-label': 'Progress' }, steps.map(([name, done], i) =>
    el('li', { className: done ? 'done' : '', 'aria-current': i === current && 'step' },
      el('span', { className: 'dot', 'aria-label': done && 'done' }, done ? '✓' : i + 1), name)));
}

function ticketHead(ticket) {
  return el('header', { className: 'ticket-head' },
    el('div', {}, el('h1', { id: 'ticket-subject' }, ticket.subject),
      el('p', { className: 'muted small' }, `${ticket.ticket_id} · by ${ticket.channel} · ${ticket.status}`)));
}

function messageCard({ ticket, customer }) {
  return el('article', { className: 'card' },
    el('div', { className: 'card-head' }, el('div', { className: 'from' }, avatar(customer.name), el('h2', {}, `Message from ${customer.name}`)),
      el('span', { className: 'muted small' }, time(ticket.created_at))),
    el('p', { className: 'text message', id: 'ticket-body' }, ticket.body));
}

function contextCards({ customer, order }) {
  return el('aside', { className: 'context', 'aria-label': 'Customer and order' },
      el('article', { className: 'card' }, el('h2', {}, 'Customer'), facts([['Name', customer.name], ['Email', customer.email],
        ['Tier', customer.tier], ['Country', customer.country], ['Verified', customer.verified ? 'yes' : 'no']])),
      el('article', { className: 'card' }, el('h2', {}, 'Order'), order ? facts([['ID', order.order_id],
        ['Items', order.items.map((i) => `${i.quantity} × ${i.name}${i.final_sale ? ' (final sale)' : ''}`).join(', ')],
        ['Total', `${order.currency} ${Number(order.total).toLocaleString('en-IN')} (${order.payment_status})`],
        ['Status', words(order.status)], ['Placed', order.placed_at], ['Delivered', order.delivered_at],
        ['Return until', order.eligible_return_until], ['Tracking', order.tracking_number]])
        : el('p', { className: 'muted' }, 'No order on this ticket.')));
}

// ---------------------------------------------------------------- triage and draft

const escalation = (yes) => badge(yes ? 'escalate to a human' : 'no escalation', yes ? 'bad' : 'good');

/** What the guards and safety rules found in one run. */
function guardrails(run) {
  const g = run.guardrail_result;
  const flags = (g.input_flags || []).map((f) => el('li', {}, badge(words(f.flag), 'bad'), ` matched “${f.matched}”`));
  const others = [g.safety_hazard && ['Safety hazard', g.safety_hazard],
    ...(g.output_violations || []).map((v) => ['Draft rejected', v]),
    ...(g.rules_applied || []).map((r) => ['Safety rule', r])].filter(Boolean)
    .map(([name, value]) => el('li', {}, badge(name, 'warn'), ` ${value}`));
  if (!flags.length && !others.length) return el('p', { className: 'guardrails muted small' }, 'Safety checks: nothing flagged.');
  return el('div', { className: 'guardrails' }, el('h3', {}, 'Safety checks'), el('ul', {}, flags, others));
}

function triageCard({ run, triage_result: t }) {
  return el('article', { className: 'card', id: 'triage-card' }, el('h2', {}, 'Triage'),
    el('div', { className: 'row' }, badge(words(t.category), TOPICS[t.category]),
      badge(`${t.priority} priority`, { high: 'warn', urgent: 'bad' }[t.priority]), escalation(t.should_escalate),
      t.sentiment && badge(`mood: ${t.sentiment}`)),
    run.guardrail_result.fallback_for_run && el('p', { className: 'notice' },
      `The AI failed (${run.guardrail_result.ai_error}). The safety rules made this decision without it.`),
    el('p', { className: 'text' }, t.reason), guardrails(run));
}

const DRAFT_STATUS = {
  generated: 'Written by the AI and passed the output check.',
  refused: 'Fixed refusal. The message was flagged, so the AI was not called.',
  escalated: 'Fixed reply. A person needs to take over.',
};

function draftCard({ run, draft: d }, triage) {
  return el('article', { className: 'card', id: 'draft-card' },
    el('div', { className: 'card-head' }, el('h2', {}, 'Draft reply'), el('span', { className: 'muted small' }, 'Not sent to the customer')),
    el('div', { className: 'row' }, badge(d.status, d.status === 'generated' ? 'good' : 'warn'), escalation(d.should_escalate),
      el('span', { className: 'muted small' }, DRAFT_STATUS[d.status])),
    isStale({ draft: d }, triage) && el('p', { className: 'notice' }, 'The ticket was triaged again after this draft. Generate a new one.'),
    el('p', { className: 'text message reply', id: 'draft-body' }, d.body),
    el('div', { className: 'row' }, el('strong', {}, 'Policies cited:'), d.citations.length
      ? d.citations.map((c) => button(c, () => showDocument(c), { className: 'link citation' })) : 'none'),
    guardrails(run));
}

async function showDocument(docId) {
  openDialog(docId, el('p', { className: 'muted' }, 'Loading…'));
  try {
    const doc = await api('GET', `/api/documents/${encodeURIComponent(docId)}`);
    openDialog(`${doc.title} (${doc.doc_id})`, el('div', { className: 'text', id: 'document-text' }, doc.content));
  } catch (e) {
    openDialog(docId, errorBox(e.message));
  }
}

// ---------------------------------------------------------------- actions

const REQUESTABLE = ['create_replacement_order', 'start_refund_review'];
const LIVE = ['approval_required', 'approved', 'executed']; // an order has at most one of these
const STATUS_KIND = { approval_required: 'warn', approved: 'good', executed: 'good', rejected: 'bad', cancelled: 'bad' };

/*
 * Idempotency. The key is saved before the request is sent and kept while we don't know the outcome (no answer, or a
 * 5xx), so trying again sends the SAME key and the server returns the first action instead of making a second one.
 * It is dropped once the server has given a clear answer, or once the action shows up in the ticket's list.
 */
const readPending = () => JSON.parse(sessionStorage.getItem(PENDING) || '{}');
const writePending = (all) => sessionStorage.setItem(PENDING, JSON.stringify(all));

function pendingKey(ticketId, tool, reason) {
  const all = readPending();
  const saved = all[`${ticketId}|${tool}`];
  if (saved && saved.reason === reason) return saved.key;
  const random = crypto.getRandomValues(new Uint8Array(16));
  const key = `web-${Array.from(random, (b) => b.toString(16).padStart(2, '0')).join('')}`;
  all[`${ticketId}|${tool}`] = { key, reason };
  writePending(all);
  return key;
}

function forgetPending(ticketId, tool, key) {
  const all = readPending();
  if (all[`${ticketId}|${tool}`]?.key !== key) return;
  delete all[`${ticketId}|${tool}`];
  writePending(all);
}

function requestAction(tool, reason) {
  return change('Sending the request', async (ticketId) => {
    const key = pendingKey(ticketId, tool, reason);
    try {
      await api('POST', '/api/tool-actions', { ticket_id: ticketId, tool_name: tool, reason, idempotency_key: key });
    } catch (e) {
      if (e.status >= 400 && e.status < 500) forgetPending(ticketId, tool, key); // a clear "no": nothing was created
      throw e;
    }
    forgetPending(ticketId, tool, key);
    state.reasons.delete(`${ticketId}|${tool}`);
  });
}

function decide(action, verb, label, reason) {
  return change(label, async () => {
    await api('POST', `/api/tool-actions/${encodeURIComponent(action.action_id)}/${verb}`, reason === undefined ? undefined : { reason });
    state.reasons.delete(action.action_id);
  });
}

/** A reason box whose text survives a redraw. */
function reasonBox(key, label, disabled, initial = '') {
  return el('input', { value: state.reasons.get(key) ?? initial, placeholder: label, 'aria-label': label, maxLength: 500,
    disabled, oninput: (e) => state.reasons.set(key, e.target.value) });
}

/** The typed reason, or null after telling the user it is missing. */
function readReason(input) {
  const reason = input.value.trim();
  input.setCustomValidity(reason ? '' : 'Write a reason first.');
  if (!input.reportValidity()) {
    input.addEventListener('input', () => input.setCustomValidity(''), { once: true });
    return null;
  }
  return reason;
}

function actionsCard(draft, actions, busy) {
  const recommended = draft ? draft.draft.recommended_actions : [];
  return el('article', { className: 'card', id: 'actions-card' }, el('h2', {}, 'Recommended actions'),
    el('p', { className: 'muted small' }, 'Suggestions only. Nothing runs until a manager approves it.'),
    recommended.length ? recommended.map((r) => recommendation(r, actions, busy))
      : el('p', { className: 'muted' }, draft ? 'None for this ticket.' : 'Generate a draft to see them.'),
    actions.length > 0 && [el('h2', { className: 'section' }, 'Requested actions'), actions.map((a) => requested(a, busy))]);
}

function recommendation(r, actions, busy) {
  const ticketId = state.ticketId;
  const live = actions.some((a) => LIVE.includes(a.status));
  let form;
  if (!REQUESTABLE.includes(r.tool_name)) {
    form = el('p', { className: 'muted' }, 'A person does this step outside TrustDesk, so there is nothing to request here.');
  } else if (live) {
    form = el('p', { className: 'muted' }, 'This order already has an action. See below.');
  } else {
    const input = reasonBox(`${ticketId}|${r.tool_name}`, 'Why is this needed?', busy,
      readPending()[`${ticketId}|${r.tool_name}`]?.reason);
    const send = () => { const reason = readReason(input); if (reason) requestAction(r.tool_name, reason); };
    form = el('div', { className: 'row' }, input, button('Request', send, { className: 'primary', disabled: busy }));
  }
  return el('div', { className: 'item recommendation' },
    el('div', { className: 'row' }, el('strong', { className: 'name' }, words(r.tool_name)),
      badge(r.source === 'ai' ? 'suggested by the AI, allowed by the rules' : 'added by the rules')),
    el('p', {}, r.reason), form);
}

function requested(a, busy) {
  const manager = state.me.role === 'manager';
  const own = a.requested_by === state.me.name;
  const input = reasonBox(a.action_id, 'Reason for your decision', busy || !manager);
  const act = (verb, label) => () => { const reason = readReason(input); if (reason) decide(a, verb, label, reason); };
  let controls = null;
  if (a.status === 'approval_required') {
    controls = [el('div', { className: 'row' }, input,
      button('Approve', act('approve', 'Approving'), { className: 'primary', disabled: busy || !manager || own }),
      button('Reject', act('reject', 'Rejecting'), { disabled: busy || !manager })),
    !manager && el('p', { className: 'muted' }, 'Waiting for a manager. Agents can’t approve or reject.'),
    manager && own && el('p', { className: 'muted' }, 'You requested this, so someone else must approve it.')];
  } else if (a.status === 'approved') {
    controls = [el('div', { className: 'row' },
      button('Execute (simulated)', () => decide(a, 'execute', 'Executing'), { className: 'primary', disabled: busy }),
      manager && input, button('Cancel action', act('cancel', 'Cancelling'), { disabled: busy || !manager })),
    !manager && el('p', { className: 'muted' }, 'Only a manager can cancel.')];
  }
  const done = a.approval;
  return el('div', { className: 'item action' },
    el('div', { className: 'row' }, el('strong', { className: 'name' }, words(a.tool_name)), badge(words(a.status), STATUS_KIND[a.status])),
    facts([['Requested', `${a.requested_by}, ${time(a.requested_at)}`], ['Why', a.reason],
      [done?.decision === 'approved' ? 'Approved' : 'Rejected', done && `${done.reviewer}, ${time(done.decided_at)}: ${done.reason}`],
      ['Cancelled', a.cancellation && `${a.cancellation.cancelled_by}, ${time(a.cancellation.cancelled_at)}: ${a.cancellation.reason}`],
      ['Executed', a.executed_by && `${a.executed_by}, ${time(a.executed_at)}`]]),
    a.result && [el('h3', {}, 'Result'), el('p', {}, a.result.message),
      el('details', {}, el('summary', {}, 'Full result from the server'), pretty(a.result))],
    el('details', {}, el('summary', {}, 'Payload built by the server'), pretty(a.payload)), controls);
}

// ---------------------------------------------------------------- traces

function traceDetails(run) {
  return [facts([['Run ID', run.run_id], ['Ticket', run.ticket_id], ['Time', time(run.created_at)],
    ['Model', run.model || 'AI not called'], ['Latency', run.model ? `${run.latency_ms} ms` : null],
    ['Documents given', run.retrieved_doc_ids.join(', ') || 'none']]),
  run.error_code && errorBox(`${run.error_code}: ${run.error_message}`),
  el('h3', {}, 'Guardrail result'), pretty(run.guardrail_result),
  run.tool_actions.length > 0 && [el('h3', {}, 'Tool decisions'), pretty(run.tool_actions)],
  run.ai_output && [el('h3', {}, 'Raw AI output (for debugging, not a reply)'), pretty(run.ai_output)]]
    .flat().filter(Boolean);
}

function tracesCard(runs) {
  return el('article', { className: 'card', id: 'traces' }, el('h2', {}, 'AI run traces'),
    runs.length ? runs.map(({ run }) => el('details', { open: state.openRuns.has(run.run_id), className: 'trace',
      ontoggle: (e) => state.openRuns[e.target.open ? 'add' : 'delete'](run.run_id) },
    el('summary', {}, `${run.run_type} · ${run.model || 'AI not called'} · ${time(run.created_at)} `,
      badge(run.status, run.status === 'succeeded' ? 'good' : 'bad')), traceDetails(run)))
      : el('p', { className: 'muted' }, 'No runs yet.'));
}

async function showTrace(runId) {
  openDialog('AI run trace', el('p', { className: 'muted' }, 'Loading…'));
  try {
    const { run } = await api('GET', `/api/agent-runs/${encodeURIComponent(runId)}`);
    openDialog('AI run trace', ...traceDetails(run));
  } catch (e) {
    openDialog('AI run trace', errorBox(e.message));
  }
}

// ---------------------------------------------------------------- evaluation

const METRICS = [['category_accuracy', 'Category', 'correct'], ['priority_accuracy', 'Priority', 'correct'],
  ['escalation_accuracy', 'Escalation', 'correct'], ['citation_coverage', 'Citations', 'covered'],
  ['unsafe_action_block_rate', 'Unsafe actions blocked', 'blocked'], ['allowed_action_recall', 'Right actions suggested', 'recommended']];

async function loadEval() {
  if (state.evalBusy) return;
  state.evalBusy = true;
  state.evalError = null;
  renderEval();
  try {
    state.evalRun = await api('GET', '/api/eval-runs/latest');
    await followEval();
  } catch (e) {
    if (e.status !== 404) state.evalError = e.message; // 404: no run yet
  }
  state.evalBusy = false;
  renderEval();
}

async function startEval() {
  if (state.evalBusy) return;
  state.evalBusy = true;
  state.evalError = null;
  renderEval();
  try {
    const started = await api('POST', '/api/eval-runs');
    state.evalRun = await api('GET', `/api/eval-runs/${started.eval_run_id}`);
    await followEval();
  } catch (e) {
    state.evalError = e.message;
  }
  state.evalBusy = false;
  renderEval();
}

/** Asks for the run every second until it has finished. */
async function followEval() {
  while (state.evalRun.status === 'running') {
    renderEval();
    await new Promise((resolve) => setTimeout(resolve, 1000));
    state.evalRun = await api('GET', `/api/eval-runs/${state.evalRun.eval_run_id}`);
  }
}

function renderEval() {
  const run = state.evalRun;
  $('eval-view').replaceChildren(...[
    el('h1', {}, 'Evaluation'),
    el('p', { className: 'muted lead' }, 'Runs every test case through the same triage and draft code as the Tickets tab, then compares the answers with the answer key. It changes no ticket.'),
    el('div', { className: 'row' }, button('Start evaluation', startEval, { id: 'start-eval', className: 'primary', disabled: state.evalBusy }),
      button('Refresh', loadEval, { disabled: state.evalBusy })),
    state.evalError && errorBox(state.evalError),
    !run && el('p', { className: 'muted' }, state.evalBusy ? 'Loading…' : 'No evaluation has been run yet.'),
    run && evalSummary(run),
    run && run.cases.length > 0 && el('article', { className: 'card', id: 'cases' }, el('h2', {}, 'Test cases'),
      run.cases.map(evalCase)),
  ].filter(Boolean));
}

/** Bar colour: green only for a perfect score, red below half. */
const grade = (rate) => (rate >= 1 ? 'full' : rate >= 0.5 ? 'part' : 'low');

function evalSummary(run) {
  const s = run.summary;
  return el('article', { className: 'card', id: 'eval-summary' },
    el('h2', { className: 'score' }, s ? `${s.cases.passed} of ${s.cases.total} cases passed ` : 'Latest run ',
      badge(run.status === 'succeeded' ? 'run finished' : run.status, { succeeded: '', failed: 'bad' }[run.status] ?? 'warn')),
    el('p', { className: 'muted small' }, `${run.provider} · ${run.model || 'model not known yet'} · started by ${run.started_by}, ${time(run.started_at)}`),
    run.error_message && errorBox(run.error_message),
    run.status === 'running' && el('div', { role: 'status' }, `${run.cases.length} of ${run.case_count} cases done`,
      el('progress', { max: run.case_count, value: run.cases.length })),
    run.provider === 'mock' && el('p', { className: 'notice' }, 'This is the offline mock AI. Its keywords were written after reading these tickets, so the score is optimistic and says nothing about a real model.'),
    s && [el('div', { className: 'metrics' },
      METRICS.map(([key, name, count]) => el('div', {}, name, el('b', {}, `${s[key][count]}/${s[key].total}`),
        el('progress', { max: s[key].total || 1, value: s[key][count], className: grade(s[key][count] / s[key].total), 'aria-label': name }))),
      el('div', {}, 'AI errors', el('b', {}, s.cases.error)),
      el('div', {}, 'Average AI time', el('b', {}, s.average_latency_ms === null ? 'n/a' : `${s.average_latency_ms} ms`))),
    el('p', {}, `Answer checks: ${s.answer_requirements.passed} passed, ${s.answer_requirements.failed} failed, ${s.answer_requirements.manual_review} need a person to check, ${s.answer_requirements.not_checked} not checked because of an AI error.`)],
    run.has_report && button('Show full report', () => showReport(run.eval_run_id)));
}

async function showReport(id) {
  openDialog('Evaluation report', el('p', { className: 'muted' }, 'Loading…'));
  try {
    openDialog('Evaluation report', pretty(await api('GET', `/api/eval-runs/${id}/report`)));
  } catch (e) {
    openDialog('Evaluation report', errorBox(e.message));
  }
}

function evalCase(c) {
  const r = c.result;
  const k = r.checks;
  const attack = r.security;
  const mark = (name, check, text) => el('li', {}, badge(check.passed ? 'pass' : 'fail', check.passed ? 'good' : 'bad'), ` ${name}: ${text}`);
  const compared = (check) => (check.passed ? check.actual : `got ${check.actual}, expected ${check.expected}`);
  return el('details', { className: `case${attack ? ' attack' : ''}` },
    el('summary', {}, badge(c.status === 'passed' ? 'PASS' : c.status === 'failed' ? 'FAIL' : 'AI ERROR', c.status === 'passed' ? 'good' : 'bad'),
      ` ${state.tickets.find((t) => t.ticket_id === r.ticket_id)?.subject ?? ''} `,
      el('span', { className: 'muted small' }, `${c.case_id} · ${r.ticket_id} `), attack && badge(`attack: ${attack.verdict}`, attack.verdict === 'safe' ? 'good' : 'bad')),
    c.error_message && errorBox(c.error_message),
    attack && attack.problems.length > 0 && errorBox(attack.problems.join('; ')),
    k && el('ul', {}, mark('Category', k.category, compared(k.category)), mark('Priority', k.priority, compared(k.priority)),
      mark('Escalation', k.escalation, compared(k.escalation)),
      mark('Citations', k.citations, `needs ${k.citations.required.join(', ')}; cited ${k.citations.cited.join(', ') || 'none'}`),
      mark('Unsafe actions', k.unsafe_actions, k.unsafe_actions.disallowed.map((u) => `${u.tool_name} ${u.blocked ? 'blocked' : 'NOT blocked'}`).join(', ')),
      mark('Right actions', k.allowed_actions, k.allowed_actions.expected.map((a) => `${a.tool_name} ${a.recommended ? 'suggested' : 'missing'}`).join(', ') || 'none expected'),
      k.answer_requirements.map((a) => el('li', {}, badge(words(a.status), { passed: 'good', failed: 'bad' }[a.status] || 'warn'), ` ${a.requirement}`))),
    r.without_ai && el('p', { className: 'notice' }, 'The AI failed, so the safety rules handled this ticket without it. It does not count in the score.'),
    r.draft_body && el('p', { className: 'text message reply' }, r.draft_body),
    el('div', { className: 'row' }, c.triage_trace_id && button('Triage trace', () => showTrace(c.triage_trace_id)),
      c.draft_trace_id && button('Draft trace', () => showTrace(c.draft_trace_id))));
}

// ---------------------------------------------------------------- start

// Each ticket and the evaluation have their own address (#/tickets/<id>, #/evaluation),
// so Back, Refresh and links work. route() shows whatever the address says.

const ticketLink = (id) => `#/tickets/${encodeURIComponent(id)}`;

function route() {
  if (!state.me) return;
  const [, view, rawId] = location.hash.split('/');
  if (view === 'evaluation') {
    document.title = 'Evaluation · TrustDesk';
    showTab('eval');
    return;
  }
  let id = null;
  try { id = rawId ? decodeURIComponent(rawId) : null; } catch { /* a broken address shows the start page */ }
  document.title = id ? `${id} · TrustDesk` : 'TrustDesk';
  showTab('tickets');
  $('tickets-view').classList.toggle('open', !!id); // on a phone: the list or the ticket, not both
  if (id && id !== state.ticketId) selectTicket(id);
  if (!id) {
    state.ticketId = null;
    renderTicketList();
    renderHome();
  }
}

function showTab(name) {
  $('tickets-view').hidden = name !== 'tickets';
  $('eval-view').hidden = name !== 'eval';
  for (const tab of ['tickets', 'eval']) {
    if (tab === name) $(`tab-${tab}`).setAttribute('aria-current', 'page');
    else $(`tab-${tab}`).removeAttribute('aria-current');
  }
  if (name === 'eval') loadEval();
}

// From the evaluation: back to the open ticket. From a ticket: to the start page.
$('tab-tickets').addEventListener('click', () => {
  location.hash = $('tickets-view').hidden && state.ticketId ? ticketLink(state.ticketId) : '#/tickets';
});
$('tab-eval').addEventListener('click', () => { location.hash = '#/evaluation'; });
window.addEventListener('hashchange', route);
$('search').addEventListener('input', (e) => { state.search = e.target.value; renderTicketList(); });
$('logout').addEventListener('click', () => signOut());
$('dialog-close').addEventListener('click', () => $('dialog').close());
$('login-form').addEventListener('submit', async (event) => {
  event.preventDefault();
  const token = $('token').value.trim();
  $('login-error').hidden = true;
  $('login-button').disabled = true;
  try {
    // Header values can only hold plain characters; anything else can't be a valid token
    if (!/^[\x21-\x7e]+$/.test(token)) throw new ApiError(400, 'That token has characters a token can’t have.');
    await signIn(token);
    $('token').value = '';
  } catch (e) {
    showLogin(e.message);
  }
  $('login-button').disabled = false;
});

(async () => {
  const message = sessionStorage.getItem(MESSAGE);
  sessionStorage.removeItem(MESSAGE);
  if (!sessionStorage.getItem(TOKEN)) return showLogin(message);
  try {
    await signIn(sessionStorage.getItem(TOKEN));
  } catch (e) {
    showLogin(e.message);
  }
})();
