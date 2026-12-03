# Depup Office — Sistem Desain "Depup Fresh" (v3)

Sumber kebenaran: `app/src/main/java/cloud/depup/office/Ui.kt` (object `C`, `Theme`, dan komponen).
Semua layar memakai token ini, sehingga tema **terang/gelap** berganti otomatis tanpa mengubah layar.

## Prinsip
1. **Praktis** — aksi paling sering (Scan) selalu satu ketukan dari mana pun; tiap layar punya satu tujuan jelas.
2. **Rapi** — satu keluarga huruf (Inter Tight), radius 12–16dp, jarak kelipatan 4dp, daftar dikelompokkan dalam satu kartu bergaris pemisah.
3. **Mudah dimengerti** — label teks selalu tampil di navigasi & tombol alat; warna jenis berkas konsisten (PDF merah, Word biru, Excel hijau, Gambar ungu).
4. **Aksesibel** — lihat bagian Aksesibilitas.

## Navigasi
`Beranda · Dokumen · [Scan] · Alat · Saya`

| Tujuan | Isi |
|---|---|
| Beranda | Sapaan, kolom cari, kartu Scan, pintasan Buka PDF/Word/Excel/Lainnya, Buat baru, Template, Terakhir dibuka |
| Dokumen | Cari langsung, segmen Terkini / Ditandai / Hasil olahan (+ chip kategori) |
| Scan | Tombol tengah, langsung membuka kamera |
| Alat | Dikelompokkan: Kelola PDF · Gambar & foto · Tanda tangan & keamanan · Bagikan & ekspor |
| Saya | Brankas, privasi, penyimpanan, **tema (Ikuti HP/Terang/Gelap)**, ukuran huruf, format bawaan, dukungan |

## Token warna
Lapisan (Modul 09): **primitive** (nilai hex, hanya di `object C`) → **semantic** (`TEXT`, `MUTED`, `SURFACE`, `PRIMARY_C`, `ERROR_T` …) → **komponen** (`btn`, `chip`, `tile` membaca token semantik). Tema gelap hanya mengganti pemetaan, bukan logika komponen. Alias lama (`NAVY`, `TEAL`, …) menunjuk ke token semantik.

| Token | Terang | Gelap |
|---|---|---|
| `BG` | #F1F0EC | #0F0F0E |
| `SURFACE` | #FFFFFF | #1B1B1A |
| `SURFACE2` | #E8E6E1 | #272725 |
| `SURFACE3` | #DCD9D3 | #34342F |
| `LINE` | #E4E2DD | #2C2C29 |
| `LINE_STRONG` | #84817B | #6F6D68 |
| `TEXT` | #111111 | #F2F1EE |
| `MUTED` | #5E5B56 | #A3A19C |
| `PRIMARY` | #1652F6 | #1D56FF |
| `PRIMARY_C` | #E8EEFF | #19254D |
| `ON_PRIMARY_C` | #1652F6 | #8FAAFF |
| `SUCCESS_C` | #DCF5E4 | #15301F |
| `SUCCESS_T` | #14532D | #BDF2CF |
| `WARN_C` | #FDF0CC | #372A0C |
| `WARN_T` | #8A4508 | #F6C35A |
| `ERROR` | #C0262D | #FF8A8A |
| `ERROR_C` | #FCE4E4 | #3A1618 |
| `ERROR_T` | #8B1A1A | #FFC9C9 |

Teks di atas warna isian bebas memakai `C.on(bg)` (memilih hitam/putih yang kontrasnya lebih tinggi).
UI kamera & panel foto selalu gelap; halaman dokumen (Word/PDF) selalu "kertas putih" seperti di Word — tema aplikasi tidak pernah mengubah warna/font dokumen yang diekspor.

## Kontras (WCAG 2.1)
Diuji otomatis oleh `app/src/test/.../DesignTokensTest.kt` di kedua tema — build gagal bila token diubah tanpa memenuhi angka di bawah.

