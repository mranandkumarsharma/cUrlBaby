# cUrlBaby 🍼

A lightweight HTTP client with a colorful CLI for API testing.

## Features

- GET, POST, PUT, PATCH, DELETE and a subset of `curl` syntax
- JSON formatting, validation and editing in your own editor
- Saved requests, organised in groups (SQLite)
- Variables per environment (`{{base_url}}`, `{{token}}`)
- One-shot mode for scripts
- Line editing and arrow-key history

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
| `group create\|list\|show\|rename\|delete` | Manage groups |
| `api save\|list\|show\|delete`, `run <id>` | Manage and run saved requests |
| `env [list\|use <name>]` | Switch environment |
| `var [list\|set\|unset]` | Manage variables in the environment |
| `set timeout\|headers` | Settings for this session |
| `history [clear]`, `status`, `help`, `exit` | Utility |

More in the [API reference](docs/api-reference.md), [examples](docs/examples.md)
and [installation guide](docs/installation.md).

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

## Your data

Saved requests live in `~/curlbaby.db` and command history in
`~/.curlbaby_history`. Both may contain credentials; they are not encrypted,
and are made readable only by you on macOS and Linux. Set `NO_COLOR` to turn
colors off.

## Development

```bash
./build.sh   # compile into bin/
./test.sh    # build and run JUnit tests (downloads the runner on first use)
```

Libraries are vendored in `lib/`: JLine (BSD), Jackson (Apache 2.0),
SQLite JDBC (Apache 2.0) and SLF4J (MIT).
