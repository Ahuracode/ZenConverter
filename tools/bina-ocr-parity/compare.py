"""Compares Python reference JSON (microscopy.py) with the Kotlin harness JSON. Exit 1 on text mismatch."""
import json, sys
py, kt, names = sys.argv[1], sys.argv[2], sys.argv[3:]
ok = True
for n in names:
    a = json.load(open(f"{py}/{n}.json", encoding="utf-8"))
    b = json.load(open(f"{kt}/{n}.json", encoding="utf-8"))["pages"][0]
    same = a["text"] == b["text"]
    ok &= same
    mb = mc = 0.0
    for la, lb in zip(a["lines"], b["lines"]):
        mb = max(mb, max(abs(x - y) for x, y in zip(la["box"], lb["box"])))
        mc = max(mc, abs(la["confidence"] - lb["confidence"]))
        if la["text"] != lb["text"]:
            print(f"  line differs: py={la['text']!r} kt={lb['text']!r}")
    print(f"{n}: text identical={same} detector py={a['detector']} kt={b['detector']} "
          f"lines py={len(a['lines'])} kt={len(b['lines'])} max box diff={mb:.2f}px max conf diff={mc:.4f}")
sys.exit(0 if ok else 1)
