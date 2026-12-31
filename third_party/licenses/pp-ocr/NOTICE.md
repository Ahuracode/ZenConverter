# PP-OCR recognition models (English / Latin)

Bundled files:

- `app/src/main/assets/ocr/en-v4/rec.onnx` + `dict.txt` — `en_PP-OCRv4_mobile_rec`
  (7.4 MB, 95-char dictionary), ONNX export of the PaddleOCR model.
- `app/src/main/assets/ocr/latin-v5/rec.onnx` + `dict.txt` — `latin_PP-OCRv5_mobile_rec`
  (7.5 MB, 502-char dictionary), ONNX export of the PaddleOCR model.

Upstream: PaddleOCR (https://github.com/PaddlePaddle/PaddleOCR), licensed
**Apache-2.0**. The ONNX exports were taken from the Hugging Face mirrors
`tobiichioriguchi/en_PP-OCRv4_mobile_rec_onnx` and `monkt/paddleocr-onnx`
(both declare Apache-2.0); model weights are unmodified PaddleOCR weights.

SHA-256:

- en-v4/rec.onnx: `75e3265c26f9685818aaf0a41d380c888d3692810d8a15ffd4f1576de809dd58`
- latin-v5/rec.onnx: `614ffc2d6d3902d360fad7f1b0dd455ee45e877069d14c4e51a99dc4ef144409`
