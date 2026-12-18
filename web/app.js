import * as core from './core.js';

const $ = (selector) => document.querySelector(selector);
const el = (tag, props = {}, ...children) => {
  const node = Object.assign(document.createElement(tag), props);
  node.append(...children);
  return node;
};
const svg = (name) => {
  const node = document.createElementNS('http://www.w3.org/2000/svg', 'svg');
  const use = document.createElementNS('http://www.w3.org/2000/svg', 'use');
  use.setAttribute('href', `#i-${name}`);
  node.append(use);
  return node;
};
const iconButton = (icon, label, onclick, extra = '') => {
  const button = el('button', { type: 'button', className: `btn icon sm ${extra}`, title: label, onclick }, svg(icon));
  button.setAttribute('aria-label', label);
  return button;
};

// In-app replacement for prompt() and confirm(). Resolves to the field values, or null.
function ask({ title, text = '', fields = [], ok = 'OK' }) {
  const dialog = $('#ask');
  $('#ask-title').textContent = title;
  $('#ask-text').textContent = text;
  $('#ask-ok').textContent = ok;
  const inputs = fields.map((f) => el('input', { value: f.value ?? '', required: true, autocomplete: 'off', spellcheck: false }));
  $('#ask-fields').replaceChildren(...fields.map((f, i) => el('label', {}, f.label, inputs[i])));
  dialog.returnValue = '';
  dialog.showModal();
  inputs[0]?.select();
  return new Promise((resolve) => dialog.addEventListener('close',
    () => resolve(dialog.returnValue === 'ok' ? inputs.map((input) => input.value.trim()) : null), { once: true }));
}

const clone = (value) => JSON.parse(JSON.stringify(value));
const MAX_SHOWN = 500_000;

// ---------- persistence ----------
const sample = () => ({
  name: 'Try me',
  requests: [
    { name: '1 · Get a user', method: 'GET', url: '{{base}}/users/1', headers: [], body: '',
      tests: [{ kind: 'status', expected: '200' }], captures: [{ variable: 'userId', source: 'body', path: 'id' }] },
    { name: "2 · That user's posts", method: 'GET', url: '{{base}}/posts?userId={{userId}}', headers: [], body: '',
      tests: [{ kind: 'contains', expected: '"title"' }], captures: [] },
    { name: '3 · Create a post', method: 'POST', url: '{{base}}/posts', headers: [['Content-Type', 'application/json']],
      body: '{\n  "title": "Hello from cUrlBaby",\n  "userId": {{userId}}\n}', tests: [{ kind: 'status', expected: '201' }], captures: [] },
  ],
});

const defaults = () => ({
  groups: [sample()], history: [], env: 'default', theme: 'dark',
  envs: { default: { base: 'https://jsonplaceholder.typicode.com' } },
});

function load() {
  try {
    const stored = JSON.parse(localStorage.getItem('curlbaby') ?? 'null');
    return stored?.groups && stored.envs ? { ...defaults(), ...stored } : defaults();
  } catch {
    return defaults();
  }
}

const state = load();
let secrets = {};
try { secrets = JSON.parse(sessionStorage.getItem('curlbaby-secrets') ?? '{}'); } catch { /* start empty */ }

function persist() {
  try {
    localStorage.setItem('curlbaby', JSON.stringify(state));
    sessionStorage.setItem('curlbaby-secrets', JSON.stringify(secrets));
  } catch {
    toast('This browser is not allowing data to be saved');
  }
}

const vars = () => ({ ...state.envs[state.env], ...secrets[state.env] });

function setVar(name, value) {
  const secret = core.SECRET_NAME.test(name);
  if (secret) (secrets[state.env] ??= {})[name] = value;
  else state.envs[state.env][name] = value;
  persist();
}

// ---------- editor state ----------
const blank = () => ({ name: '', method: 'GET', url: '', headers: [], body: '', tests: [], captures: [] });
let current = blank();
let selected = null; // the saved request being edited
let lastBody = '';
const marks = new WeakMap();

let toastTimer;
function toast(message) {
  $('#toast').textContent = message;
  $('#toast').classList.add('show');
  clearTimeout(toastTimer);
  toastTimer = setTimeout(() => $('#toast').classList.remove('show'), 3500);
}