| Pasangan | Token | Terang | Gelap |
|---|---|---|---|
| Teks utama di latar | `TEXT` / `BG` | 16.6 : 1 | 17.0 : 1 |
| Teks utama di kartu | `TEXT` / `SURFACE` | 18.9 : 1 | 15.3 : 1 |
| Teks sekunder di latar | `MUTED` / `BG` | 5.9 : 1 | 7.4 : 1 |
| Teks sekunder di kolom/chip | `MUTED` / `SURFACE2` | 5.4 : 1 | 5.8 : 1 |
| Teks sekunder di item terpilih | `MUTED` / `SURFACE3` | 4.8 : 1 | 4.8 : 1 |
| Tautan/aksen di kartu (non-teks min 3:1) | `PRIMARY` / `SURFACE` | 5.9 : 1 | 3.1 : 1 |
| Teks tombol utama | `ON_PRIMARY` / `PRIMARY` | 5.9 : 1 | 5.5 : 1 |
| Teks di wadah biru lembut | `ON_PRIMARY_C` / `PRIMARY_C` | 5.1 : 1 | 6.6 : 1 |
| Status sukses | `SUCCESS_T` / `SUCCESS_C` | 7.9 : 1 | 11.4 : 1 |
| Peringatan | `WARN_T` / `WARN_C` | 6.3 : 1 | 8.6 : 1 |
| Galat | `ERROR_T` / `ERROR_C` | 7.7 : 1 | 11.0 : 1 |
| Lencana PDF | `PDF_FG` / `PDF_BG` | 4.6 : 1 | 6.9 : 1 |
| Lencana Word | `DOC_FG` / `DOC_BG` | 5.2 : 1 | 7.3 : 1 |
| Lencana Excel | `XLS_FG` / `XLS_BG` | 4.6 : 1 | 7.8 : 1 |
| Lencana Gambar | `IMG_FG` / `IMG_BG` | 5.0 : 1 | 7.4 : 1 |
| Batas kontrol (non-teks, min 3:1) | `LINE_STRONG` / `SURFACE` | 3.9 : 1 | 3.3 : 1 |

Semua teks ≥ 4,5 : 1 (AA), kontrol & lencana non-teks ≥ 3 : 1.

## Jarak (`Space`)
Skala 4 · 8 · 12 · 16 · 24 · 32 · 48 dp (`Space.XXS … XXL`), target sentuh `Space.TOUCH` = 48 dp. Angka lepas di layar baru perlu alasan tertulis (mis. editor padat, ukuran kertas).

## Tipografi (`Type`, sp, mengikuti ukuran huruf sistem — tinggi teks tidak dikunci)
| Peran | Ukuran | Bobot |
|---|---|---|
| Judul layar | 22–24 | Bold |
| Judul seksi | 18–19 | Bold, ditandai *heading* |
| Isi / judul baris | 15–16 | SemiBold |
| Keterangan | 13–14 | Regular |
| Minimum mutlak | 12 | (dijaga oleh `tv()`, `MIN_SP`) |

## Komponen (Ui.kt)
`btn` (utama/tonal, 48dp), `outlineBtn`, `iconBtn` (48dp + label TalkBack + tooltip), `ImageView.asButton()`,
`tappable()`, `field` (cincin fokus 2dp), `card`, `listCard` (MainActivity), `actionRow`, `tile`, `segmented`,
`filterChip`, `emptyState`, `sheet` + `sheetHeader` (tombol Tutup berlabel), `headingTv`.

## Ikon (Depup Solid)
Ikon 24dp bergaya **solid membulat**: bentuk penuh bersudut squircle, detail berupa lubang (bukan warna putih),
ujung garis bulat, celah kecil antar-bagian; glyph garis (panah, tutup, plus, centang) bertebal 2,2–2,5.
Warna selalu lewat tint di kode. Semua dibuat oleh `tools/icons/gen.py` — ubah/tambah ikon di sana, jangan edit
XML-nya langsung. `ic_bookmark_off` sengaja garis (pasangan sakelar `ic_bookmark`).

## Aksesibilitas
- Target sentuh minimal **48×48dp** untuk semua tombol, baris, chip (≥ 40dp + jarak), item navigasi 56dp.
- Setiap tombol ikon punya `contentDescription` (dan tooltip saat ditekan lama). Ikon dekoratif disembunyikan dari pembaca layar.
- Baris berkas dibacakan sebagai satu kalimat: nama, jenis, ukuran, waktu; aksi ⋮ dan penanda punya label sendiri.
- Judul seksi ditandai `isAccessibilityHeading` sehingga TalkBack bisa melompat per judul.
- Status terpilih (tab, segmen, chip, alat pita) diumumkan (`isSelected` / checkable).
- Teks minimal 12sp, mengikuti setelan ukuran huruf HP; halaman Privasi juga mengikuti (`textZoom`).
- Animasi pendek (≤ 320ms) dan otomatis mati bila "Hapus animasi" aktif di HP.
- Mode gelap ikut sistem atau dipilih manual di **Saya › Tampilan**.
