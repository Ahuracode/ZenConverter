# 0033 - On-device Persian OCR (Bina 0.4 Microscopy, ONNX Runtime)

## Status

Accepted (fork: Ahuracode/ZenConverter).

## Context

Users need to turn photos and scanned PDFs of Persian text into editable text
without uploading them. [Bina 0.4 Microscopy](https://huggingface.co/Reza2kn/Bina-0.4-Microscopy)
is a 9.56M-parameter Persian page OCR shipped as ONNX models with a ~270-line
Python reference pipeline (`microscopy.py` + `bina_rtl.py`).

## Decision

- New targets for image and PDF inputs, grouped under a "Persian OCR" tab in the
  target picker: `ocr_txt`, `ocr_docx`, `ocr_pdf`, `ocr_json`.
- Engine: `com.microsoft.onnxruntime:onnxruntime-android:1.32.0`, CPU provider,
  arm64 only. Telemetry is switched off (`OrtEnvironment.setTelemetry(false)`),
  and the AAR's `TelemetryInitializer` provider and `ACCESS_NETWORK_STATE`
  permission are removed in the manifest, so OCR never touches the network.
- Models are bundled (not downloaded): `det_main.onnx`, `det_print.onnx`,
  `reader.int8.onnx` (the int8 reader, ~1.5x faster than FP32) and `vocab.json`
  in `assets/ocr/bina/` (~15 MB). They load as data through
  `OrtEnvironment.createSession(bytes)`.
- `ocr/core/` is a faithful pure-JVM Kotlin port of the reference pipeline:
  Pillow luma, OpenCV `resize` (INTER_AREA / INTER_LINEAR fixed-point, same
  coefficient tables and rounding), 8-connected components, minimum-area
  rectangles, both detectors at 1024 px long side, the confidence router, RTL
  column/row reading order, 64 px line crops with inverted reading for light text,
  batched CTC greedy decoding, `bina_rtl.flip`, and the duplicate/noise clean-up
  (rapidfuzz `partial_ratio`). It has no Android dependencies so
  `tools/bina-ocr-parity/` can run it on the JVM against the Python reference.
- PDF input reuses the PDF-to-image renderer: `writePdfToImageFiles` was split
  into `renderPdfPages(...)`, which both the image export and OCR call. OCR renders
  at 200 dpi (the reference CLI's default), capped at 3508 px / 12 MP.
- Outputs: TXT (`=== صفحه N ===` between pages), DOCX (bidi paragraphs, one per
  line, page break between pages), text PDF (Vazirmatn via `StaticLayout` on
  `PdfDocument`, which shapes Arabic script; each source page starts a PDF page),
  JSON (per page: size, detector, text, lines with `box`, `text`, `confidence`).
- Work runs in the foreground conversion service on `Dispatchers.Default`, with
  progress reported per page (and per reader batch); the existing Cancel stops it
  between detector passes and reader batches.

## Consequences

- APK grows by about 15 MB of models plus the ONNX Runtime arm64 library.
- The model licence is CC BY-NC 4.0: non-commercial use only, attribution in
  README, `third_party/THANKS.md`, the OCR target hint and
  `third_party/licenses/bina-0.4-microscopy/NOTICE.md`.
- Bit-exactness: the port matches generic (x86) OpenCV. OpenCV builds that use the
  ARM Carotene/KleidiCV HAL round some resize pixels differently (±1), which can
  change a character in rare lines; boxes and the rest stay identical.
- Not available on emulators (ONNX Runtime arm64 crashes under translation; see 0019).
- Very large photos are decoded at most 4096 px on the long side.
