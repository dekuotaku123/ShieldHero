"""Draws the ShieldHero shield icons (extension/icons/icon{16,48,128}.png) with only the stdlib.

Usage: python tools/gen_icons.py [out_dir]   (default: extension/icons next to this folder)
"""
import os, struct, sys, zlib

BLUE = (47, 111, 222)
DARK = (28, 74, 160)
WHITE = (255, 255, 255)
SS = 4  # supersampling per axis


def in_shield(x, y, inset=0.0):
    """Shield in unit coordinates: flat top, straight sides, curved sides meeting at a point."""
    top, side, mid, bottom = 0.08 + inset, 0.14 + inset, 0.55, 0.94 - inset * 1.4
    if y < top or y > bottom:
        return False
    if y <= mid:
        return side <= x <= 1 - side
    t = (y - mid) / (bottom - mid)            # 0 at mid, 1 at the point
    half = (0.5 - side) * (1 - t * t) ** 0.5  # elliptical taper to the tip
    return abs(x - 0.5) <= half


def in_check(x, y):
    """Thick check mark."""
    def near(ax, ay, bx, by, w):
        dx, dy = bx - ax, by - ay
        t = max(0.0, min(1.0, ((x - ax) * dx + (y - ay) * dy) / (dx * dx + dy * dy)))
        px, py = ax + t * dx, ay + t * dy
        return (x - px) ** 2 + (y - py) ** 2 <= w * w
    return near(0.33, 0.50, 0.46, 0.63, 0.06) or near(0.46, 0.63, 0.69, 0.36, 0.06)


def pixel(size, px, py):
    acc = [0.0, 0.0, 0.0, 0.0]
    for sy in range(SS):
        for sx in range(SS):
            x = (px + (sx + 0.5) / SS) / size
            y = (py + (sy + 0.5) / SS) / size
            if not in_shield(x, y):
                continue
            if size >= 32 and in_check(x, y):
                c = WHITE
            elif in_shield(x, y, 0.05 if size >= 32 else 0.07):
                c = BLUE
            else:
                c = DARK
            acc[0] += c[0]; acc[1] += c[1]; acc[2] += c[2]; acc[3] += 255
    n = SS * SS
    a = acc[3] / n
    if a == 0:
        return (0, 0, 0, 0)
    k = 255.0 / acc[3]
    return (round(acc[0] * k), round(acc[1] * k), round(acc[2] * k), round(a))


def png(size):
    rows = bytearray()
    for py in range(size):
        rows.append(0)
        for px in range(size):
            rows.extend(pixel(size, px, py))

    def chunk(kind, data):
        return struct.pack(">I", len(data)) + kind + data + struct.pack(">I", zlib.crc32(kind + data) & 0xFFFFFFFF)
    return (b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", size, size, 8, 6, 0, 0, 0))
            + chunk(b"IDAT", zlib.compress(bytes(rows), 9)) + chunk(b"IEND", b""))


def main():
    out = sys.argv[1] if len(sys.argv) > 1 else os.path.join(
        os.path.dirname(os.path.dirname(os.path.abspath(__file__))), "extension", "icons")
    os.makedirs(out, exist_ok=True)
    for size in (16, 48, 128):
        path = os.path.join(out, "icon%d.png" % size)
        with open(path, "wb") as f:
            f.write(png(size))
        print("wrote", path)


if __name__ == "__main__":
    main()
