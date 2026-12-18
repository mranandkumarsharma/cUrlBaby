# cUrlBaby 🍼

A lightweight HTTP client with a colorful CLI for API testing.

## Features

- GET, POST, PUT, PATCH, DELETE and a subset of `curl` syntax
- JSON formatting and validation, with a built-in full-screen editor
- Saved requests, organised in groups (SQLite)
- Variables per environment (`{{base_url}}`, `{{token}}`)
- Expectations, to run a group as an API test
- Captured response values, such as a login token, for later requests
- Postman collection import and export
- Credentials encrypted at rest
- One-shot mode for scripts
- Line editing, arrow-key history and Tab completion

## Web version

**Try it: <https://curlbaby.vercel.app>**

[`web/`](web/) is a browser version with collections, environments, tests,
captures, `curl` paste and Postman import/export. Requests go straight from the
browser to the API, so it only reaches APIs that allow browser calls (CORS).
It stores data in the browser and needs no server.

## Quick start

Needs a JDK, version 17 or newer.

```bash
git clone https://github.com/mranandkumarsharma/cUrlBaby.git
cd cUrlBaby
./curlbaby.sh          # Windows: curlbaby.bat
```

```
> get jsonplaceholder.typicode.com/users/1
> curl -H "Accept: application/json" https://jsonplaceholder.typicode.com/posts/1
> help
```

A URL without a scheme is sent over `http://`.

## Commands

| Command | Purpose |
|---|---|
| `get` / `delete <url>` | Send a request |
| `post` / `put` / `patch <url>` | Send a request with an interactive body |
| `curl [options] <url>` | curl-style request |
| `json format\|compact\|validate\|edit <json>` | Work with JSON |
| `edit <file>` | Open a file in the built-in editor |
| `group create\|list\|show\|rename\|delete` | Manage groups |
| `api save\|list\|show\|edit\|delete` | Manage saved requests |
| `run <id> [-o file]` | Run a saved request, optionally saving the body |
| `api expect <id> status <code>\|contains <text>\|clear`, `test <group>` | API tests |
| `export <group> <file>`, `import <file> [group]` | Postman v2.1 |
| `env [list\|use <name>]` | Switch environment |
| `var [list\|set\|unset]` | Manage variables in the environment |
| `set timeout\|headers` | Settings for this session |
| `history [clear]`, `status`, `help`, `exit` | Utility |

More in the [API reference](docs/api-reference.md), [examples](docs/examples.md)
and [installation guide](docs/installation.md).

## Editor

Type `json` (or `edit` for other text) at a body prompt, use `json edit`, or run
`edit <file>`. It works like nano: `Ctrl-O` then Enter saves, `Ctrl-X` leaves.
When editing a saved request, it opens with the current body. To use another
program, set `CURLBABY_EDITOR`, for example `export CURLBABY_EDITOR=vim`.

## Variables

```
> env use local
> var set base_url http://localhost:8080
> get {{base_url}}/users
```

Placeholders work in URLs, headers and bodies. Saved requests keep them, so the
same request runs against whichever environment is active. Values whose names
contain `token`, `key`, `secret`, `password` or `auth` are masked in `var list`.

## Scripting

Pass a command as arguments to run it once. The response body goes to standard
output and everything else to standard error. The exit code is `1` on an error
or an HTTP status of 400 or above.

```bash
./curlbaby.sh get https://api.github.com/zen
./curlbaby.sh run 3 > response.json
./curlbaby.sh curl -H "Authorization: Bearer {{token}}" '{{base_url}}/me'
```

## API tests

```
> api expect 1 status 200
> api expect 1 contains "active"
> test users
```

To pass a value from one request to the next, capture it into a variable:

```
> api capture 1 token body data.token        # or: header X-Session
> api capture 2 clear
```

Then use `{{token}}` in a later request. Captures happen on `run` and `test`,
only when the request succeeds, and go into the active environment. `test` runs
requests in name order, so name them `1-login`, `2-profile`, and so on.

`./curlbaby.sh test users` exits with `1` if anything fails, so it works in CI.
A request without expectations passes on any status below 400.

## Your data

Saved requests and variables live in `~/curlbaby.db`, command history in
`~/.curlbaby_history`.

- Variables and headers whose names contain `token`, `key`, `secret`,
  `password`, `auth` or `cookie` are encrypted with the key in `~/.curlbaby.key`
  and masked when listed. Back up that file with the database: without it they
  cannot be read.
- This protects a database that is copied or shared, **not** an account that
  someone else can read, because the key sits beside it.
- URLs, request bodies and expectations are not encrypted. Exported collections
  are plain text.
- History lines that look like they carry credentials are not saved to disk.

Set `NO_COLOR` to turn colors off.

## Development

```bash
./build.sh   # compile into bin/
./test.sh    # build and run JUnit tests (downloads the runner on first use)
```

Released under the [MIT License](LICENSE). Libraries are vendored in `lib/`: JLine (BSD), Jackson (Apache 2.0),
SQLite JDBC (Apache 2.0) and SLF4J (MIT).
