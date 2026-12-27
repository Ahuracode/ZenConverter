# Bina OCR parity harness

Checks that the app's Kotlin port of Bina 0.4 Microscopy (`app/src/main/java/org/zenconverter/app/ocr/core/`)
reads the same text as the Python reference (`microscopy.py`, ONNX Runtime 1.32.0, `reader.int8.onnx`).
CI runs it in `.github/workflows/android-debug.yml` (job `ocr-parity`).

```bash
# models + microscopy.py/bina_rtl.py/vocab.json in $REF; needs JDK 17 and kotlinc on PATH
python3 $REF/microscopy.py img1.png img2.png --reader reader.int8.onnx --out py-out
tools/bina-ocr-parity/run.sh $REF kt-out img1.png img2.png
python3 tools/bina-ocr-parity/compare.py py-out kt-out img1 img2

# resize primitives vs cv2.resize
python3 tools/bina-ocr-parity/resize_cases.py /tmp/rz some.png
PARITY_MAIN=ResizeParityKt tools/bina-ocr-parity/run.sh /tmp/rz
```

`samples/sample_fa.pdf` (two pages of shaped Persian text, made by `make_sample_pdf.py`) is
rendered at 200 dpi for the PDF case. Note: OpenCV wheels for aarch64 use the Carotene/KleidiCV
HAL, whose INTER_LINEAR rounding differs by ±1 from generic OpenCV; compare on x86_64.