function rows(kind) {
  const list = current[kind];
  const field = (value, placeholder, apply) =>
    el('input', { value, placeholder, spellcheck: false, oninput: (e) => { apply(e.target.value); counts(); } });
  const choice = (value, options, apply) => {
    const select = el('select', { onchange: (e) => apply(e.target.value) },
      ...options.map(([v, label]) => el('option', { value: v, textContent: label })));
    select.value = value;
    return select;
  };
  $(`#${kind}`).replaceChildren(...list.map((item, i) => {
    const remove = iconButton('x', 'Remove', () => { list.splice(i, 1); rows(kind); counts(); });
    if (kind === 'headers') {
      return el('div', { className: 'row' }, field(item[0], 'Header', (v) => { item[0] = v; }),
        field(item[1], 'Value', (v) => { item[1] = v; }), remove);
    }
    if (kind === 'tests') {
      return el('div', { className: 'row' }, choice(item.kind, [['status', 'Status is'], ['contains', 'Body contains']], (v) => { item.kind = v; }),
        field(item.expected, '200', (v) => { item.expected = v; }), remove);
    }
    return el('div', { className: 'row' }, field(item.variable, 'Variable', (v) => { item.variable = v; }),
      choice(item.source, [['body', 'from body'], ['header', 'from header']], (v) => { item.source = v; }),
      field(item.path, 'data.token', (v) => { item.path = v; }), remove);
  }));
}

function counts() {
  for (const kind of ['headers', 'tests', 'captures']) $(`#n-${kind}`).textContent = current[kind].length || '';
  $('#n-body').textContent = current.body ? '●' : '';
}

