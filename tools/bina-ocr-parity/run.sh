#!/usr/bin/env bash
# Usage: run.sh <model_dir> <out_dir> <image>...   (needs kotlinc and JDK 17 on PATH)
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
root="$(cd "$here/../.." && pwd)"
ort_ver="1.32.0"
jar="$here/build/onnxruntime-$ort_ver.jar"
mkdir -p "$here/build"
[ -f "$jar" ] || curl -sSL -o "$jar" "https://repo1.maven.org/maven2/com/microsoft/onnxruntime/onnxruntime/$ort_ver/onnxruntime-$ort_ver.jar"
kotlinc -nowarn -cp "$jar" -d "$here/build/parity.jar" \
  "$root"/app/src/main/java/org/zenconverter/app/ocr/core/*.kt "$here/BinaParity.kt" "$here/ResizeParity.kt"
main="${PARITY_MAIN:-BinaParityKt}"
kotlin -cp "$here/build/parity.jar:$jar" "$main" "$@"
