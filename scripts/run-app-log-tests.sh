#!/usr/bin/env bash
# Standalone JVM tests for the debug logger core (needs kotlinc + JDK 17).
# Usage: scripts/run-app-log-tests.sh
set -euo pipefail
root="$(cd "$(dirname "$0")/.." && pwd)"
cd "$root"
out="$(mktemp -d)"
trap 'rm -rf "$out"' EXIT
kotlinc -nowarn -include-runtime -d "$out/app-log-test.jar" \
  app/src/main/java/org/zenconverter/app/log/AppLog.kt \
  scripts/AppLogTest.kt
java -jar "$out/app-log-test.jar"
