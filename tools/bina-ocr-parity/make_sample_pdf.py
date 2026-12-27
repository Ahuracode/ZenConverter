"""Builds samples/sample_fa.pdf: a two-page vector PDF of shaped Persian text (Vazirmatn)."""
import sys
from pathlib import Path
from fpdf import FPDF

font = sys.argv[1] if len(sys.argv) > 1 else "Vazirmatn-Regular.ttf"
out = Path(__file__).with_name("samples") / "sample_fa.pdf"
pages = [
    ["آزمون نویسه‌خوانی فارسی", "",
     "این سند برای آزمودن تبدیل پی‌دی‌اف به متن ساخته شده است.",
     "هر صفحه نخست به تصویر تبدیل می‌شود و سپس خط‌به‌خط خوانده می‌شود.",
     "زبان فارسی از راست به چپ نوشته می‌شود و حروف آن به هم می‌پیوندند.",
     "تاریخ: ۱۴۰۵/۱۰/۰۶     شماره: ۳۸۲۱",
     "کتابخانه‌ها گنجینه‌های دانش و فرهنگ هر ملت هستند.",
     "خواندن کتاب ذهن را روشن و اندیشه را ژرف می‌کند."],
    ["صفحه دوم", "",
     "در این صفحه چند جمله کوتاه دیگر آمده است.",
     "باران پاییزی بر شیشه‌های پنجره می‌بارید.",
     "دانش‌آموزان با شوق به کلاس درس آمدند.",
     "قیمت این کتاب ۲۵۰٬۰۰۰ ریال است."],
]
pdf = FPDF(format="A4")
pdf.add_font("Vazirmatn", fname=font)
pdf.set_text_shaping(use_shaping_engine=True, direction="rtl", script="arab", language="fas")
for lines in pages:
    pdf.add_page()
    for i, line in enumerate(lines):
        pdf.set_font("Vazirmatn", size=20 if i == 0 else 15)
        pdf.cell(0, 13, line, align="R", new_x="LMARGIN", new_y="NEXT")
pdf.output(str(out))
print(out)
