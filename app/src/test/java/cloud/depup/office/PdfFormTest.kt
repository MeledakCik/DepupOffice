package cloud.depup.office

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

/**
 * Isi formulir PDF: membaca isian, mengisinya, dan menyimpan tanpa merusak berkas aslinya. Berkas ujinya sintetis
 * (form/): formulir pendaftaran biasa, objek termampatkan, terkunci AES-256 (password "buka"), halaman diputar tanpa
 * gambar isian, dan kotak centang bergaya Acrobat.
 */
class PdfFormTest {
    private fun raw(n: String) = javaClass.classLoader!!.getResourceAsStream("form/$n.pdf")!!.readBytes()
    private class Work(val bytes: ByteArray, val password: String = "") {
        val form = PdfForm.of(PdfFile.open(bytes, password)); val st = FormState(form)
        operator fun get(n: String) = form.fields.first { it.name == n }
        /** Ketik seperti di layar: diterima atau ditolak menurut format isiannya. */
        fun type(n: String, v: String): String? { val x = this[n]; val r = FormScript.accept(v, x.format, x.range, form.local); st.edit(mapOf(x to r.raw)); return r.error }
        fun fill() {
            type("nama", "Siti Contoh – “Ayu”"); type("lahir", "26121998"); type("nik", "3277012612980001"); type("alamat", "Jalan Contoh No. 5\nKota Contoh"); type("harga", "1.250.000"); type("jumlah", "3")
            st.edit(mapOf(this["jk"] to this["jk"].spots[1].on, this["hobi_baca"] to this["hobi_baca"].spots[0].on, this["hobi_olah"] to "", this["didik"] to "s1", this["kota"] to "Garut"))
            st.inks["a"] = FormInk(100f, 40f, listOf(FormInk.Stroke(floatArrayOf(5f, 30f, 40f, 5f, 95f, 30f), 3f, 0xFF0B1F6B.toInt()))); st.edit(mapOf(this["ttd"] to "a"))
        }
        fun save(locked: Boolean) = ByteArrayOutputStream().also { FormSave.write(st, it, locked) }.toByteArray()
    }
    private fun words(f: PdfFile) = f.pages().joinToString("\n") { p -> PdfLayout.page(f, p).glyphs.joinToString("") { it.text } }

    @Test fun membacaIsian() {
        val w = Work(raw("acro")); val f = w.form
        assertEquals(listOf("nama", "lahir", "nik", "alamat", "jk", "hobi_baca", "hobi_olah", "didik", "kota", "harga", "jumlah", "total", "catatan", "ttd", "btn"), f.fields.map { it.name })
        assertEquals(PdfForm.Kind.RADIO, w["jk"].kind); assertEquals(listOf("L", "P"), w["jk"].spots.map { it.on })
        assertTrue(w["nik"].comb); assertEquals(16, w["nik"].maxLen); assertTrue(w["alamat"].multi); assertTrue(w["nama"].required)
        assertEquals("dd/mm/yyyy", (w["lahir"].format as FormScript.Format.Date).pattern); assertTrue(w["total"].auto); assertFalse(w["total"].fillable)
        assertEquals("SMA", w["didik"].labelOf(w["didik"].start)); assertEquals(1, w["catatan"].spots[0].page)
        assertEquals("tombol & hitungan otomatis tidak ikut antrean mengisi", 13, w.st.todo().size)
    }

    @Test fun hitunganOtomatisDanUrung() {
        val w = Work(raw("acro")); val awal = w.form.fields.map { w.st[it] }
        assertNull(w.type("harga", "1.250.000")); assertNull(w.type("jumlah", "3"))
        assertEquals("3750000", w.st[w["total"]]); assertEquals("Rp 3.750.000", w.st.shown(w["total"]).text)
        while (w.st.canUndo) w.st.undo()
        assertEquals(awal, w.form.fields.map { w.st[it] }); assertFalse(w.st.dirty)
        while (w.st.canRedo) w.st.redo()
        assertEquals("Rp 3.750.000", w.st.shown(w["total"]).text); assertTrue(w.st.dirty)
    }

