"""Compile pinned public-domain Natural Earth polygons, without any user data."""
import gzip
import json
import pathlib
import re
import sys

src, dst = map(pathlib.Path, sys.argv[1:])
zones = json.loads(src.read_text(encoding="utf-8"))["features"]
lines = []
seen = set()
for feature in zones:
    tags = feature["properties"]
    code = tags["ISO_A2"]
    if not re.fullmatch(r"[A-Z]{2}", code):
        code = tags.get("ISO_A2_EH", "")
    if not re.fullmatch(r"[A-Z]{2}", code):
        continue
    g = feature["geometry"]
    if g["type"] not in ("Polygon", "MultiPolygon"):
        raise ValueError(g["type"])
    for polygon in [g["coordinates"]] if g["type"] == "Polygon" else g["coordinates"]:
        if not polygon or any(len(ring) < 4 for ring in polygon):
            raise ValueError(code)
        geom = "|".join(",".join(f"{n:.5f}" for xy in ring for n in xy[:2]) for ring in polygon)
        lines.append(f"{code}\t{geom}\n")
    seen.add(code)
assert len(seen) >= 200 and {"KR", "VN", "JP", "US", "SG", "NZ", "FR", "IT"} <= seen
dst.parent.mkdir(parents=True, exist_ok=True)
dst.write_bytes(gzip.compress("".join(lines).encode(), mtime=0))
print("OFFLINE_COUNTRY_PACK", len(seen), len(lines), dst.stat().st_size)
