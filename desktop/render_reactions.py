"""Bake Noto Color Emoji into Relay's premultiplied RGBA atlas format."""
import struct
import sys
from pathlib import Path

from PIL import Image, ImageDraw, ImageFont

font = ImageFont.truetype(sys.argv[1], 109)
choices = (Path(__file__).parent / "lean/RelayDesktop/reactions.txt").read_text().split()
size = 64
strip = Image.new("RGBA", (size * 6, size * ((len(choices) + 5) // 6)))
for i, emoji in enumerate(choices):
    glyph = Image.new("RGBA", (136, 136))
    ImageDraw.Draw(glyph).text((0, 4), emoji, font=font, embedded_color=True)
    strip.paste(glyph.resize((size, size), Image.Resampling.LANCZOS), (i % 6 * size, i // 6 * size))
Path(sys.argv[2]).write_bytes(struct.pack("<HH", *strip.size) + strip.convert("RGBa").tobytes())

# Individual tiles keep the full Unicode catalog out of the resident GPU atlas.
if len(sys.argv) > 3:
    directory = Path(sys.argv[2]).parent / "favorites"
    directory.mkdir(exist_ok=True)
    with (directory / "names").open("w") as names:
        for line in Path(sys.argv[3]).read_text().splitlines():
            if "; fully-qualified" not in line:
                continue
            emoji, _, name = line.split("# ", 1)[1].split(" ", 2)
            print(emoji, name, file=names)
            glyph = Image.new("RGBA", (136, 136))
            ImageDraw.Draw(glyph).text((0, 4), emoji, font=font, embedded_color=True)
            tile = glyph.resize((48, 48), Image.Resampling.LANCZOS)
            (directory / (emoji + ".rgba")).write_bytes(
                struct.pack("<HH", *tile.size) + tile.convert("RGBa").tobytes()
            )