function bodyChanged() {
  const text = $('#body').value;
  current.body = text;
  $('#gutter').textContent = Array.from({ length: text.split('\n').length }, (_, i) => i + 1).join('\n');
  let note = '';
  if (/^\s*[[{]/.test(text)) {
    try { JSON.parse(text.replace(/\{\{[\w.-]+\}\}/g, '0')); note = 'Valid JSON'; } catch (e) { note = e.message; }
  }
  $('#json-state').textContent = note;
  counts();
}

function show() {
  const group = state.groups.find((g) => g.requests.includes(selected));
  $('#crumb').textContent = group?.name ?? '';
  $('#title').textContent = selected?.name ?? 'New request';
  $('#method').value = current.method;
  $('#url').value = current.url;
  $('#body').value = current.body;
  for (const kind of ['headers', 'tests', 'captures']) rows(kind);
  bodyChanged();
}

function open(request, saved = null) {
  current = { ...blank(), ...clone(request) };
  selected = saved;
  show();
  drawGroups();
  $('#side').classList.remove('open');
}

// ---------- sidebar ----------
const collapsed = new Set();

function drawGroups() {
  const term = $('#filter').value.trim().toLowerCase();
  $('#groups').replaceChildren(...state.groups.map((group, g) => {
    const matches = group.requests.filter((r) => `${r.name} ${r.url}`.toLowerCase().includes(term));
    if (term && !matches.length) return '';
    const expanded = Boolean(term) || !collapsed.has(group);
    const toggle = el('button', { type: 'button', className: 'toggle', title: group.name, onclick: () => {
      if (!collapsed.delete(group)) collapsed.add(group);
      drawGroups();
    } }, svg('chevron'), el('span', { textContent: group.name }));
    toggle.setAttribute('aria-expanded', String(expanded));
    const run = iconButton('play', 'Run all and test', () => runGroup(group), 'act');
    run.dataset.act = 'run';
    const head = el('div', { className: 'group-head' }, toggle, run,
      iconButton('export', 'Export as Postman collection', () => download(`${group.name}.postman_collection.json`,
        JSON.stringify(core.toPostman(group), null, 2), 'application/json'), 'act'),
      iconButton('trash', 'Delete collection', async () => {
        if (!await ask({ title: 'Delete collection', text: `"${group.name}" and its requests will be removed.`, ok: 'Delete' })) return;
        state.groups.splice(state.groups.indexOf(group), 1);
        if (group.requests.includes(selected)) { selected = null; show(); }
        persist();
        drawGroups();
      }, 'act'));
    const items = expanded ? matches.map((request) => {
      const mark = marks.get(request);
      const item = el('button', { type: 'button', className: 'item', title: request.name, onclick: () => open(request, request) },
        el('b', { className: `verb ${request.method}`, textContent: request.method }),
        el('span', { textContent: request.name }),
        el('em', { className: `mark ${mark === undefined ? '' : mark ? 'pass' : 'fail'}`, textContent: mark === undefined ? '' : mark ? '✓' : '✗' }));
      const remove = iconButton('trash', `Delete ${request.name}`, async () => {
        if (!await ask({ title: 'Delete request', text: `"${request.name}" will be removed.`, ok: 'Delete' })) return;
        group.requests.splice(group.requests.indexOf(request), 1);
        if (selected === request) { selected = null; show(); }
        persist();
        drawGroups();
      }, 'act');
      return el('div', { className: `entry${selected === request ? ' active' : ''}` }, item, remove);
    }) : [];
    return el('div', { className: 'group' }, head, ...items);
  }));
}

function drawHistory() {
  $('#history').replaceChildren(...state.history.map((entry) => el('li', { className: 'entry' },
    el('button', { type: 'button', className: 'item', title: entry.url, onclick: () => open(entry) },
      el('b', { className: `verb ${entry.method}`, textContent: entry.method }),
      el('span', { textContent: entry.url })))));
}

async function save() {
  if (!current.url.trim()) return toast('Enter a URL first');
  if ($('#ask').open) return undefined;
  if (selected) {
    Object.assign(selected, clone(current), { name: selected.name });
    persist();
    drawGroups();
    return toast(`Updated "${selected.name}"`);
  }
  const answer = await ask({ title: 'Save request', ok: 'Save', fields: [
    { label: 'Name' }, { label: 'Collection (new or existing)', value: state.groups[0]?.name ?? 'My requests' }] });
  if (!answer || !answer.every(Boolean)) return undefined;
  const [name, groupName] = answer;
  let group = state.groups.find((g) => g.name === groupName);
  if (!group) state.groups.push(group = { name: groupName, requests: [] });
  selected = { ...clone(current), name };
  group.requests.push(selected);
  persist();
  show();
  drawGroups();
  return toast(selected.headers.some(isLiteralSecret)
    ? 'Saved, including a credential in plain text. Use a {{variable}} to avoid that.' : 'Saved');
}

// ---------- sending ----------
const BROWSER_OWNED = /^(cookie|host|user-agent|referer|origin|content-length|connection)$/i;

const REASONS = { 200: 'OK', 201: 'Created', 202: 'Accepted', 204: 'No Content', 301: 'Moved Permanently', 302: 'Found',
  304: 'Not Modified', 400: 'Bad Request', 401: 'Unauthorized', 403: 'Forbidden', 404: 'Not Found', 405: 'Method Not Allowed',
  409: 'Conflict', 422: 'Unprocessable Content', 429: 'Too Many Requests', 500: 'Internal Server Error', 502: 'Bad Gateway',
  503: 'Service Unavailable' };
const isLiteralSecret = ([name, value]) => core.SECRET_NAME.test(name) && !value.includes('{{');

async function perform(template) {
  const request = core.resolve(template, vars());
  const started = performance.now();
  let reply;
  try {
    reply = await fetch(request.url, {
      method: request.method,
      headers: request.headers,
      body: request.body || undefined,
      credentials: 'omit',
      referrerPolicy: 'no-referrer',
      signal: AbortSignal.timeout(30_000),
    });
  } catch (error) {
    if (error.name === 'TimeoutError') throw new Error('The request timed out after 30 seconds');
    throw new Error(`${error.message}\n\nThe browser could not complete this request. Common reasons:\n`
      + '• the server does not allow browser calls (CORS)\n• the address is wrong or the server is down\n'
      + '• an http:// address blocked on this https page\n\nThe terminal client has no CORS limit.');
  }
  const buffer = await reply.arrayBuffer();
  return {
    statusText: reply.statusText || REASONS[reply.status] || '',
    status: reply.status,
    headers: [...reply.headers],
    body: new TextDecoder().decode(buffer),
    bytes: buffer,
    millis: Math.round(performance.now() - started),
    ignored: request.headers.map(([k]) => k).filter((k) => BROWSER_OWNED.test(k)),
  };
}

function judge(template, response) {
  const results = core.checkTests(template.tests, response, vars());
  if (results.every((r) => r.pass)) {
    for (const capture of template.captures.filter((c) => c.variable && c.path)) {
      try {
        setVar(capture.variable, core.captureValue(capture, response));
        results.push({ label: `captured {{${capture.variable}}}`, pass: true });
      } catch (error) {
        results.push({ label: error.message, pass: false });
      }
    }
  }
  return results;
}

function showResults(results) {
  $('#results').replaceChildren(...results.map((r) =>
    el('li', { className: r.pass ? 'pass' : 'fail', textContent: `${r.pass ? '✓' : '✗'} ${r.label}` })));
  $('#n-results').textContent = results.length ? `${results.filter((r) => r.pass).length}/${results.length}` : '';
}

const showBody = () => document.querySelector('[data-tab=out]').click();

// Line numbers only make sense for pre-formatted text, which does not wrap.
function writeOutput({ text = '', html = null, className = '' }) {
  const out = $('#out');
  $('#empty').hidden = true;
  if (html === null) out.textContent = text;
  else out.innerHTML = html; // highlightJson escapes everything it is given
  out.className = html === null ? `plain ${className}` : '';
  $('#lines').textContent = html === null ? '' : Array.from({ length: out.textContent.split('\n').length }, (_, i) => i + 1).join('\n');
}

function render(response) {
  showBody();
  const pill = $('#status');
  pill.hidden = false;
  pill.textContent = `${response.status} ${response.statusText}`.trim();
  pill.className = `pill ${response.status >= 400 ? 'bad' : response.status >= 300 ? 'warn' : 'ok'}`;
  const size = response.bytes.byteLength;
  $('#meta').textContent = `${response.millis} ms · ${size < 1024 ? `${size} B` : `${(size / 1024).toFixed(1)} KB`}`;
  lastBody = response.bytes;
  let html = null;
  if (response.body.length <= MAX_SHOWN) {
    try { html = core.highlightJson(core.formatJson(response.body)); } catch { /* not JSON */ }
  }
  writeOutput({ text: response.body.slice(0, MAX_SHOWN) || '(empty body)', html });
  $('#res-headers').replaceChildren(...response.headers.map(([k, v]) => el('tr', {}, el('td', { textContent: k }), el('td', { textContent: v }))));
  $('#n-res-headers').textContent = response.headers.length || '';
  $('#copy-body').hidden = $('#download').hidden = false;
}

function fail(message) {
  showBody();
  $('#status').hidden = true;
  $('#meta').textContent = '';
  $('#copy-body').hidden = $('#download').hidden = true;
  $('#res-headers').replaceChildren();
  $('#n-res-headers').textContent = '';
  showResults([]);
  writeOutput({ text: message, className: 'error' });
}

async function send() {
  if (/^\s*curl\s/.test($('#url').value)) importCurl($('#url').value);
  if (!current.url.trim()) return toast('Enter a URL or paste a curl command');
  const button = $('#send');
  if (button.disabled) return undefined;
  button.disabled = true;
  button.textContent = 'Sending…';
  $('#progress').classList.add('busy');
  const template = clone(current);
  try {
    const response = await perform(template);
    render(response);
    showResults(judge(template, response));
    if (response.ignored.length) toast(`The browser controls these headers and did not send yours: ${response.ignored.join(', ')}`);
    // History is automatic, so literal credentials are left out of it.
    const remembered = { ...template, headers: template.headers.filter((h) => !isLiteralSecret(h)) };
    state.history = [remembered, ...state.history.filter((h) => h.url !== template.url || h.method !== template.method)].slice(0, 25);
    persist();
    drawHistory();
  } catch (error) {
    fail(error.message);
  } finally {
    button.disabled = false;
    button.textContent = 'Send';
    $('#progress').classList.remove('busy');
  }
  return undefined;
}

async function runGroup(group) {
  if (!group.requests.length) return toast('This collection is empty');
  const results = [];
  let passed = 0;
  for (const request of group.requests) {
    let outcome;
    try {
      const response = await perform(request);
      outcome = judge(request, response);
    } catch (error) {
      outcome = [{ label: error.message.split('\n')[0], pass: false }];
    }
    const ok = outcome.every((r) => r.pass);
    passed += ok;
    marks.set(request, ok);
    results.push({ label: request.name, pass: ok }, ...outcome.map((r) => ({ ...r, label: `   ${r.label}` })));
    drawGroups();
  }
  showResults(results);
  $('#n-results').textContent = `${passed}/${group.requests.length}`;
  document.querySelector('[data-tab=results]').click();
  return toast(`${group.name}: ${passed} passed, ${group.requests.length - passed} failed`);
}

function importCurl(text) {
  try {
    const parsed = core.parseCurl(text);
    current = { ...blank(), ...parsed };
    selected = null;
    show();
    drawGroups();
    toast('curl command imported');
  } catch (error) {
    current.url = '';
    fail(error.message);
  }
}

function download(name, content, type) {
  const link = el('a', { href: URL.createObjectURL(new Blob([content], { type })), download: name });
  link.click();
  setTimeout(() => URL.revokeObjectURL(link.href), 1000);
}

const copy = (text) => navigator.clipboard.writeText(text).then(() => toast('Copied'), () => toast('Could not copy'));

// ---------- environments ----------
function drawEnvs() {
  $('#env').replaceChildren(...Object.keys(state.envs).map((name) => el('option', { value: name, textContent: name })));
  $('#env').value = state.env;
}

function drawVars() {
  $('#vars-env').textContent = state.env;
  const entries = Object.entries(vars());
  const row = ([name, value]) => {
    const key = el('input', { value: name, placeholder: 'name', spellcheck: false });
    const val = el('input', { value, placeholder: 'value', spellcheck: false, type: core.SECRET_NAME.test(name) ? 'password' : 'text', autocomplete: 'off' });
    key.oninput = () => { val.type = core.SECRET_NAME.test(key.value) ? 'password' : 'text'; };
    const node = el('div', { className: 'row' }, key, val,
      iconButton('x', 'Remove variable', () => node.remove()));
    return node;
  };
  $('#var-rows').replaceChildren(...entries.map(row));
  $('#add-var').onclick = () => $('#var-rows').append(row(['', '']));
}

function storeVars() {
  state.envs[state.env] = {};
  delete secrets[state.env];
  for (const node of $('#var-rows').children) {
    const [key, value] = node.querySelectorAll('input');
    if (/^[A-Za-z_][\w.-]*$/.test(key.value)) setVar(key.value, value.value);
    else if (key.value) toast(`Invalid variable name: ${key.value}`);
  }
  persist();
}

// ---------- wiring ----------
// ---------- resizable panes ----------
const splitter = $('#splitter');
function setSplit(percent) {
  state.split = Math.min(70, Math.max(28, percent));
  $('#split').style.setProperty('--split', `${state.split}%`);
}
splitter.onpointerdown = (e) => {
  splitter.setPointerCapture(e.pointerId);
  const box = $('#split').getBoundingClientRect();
  splitter.onpointermove = (move) => setSplit(((move.clientX - box.left) / box.width) * 100);
  splitter.onpointerup = splitter.onpointercancel = () => { splitter.onpointermove = null; persist(); };
};
splitter.onkeydown = (e) => {
  const step = { ArrowLeft: -3, ArrowRight: 3 }[e.key];
  if (step) { setSplit((state.split ?? 46) + step); persist(); }
};

function theme() {
  document.documentElement.dataset.theme = state.theme;
}

$('#bar').addEventListener('submit', (e) => { e.preventDefault(); send(); });
$('#save').onclick = save;
$('#method').onchange = (e) => { current.method = e.target.value; };
$('#url').oninput = (e) => { current.url = e.target.value; };
$('#url').addEventListener('paste', (e) => {
  const text = e.clipboardData.getData('text');
  if (!/^\s*curl\s/.test(text)) return;
  e.preventDefault(); // an input would drop the line breaks
  importCurl(text);
});
$('#body').oninput = bodyChanged;
$('#body').onscroll = (e) => { $('#gutter').scrollTop = e.target.scrollTop; };
$('#body').onkeydown = (e) => {
  if (e.key !== 'Tab' || e.shiftKey) return;
  e.preventDefault();
  e.target.setRangeText('  ', e.target.selectionStart, e.target.selectionEnd, 'end');
  bodyChanged();
};
$('#format').onclick = () => {
  try {
    $('#body').value = core.formatJson($('#body').value);
    bodyChanged();
  } catch (error) {
    toast(`Not valid JSON: ${error.message}`);
  }
};
document.addEventListener('keydown', (e) => {
  if ((e.ctrlKey || e.metaKey) && e.key === 'Enter') { e.preventDefault(); send(); }
  else if ((e.ctrlKey || e.metaKey) && e.key === 's') { e.preventDefault(); save(); }
});
for (const nav of document.querySelectorAll('[data-tabs]')) {
  nav.addEventListener('click', (e) => {
    const tab = e.target.closest('[data-tab]');
    if (!tab) return;
    for (const button of nav.querySelectorAll('[data-tab]')) button.classList.toggle('active', button === tab);
    for (const panel of nav.parentElement.querySelectorAll('[data-panel]')) panel.classList.toggle('active', panel.dataset.panel === tab.dataset.tab);
  });
}
const EMPTY = { headers: () => ['', ''], tests: () => ({ kind: 'status', expected: '200' }), captures: () => ({ variable: '', source: 'body', path: '' }) };
for (const button of document.querySelectorAll('[data-add]')) {
  button.onclick = () => {
    current[button.dataset.add].push(EMPTY[button.dataset.add]());
    rows(button.dataset.add);
    counts();
  };
}
$('#auth-type').onchange = (e) => {
  const basic = e.target.value === 'basic';
  $('#auth-b').hidden = !basic;
  $('#auth-a').placeholder = basic ? 'Username' : 'Token, or {{token}}';
  $('#auth-a').type = basic ? 'text' : 'password';
};
$('#auth-apply').onclick = () => {
  const type = $('#auth-type').value, a = $('#auth-a').value, b = $('#auth-b').value;
  if (!type || !a) return toast('Choose a type and enter a value');
  let value = `Bearer ${a}`;
  if (type === 'basic') {
    if (`${a}${b}`.includes('{{')) return toast('Basic auth cannot use variables here');
    value = `Basic ${core.base64(`${a}:${b}`)}`;
  }
  current.headers = current.headers.filter(([k]) => k.toLowerCase() !== 'authorization');
  current.headers.push(['Authorization', value]);
  $('#auth-a').value = $('#auth-b').value = '';
  rows('headers');
  counts();
  return toast('Authorization header added');
};
$('#copy-curl').onclick = () => {
  if (!current.url) return toast('Enter a URL first');
  return copy(core.toCurl(current));
};
$('#copy-body').onclick = () => copy(new TextDecoder().decode(lastBody));
$('#download').onclick = () => download('response', lastBody, 'application/octet-stream');
$('#new-group').onclick = async () => {
  const [name] = await ask({ title: 'New collection', fields: [{ label: 'Name' }], ok: 'Create' }) ?? [];
  if (!name) return;
  if (state.groups.some((g) => g.name === name)) { toast('That collection already exists'); return; }
  state.groups.push({ name, requests: [] });
  persist();
  drawGroups();
};
$('#import').onclick = () => $('#import-file').click();
$('#import-file').onchange = async (e) => {
  const [file] = e.target.files;
  e.target.value = '';
  if (!file) return;
  try {
    const group = core.fromPostman(JSON.parse(await file.text()));
    let name = group.name;
    for (let i = 2; state.groups.some((g) => g.name === name); i++) name = `${group.name} (${i})`;
    state.groups.push({ name, requests: group.requests });
    persist();
    drawGroups();
    toast(group.warnings[0] ?? `Imported ${group.requests.length} request(s)`);
  } catch (error) {
    toast(`Import failed: ${error.message}`);
  }
};
$('#clear-history').onclick = () => { state.history = []; persist(); drawHistory(); };
$('#env').onchange = (e) => { state.env = e.target.value; persist(); };
$('#vars').onclick = () => { drawVars(); $('#vars-dialog').showModal(); };
$('#vars-dialog').addEventListener('close', storeVars);
$('#new-env').onclick = async () => {
  storeVars();
  $('#vars-dialog').close();
  const [name] = await ask({ title: 'New environment', fields: [{ label: 'Name (letters, digits, . _ -)' }], ok: 'Create' }) ?? [];
  if (name && /^[\w.-]+$/.test(name)) {
    state.envs[name] ??= {};
    state.env = name;
    persist();
    drawEnvs();
  }
  drawVars();
  $('#vars-dialog').showModal();
};
$('#theme').onclick = () => { state.theme = state.theme === 'dark' ? 'light' : 'dark'; theme(); persist(); };
$('#menu').onclick = () => $('#side').classList.toggle('open');

$('#filter').oninput = drawGroups;
function clearResponse() {
  showResults([]);
  $('#empty').hidden = false;
  $('#status').hidden = $('#copy-body').hidden = $('#download').hidden = true;
  $('#meta').textContent = $('#out').textContent = $('#lines').textContent = $('#n-res-headers').textContent = '';
  $('#res-headers').replaceChildren();
}
$('#new-request').onclick = () => { open(blank()); clearResponse(); $('#url').focus(); };

theme();
if (state.split) setSplit(state.split);
drawEnvs();
drawHistory();
open(state.groups[0]?.requests[0] ?? blank(), state.groups[0]?.requests[0] ?? null);
