"""Convert Windows OCR JSON + manifest into the TSV consumed by :core:validateSamples."""
import base64
import json
import os

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
OUT = os.path.join(ROOT, "build", "validation")


def b64(text):
    return base64.b64encode(text.encode("utf-8")).decode("ascii")


def main():
    manifest = json.load(open(os.path.join(OUT, "manifest.json"), encoding="utf-8"))
    by_sample = {}
    for entry in manifest:
        by_sample.setdefault(entry["sample"], []).append(entry)
    for sample, entries in by_sample.items():
        entries.sort(key=lambda e: e["page"])
        lines_out = []
        for entry in entries:
            scale = entry["scale"]
            lines_out.append(
                "\t".join(
                    [
                        "PAGE",
                        str(entry["page"]),
                        f"{entry['widthPt']:.3f}",
                        f"{entry['heightPt']:.3f}",
                    ]
                )
            )
            for box in entry.get("imageBoxes", []):
                lines_out.append(
                    "\t".join(["OBJ", "IMAGE", f"{box[0]:.3f}", f"{box[1]:.3f}", f"{box[2]:.3f}", f"{box[3]:.3f}"])
                )
            layout_path = os.path.join(OUT, "layout", entry["name"] + ".tsv")
            if os.path.exists(layout_path):
                for raw in open(layout_path, encoding="utf-8"):
                    fields = raw.rstrip("\n").split("\t")
                    if len(fields) == 6:
                        lines_out.append("HINT\t" + "\t".join(fields))
            ocr_path = os.path.join(OUT, "ocr", entry["name"] + ".json")
            if not os.path.exists(ocr_path):
                continue
            ocr = json.load(open(ocr_path, encoding="utf-8-sig"))
            line_index = 0
            for line in ocr.get("lines", []):
                text = (line.get("text") or "").strip()
                if not text:
                    continue
                words = [w for w in line.get("words", []) if (w.get("text") or "").strip()]
                if not words:
                    continue
                x0 = min(w["x"] for w in words) / scale
                y0 = min(w["y"] for w in words) / scale
                x1 = max(w["x"] + w["w"] for w in words) / scale
                y1 = max(w["y"] + w["h"] for w in words) / scale
                font_size = max(1.0, (y1 - y0) * 0.8)
                lines_out.append(
                    "\t".join(
                        [
                            "LINE",
                            str(line_index),
                            f"{x0:.3f}",
                            f"{y0:.3f}",
                            f"{x1:.3f}",
                            f"{y1:.3f}",
                            f"{font_size:.3f}",
                            b64(text),
                        ]
                    )
                )
                for word in sorted(words, key=lambda w: w["x"]):
                    wx0 = word["x"] / scale
                    wy0 = word["y"] / scale
                    wx1 = (word["x"] + word["w"]) / scale
                    wy1 = (word["y"] + word["h"]) / scale
                    lines_out.append(
                        "\t".join(
                            [
                                "ELEM",
                                str(line_index),
                                f"{wx0:.3f}",
                                f"{wy0:.3f}",
                                f"{wx1:.3f}",
                                f"{wy1:.3f}",
                                b64(word["text"].strip()),
                            ]
                        )
                    )
                line_index += 1
        out_path = os.path.join(OUT, f"valid_{sample}.tsv")
        with open(out_path, "w", encoding="utf-8") as f:
            f.write("\n".join(lines_out) + "\n")
        print(f"{sample}: {len(entries)} pages -> {out_path}")


if __name__ == "__main__":
    main()
