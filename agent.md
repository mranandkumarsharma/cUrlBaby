# Agent guide — cUrlBaby

Interactive HTTP client. Java 17, no build tool; dependencies are vendored jars in `lib/`.

## Commands

```bash
./build.sh       # compiles with -Xlint -Werror into bin/
./test.sh        # build + JUnit tests
./curlbaby.sh    # run
```

## Layout (`src/com/curlbaby/`)

| File | Responsibility |
|---|---|
| `CurlBabyApp` | Wiring and main loop |
| `Console` | The only reader of stdin; history |
| `Completion` | Tab completion; update its lists when adding commands |
| `CommandProcessor` | Command dispatch |
| `ApiCollectionCommands` / `ApiCollectionManager` | Saved requests: UI / SQLite |
| `HttpRequestHandler`, `ApiRequest` | Sending, redirects, printing |
| `CurlParser`, `Tokenizer` | curl-style input |
| `Variables` | `{{name}}` substitution |
| `Secrets` | AES-GCM for credential variables and headers |
| `PostmanFormat`, `Assertion`, `Capture` | Import/export; expectations; values taken from responses |
| `JsonFormatter`, `TextEditor`, `UIManager` | JSON and terminal output |

## Web version

`web/` is static HTML/CSS/JS with no build step. Logic is in `core.js` (tested by
`node --test test/core.test.js`), UI in `app.js`. Keep it in step with the Java
rules. Never add a server-side proxy: it could be abused to reach other systems.
Deploy with `npx vercel --prod` from `web/`.

## Rules

- Never open another reader on `System.in`; use `Console`.
- Prompt answers must not enter history (`ask`, not `readCommand`).
- Never forward `Authorization` or `Cookie` across origins.
- Unsupported curl options are errors, never ignored.
- Store and print request templates; substitute variables only when sending.
- In one-shot mode only response bodies and requested listings go to stdout.
- Stay compatible with existing `~/curlbaby.db` and `~/.curlbaby_history`.
- SQL goes through prepared statements.
- Credentials (`Secrets.isSecret` names) are stored only encrypted and shown masked.
- Tests must not touch the real home directory. Note that Java ignores `$HOME`;
  use `-Duser.home=<temp dir>` when running the app by hand in a test.
- Add a test for every behaviour change. Keep `help`, README and `docs/` in step.

## Handoff

Read `handoff.md` (local only, never commit it) before starting, and update it
before you finish any task.
