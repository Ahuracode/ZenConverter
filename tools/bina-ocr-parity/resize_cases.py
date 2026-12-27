"""Writes random cv2.resize cases (uint8, gray and RGB) for ResizeParity.kt."""
import json, sys
from pathlib import Path
import cv2, numpy as np
from PIL import Image

out = Path(sys.argv[1]); out.mkdir(parents=True, exist_ok=True)
src = np.asarray(Image.open(sys.argv[2]).convert("RGB"))
rng = np.random.default_rng(7)
cases = []
def add(img, dw, dh, mode):
    k = len(cases)
    r = cv2.resize(img, (dw, dh), interpolation=cv2.INTER_AREA if mode == "AREA" else cv2.INTER_LINEAR)
    np.ascontiguousarray(img).tofile(out / f"{k}.in"); np.ascontiguousarray(r).tofile(out / f"{k}.out")
    cases.append(dict(k=k, w=img.shape[1], h=img.shape[0], c=1 if img.ndim == 2 else 3, dw=dw, dh=dh, mode=mode))
gray = np.asarray(Image.fromarray(src).convert("L"))
for _ in range(60):
    img = gray if rng.random() < .7 else src
    h = int(rng.integers(8, 200)); w = int(rng.integers(8, 700))
    y = int(rng.integers(0, img.shape[0] - h)); x = int(rng.integers(0, img.shape[1] - w))
    c = np.ascontiguousarray(img[y:y + h, x:x + w])
    kind = rng.integers(0, 5)
    if kind == 0: dw, dh = int(rng.integers(4, 3 * w)), int(rng.integers(4, 3 * h))      # anything
    elif kind == 1: dw, dh = max(1, w // 2), max(1, h // 2)                              # 2x down
    elif kind == 2: dw, dh = max(1, w // 3), max(1, h // 3)                              # 3x down
    elif kind == 3: dw, dh = int(w * rng.uniform(.3, .9)) + 1, int(h * rng.uniform(1.05, 1.6))  # mixed
    else: dw, dh = int(w * rng.uniform(1.1, 3)), int(h * rng.uniform(1.1, 3))             # upscale
    for mode in ("AREA", "LINEAR"):
        add(c, dw, dh, mode)
(out / "cases.json").write_text(json.dumps(cases))
print(len(cases), "cases")
