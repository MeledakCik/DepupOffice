package cloud.depup.office

/**
 * Templat CV: satu kolom (mudah dibaca HRD & sistem lamaran kerja) dan dua kolom (bilah samping berwarna).
 * Isian ditandai (dalam kurung). Kolom disusun dengan tabel tanpa garis, bukan tab: titik dua & tanggal tetap sejajar
 * di editor, mode baca, Word, dan hasil cetak.
 */
object CvTemplate {
    private const val NAVY = "001156"
    private const val GREY = "4A5580"
    private const val WHITE = "FFFFFF"

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

    /** [sz] = setengah-poin; [align] 0 bawaan gaya, 1 paksa kiri, 2 kanan, 3 rata penuh. */
    private fun p(text: String, sz: Int = 21, bold: Boolean = false, color: String? = null, align: Int = 0,
                  before: Int = 0, after: Int = 40, left: Int = 0, hang: Int = 0, pExtra: String = ""): String = buildString {
        append("<w:p><w:pPr>").append(pExtra)
        append("<w:spacing w:before=\"$before\" w:after=\"$after\" w:line=\"259\" w:lineRule=\"auto\"/>")
        if (left > 0) append("<w:ind w:left=\"$left\" w:hanging=\"$hang\"/>")
        when (align) { 1 -> append("<w:jc w:val=\"left\"/>"); 2 -> append("<w:jc w:val=\"right\"/>"); 3 -> append("<w:jc w:val=\"both\"/>") }
        append("</w:pPr><w:r><w:rPr>")
        if (bold) append("<w:b/>")
        if (color != null) append("<w:color w:val=\"$color\"/>")
        append("<w:sz w:val=\"$sz\"/><w:szCs w:val=\"$sz\"/></w:rPr><w:t xml:space=\"preserve\">").append(esc(text)).append("</w:t></w:r></w:p>")
    }

    private fun bullet(text: String, color: String? = null) = p("•  $text", color = color, left = 220, hang = 220, after = 30)

    /** Judul bagian + garis tipis di bawahnya. Memakai gaya Judul 1 supaya muncul di navigasi Word. */
    private fun head(text: String, color: String = NAVY, before: Int = 200): String =
        p(text.uppercase(), sz = 23, bold = true, color = color, before = before, after = 90,
            pExtra = "<w:pStyle w:val=\"Heading1\"/><w:keepNext/><w:pBdr><w:bottom w:val=\"single\" w:sz=\"6\" w:space=\"2\" w:color=\"$color\"/></w:pBdr>")

    private class Cell(val xml: String, val fill: String? = null)

    private fun table(cols: List<Int>, rows: List<List<Cell>>, padX: Int = 0, padY: Int = 0, minH: Int = 0): String = buildString {
        append("<w:tbl><w:tblPr><w:tblW w:w=\"${cols.sum()}\" w:type=\"dxa\"/><w:tblBorders>")
        for (b in listOf("top", "left", "bottom", "right", "insideH", "insideV")) append("<w:$b w:val=\"nil\"/>")
        append("</w:tblBorders><w:tblLayout w:type=\"fixed\"/><w:tblCellMar>")
        append("<w:top w:w=\"$padY\" w:type=\"dxa\"/><w:left w:w=\"$padX\" w:type=\"dxa\"/><w:bottom w:w=\"$padY\" w:type=\"dxa\"/><w:right w:w=\"$padX\" w:type=\"dxa\"/>")
        append("</w:tblCellMar></w:tblPr><w:tblGrid>")
        for (c in cols) append("<w:gridCol w:w=\"$c\"/>")
        append("</w:tblGrid>")
        for (r in rows) {
            append("<w:tr>")
            if (minH > 0) append("<w:trPr><w:trHeight w:val=\"$minH\" w:hRule=\"atLeast\"/></w:trPr>")
            r.forEachIndexed { i, c ->
                append("<w:tc><w:tcPr><w:tcW w:w=\"${cols[i]}\" w:type=\"dxa\"/>")
                if (c.fill != null) append("<w:shd w:val=\"clear\" w:color=\"auto\" w:fill=\"${c.fill}\"/>")
                append("</w:tcPr>").append(c.xml).append("</w:tc>")
            }
            append("</w:tr>")
        }
        append("</w:tbl>")
    }

    /** Baris "label : isi". */
    private fun facts(width: Int, labelW: Int, vararg rows: Pair<String, String>): String =
        table(listOf(labelW, 220, width - labelW - 220), rows.map { (k, v) -> listOf(Cell(p(k, color = GREY)), Cell(p(":")), Cell(p(v))) })

    /** Baris tebal di kiri dengan rentang tahun rata kanan, lalu keterangan di bawahnya. */
    private fun entry(width: Int, title: String, period: String, place: String, before: Int = 0): String {
        val r = width * 32 / 100
        return table(listOf(width - r, r), listOf(listOf(
            Cell(p(title, sz = 22, bold = true, before = before, after = 0) + p(place, color = GREY, after = 50)),
            Cell(p(period, color = GREY, align = 2, before = before, after = 0)))))
    }

