"""Packs the places used to name a ship's port calls into src/main/resources/geo/ports.csv.gz for Ports.java.

Get the data:
  UN/LOCODE:  https://raw.githubusercontent.com/datasets/un-locode/main/data/code-list.csv   (UNECE, about 7 MB)
  GeoNames:   https://download.geonames.org/export/dump/DK.zip, SG.zip, MY.zip           (CC BY 4.0)
Run:          python3 tools/build_ports.py code-list.csv DK.zip SG.zip MY.zip src/main/resources/geo/ports.csv.gz

Each line: kind, id, name, lat, lon. Kinds, in the order a port call is named by:
  HARBOUR  a harbour or port in GeoNames: precise, but only for the countries given
  PORT     a UN/LOCODE location with a port: worldwide, positions to the nearest minute, many missing
  TOWN     a GeoNames town of 1,000 people or more, for harbours neither list places
"""
import csv
import gzip
import io
import re
import sys
import zipfile


def minutes(s):
    m = re.fullmatch(r"(\d{2,3})(\d{2})([NSEW])", s)
    if not m:
        return None
    v = int(m.group(1)) + int(m.group(2)) / 60
    return -v if m.group(3) in "SW" else v


def unlocode(path):
    with open(path, newline="", encoding="utf-8") as f:
        for r in csv.DictReader(f):
            if not r["Function"].startswith("1") or r["Change"].strip() == "X":
                continue
            parts = r["Coordinates"].split()
            if len(parts) != 2:
                continue
            lat, lon = minutes(parts[0]), minutes(parts[1])
            if lat is None or lon is None or abs(lat) > 90 or abs(lon) > 180:
                continue
            yield "PORT", r["Country"] + r["Location"], r["NameWoDiacritics"] or r["Name"], lat, lon


def geonames(path):
    with zipfile.ZipFile(path) as z:
        name = next(n for n in z.namelist() if n != "readme.txt")
        for line in io.TextIOWrapper(z.open(name), encoding="utf-8"):
            p = line.rstrip("\n").split("\t")
            if len(p) < 15:
                continue
            lat, lon = float(p[4]), float(p[5])
            if p[7] in ("HBR", "PRT"):
                yield "HARBOUR", "GN" + p[0], p[2], lat, lon
            elif p[6] == "P" and p[14].isdigit() and int(p[14]) >= 1000:
                yield "TOWN", "GN" + p[0], p[2], lat, lon


def main(unlocode_csv, *rest):
    zips, out = rest[:-1], rest[-1]
    rows = list(unlocode(unlocode_csv))
    for z in zips:
        rows.extend(geonames(z))
    order = {"HARBOUR": 0, "PORT": 1, "TOWN": 2}
    rows.sort(key=lambda r: (order[r[0]], r[1]))
    with gzip.open(out, "wt", encoding="utf-8", newline="") as f:
        w = csv.writer(f)
        for kind, pid, name, lat, lon in rows:
            w.writerow([kind, pid, name.replace(",", " ").strip(), f"{lat:.4f}", f"{lon:.4f}"])
    counts = {k: sum(1 for r in rows if r[0] == k) for k in order}
    print(out, counts)


if __name__ == "__main__":
    main(*sys.argv[1:])
