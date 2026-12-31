#!/usr/bin/env bash
# Standalone JVM tests for OCR/document logic (needs kotlinc + JDK 17 on PATH).
# Usage: scripts/run-ocr-document-tests.sh
set -euo pipefail
root="$(cd "$(dirname "$0")/.." && pwd)"
cd "$root"
out="$(mktemp -d)"
trap 'rm -rf "$out"' EXIT
# BinaMicroscopy references ONNX Runtime; reuse the parity harness jar if present,
# otherwise fetch it (same version as tools/bina-ocr-parity/run.sh).
ort_ver="1.32.0"
jar="tools/bina-ocr-parity/build/onnxruntime-$ort_ver.jar"
mkdir -p "$(dirname "$jar")"
[ -f "$jar" ] || curl -sSL -o "$jar" "https://repo1.maven.org/maven2/com/microsoft/onnxruntime/onnxruntime/$ort_ver/onnxruntime-$ort_ver.jar"
kotlinc -nowarn -cp "$jar" -include-runtime -d "$out/ocr-document-test.jar" \
  app/src/main/java/org/zenconverter/app/ocr/core/*.kt \
  app/src/main/java/org/zenconverter/app/conversion/DocumentText.kt \
  scripts/OcrDocumentTest.kt
java -cp "$out/ocr-document-test.jar:$jar" org.zenconverter.app.OcrDocumentTestKt
