from __future__ import annotations

from pathlib import Path
from PIL import Image, ImageDraw


def generate_verapocket_ico(out_path: Path) -> None:
    out_path.parent.mkdir(parents=True, exist_ok=True)
    size = 512
    img = Image.new("RGBA", (size, size), (0, 0, 0, 0))
    d = ImageDraw.Draw(img)

    # Soft mint circular badge with emerald ring
    m = 24
    d.ellipse([m, m, size - m, size - m], fill=(236, 253, 245, 255), outline=(16, 185, 129, 255), width=20)

    # Shield polygon
    shield_pts = [
        (256, 84),
        (402, 144),
        (402, 268),
        (376, 344),
        (320, 404),
        (256, 444),
        (192, 404),
        (136, 344),
        (110, 268),
        (110, 144),
    ]
    d.polygon(shield_pts, fill=(5, 150, 105, 255))

    # Inner white padlock body
    d.rounded_rectangle([188, 252, 324, 362], radius=18, fill=(255, 255, 255, 255))

    # Shackle arc
    d.arc([208, 176, 304, 286], start=180, end=360, fill=(255, 255, 255, 255), width=26)

    # Keyhole dot
    d.ellipse([238, 290, 274, 326], fill=(5, 150, 105, 255))

    img.save(
        out_path,
        format="ICO",
        sizes=[(16, 16), (24, 24), (32, 32), (48, 48), (64, 64), (128, 128), (256, 256)],
    )
    print(f"Generated {out_path}")


if __name__ == "__main__":
    generate_verapocket_ico(Path(__file__).resolve().parent.parent / "assets" / "verapocket.ico")
