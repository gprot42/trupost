"""Contact sheets from the audit: for each screen, every profile side by side at the same height, labelled."""
import os, sys
from PIL import Image, ImageDraw

HERE = os.path.dirname(os.path.abspath(__file__))
AUDIT = os.path.join(HERE, "audit")
OUT = os.path.join(HERE, "sheets")
ROW_HEIGHT = 700
PER_ROW = int(sys.argv[1]) if len(sys.argv) > 1 else 8

os.makedirs(OUT, exist_ok=True)
profiles = sorted(os.listdir(AUDIT))
screens = sorted({f for p in profiles for f in os.listdir(os.path.join(AUDIT, p)) if f.endswith(".png")})
for screen in screens:
    tiles = []
    for p in profiles:
        path = os.path.join(AUDIT, p, screen)
        if not os.path.exists(path):
            continue
        img = Image.open(path).convert("RGB")
        scale = ROW_HEIGHT / img.height
        img = img.resize((max(1, int(img.width * scale)), ROW_HEIGHT))
        label = Image.new("RGB", (img.width, 28), "white")
        ImageDraw.Draw(label).text((4, 6), p, fill="black")
        tile = Image.new("RGB", (img.width, ROW_HEIGHT + 28), "white")
        tile.paste(label, (0, 0))
        tile.paste(img, (0, 28))
        tiles.append(tile)
    for start in range(0, len(tiles), PER_ROW):
        chunk = tiles[start:start + PER_ROW]
        width = sum(t.width for t in chunk) + 10 * len(chunk)
        sheet = Image.new("RGB", (width, ROW_HEIGHT + 28), (200, 200, 200))
        x = 0
        for t in chunk:
            sheet.paste(t, (x, 0))
            x += t.width + 10
        sheet.save(os.path.join(OUT, f"{screen[:-4]}-{start // PER_ROW + 1}.png"))
print("sheets:", sorted(os.listdir(OUT)))
