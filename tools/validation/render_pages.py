"""Render the sample PDFs and dump image boxes for offline core validation.

Usage: python tools/validation/render_pages.py
Outputs: build/validation/pages/*.png, build/validation/manifest.json
"""
import json
import os
import sys

try:
    import pymupdf
except ImportError:  # older package name
    import fitz as pymupdf

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
OUT = os.path.join(ROOT, "build", "validation")
PAGES = os.path.join(OUT, "pages")

SAMPLES = {
    "low_quality_scan": "低质扫描件.pdf",
    "tables_formulas": "带表格公式.pdf",
}


def main():
    os.makedirs(PAGES, exist_ok=True)
    manifest = []
    for key, rel_path in SAMPLES.items():
        doc = pymupdf.open(os.path.join(ROOT, rel_path))
        for index, page in enumerate(doc):
            rect = page.rect
            raw_scale = min(3.2, 2400.0 / max(rect.width, rect.height))
            scale = max(1.0, round(raw_scale * 4) / 4.0)
            pix = page.get_pixmap(matrix=pymupdf.Matrix(scale, scale), alpha=False)
            name = f"{key}_{index + 1:02d}"
            pix.save(os.path.join(PAGES, name + ".png"))
            image_boxes = []
            for info in page.get_image_info():
                box = info.get("bbox")
                if box:
                    image_boxes.append([round(float(v), 2) for v in box])
            manifest.append(
                {
                    "name": name,
                    "sample": key,
                    "page": index,
                    "widthPt": float(rect.width),
                    "heightPt": float(rect.height),
                    "scale": scale,
                    "widthPx": pix.width,
                    "heightPx": pix.height,
                    "imageBoxes": image_boxes,
                }
            )
            print(f"{name}: {rect.width:.1f}x{rect.height:.1f}pt scale={scale} images={len(image_boxes)}")
    with open(os.path.join(OUT, "manifest.json"), "w", encoding="utf-8") as f:
        json.dump(manifest, f, ensure_ascii=False, indent=2)


if __name__ == "__main__":
    main()
