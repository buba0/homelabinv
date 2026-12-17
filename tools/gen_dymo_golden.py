#!/usr/bin/env python3
"""Generates the DYMO protocol golden files (SPEC 16.3 "DYMO protocol").

The byte stream comes from labelle itself (pip install labelle==1.5.0), so the Java port in
DymoProtocol is checked against the original, not against itself.

Run: python tools/gen_dymo_golden.py core/src/test/resources/golden
Writes dymo-<name>.png (black ink on white) and dymo-<name>.bin (what labelle sends).
"""
import sys
from pathlib import Path

from PIL import Image, ImageDraw, ImageOps

from labelle.lib.devices.dymo_labeler import DymoLabelerFunctions


class Out:
    def __init__(self):
        self.data = bytearray()

    def write(self, b):
        self.data += bytes(b)


class In:
    def read(self, n):
        return bytes([0x00])  # status: ready, tape present


def encode(img_ink: Image.Image) -> bytes:
    # labelle burns pixels whose value is 1 (white in PIL mode "1"), so invert our black ink
    burn = ImageOps.invert(img_ink.convert("L")).convert("1")
    rotated = burn.transpose(Image.Transpose.ROTATE_270)
    stream = rotated.tobytes()
    row = (burn.height + 7) // 8
    lines = [list(stream[i : i + row]) for i in range(0, len(stream), row)]
    out = Out()
    DymoLabelerFunctions(devout=out, devin=In(), synwait=64).print_label(lines)
    return bytes(out.data)


def sample(width: int, height: int) -> Image.Image:
    img = Image.new("1", (width, height), 1)  # white
    d = ImageDraw.Draw(img)
    d.rectangle([0, 0, width - 1, height - 1], outline=0)  # 1-dot border
    for x in range(4, width - 4, 10):  # ruler ticks every 10 dots
        d.line([x, height - 1, x, height - (12 if (x - 4) % 50 == 0 else 6)], fill=0)
    d.line([0, 0, width - 1, height - 1], fill=0)
    d.rectangle([6, 6, 20, height // 2], fill=0)
    return img


def main(out_dir: str) -> None:
    out = Path(out_dir)
    out.mkdir(parents=True, exist_ok=True)
    for name, (w, h) in {"12mm-short": (120, 64), "12mm-long": (450, 64), "9mm": (90, 48), "6mm": (60, 32)}.items():
        img = sample(w, h)
        img.save(out / f"dymo-{name}.png")
        (out / f"dymo-{name}.bin").write_bytes(encode(img))
        print(name, w, h, len(encode(img)), "bytes")


if __name__ == "__main__":
    main(sys.argv[1] if len(sys.argv) > 1 else "golden")
