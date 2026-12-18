#!/usr/bin/env bash
# Builds if needed, then starts cUrlBaby. With arguments, runs that one command.
set -euo pipefail
dir="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"

if [ ! -f "$dir/bin/com/curlbaby/CurlBabyApp.class" ] ||
    [ -n "$(find "$dir/src" "$dir/lib" -newer "$dir/bin/com/curlbaby/CurlBabyApp.class" -print -quit)" ]; then
    "$dir/build.sh" >&2
fi

sep=":"
case "${OSTYPE:-}" in msys*|cygwin*|win32) sep=";" ;; esac

exec java --enable-native-access=ALL-UNNAMED -Dfile.encoding=UTF-8 \
    -cp "$dir/bin${sep}$dir/lib/*" com.curlbaby.CurlBabyApp "$@"
