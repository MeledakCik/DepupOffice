#!/usr/bin/env python3
"""Uji alat benchmark (python3 tools/perf/test_compare.py)."""
import csv, io, os, tempfile, unittest, zipfile, subprocess, sys, json
sys.path.insert(0, os.path.dirname(__file__))
import compare

HEAD = "waktu,versi,commit,skenario,layar,hz,sampel,p50_ms,p95_ms,p99_ms,telat_pct,input_p50_ms,input_p95_ms,heap_puncak_mb,native_puncak_mb,daya,termal,baterai_pct,durasi_s".split(",")


def write(rows):
    f = tempfile.NamedTemporaryFile("w", suffix=".csv", delete=False, newline="")
    w = csv.DictWriter(f, fieldnames=HEAD)
    w.writeheader()
    for r in rows:
        w.writerow({**{k: "" for k in HEAD}, **r})
    f.close()
    return f.name


class T(unittest.TestCase):
    def test_percentile_nearest_rank(self):
        self.assertEqual(compare.pct(list(range(1, 101)), 0.95), 95)
        self.assertEqual(compare.pct([5], 0.95), 5)

    def test_regression_formula(self):
        self.assertAlmostEqual(compare.regression(100, 112), 12.0)
        self.assertAlmostEqual(compare.regression(100, 90), -10.0)

    def test_flags_regression_over_limit_and_separates_refresh_rates(self):
        base = write([{"skenario": "sesi_layar", "layar": "DocEditorActivity", "hz": "120", "p95_ms": str(8 + i * 0.01)} for i in range(10)]
                     + [{"skenario": "sesi_layar", "layar": "DocEditorActivity", "hz": "60", "p95_ms": "15"} for _ in range(10)])
        new = write([{"skenario": "sesi_layar", "layar": "DocEditorActivity", "hz": "120", "p95_ms": "9.5"} for _ in range(10)]
                    + [{"skenario": "sesi_layar", "layar": "DocEditorActivity", "hz": "60", "p95_ms": "15"} for _ in range(10)])
        out = io.StringIO()
        bad = compare.compare(base, new, 10.0, out)
        self.assertEqual(bad, 1)                       # hanya 120 Hz yang regresi (8.09 → 9.5 ≈ +17 %)
        self.assertIn("SELIDIKI", out.getvalue())

    def test_small_samples_flagged(self):
        base = write([{"skenario": "startup_dingin", "layar": "MainActivity", "hz": "120", "p95_ms": "800"}])
        new = write([{"skenario": "startup_dingin", "layar": "MainActivity", "hz": "120", "p95_ms": "805"}])
        out = io.StringIO()
        self.assertEqual(compare.compare(base, new, 10.0, out), 0)
        self.assertIn("sampel kurang", out.getvalue())

    def test_fixtures_are_deterministic_and_valid(self):
        here = os.path.dirname(__file__)
        a, b = tempfile.mkdtemp(), tempfile.mkdtemp()
        for d in (a, b):
            subprocess.run([sys.executable, os.path.join(here, "make_fixtures.py"), d], check=True, capture_output=True)
        ma = json.load(open(os.path.join(a, "manifest.json")))
        mb = json.load(open(os.path.join(b, "manifest.json")))
        self.assertEqual(ma, mb)                       # hash sama di setiap pembuatan
        with zipfile.ZipFile(os.path.join(a, "doc_500.docx")) as z:
            self.assertIn("word/document.xml", z.namelist())
            self.assertEqual(z.read("word/document.xml").count(b'w:type="page"'), 499)
        self.assertEqual(ma["sheet_formula.xlsx"]["objek"]["baris"], 5000)


if __name__ == "__main__":
    unittest.main()
