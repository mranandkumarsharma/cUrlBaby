#!/usr/bin/env bash
# Builds, then runs the JUnit tests. The test runner is downloaded once into .tools/.
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")"

version=6.1.3
sha1=bb65bef57072d36433e8a863016163858c926113
jar=".tools/junit-platform-console-standalone-$version.jar"

if [ ! -f "$jar" ]; then
    mkdir -p .tools
    curl -fsSL -o "$jar.part" \
        "https://repo1.maven.org/maven2/org/junit/platform/junit-platform-console-standalone/$version/junit-platform-console-standalone-$version.jar"
    actual=$( (command -v sha1sum >/dev/null && sha1sum "$jar.part" || shasum -a 1 "$jar.part") | cut -d' ' -f1)
    [ "$actual" = "$sha1" ] || { echo "Checksum mismatch for $jar" >&2; rm -f "$jar.part"; exit 1; }
    mv "$jar.part" "$jar"
fi

./build.sh

sep=":"
case "${OSTYPE:-}" in msys*|cygwin*|win32) sep=";" ;; esac

# The launcher does not expand "lib/*", so list the jars.
runtime=".tools/test-classes${sep}bin"
for dependency in lib/*.jar; do runtime="$runtime$sep$dependency"; done

rm -rf .tools/test-classes
javac --release 17 -encoding UTF-8 -cp "bin${sep}lib/*${sep}$jar" -d .tools/test-classes \
    test/com/curlbaby/*.java
java --enable-native-access=ALL-UNNAMED -jar "$jar" execute --disable-banner --fail-if-no-tests \
    --class-path "$runtime" --scan-class-path .tools/test-classes
