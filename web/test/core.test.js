import test from 'node:test';
import assert from 'node:assert/strict';
import * as core from '../core.js';

test('substitutes variables once and reports missing ones', () => {
  assert.equal(core.substitute('{{a}}/{{a}}', { a: '{{b}}$1' }), '{{b}}$1/{{b}}$1');
  assert.throws(() => core.substitute('{{nope}}', {}), /not set/);
  assert.throws(() => core.substitute('{{constructor}}', {}), /not set/);
});

test('parses curl commands, including multi-line ones', () => {
  const r = core.parseCurl(`curl -sSL -XPUT \\\n -H 'Accept: a, b' -u me:pw -d a=1 -d b=2 example.com`);
  assert.equal(r.method, 'PUT');
  assert.equal(r.body, 'a=1&b=2');
  assert.deepEqual(r.headers[0], ['Accept', 'a, b']);
  assert.deepEqual(r.headers[1], ['Authorization', 'Basic bWU6cHc=']);
  assert.equal(core.parseCurl('curl --json {} x.test').method, 'POST');
  assert.equal(core.parseCurl("curl -G --data-urlencode 'q=a b' x.test").url, 'x.test?q=a+b');
});

test('rejects what it cannot honour', () => {
  for (const line of ['curl -k x', 'curl -d @file x', 'curl a b', "curl 'open", 'curl', 'curl -o f x']) {
    assert.throws(() => core.parseCurl(line), Error, line);
  }
});

test('copy as curl round trips', () => {
  const request = { method: 'POST', url: 'https://x.test/a', headers: [['X', "it's"], ['Content-Type', 'application/json']], body: '{"a":"b c"}' };
  assert.deepEqual(core.parseCurl(core.toCurl(request)), request);
});

test('only allows web URLs', () => {
  assert.equal(core.normalizeUrl('x.test/a b'), 'https://x.test/a%20b');
  assert.throws(() => core.normalizeUrl('javascript://alert(1)'));
  assert.throws(() => core.normalizeUrl('file:///etc/passwd'));
});

test('formats JSON without rounding numbers', () => {
  const text = '{"big":12345678901234567890,"f":1.50,"e":{},"s":"a, {b}: c","l":[1,null]}';
  const formatted = core.formatJson(text);
  assert.match(formatted, /"big": 12345678901234567890,\n {2}"f": 1\.50,\n {2}"e": \{\}/);
  assert.match(formatted, /"s": "a, \{b\}: c"/);
  assert.throws(() => core.formatJson('{oops'));
});

test('highlighting escapes markup', () => {
  const html = core.highlightJson('{"<img src=x>": "</pre><script>"}');
  assert.ok(!/<(img|script|\/pre)/.test(html), html);
});

test('checks expectations and captures values', () => {
  const response = { status: 201, headers: [['x-session', 'S']], body: '{"data":{"users":[{"id":7}]},"n":null}' };
  assert.deepEqual(core.checkTests([], response, {}).map((r) => r.pass), [true]);
  assert.deepEqual(core.checkTests([{ kind: 'status', expected: '200' }, { kind: 'contains', expected: '"id":{{id}}' }],
    response, { id: '7' }).map((r) => r.pass), [false, true]);
  assert.equal(core.captureValue({ source: 'body', path: 'data.users[0].id' }, response), '7');
  assert.equal(core.captureValue({ source: 'header', path: 'X-Session' }, response), 'S');
  for (const path of ['n', 'data.nope', '__proto__']) {
    assert.throws(() => core.captureValue({ source: 'body', path }, response), /No value/);
  }
});

test('Postman collections round trip and warn about what is skipped', () => {
  const group = { name: 'g', requests: [{ name: 'r', method: 'POST', url: '{{base}}/x', headers: [['A', '1']], body: 'b',
    tests: [{ kind: 'status', expected: '200' }], captures: [{ variable: 't', source: 'body', path: 'a' }] }] };
  assert.deepEqual(core.fromPostman(core.toPostman(group)).requests, group.requests);
  const other = core.fromPostman({ info: { name: 'p' }, item: [{ name: 'f', item: [{ name: 'x', request: {
    url: { raw: 'u' }, auth: { type: 'bearer', bearer: [{ key: 'token', value: 'T' }] } } }] }, { name: 'y', request: {} }] });
  assert.equal(other.requests[0].name, 'f / x');
  assert.deepEqual(other.requests[0].headers, [['Authorization', 'Bearer T']]);
  assert.match(other.warnings[0], /Skipped/);
  assert.throws(() => core.fromPostman({}));
});
