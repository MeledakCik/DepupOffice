package cloud.depup.office

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

/** Formulir tanpa isian asli (surat bertitik-titik, tabel, garis): tempat mengisinya dikenali dari halamannya. */
class FormGuessTest {
    private fun open(n: String): FormState {
        val form = PdfForm.of(PdfFile.open(javaClass.classLoader!!.getResourceAsStream("form/$n.pdf")!!.readBytes()))
        val t = FormGuess.text(form.f, form.pages[0].page); form.add(FormGuess.find(t, 0)); form.tongue(t.plain()); return FormState(form)
    }
    private fun FormState.at(l: String) = form.fields.first { it.label == l }

    @Test fun suratBertitikTitik() {
        val s = open("surat"); val l = s.form.fields
        assertEquals(listOf("Nama", "Tempat, Tanggal Lahir", "NIK", "Alamat", "No. HP/WA", "Pekerjaan", "Email", "Agama", "Menikah", "Belum menikah", "Cerai"), l.take(11).map { it.label })
        assertEquals(3, l.count { it.kind == PdfForm.Kind.CHECK }); assertEquals(1, l.count { it.kind == PdfForm.Kind.SIGN })
        assertEquals(PdfForm.Hint.PHONE, s.at("No. HP/WA").hint); assertEquals(PdfForm.Hint.EMAIL, s.at("Email").hint); assertTrue(FormGuess.formal(l))
    }

    @Test fun tahunTerpisahIkutTerisi() {
        val s = open("surat"); val m = FormGuess.date(s.form, s.at("Tanggal (Cimahi)"), FormScript.Moment(2026, 12, 26))
        assertEquals(mapOf("Tanggal (Cimahi)" to "26 Desember", "Dua angka tahun" to "26"), m.mapKeys { it.key.label })
    }

    @Test fun tabelDanPetak() {
        val s = open("tabel"); val nik = s.at("NIK"); assertTrue(nik.comb); assertEquals(16, nik.maxLen)
        assertTrue(s.at("kesehatan atau kebutuhan khusus").multi); assertEquals(3, s.form.fields.count { it.label.startsWith("Hubungan ") })
    }

    @Test fun laporanBukanFormulir() = assertTrue(open("laporan").form.fields.isEmpty())

    @Test fun hasilnyaTeksDiHalaman() {
        val s = open("garis"); assertTrue(s.form.fields.size >= 10); val x = s.form.fields.first { it.kind == PdfForm.Kind.TEXT }
        s.edit(mapOf(x to "Contoh Isian")); val o = ByteArrayOutputStream(); FormSave.write(s, o, true); assertNull(FormSave.check(s, o.toByteArray(), true))
        val f = PdfFile.open(o.toByteArray()); val g = PdfLayout.page(f, f.pages()[0]).glyphs
        val i = (0..g.size - 7).first { k -> (0 until 6).joinToString("") { g[k + it].text } == "Contoh" }; val b = x.spots[0].box
        assertTrue("teks harus duduk di kotaknya", g[i].x >= b[0] - 1f && g[i].x < b[0] + 12f && g[i].y in b[1]..b[3] + 1f)
    }

    @Test fun dataDiri() {
        val s = open("surat"); val d = mapOf("nama" to "Siti Contoh", "nik" to "3277012612980001", "tempat" to "Cimahi", "lahir" to "26/12/1998", "telepon" to "081234567890")
        val m = FormProfile.fill(s, d).mapKeys { it.key.label }
        assertEquals("Siti Contoh", m["Nama"]); assertEquals("Siti Contoh", m["Nama terang"]); assertEquals("Cimahi, 26 Desember 1998", m["Tempat, Tanggal Lahir"]); assertEquals("081234567890", m["No. HP/WA"]); assertFalse("Pekerjaan" in m)
        // dan sebaliknya: yang diketik bisa disimpan untuk formulir berikutnya
        s.edit(FormProfile.fill(s, d) + (s.at("Agama") to "Islam")); val learn = FormProfile.learn(s, emptyMap()); assertEquals("Siti Contoh", learn["nama"]); assertEquals("Islam", learn["agama"])
    }
}
