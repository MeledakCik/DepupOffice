#!/usr/bin/env python3
"""Bandingkan dua log performa Depup Office (Modul 16).

  python3 tools/perf/compare.py baseline.csv baru.csv [--batas 10]

Log = berkas dari Setelan → "Ekspor log performa". Dikelompokkan per (skenario, layar, hz) — hanya kondisi yang
SETARA yang dibandingkan (refresh rate berbeda tidak dicampur). Per kelompok: jumlah sampel, median & p95 dari
p95_ms tiap sesi (atau waktu startup), % frame telat, latensi input p95, puncak heap.
Regresi (%) = (baru − baseline) / baseline × 100; > --batas (bawaan 10 %) ditandai SELIDIKI.
Kelompok dengan < 3 sampel ditandai "sampel kurang" — ulangi pengukuran (modul: ≥ 10 iterasi).
Keluar dengan kode 1 bila ada regresi di atas batas (untuk dipakai sebagai quality gate).
"""
import csv, math, sys
from collections import defaultdict


def pct(values, p):
    """Nearest-rank (sama dengan PerfLog.summarize di aplikasi)."""
    s = sorted(values)
    if not s:
        return float("nan")
    return s[min(len(s) - 1, max(0, math.ceil(p * len(s)) - 1))]


def regression(base, new):
    return 0.0 if base <= 0 else (new - base) / base * 100.0


def load(path):
    groups = defaultdict(list)
    with open(path, newline="", encoding="utf-8") as f:
        for row in csv.DictReader(f):
            key = (row.get("skenario", ""), row.get("layar", ""), row.get("hz", ""))
            groups[key].append(row)
    return groups


def num(rows, col):
    out = []
    for r in rows:
        try:
            v = r.get(col, "")
            if v != "":
                out.append(float(v))
        except ValueError:
            pass
    return out


def summarize(rows):
    metric = num(rows, "p95_ms")      # startup: p95_ms = waktu startup
    return {
        "n": len(rows),
        "median": pct(metric, 0.5),
        "p95": pct(metric, 0.95),
        "telat": pct(num(rows, "telat_pct"), 0.5),
        "input_p95": pct(num(rows, "input_p95_ms"), 0.95),
        "heap": max(num(rows, "heap_puncak_mb") or [float("nan")]),
    }


def fmt(x):
    return "-" if x != x else f"{x:.1f}"


def compare(base_path, new_path, limit=10.0, out=sys.stdout):
    base, new = load(base_path), load(new_path)
    bad = 0
    print(f"{'skenario/layar@hz':40s} {'n b/n':>7s} {'median b→n':>17s} {'p95 b→n':>17s} {'Δp95':>8s}  catatan", file=out)
    for key in sorted(set(base) | set(new)):
        name = f"{key[0]}/{key[1]}@{key[2]}"
        if key not in base or key not in new:
            print(f"{name:40s} {'':>7s} {'':>17s} {'':>17s} {'':>8s}  hanya ada di {'baru' if key in new else 'baseline'}", file=out)
            continue
        b, n = summarize(base[key]), summarize(new[key])
        d = regression(b["p95"], n["p95"])
        notes = []
        if min(b["n"], n["n"]) < 3:
            notes.append("sampel kurang")
        if d > limit:
            notes.append(f"SELIDIKI regresi > {limit:g}%")
            bad += 1
        print(f"{name:40s} {b['n']:>3d}/{n['n']:<3d} {fmt(b['median']):>8s}→{fmt(n['median']):<8s} "
              f"{fmt(b['p95']):>8s}→{fmt(n['p95']):<8s} {d:>+7.1f}%  {', '.join(notes)}", file=out)
    return bad


if __name__ == "__main__":
    args = [a for a in sys.argv[1:] if not a.startswith("--")]
    limit = 10.0
    if "--batas" in sys.argv:
        limit = float(sys.argv[sys.argv.index("--batas") + 1])
        args = [a for a in args if a != sys.argv[sys.argv.index("--batas") + 1]]
    if len(args) != 2:
        print(__doc__)
        sys.exit(2)
    sys.exit(1 if compare(args[0], args[1], limit) else 0)
