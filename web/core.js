// Pure logic shared by the UI and the tests. Mirrors the rules of the Java client.
export const SECRET_NAME = /(token|secret|password|passwd|key|auth|cookie)/i;
const PLACEHOLDER = /\{\{([A-Za-z_][A-Za-z0-9_.-]*)\}\}/g;

export function substitute(text, vars) {
  return String(text ?? '').replace(PLACEHOLDER, (_, name) => {
    if (!Object.hasOwn(vars, name)) throw new Error(`Variable {{${name}}} is not set`);
    return vars[name];
  });
}

export function tokenize(line) {
  const words = [];
  let word = '', inWord = false, quote = '';
  for (let i = 0; i < line.length; i++) {
    const c = line[i];
    if (quote === "'") {
      if (c === quote) quote = ''; else word += c;
    } else if (c === '\\' && (line[i + 1] === '\n' || (line[i + 1] === '\r' && line[i + 2] === '\n'))) {
      i += line[i + 1] === '\r' ? 2 : 1; // line continuation
    } else if (c === '\\' && i + 1 < line.length && (!quote || '"\\'.includes(line[i + 1]))) {
      word += line[++i]; inWord = true;
    } else if (quote) {
      if (c === quote) quote = ''; else word += c;
    } else if (c === '"' || c === "'") {
      quote = c; inWord = true;
    } else if (/\s/.test(c)) {
      if (inWord) words.push(word);
      word = ''; inWord = false;
    } else {
      word += c; inWord = true;
    }
  }
  if (quote) throw new Error('Unclosed quote');
  if (inWord) words.push(word);
  return words;
}

export function base64(text) {
  return btoa(String.fromCharCode(...new TextEncoder().encode(text)));
}

const IGNORED = new Set(['-s', '--silent', '-S', '--show-error', '-i', '--include', '-v', '--verbose',
  '-L', '--location', '--compressed']);
const WITH_VALUE = 'XHduAeb';

export function parseCurl(command) {
  const args = tokenize(command.trim());
  if (args[0] === 'curl') args.shift();
  const headers = [], data = [];
  let method = '', url = '', get = false, head = false, json = false, next = 0;
  const set = (key, value) => {
    const at = headers.findIndex(([k]) => k.toLowerCase() === key.toLowerCase());
    if (at >= 0) headers.splice(at, 1);
    headers.push([key, value]);
  };
  const option = (name, attached) => {
    const value = () => {
      if (attached !== undefined) return attached;
      if (next >= args.length) throw new Error(`Option ${name} needs a value`);
      return args[next++];
    };
    const inline = () => {
      const v = value();
      if (v.startsWith('@')) throw new Error('Reading files (@) is not available in the browser');
      return v;
    };
    switch (name) {
      case '-X': case '--request': method = value(); break;
      case '-H': case '--header': {
        const h = value(), colon = h.indexOf(':');
        if (colon <= 0) throw new Error(`Invalid header: ${h}`);
        set(h.slice(0, colon).trim(), h.slice(colon + 1).trim());
        break;
      }
      case '-d': case '--data': case '--data-ascii': case '--data-binary': data.push(inline()); break;
      case '--data-raw': data.push(value()); break;
      case '--data-urlencode': {
        const v = value(), eq = v.indexOf('=');
        const encoded = encodeURIComponent(v.slice(eq + 1)).replace(/%20/g, '+');
        data.push(eq > 0 ? v.slice(0, eq + 1) + encoded : encoded);
        break;
      }
      case '--json': data.push(inline()); json = true; break;
      case '-u': case '--user': set('Authorization', 'Basic ' + base64(value())); break;
      case '-A': case '--user-agent': set('User-Agent', value()); break;
      case '-e': case '--referer': set('Referer', value()); break;
      case '-b': case '--cookie': set('Cookie', value()); break;
      case '--url': url = value(); break;
      case '-G': case '--get': get = true; break;
      case '-I': case '--head': head = true; break;
      default:
        if (!IGNORED.has(name)) throw new Error(`Unsupported curl option: ${name}`);
    }
  };
  while (next < args.length) {
    const arg = args[next++];
    if (arg.startsWith('--')) {
      option(arg);
    } else if (arg.length > 1 && arg.startsWith('-')) {
      for (let i = 1; i < arg.length; i++) {
        if (WITH_VALUE.includes(arg[i])) {
          option('-' + arg[i], arg.length > i + 1 ? arg.slice(i + 1) : undefined);
          break;
        }
        option('-' + arg[i]);
      }
    } else if (url) {
      throw new Error('Only one URL is supported');
    } else {
      url = arg;
    }
  }
  if (!url) throw new Error('No URL given');
  let body = data.join('&');
  if (get && body) {
    url += (url.includes('?') ? '&' : '?') + body;
    body = '';
  }
  const has = (key) => headers.some(([k]) => k.toLowerCase() === key.toLowerCase());
  if (body && !has('Content-Type')) set('Content-Type', json ? 'application/json' : 'application/x-www-form-urlencoded');
  if (json && !has('Accept')) set('Accept', 'application/json');
  return { method: (method || (head ? 'HEAD' : body ? 'POST' : 'GET')).toUpperCase(), url, headers, body };
}

