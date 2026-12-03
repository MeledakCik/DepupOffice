#!/usr/bin/env python3
"""Fixture benchmark Depup Office (Modul 16) — dokumen SINTETIS yang deterministik, bukan dokumen pribadi.

Menghasilkan:
  doc_10.docx, doc_100.docx, doc_500.docx   halaman teks (heading, paragraf, daftar, tabel kecil tiap 10 halaman)
  sheet_formula.xlsx                         5.000 baris × 6 kolom + kolom rumus (SUM/IF/VLOOKUP sederhana)
  manifest.json                              ukuran, jumlah objek & SHA-256 tiap fixture

Isi dibuat dari benih tetap → berkas identik di setiap mesin (hash sama = fixture sama).
Pemakaian: python3 tools/perf/make_fixtures.py [folder_keluaran]   (bawaan: build/perf-fixtures)
"""
import hashlib, json, os, random, sys, zipfile

FIXED_TIME = (2026, 1, 1, 0, 0, 0)   # stempel waktu zip tetap → hash stabil
WORDS = ("dokumen laporan anggaran kegiatan warga rapat bulanan kas sekretariat notulen jadwal piket ronda "
         "kebersihan lingkungan iuran bantuan sosial pemuda karang taruna kegiatan olahraga lomba agustus").split()


def zput(z, name, data):
    info = zipfile.ZipInfo(name, FIXED_TIME)
    info.compress_type = zipfile.ZIP_DEFLATED
    z.writestr(info, data)


def esc(s):
    return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")


def sentence(rng, n=14):
    w = [rng.choice(WORDS) for _ in range(n)]
    return (" ".join(w)).capitalize() + "."


def docx(path, pages, seed):
    rng = random.Random(seed)
    body, objs = [], {"paragraf": 0, "heading": 0, "daftar": 0, "tabel": 0, "halaman": pages}
    for p in range(1, pages + 1):
        body.append(f'<w:p><w:pPr><w:pStyle w:val="Heading1"/></w:pPr><w:r><w:t>Bagian {p}</w:t></w:r></w:p>')
        objs["heading"] += 1
        for _ in range(6):
            body.append(f'<w:p><w:r><w:t xml:space="preserve">{esc(" ".join(sentence(rng) for _ in range(3)))}</w:t></w:r></w:p>')
            objs["paragraf"] += 1
        for i in range(3):
            body.append(f'<w:p><w:pPr><w:numPr><w:ilvl w:val="0"/><w:numId w:val="1"/></w:numPr></w:pPr>'
                        f'<w:r><w:t>{esc(sentence(rng, 6))}</w:t></w:r></w:p>')
            objs["daftar"] += 1
        if p % 10 == 0:
            rows = "".join("<w:tr>" + "".join(f"<w:tc><w:p><w:r><w:t>{rng.randint(1, 999)}</w:t></w:r></w:p></w:tc>"
                                              for _ in range(4)) + "</w:tr>" for _ in range(5))
            body.append(f"<w:tbl><w:tblPr><w:tblW w:w=\"0\" w:type=\"auto\"/></w:tblPr>{rows}</w:tbl>")
            objs["tabel"] += 1
        if p < pages:
            body.append('<w:p><w:r><w:br w:type="page"/></w:r></w:p>')
    doc = ('<?xml version="1.0" encoding="UTF-8" standalone="yes"?>'
           '<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:body>'
           + "".join(body) + '<w:sectPr><w:pgSz w:w="11906" w:h="16838"/></w:sectPr></w:body></w:document>')
    with zipfile.ZipFile(path, "w") as z:
        zput(z, "[Content_Types].xml",
             '<?xml version="1.0" encoding="UTF-8"?><Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">'
             '<Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>'
             '<Default Extension="xml" ContentType="application/xml"/>'
             '<Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/>'
             '</Types>')
        zput(z, "_rels/.rels",
             '<?xml version="1.0" encoding="UTF-8"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">'
             '<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/>'
             '</Relationships>')
        zput(z, "word/document.xml", doc)
    return objs