    @Test fun simpanTerbukaTidakMenyentuhIsiAsli() = listOf("acro", "objstm").forEach { n ->
        val w = Work(raw(n)); w.fill(); val out = w.save(false)
        assertNull(n, FormSave.check(w.st, out, false))
        assertTrue("$n: isi asli harus utuh di depan", out.copyOf(w.bytes.size).contentEquals(w.bytes))
        val g = Work(out)
        for (k in listOf("nama", "lahir", "nik", "alamat", "jk", "hobi_baca", "hobi_olah", "didik", "kota", "harga", "jumlah", "total")) assertEquals("$n.$k", w.st[w[k]], g.st[g[k]])
        assertEquals("26/12/1998", g.st[g["lahir"]]); assertEquals("", g.st[g["hobi_olah"]])
        // isian yang tidak disentuh nilainya tetap, dan hasilnya masih bisa diisi lagi
        assertEquals("Isi awal", g.st[g["catatan"]]); assertTrue(g["nama"].fillable)
    }

    @Test fun simpanTerkunciMenjadiIsiHalaman() {
        val w = Work(raw("acro")); w.fill(); w.st.edit(marks1 = listOf(FormMark.Text(0, 1, 300f, 40f, "Tempelan bebas", 12f, -0x1000000)))
        val out = w.save(true); assertNull(FormSave.check(w.st, out, true))
        val f = PdfFile.open(out); assertNull(f.catalog["AcroForm"]); assertFalse(PdfForm.any(f))
        val t = words(f).replace(" ", ""); for (s in listOf("Siti", "26/12/1998", "Rp3.750.000", "Garut", "Tempelanbebas", "Isiawal")) assertTrue(s, s in t)
        assertFalse("teks bantuan tidak boleh ikut tersimpan", "tanganidisini" in t)
    }

    @Test fun formulirTerkunciTetapTerkunci() {
        val b = raw("aes256"); assertTrue(runCatching { PdfFile.open(b, "salah") }.exceptionOrNull() is PdfPasswordException)
        val w = Work(b, "buka"); w.fill()
        for (locked in listOf(false, true)) {
            val out = w.save(locked); assertNull(FormSave.check(w.st, out, locked, "buka"))
            assertTrue("hasilnya harus tetap minta password", runCatching { PdfFile.open(out, "") }.exceptionOrNull() is PdfPasswordException)
            if (!locked) Work(out, "buka").let { assertEquals("Siti Contoh – “Ayu”", it.st[it["nama"]]) }
        }
    }

    @Test fun halamanDiputar() {
        val w = Work(raw("putar")); val p = w.form.pages[0]; assertTrue(p.w > p.h)
        for (x in w.form.page(0)) for (s in x.spots) assertTrue(x.name, s.box[0] >= 0 && s.box[1] >= 0 && s.box[2] <= p.w && s.box[3] <= p.h)
        w.fill(); val t = words(PdfFile.open(w.save(true))).replace(" ", ""); assertTrue("26/12/1998" in t)
    }

    /** Tanda di layar harus duduk di tempat yang sama dengan gambar milik berkasnya. */
    @Test fun tandaMengikutiGambarBerkas() {
        val w = Work(raw("tanda")); fun s(n: String) = w[n].spots[0]
        assertEquals(listOf('4', '8', 'l', 'n'), listOf("centang", "silang", "bulat", "kotak").map { s(it).stamp!!.kind })
        assertEquals("huruf X biasa dibaca sebagai silang", '8', s("huruf X").stamp!!.kind); assertEquals(0xFF0000FF.toInt(), s("biru").stamp!!.color)
        for (x in w.form.fields) { val b = x.spots[0].box; val m = x.spots[0].stamp!!.box; assertTrue(x.name, m[0] >= b[0] && m[1] >= b[1] && m[2] <= b[2] && m[3] <= b[3] && m[2] - m[0] > (b[2] - b[0]) * 0.3f) }
        val o = ByteArrayOutputStream(); FormSave.canvas(w.form, o); assertNotNull(PdfFile.open(o.toByteArray()).pages().first())
    }

    @Test fun wajibYangKosong() {
        val w = Work(raw("acro")); assertEquals(listOf("nama", "jk"), w.st.missing().map { it.name })
        w.fill(); assertTrue(w.st.missing().isEmpty()); w.st.reset(); assertTrue(w.st.empty(w["nama"])); assertEquals(0, w.st.marks.size)
    }

    @Test fun drafMelanjutkanTanpaDianggapTersimpan() {
        val w = Work(raw("acro")); w.fill(); val b = Work(w.bytes)
        b.st.revive(w.st.edits().mapKeys { b[it.key.name] }, w.st.marks, w.st.inks)
        assertEquals(w.form.fields.map { w.st[it] }, b.form.fields.map { b.st[it] }); assertTrue(b.st.dirty); assertFalse(b.st.canUndo)
        b.st.saved(); assertFalse(b.st.dirty)
    }
}