const shellQuote = (s) => `'${String(s).replace(/'/g, `'\\''`)}'`;

export function toCurl({ method, url, headers, body }) {
  const parts = ['curl'];
  if (method !== 'GET' || body) parts.push('-X', method);
  for (const [k, v] of headers) parts.push('-H', shellQuote(`${k}: ${v}`));
  if (body) parts.push('--data-raw', shellQuote(body));
  parts.push(shellQuote(url));
  return parts.join(' ');
}

export function normalizeUrl(url) {
  const full = url.includes('://') ? url : `https://${url}`;
  const parsed = new URL(full);
  if (!/^https?:$/.test(parsed.protocol)) throw new Error('Only http and https URLs are supported');
  return parsed.href;
}

export function resolve(request, vars) {
  return {
    method: request.method,
    url: normalizeUrl(substitute(request.url, vars)),
    headers: request.headers.filter(([k]) => k.trim()).map(([k, v]) => [substitute(k, vars), substitute(v, vars)]),
    body: ['GET', 'HEAD'].includes(request.method) ? '' : substitute(request.body, vars),
  };
}

export function checkTests(tests, response, vars) {
  const list = tests.length ? tests : [{ kind: 'below', expected: '400' }];
  return list.map(({ kind, expected }) => {
    let pass = false;
    if (kind === 'below') pass = response.status < 400;
    else if (kind === 'status') pass = response.status === Number(expected);
    else if (kind === 'contains') {
      try { pass = response.body.includes(substitute(expected, vars)); } catch { pass = false; }
    }
    return { label: kind === 'below' ? 'status below 400' : `${kind} ${expected}`, pass };
  });
}

export function captureValue({ source, path }, response) {
  if (source === 'header') {
    const found = response.headers.find(([k]) => k.toLowerCase() === path.toLowerCase());
    if (!found) throw new Error(`No header '${path}' in the response`);
    return found[1];
  }
  let node;
  try { node = JSON.parse(response.body); } catch { throw new Error('The response body is not JSON'); }
  for (const step of path.replace(/\[(\d+)]/g, '.$1').split('.').filter(Boolean)) {
    node = node !== null && typeof node === 'object' && Object.hasOwn(node, step) ? node[step] : undefined;
  }
  if (node === undefined || node === null) throw new Error(`No value at '${path}' in the response body`);
  return typeof node === 'object' ? JSON.stringify(node) : String(node);
}

export const escapeHtml = (s) => String(s).replace(/[&<>"']/g, (c) =>
  ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));

const JSON_TOKEN = /("(?:\\.|[^"\\])*")(\s*:)?|\b(true|false|null)\b|-?\d+(?:\.\d+)?(?:[eE][+-]?\d+)?/g;

