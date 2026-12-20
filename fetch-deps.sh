#!/usr/bin/env bash
# Fetch pinned compile-time jars (not committed: binary). Hash-verified, fail-closed.
set -euo pipefail
cd "$(dirname "$0")"
mkdir -p app/libs
SHERPA_JAR=app/libs/sherpa-onnx-1.12.34.jar
SHERPA_SHA=704c3df2b552451f2267fbee974cde21cc871bb918b0ac1c307f5588c50de257
KOTLIN_JAR=app/libs/kotlin-stdlib-1.9.24.jar
KOTLIN_SHA=858b902696da9cf585ab9d98ffc1c2712269828354dfe9107e3711b084a36468
check() { [ -f "$1" ] && echo "$2  $1" | sha256sum -c - >/dev/null 2>&1; }
if ! check "$KOTLIN_JAR" "$KOTLIN_SHA"; then
  curl -fsSL -o "$KOTLIN_JAR.tmp" \
    https://repo1.maven.org/maven2/org/jetbrains/kotlin/kotlin-stdlib/1.9.24/kotlin-stdlib-1.9.24.jar
  echo "$KOTLIN_SHA  $KOTLIN_JAR.tmp" | sha256sum -c -
  mv "$KOTLIN_JAR.tmp" "$KOTLIN_JAR"
fi
if ! check "$SHERPA_JAR" "$SHERPA_SHA"; then
  TMP=$(mktemp -d); trap 'rm -rf "$TMP"' EXIT
  curl -fsSL -o "$TMP/sherpa.aar" \
    https://github.com/k2-fsa/sherpa-onnx/releases/download/v1.12.34/sherpa-onnx-1.12.34.aar
  (cd "$TMP" && unzip -qo sherpa.aar classes.jar)
  echo "$SHERPA_SHA  $TMP/classes.jar" | sha256sum -c -
  cp "$TMP/classes.jar" "$SHERPA_JAR"
fi
echo "Deps OK (pinned, hash-verified)"
