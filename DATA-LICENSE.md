# Tower data license

`androidApp/src/main/assets/towers-us.tsp` is cell tower data from [OpenCelliD](https://opencellid.org), licensed
under [Creative Commons Attribution-ShareAlike 4.0](https://creativecommons.org/licenses/by-sa/4.0/) (CC BY-SA 4.0).

- **Source:** OpenCelliD's United States downloads (310 to 314), https://opencellid.org/downloads.php, taken on
  2026-11-28.
- **Changes:** repacked into a compact format by `scripts/build_towers.py`. Positions are rounded to about 5 m,
  ranges to 50 m and update times to the day; report counts stop at 1,000; some columns are left out, as are 2G and 3G cells
  with only one report.
- **Your rights:** the packed file is shared under the same license, CC BY-SA 4.0. You can extract, reuse and share
  it under those terms, with credit to OpenCelliD.

This covers the data file only, not the app's code.