// Re-indents without re-serialising values, so large numbers are not rounded.
export function formatJson(text) {
  JSON.parse(text);
  const tokens = text.match(/"(?:\\.|[^"\\])*"|[{}[\]:,]|[^\s{}[\]:,"]+/g) ?? [];
  let out = '', depth = 0;
  const line = () => '\n' + '  '.repeat(depth);
  tokens.forEach((t, i) => {
    if (t === '{' || t === '[') {
      out += t;
      depth++;
      if (tokens[i + 1] !== '}' && tokens[i + 1] !== ']') out += line();
    } else if (t === '}' || t === ']') {
      depth--;
      if (tokens[i - 1] !== '{' && tokens[i - 1] !== '[') out += line();
      out += t;
    } else if (t === ',') out += t + line();
    else if (t === ':') out += ': ';
    else out += t;
  });
  return out;
}

// Input is escaped piece by piece; the result is safe to assign to innerHTML.
export function highlightJson(text) {
  let out = '', last = 0;
  for (const m of text.matchAll(JSON_TOKEN)) {
    const type = m[1] ? (m[2] ? 'key' : 'str') : m[3] ? 'lit' : 'num';
    const shown = m[1] ?? m[0];
    out += escapeHtml(text.slice(last, m.index)) + `<span class="j-${type}">${escapeHtml(shown)}</span>` + escapeHtml(m[2] ?? '');
    last = m.index + m[0].length;
  }
  return out + escapeHtml(text.slice(last));
}

const SCHEMA = 'https://schema.getpostman.com/json/collection/v2.1.0/collection.json';

// Compatible with the command-line client's export, including its x-curlbaby fields.
export function toPostman(group) {
  return {
    info: { name: group.name, schema: SCHEMA },
    item: group.requests.map((r) => ({
      name: r.name,
      request: {
        method: r.method,
        header: r.headers.filter(([k]) => k).map(([key, value]) => ({ key, value })),
        url: { raw: r.url },
        ...(r.body ? { body: { mode: 'raw', raw: r.body } } : {}),
      },
      ...(r.tests.length ? { 'x-curlbaby-expect': r.tests } : {}),
      ...(r.captures.length ? { 'x-curlbaby-capture': r.captures } : {}),
    })),
  };
}

export function fromPostman(data) {
  if (!data?.info?.name || !Array.isArray(data.item)) throw new Error('Not a Postman collection (v2.x)');
  const requests = [], warnings = [];
  const text = (v) => (typeof v === 'string' ? v : '');
  const walk = (items, folder) => {
    for (const item of items) {
      const name = folder + (text(item?.name) || 'unnamed');
      if (Array.isArray(item?.item)) { walk(item.item, `${name} / `); continue; }
      const r = item?.request;
      const url = typeof r === 'string' ? r : typeof r?.url === 'string' ? r.url : text(r?.url?.raw);
      if (!url) { warnings.push(`Skipped '${name}': no URL`); continue; }
      const headers = (Array.isArray(r.header) ? r.header : [])
        .filter((h) => !h.disabled).map((h) => [text(h.key), text(h.value)]);
      const auth = r.auth?.type;
      const field = (key) => text(r.auth?.[auth]?.find((p) => p.key === key)?.value);
      if (auth === 'bearer') headers.push(['Authorization', `Bearer ${field('token')}`]);
      else if (auth === 'basic') headers.push(['Authorization', `Basic ${base64(`${field('username')}:${field('password')}`)}`]);
      else if (auth && auth !== 'noauth') warnings.push(`'${name}': ${auth} authorization was not imported`);
      let body = '';
      if (r.body?.mode === 'raw') body = text(r.body.raw);
      else if (r.body?.mode) warnings.push(`'${name}': ${r.body.mode} body was not imported`);
      requests.push({
        name,
        method: (text(r.method) || 'GET').toUpperCase(),
        url,
        headers,
        body,
        tests: (item['x-curlbaby-expect'] ?? []).map((t) => ({ kind: text(t.kind), expected: text(t.expected) })),
        captures: (item['x-curlbaby-capture'] ?? []).map((c) => ({ variable: text(c.variable), source: text(c.source), path: text(c.path) })),
      });
    }
  };
  walk(data.item, '');
  return { name: String(data.info.name), requests, warnings };
}
