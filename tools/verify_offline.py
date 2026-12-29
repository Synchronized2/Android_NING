"""Check a release against the source roster, including all PNG scanlines and metadata."""
import json
from pathlib import Path
import sys
from zipfile import ZipFile
import zlib


def png_data(data):
    pos = 8
    chunks, pixels = [], []
    while pos < len(data):
        size = int.from_bytes(data[pos:pos + 4], "big")
        block = data[pos + 4:pos + size + 8]
        assert zlib.crc32(block) == int.from_bytes(data[pos + size + 8:pos + size + 12], "big")
        if block[:4] == b"IDAT":
            pixels.append(block[4:])
        else:
            chunks.append(block)
        pos += size + 12
    return chunks, zlib.decompress(b"".join(pixels))


def verify(apk):
    root = Path(__file__).resolve().parents[1] / "app/src/main/assets"
    with ZipFile(apk) as package:
        text = package.read("assets/live2d/aliases.tsv").decode()
        aliases = dict(row.split("\t") for row in text.splitlines())
        catalog = json.loads(package.read("assets/live2d/catalog.json"))
        files = [f for f in root.rglob("*") if f.is_file()]
        optimized = 0
        for file in files:
            name = file.relative_to(root).as_posix()
            result = package.read("assets/" + aliases.get(name, name))
            original = file.read_bytes()
            if result != original:
                assert name.endswith(".png") and png_data(result) == png_data(original), name
                optimized += 1
        print(f"PASS: {len(catalog)} characters, {len(files)} assets, "
              f"{len(aliases)} aliases, {optimized} losslessly repacked PNG files")


if __name__ == "__main__":
    verify(sys.argv[1])
