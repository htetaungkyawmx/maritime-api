"""Packs a GeoJSON map of the world's land into src/main/resources/geo/coastline.bin.gz for Coastline.java.

Get the map:  npm pack @geo-maps/earth-lands-500m@0.6.0   (then unpack it)
Run:          python3 tools/build_coastline.py package/map.geo.json src/main/resources/geo/coastline.bin.gz

Format, all big-endian 32-bit integers: for each ring, the number of points, then longitude and latitude of
the first point, then the difference from each point to the next. A zero ends the file. One unit is 0.00001 degree.
"""
import gzip
import json
import struct
import sys

UNITS = 100_000


def rings(node):
    kind = node["type"]
    if kind == "FeatureCollection":
        for f in node["features"]:
            yield from rings(f["geometry"])
    elif kind == "GeometryCollection":
        for g in node["geometries"]:
            yield from rings(g)
    elif kind == "Feature":
        yield from rings(node["geometry"])
    elif kind == "Polygon":
        yield from node["coordinates"]
    elif kind == "MultiPolygon":
        for polygon in node["coordinates"]:
            yield from polygon
    else:
        raise ValueError(f"unexpected {kind}")


source, target = sys.argv[1:]
with open(source) as f:
    world = json.load(f)

count = points = 0
# mtime=0 keeps the file identical when it is rebuilt from the same map
with open(target, "wb") as raw, gzip.GzipFile(fileobj=raw, mode="wb", mtime=0, filename="") as out:
    for ring in rings(world):
        xy = [(round(p[0] * UNITS), round(p[1] * UNITS)) for p in ring]
        assert xy[0] == xy[-1], "ring is not closed"
        # Coastline.java treats the map as flat. The only very wide edge should be the bottom of Antarctica.
        assert all(abs(a[0] - b[0]) < 180 * UNITS or max(a[1], b[1]) < -80 * UNITS for a, b in zip(xy, xy[1:])), \
            "edge crosses the date line"
        out.write(struct.pack(">3i", len(xy), *xy[0]))
        out.write(b"".join(struct.pack(">2i", b[0] - a[0], b[1] - a[1]) for a, b in zip(xy, xy[1:])))
        count += 1
        points += len(xy)
    out.write(struct.pack(">i", 0))
print(f"{count} rings, {points} points")
