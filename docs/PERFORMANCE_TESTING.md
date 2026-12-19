# Pengujian Performa Depup Office (Modul 16)

Tujuan: klaim performa hanya dari **pengukuran yang dapat diulang**, regresi terdeteksi sebelum rilis.
Angka di bawah adalah **ambang usulan**, bukan hasil ukur — kalibrasi dari baseline perangkat nyata.

## 1. Alat

| Alat | Untuk | Tempat |
|---|---|---|
| Setelan → **Pantau kelancaran** | Pil langsung: Hz, p95 frame vs anggaran, % telat, latensi input p50/p95, heap/native, status daya | aplikasi |
| Setelan → **Ekspor log performa** | CSV satu baris per layar yang ditinggalkan (`sesi_layar`) + `startup_dingin` / `startup_hangat` + `buka_docx`/`buka_xlsx`/`buka_pptx` (mulai mengurai → isi siap tampil) + `tata_letak_docx` (pemenggalan halaman di WebView; kolom `layar` memuat jumlah halaman, mis. `ViewerActivity:500hal`) | aplikasi |
| `tools/perf/make_fixtures.py` | Fixture sintetis deterministik: Word 10/100/500 halaman, Excel 5.000 baris + rumus, `manifest.json` (SHA-256) | repo |
| `tools/perf/compare.py` | Bandingkan dua CSV: median, p95, regresi %, tandai > 10 % (kode keluar 1 = gagal gate) | repo |
| Perfetto / Android Studio Profiler | Trace penyebab (bagian `depup:work`, `depup:draft`, `depup:thumb`) & heap | Android Studio |

Log hanya berisi angka & nama layar — tidak ada isi dokumen atau nama berkas.

## 2. Protokol

1. **Build**: APK rilis dari CI (bukan debug, bukan emulator). Catat versi & commit (kolom `versi`, `commit` terisi otomatis).
2. **Perangkat**: catat model, RAM, refresh rate. Matriks minimal: 1 HP rendah, 1 menengah, 1 atas.
3. **Kondisi**: baterai > 50 %, tidak mengisi daya, Mode Hemat Daya mati, HP dingin (kolom `daya`, `termal`, `baterai_pct` tercatat — jangan bandingkan baris dengan kondisi berbeda).
4. **Fixture**: `python3 tools/perf/make_fixtures.py`, salin `build/perf-fixtures/*` ke HP. Cocokkan SHA-256 dengan `manifest.json`. Jangan pakai dokumen pribadi.
5. **Hapus log lama**, nyalakan *Pantau kelancaran*, jalankan tiap skenario **≥ 10 kali**.
6. Ekspor log → `baseline.csv`. Setelah perubahan, ulangi persis sama → `baru.csv`.
7. `python3 tools/perf/compare.py baseline.csv baru.csv` — hasil di dekat ambang: **ulangi** sebelum memutuskan.

Catatan: pil & baris `sesi_layar` memakai ± 600 frame TERAKHIR sebelum layar ditinggalkan (± 5–10 dtk). Untuk skenario
yang lebih panjang, tinggalkan layar tepat setelah bagian yang diukur.

## 3. Skenario wajib

| Skenario | Langkah | Validasi kebenaran |
|---|---|---|
| Startup dingin | Tutup paksa → buka (×10) | Beranda lengkap, "Baru dibuka" benar |
| Startup hangat | Kembali ke Home → buka lagi (×10) | Tab & posisi gulir tetap |
| Dokumen besar | Buka `doc_500.docx` → gulir cepat 30 dtk → keluar | Halaman 500 & tabel terakhir tampil; `buka_docx` & `tata_letak_docx` (500hal) tercatat, kerangka memuat tampil sampai halaman siap (tanpa layar kosong) |
| Mengetik | `doc_100.docx`, ketik 1 paragraf, Simpan | Isi tersimpan identik setelah dibuka ulang |
| Spreadsheet | `sheet_formula.xlsx`, ubah C2 → keluar | F2 & jumlah F5002 ikut berubah benar |
| Ekspor | `doc_100.docx` → PDF | PDF terbuka, 100+ halaman, sumber utuh |
| Siklus editor | Buka-tutup `doc_100.docx` 20× | `heap_puncak_mb` tidak naik terus |
| Soak | Pakai normal 30–60 menit | Tanpa crash/ANR, termal & heap stabil |

Fault injection (Modul 11/12): penyimpanan penuh, izin dicabut, berkas rusak, batal ekspor, matikan proses saat
menyimpan → dokumen terakhir yang berhasil disimpan harus tetap utuh.

## 4. Quality gate (usulan awal)

| Area | Kriteria |
|---|---|
| Startup & input | Regresi p95 > 10 % terhadap baseline kelas perangkat yang sama → selidiki |
| Frame | `telat_pct` < 1 % pada skenario normal |
| Memori | Tidak ada pertumbuhan tanpa batas setelah 20 siklus editor |
| Keandalan | Tanpa crash, ANR, atau kehilangan data pada suite wajib |
| Termal & energi | Dibandingkan pada kondisi setara saja |

Jangan memperbarui baseline hanya agar lulus; jangan membuang hasil buruk tanpa alasan tertulis.

## 5. CI

- Setiap perubahan: unit & correctness test (`testDebugUnitTest`) + uji alat benchmark (`tools/perf/test_compare.py`).
- Benchmark perangkat fisik: **belum otomatis** (tidak ada perangkat di CI) — jalankan manual sebelum rilis sesuai protokol di
  atas dan simpan CSV + commit SHA bersama catatan rilis.
- Belum dipakai: Macrobenchmark/JankStats (perlu modul uji + perangkat terhubung; AGP 9 & pemeriksaan tanda tangan aplikasi
  perlu disiapkan dulu) — kandidat langkah berikutnya.
