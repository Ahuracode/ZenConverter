# OCR/document unit tests

Standalone JVM checks for the v0.2.7 OCR and document logic, in the same style
as `scripts/FfmpegParametersTest.kt` (no Android SDK needed).

Run locally (needs `kotlinc` and JDK 17 on PATH):

```bash
scripts/run-ocr-document-tests.sh
```

Covered: OCR model selection/fallback, PP-OCR charset parsing (including the
bundled en/latin dicts), recognition crop-width cap, CTC greedy decoding,
RTL/LTR reading order, TXT/JSON/DOCX writers, blood-anydoc try/fallback
decisions, and Markdown-to-plain-text stripping.

CI runs the same script in the `unit-tests` job of
`.github/workflows/android-debug.yml`. On-device behaviour (WebView/Wasm,
real OCR accuracy) is not covered here.
