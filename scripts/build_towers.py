#!/usr/bin/env python3
"""Packs OpenCelliD country files into the app's offline tower file.

    scripts/build_towers.py OUT.tsp 310.csv.gz 311.csv.gz ...

Download the files from https://opencellid.org/downloads.php (they need a free account). The data is licensed
CC BY-SA 4.0; the packed file is adapted from it and carries the same licence (see DATA-LICENSE.md).

Layout, all big-endian:
  "TSP1", u16 newest record as days since 1970, u16 network count, then per network: u8 radio, u16 mcc, u16 mnc
  u16 tile count, then per tile: i16 latitude row, i16 longitude column, u32 offset, u32 length, u32 unpacked length
  tiles, each zlib-compressed; offsets count from the end of the index
A tile covers 0.5 degrees. Unpacked it is a varint count, then columns of varints, one value per cell, sorted by
network, cell and area: network step, cell, area, latitude, longitude, range / 50 m, reports, days since 2000.
Cell restarts at each network; cell is a step, and area, latitude and longitude are zigzag steps from the previous row.
"""
import csv
import gzip
import math
import struct
import sys
import time
import zlib

RADIOS = ["GSM", "CDMA", "UMTS", "LTE", "NR"]
TILE = 0.5
UNIT = 20000  # positions in 1/20000 degree, about 5 m
DAY_2000 = 10957


def varint(x, out):
    while x > 127:
        out.append(x & 127 | 128)
        x >>= 7
    out.append(x)


def zz(x):
    return x * 2 if x >= 0 else -x * 2 - 1


def read(paths):
    cells, bad, few = {}, 0, 0
    for p in paths:
        with gzip.open(p, "rt", newline="") as f:
            for r in csv.reader(f):
                if r and r[0] == "radio":
                    continue
                try:
                    radio = RADIOS.index(r[0])
                    key = (radio, int(r[1]), int(r[2]), int(r[4]), int(r[3]))
                    lon, lat = float(r[6]), float(r[7])
                    row = (lat, lon, int(r[8]), int(r[9]), int(r[12]))
                except (ValueError, IndexError):
                    bad += 1
                    continue
                if not (math.isfinite(lat) and math.isfinite(lon) and -85 < lat < 85 and -180 <= lon < 180) or (lat == 0 and lon == 0) or min(key) < 0 or row[2] < 0 or row[3] < 0:
                    bad += 1
                    continue
                # 2G and 3G cells reported only once are often junk.
                if RADIOS[radio] not in ("LTE", "NR") and row[3] < 2:
                    few += 1
                    continue
                if key not in cells or cells[key][4] < row[4]:
                    cells[key] = row
    return cells, bad, few


def build(cells):
    nets = sorted({k[:3] for k in cells})
    net_id = {n: i for i, n in enumerate(nets)}
    tiles = {}
    for k, v in cells.items():
        tiles.setdefault((math.floor(v[0] / TILE), math.floor(v[1] / TILE)), []).append((net_id[k[:3]], k[3], k[4]) + v)
    newest = max(v[4] for v in cells.values()) // 86400
    head = bytearray(b"TSP1" + struct.pack(">HH", newest, len(nets)))
    for r, mcc, mnc in nets:
        head += struct.pack(">BHH", r, mcc, mnc)
    head += struct.pack(">H", len(tiles))
    body = bytearray()
    for (ty, tx) in sorted(tiles):
        rows = sorted(tiles[ty, tx])
        cols = [bytearray() for _ in range(8)]
        pn = pc = pa = py = px = 0
        for n, c, a, lat, lon, rng, samples, upd in rows:
            if n != pn:
                pc = 0
            y, x = round(lat * UNIT), round(lon * UNIT)
            for col, val in zip(cols, (n - pn, c - pc, zz(a - pa), zz(y - py), zz(x - px), min(rng, 100_000) // 50, min(samples, 1000), max(0, upd // 86400 - DAY_2000))):
                varint(val, col)
            pn, pc, pa, py, px = n, c, a, y, x
        raw = bytearray()
        varint(len(rows), raw)
        raw += b"".join(cols)
        z = zlib.compress(bytes(raw), 9)
        head += struct.pack(">hhIII", ty, tx, len(body), len(z), len(raw))
        body += z
    return bytes(head + body), len(nets), len(tiles), newest


def main():
    out, paths = sys.argv[1], sys.argv[2:]
    cells, bad, few = read(paths)
    data, nets, tiles, newest = build(cells)
    with open(out, "wb") as f:
        f.write(data)
    print(f"{len(cells):,} cells, {nets} networks, {tiles} tiles, {bad} rows skipped, {few} one-report 2G/3G cells left out, newest {time.strftime('%Y-%m-%d', time.gmtime(newest * 86400))}, {len(data) / 1e6:.2f} MB")


if __name__ == "__main__":
    main()