def col(i):
    s = ""
    i += 1
    while i:
        i, r = divmod(i - 1, 26)
        s = chr(65 + r) + s
    return s


def xlsx(path, rows, seed):
    rng = random.Random(seed)
    out = []
    head = ["No", "Nama", "Iuran", "Bulan", "Denda", "Total", "Status"]
    out.append('<row r="1">' + "".join(f'<c r="{col(i)}1" t="inlineStr"><is><t>{h}</t></is></c>' for i, h in enumerate(head)) + "</row>")
    formulas = 0
    for r in range(2, rows + 2):
        cells = [f'<c r="A{r}"><v>{r - 1}</v></c>',
                 f'<c r="B{r}" t="inlineStr"><is><t>Warga {r - 1}</t></is></c>',
                 f'<c r="C{r}"><v>{rng.choice((10000, 15000, 20000, 25000))}</v></c>',
                 f'<c r="D{r}"><v>{rng.randint(1, 12)}</v></c>',
                 f'<c r="E{r}"><f>IF(D{r}&gt;6,C{r}*0.1,0)</f></c>',
                 f'<c r="F{r}"><f>C{r}*D{r}+E{r}</f></c>',
                 f'<c r="G{r}" t="str"><f>IF(F{r}&gt;100000,"Lunas","Cicil")</f></c>']
        formulas += 3
        out.append(f'<row r="{r}">' + "".join(cells) + "</row>")
    last = rows + 1
    out.append(f'<row r="{last + 1}"><c r="E{last + 1}" t="inlineStr"><is><t>Jumlah</t></is></c>'
               f'<c r="F{last + 1}"><f>SUM(F2:F{last})</f></c></row>')
    formulas += 1
    sheet = ('<?xml version="1.0" encoding="UTF-8" standalone="yes"?>'
             '<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><sheetData>'
             + "".join(out) + "</sheetData></worksheet>")
    with zipfile.ZipFile(path, "w") as z:
        zput(z, "[Content_Types].xml",
             '<?xml version="1.0" encoding="UTF-8"?><Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">'
             '<Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>'
             '<Default Extension="xml" ContentType="application/xml"/>'
             '<Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/>'
             '<Override PartName="/xl/worksheets/sheet1.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/>'
             '</Types>')
        zput(z, "_rels/.rels",
             '<?xml version="1.0" encoding="UTF-8"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">'
             '<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/>'
             '</Relationships>')
        zput(z, "xl/workbook.xml",
             '<?xml version="1.0" encoding="UTF-8"?><workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" '
             'xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><sheets>'
             '<sheet name="Iuran" sheetId="1" r:id="rId1"/></sheets></workbook>')
        zput(z, "xl/_rels/workbook.xml.rels",
             '<?xml version="1.0" encoding="UTF-8"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">'
             '<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/>'
             '</Relationships>')
        zput(z, "xl/worksheets/sheet1.xml", sheet)
    return {"baris": rows, "kolom": 7, "rumus": formulas}


def sha(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for b in iter(lambda: f.read(1 << 16), b""):
            h.update(b)
    return h.hexdigest()


def main():
    out = sys.argv[1] if len(sys.argv) > 1 else os.path.join("build", "perf-fixtures")
    os.makedirs(out, exist_ok=True)
    manifest = {}
    for pages in (10, 100, 500):
        p = os.path.join(out, f"doc_{pages}.docx")
        objs = docx(p, pages, seed=1600 + pages)
        manifest[os.path.basename(p)] = {"bytes": os.path.getsize(p), "objek": objs, "sha256": sha(p)}
    p = os.path.join(out, "sheet_formula.xlsx")
    objs = xlsx(p, 5000, seed=16)
    manifest[os.path.basename(p)] = {"bytes": os.path.getsize(p), "objek": objs, "sha256": sha(p)}
    with open(os.path.join(out, "manifest.json"), "w") as f:
        json.dump(manifest, f, indent=2, sort_keys=True)
    for k, v in manifest.items():
        print(f"{k:22s} {v['bytes']:>9d} B  {v['sha256'][:12]}")


if __name__ == "__main__":
    main()
