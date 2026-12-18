#!/usr/bin/env bash
# Compiles the sources into bin/. Needs JDK 17 or newer.
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")"

if ! javac -version >/dev/null 2>&1; then
    echo "Error: a JDK (17 or newer) is required and 'javac' was not found on PATH." >&2
    exit 1
fi

sep=":"
case "${OSTYPE:-}" in msys*|cygwin*|win32) sep=";" ;; esac

rm -rf bin
mkdir -p bin
javac --release 17 -encoding UTF-8 -Xlint:all,-path,-processing,-classfile -Werror \
    -cp "lib/*${sep}." -d bin src/com/curlbaby/*.java
