#!/usr/bin/env python3
"""Build androidApp/src/main/assets/oui.txt, the offline hardware-vendor list for Wireless mode.

Download the three public IEEE registries into one folder, then run:
    scripts/build_oui.py FOLDER
      oui.csv    https://standards-oui.ieee.org/oui/oui.csv      (MA-L, 24-bit)
      mam.csv    https://standards-oui.ieee.org/oui28/mam.csv    (MA-M, 28-bit)
      oui36.csv  https://standards-oui.ieee.org/oui36/oui36.csv  (MA-S, 36-bit)

Output: one "VENDOR<TAB>PREFIX,PREFIX,..." line per vendor. Prefixes are 6, 7 or 9 hex digits.
"""
import csv
import re
import sys
from collections import defaultdict
from pathlib import Path

SUFFIX = re.compile(
    r"[\s,.]+(inc|incorporated|corp|corporation|co|company|ltd|limited|llc|l\.l\.c|gmbh|ag|s\.?a|s\.?r\.?l|"
    r"b\.?v|a/s|oy|ab|plc|pte|pty|kg|kk|k\.k|international|technologies|technology|electronics)\.?$",
    re.I,
)


def short(name: str) -> str:
    name = re.sub(r"\s+", " ", name.replace("\t", " ")).strip().strip('"')
    for _ in range(4):
        cut = SUFFIX.sub("", name).rstrip(" ,.&(")
        if cut == name or len(cut) < 3:
            break
        name = cut
    return name[:40]


def main() -> None:
    src = Path(sys.argv[1])
    out = Path(__file__).resolve().parent.parent / "androidApp/src/main/assets/oui.txt"
    vendors = defaultdict(set)
    for f in ("oui.csv", "mam.csv", "oui36.csv"):
        with open(src / f, newline="", encoding="utf-8") as fh:
            for row in csv.DictReader(fh):
                prefix, org = row["Assignment"].strip().upper(), row["Organization Name"].strip()
                # Blocks that IEEE split into smaller ones, and unlisted owners, carry no useful name.
                if not org or org in ("Private", "IEEE Registration Authority"):
                    continue
                vendors[short(org)].add(prefix)
    out.parent.mkdir(parents=True, exist_ok=True)
    with open(out, "w", encoding="utf-8", newline="\n") as fh:
        for v in sorted(vendors):
            fh.write(f"{v}\t{','.join(sorted(vendors[v]))}\n")
    print(f"{out}: {len(vendors)} vendors, {sum(map(len, vendors.values()))} prefixes, {out.stat().st_size} bytes")


if __name__ == "__main__":
    main()