    fun fill(w: DocxWriter) {
        val tw = w.textWidthDxa()
        w.raw(p("(NAMA LENGKAP)", sz = 44, bold = true, color = NAVY, after = 0, align = 1, pExtra = "<w:pStyle w:val=\"Title\"/>"))
        w.raw(p("(Posisi yang dilamar)", sz = 24, color = GREY, after = 60))
        w.raw(p("(Kota)  |  (No. HP)  |  (Email)  |  (LinkedIn / Portofolio)", sz = 20, after = 0))
        w.raw(head("Ringkasan Profil"))
        w.raw(p("(Bidang) dengan pengalaman (jumlah) tahun di (industri). Terbiasa (keahlian utama) dan pernah (pencapaian terbaik, sertakan angka). Mencari peran sebagai (posisi) untuk (kontribusi yang ditawarkan).", align = 3))
        w.raw(head("Data Pribadi"))
        w.raw(facts(tw, tw * 27 / 100, "Tempat, Tanggal Lahir" to "(Kota, Tanggal)", "Jenis Kelamin" to "(L/P)", "Status" to "(Belum Menikah / Menikah)", "Alamat" to "(Alamat lengkap)"))
        w.raw(head("Pengalaman Kerja"))
        w.raw(entry(tw, "(Jabatan)", "(Bulan Tahun) – Sekarang", "(Nama Perusahaan), (Kota)"))
        w.raw(bullet("(Tugas utama dan hasilnya, misalnya: melayani 40 pelanggan per hari)"))
        w.raw(bullet("(Pencapaian dengan angka, misalnya: menurunkan salah kirim 15%)"))
        w.raw(entry(tw, "(Jabatan sebelumnya)", "(Tahun) – (Tahun)", "(Nama Perusahaan), (Kota)", before = 80))
        w.raw(bullet("(Tugas utama dan hasilnya)"))
        w.raw(head("Pendidikan"))
        w.raw(entry(tw, "(Nama Sekolah / Kampus)", "(Tahun) – (Tahun)", "(Jurusan), nilai akhir / IPK (Nilai)"))
        w.raw(head("Keahlian"))
        w.raw(table(listOf(tw / 2, tw - tw / 2), listOf(listOf(
            Cell(bullet("(Keahlian 1)") + bullet("(Keahlian 2)")), Cell(bullet("(Keahlian 3)") + bullet("(Bahasa: tingkat kemampuan)"))))))
        w.raw(head("Sertifikat & Organisasi"))
        w.raw(bullet("(Nama sertifikat / organisasi), (Penyelenggara), (Tahun)"))
    }

    /** Dua kolom: bilah samping berwarna (profil, keahlian, kontak) + riwayat di kanan. */
    fun fillTwoColumn(w: DocxWriter) {
        val tw = w.textWidthDxa()
        val side = tw * 36 / 100
        val pad = 200
        val left = p("(NAMA LENGKAP)", sz = 34, bold = true, color = WHITE, after = 0) +
            p("(Posisi yang dilamar)", sz = 22, color = "D5DBF0", after = 120) +
            p("(Dua atau tiga kalimat: latar belakang, kekuatan utama, dan posisi yang dituju.)", color = WHITE) +
            head("Keahlian", WHITE) + bullet("(Keahlian 1)", WHITE) + bullet("(Keahlian 2)", WHITE) + bullet("(Keahlian 3)", WHITE) + bullet("(Keahlian 4)", WHITE) +
            head("Bahasa", WHITE) + bullet("(Bahasa Indonesia: lancar)", WHITE) + bullet("(Bahasa Inggris: menengah)", WHITE) +
            head("Kontak", WHITE) + p("(No. HP)", color = WHITE) + p("(Email)", color = WHITE) + p("(Alamat singkat)", color = WHITE)
        // tanpa tabel bersarang (editor hanya bisa mengubah teksnya) → sisi kanan memakai paragraf biasa
        fun item(title: String, sub: String, before: Int = 0) = p(title, sz = 22, bold = true, before = before, after = 0) + p(sub, color = GREY, after = 50)
        val right = head("Data Pribadi", before = 0) +
            p("Lahir: (Kota, Tanggal)") + p("Jenis kelamin: (L/P)") + p("Status: (Belum Menikah / Menikah)") +
            head("Pengalaman") + item("(Jabatan)", "(Nama Perusahaan), (Tahun) – Sekarang") +
            bullet("(Tugas utama dan hasilnya)") + bullet("(Pencapaian dengan angka)") +
            item("(Jabatan sebelumnya)", "(Nama Perusahaan), (Tahun) – (Tahun)", 80) + bullet("(Tugas utama dan hasilnya)") +
            head("Pendidikan") + item("(Nama Sekolah / Kampus)", "(Jurusan), (Tahun) – (Tahun)") +
            item("(Sekolah sebelumnya)", "(Jurusan), (Tahun) – (Tahun)", 60) +
            head("Sertifikat & Organisasi") + bullet("(Nama kegiatan), (Tahun)")
        w.raw(table(listOf(side, tw - side), listOf(listOf(Cell(left, NAVY), Cell(right))), padX = pad, padY = 200, minH = 12400))
        w.raw(p("", sz = 4, after = 0))
    }
}
