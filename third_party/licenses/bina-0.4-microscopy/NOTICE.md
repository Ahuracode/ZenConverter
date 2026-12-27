# Bina 0.4 Microscopy (bundled OCR model)

ZenConverter's on-device Persian OCR bundles these files from
[Reza2kn/Bina-0.4-Microscopy](https://huggingface.co/Reza2kn/Bina-0.4-Microscopy)
(revision `78886cef0ba985b47f9807a0a059f60be94087bc`), unmodified, under
`app/src/main/assets/ocr/bina/`:

| File | SHA-256 |
| --- | --- |
| `det_main.onnx` | `19834986995b2445d4242b4ddf691568fd9c62f23ad639310f460f8f839122b4` |
| `det_print.onnx` | `fe5aa44fa6092c79ee165a1f3fc741bb27e2c5f2d935cf099f0591a86a5b7ee8` |
| `reader.int8.onnx` | `6f63a4f371541961c46afe32a7887ff73d173458187eca2971bfd80a06c308e2` |
| `vocab.json` | `d4330d46b65dca6f328fa6191bf02240c819ad83d9216bd9c78c13de895048dc` |

The Kotlin code in `app/src/main/java/org/zenconverter/app/ocr/core/`
(`BinaMicroscopy.kt`, `BinaRtl.kt`) is a port of the model's reference pipeline
`microscopy.py` and `bina_rtl.py` from the same repository.

**Author:** Reza2kn (Bina OCR).
**License:** Creative Commons Attribution-NonCommercial 4.0 International
(CC BY-NC 4.0), https://creativecommons.org/licenses/by-nc/4.0/

The model and the code derived from it may be used, shared and adapted **for
non-commercial purposes only**, with attribution. This licence differs from the
rest of ZenConverter (AGPL-3.0-or-later): any commercial distribution of a build
that contains the OCR assets needs separate permission from the model's author.
