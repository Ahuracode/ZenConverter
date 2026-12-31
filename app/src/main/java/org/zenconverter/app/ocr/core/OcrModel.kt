package org.zenconverter.app.ocr.core

/** Selectable OCR recognition models; line detection is shared. Pure JVM so it is unit-testable. */
enum class OcrModel(val key: String, val rtl: Boolean, val displayName: String) {
    PersianBina("fa_bina", rtl = true, displayName = "Reza2kn/Bina-0.4-Microscopy"),
    EnglishPpOcrV4("en_ppocr_v4", rtl = false, displayName = "PaddleOCR/en_PP-OCRv4_mobile_rec"),
    LatinPpOcrV5("latin_ppocr_v5", rtl = false, displayName = "PaddleOCR/latin_PP-OCRv5_mobile_rec");

    companion object {
        /** Default for English text (Latin PP-OCRv5); en PP-OCRv4 stays as fallback. */
        val englishDefault: OcrModel = LatinPpOcrV5

        /** Unknown or missing keys fall back to the Persian default. */
        fun fromKey(key: String?): OcrModel = entries.firstOrNull { it.key == key } ?: PersianBina
    }
}
