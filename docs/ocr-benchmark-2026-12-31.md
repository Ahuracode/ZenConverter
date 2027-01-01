# English OCR recognition benchmark (2026-12-31)

Candidates, all run through the app's shared Bina line detector (`det_print`,
thr 0.2) with identical 48-px BGR crops, CTC greedy decoding, batch 16,
ONNX Runtime 1.32 CPU (1 thread, shared-CPU VM — absolute times are
pessimistic, ratios are meaningful):

1. `en_PP-OCRv4_mobile_rec` (bundled, 7.7 MB, 95-char dict)
2. `latin_PP-OCRv5_mobile_rec` (bundled, 7.9 MB, 502-char dict)
3. `PP-OCRv5_server_rec` (official ONNX from
   `PaddlePaddle/PP-OCRv5_server_rec_onnx`, 84.5 MB, 18,383-char dict,
   SHA-256 `d9dc333c…e94752`)
4. `PP-OCRv6_medium_rec` (official ONNX from
   `PaddlePaddle/PP-OCRv6_medium_rec_onnx`, 76.6 MB, 18,708-char dict,
   SHA-256 `9c09abf0…73ba`)

All PaddleOCR, Apache-2.0. Persian Bina OCR was not touched.

## Dataset

100 English book pages (1240×1754) rendered from public-domain Project
Gutenberg texts (Pride and Prejudice, Alice's Adventures in Wonderland,
The Adventures of Sherlock Holmes) with exact ground truth:
normal 30, small font (20–22 px) 20, punctuation-heavy 15, footnotes 15,
two-column 10, scanned-style (rotation/blur/noise/uneven light) 10.
Limitation: rendered pages, not physical scans; scanned category is a
degradation simulation. CER is character-weighted; WER is page-mean.
Peak RAM is whole-process RSS (Python + OpenCV + detector + recognizer),
so compare models, not absolute Android footprint.

## Results

| Model | CER | WER | ms/page | Peak RAM | Size | Pages CER>5% |
|---|---|---|---|---|---|---|
| en PP-OCRv4 mobile | 0.285% | 1.66% | 4,500 | 1,046 MB | 7.7 MB | 0 |
| **Latin PP-OCRv5 mobile** | **0.059%** | **0.28%** | **4,355** | **1,022 MB** | **7.9 MB** | **0** |
| PP-OCRv5 server | 37.83% | 39.88% | 17,268 | 3,352 MB | 84.5 MB | 59 |
| PP-OCRv6 medium | 1.68% | 1.92% | 28,625 | 3,246 MB | 76.6 MB | 3 |

Per-category CER (%):

| Category | en v4 | Latin v5 | v5 server | v6 medium |
|---|---|---|---|---|
| normal | 0.277 | 0.018 | 19.05 | 0.008 |
| small font | 0.240 | 0.118 | 67.59 | 4.67 |
| punctuation | 0.346 | 0.032 | 31.33 | 0.034 |
| footnotes | 0.487 | 0.012 | 9.50 | 0.014 |
| multi-column | 0.136 | 0.017 | 1.24 | 0.034 |
| scanned-style | 0.292 | 0.095 | 63.53 | 0.976 |

## Findings

- Latin PP-OCRv5 is best overall and best or near-best in every category,
  at mobile size/speed/RAM. It is the English default
  (`OcrModel.englishDefault`); en PP-OCRv4 stays as fallback.
- PP-OCRv6 medium is the most accurate on normal-size text (CER 0.008%)
  but collapses on some small-font pages (CER 4.67%, 3 pages >5%), and at
  76.6 MB, ~28.6 s/page and ~3.2 GB peak RSS in this harness it is not
  suitable as an on-device Android default. Not bundled.
- PP-OCRv5 server does not reproduce its advertised accuracy through this
  pipeline: near-perfect on some pages, catastrophic on 59/100, worst on
  long lines / small font / scanned-style. Width-capping crops made it
  worse, batch size was not the cause. Whatever preprocessing it expects,
  it is incompatible with the app's shared-detector crops as-is, and its
  size/RAM/speed rule it out on Android regardless. Not bundled.
- Android compatibility: bundled models run on onnxruntime-android 1.32
  (same version as this benchmark); server/v6 graphs load in ORT 1.32 CPU
  but their memory footprint makes on-device use impractical.
