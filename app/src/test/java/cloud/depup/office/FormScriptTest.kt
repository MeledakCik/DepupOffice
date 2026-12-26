package cloud.depup.office

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Format & hitungan formulir: pola baku Acrobat dikenali tanpa pernah menjalankan JavaScript dari berkasnya. */
class FormScriptTest {
    private val rupiah = FormScript.format("AFNumber_Format(0, 2, 0, 0, \"Rp \", true);")
    private val tanggal = FormScript.format("AFDate_FormatEx(\"dd/mm/yyyy\");")

    @Test fun bilangan() {
        assertEquals("Rp 1.250.000", FormScript.show("1250000", rupiah, true).text)
        for (s in listOf("1.250.000", "1250000", "Rp 1.250.000")) assertEquals(s, "1250000", FormScript.accept(s, rupiah).raw)
        assertNotNull(FormScript.accept("dua belas", rupiah).error)
        val koma = FormScript.format("AFNumber_Format(2, 0, 0, 0, \"\", true);"); assertEquals("1,234.50", FormScript.show("1234.5", koma, true).text)
        val persen = FormScript.format("AFPercent_Format(0, 0);"); assertEquals("0.25", FormScript.accept("25", persen).raw); assertEquals("25%", FormScript.show("0.25", persen, true).text)
    }

    @Test fun tanggalDariBanyakCaraMengetik() {
        for (s in listOf("26121998", "26/12/1998", "26-12-1998", "26 Desember 1998", "26 Des 98", "1998-12-26")) assertEquals(s, "26/12/1998", FormScript.accept(s, tanggal).raw)
        for (s in listOf("31/02/1998", "31021998", "besok")) { val r = FormScript.accept(s, tanggal); assertNotNull(s, r.error); assertEquals("ketikan pengguna tidak dibuang", s, r.raw) }
    }

    @Test fun belumSelesaiDiketikTidakDitegur() {
        assertTrue(FormScript.partway("26/1", tanggal)); assertFalse(FormScript.partway("31021998", tanggal)); assertEquals("mis. 26/12/2026", FormScript.sample(tanggal, true))
        val umur = FormScript.range("AFRange_Validate(true, 17, true, 60);")!!; assertTrue(FormScript.partway("1", null, umur)); assertFalse(FormScript.partway("99", null, umur)); assertEquals("Isi antara 17 dan 60", FormScript.accept("99", null, umur).error)
    }

    @Test fun hitungan() {
        val v = mapOf("a" to listOf("2"), "b" to listOf("3,5"), "harga" to listOf("1250000"), "n" to listOf("3")); fun run(js: String) = FormScript.calc(js)!!.run { v[it].orEmpty() }
        assertEquals("5.5", run("AFSimple_Calculate(\"SUM\", new Array (\"a\", \"b\"));")); assertEquals("7", run("AFSimple_Calculate(\"PRD\", \"a, b\");"))
        assertEquals("3750000", run("event.value = this.getField(\"harga\").value * this.getField(\"n\").value;"))
    }

    /** Naskah di luar pola yang dikenal tidak dijalankan dan tidak mengunci isiannya. */
    @Test fun naskahAsingDiabaikan() {
        for (js in listOf("app.alert('x')", "this.submitForm('http://contoh.id')", "while(true){}", "event.value = app.response('?')")) { assertNull(js, FormScript.format(js)); assertTrue(js, FormScript.calc(js)?.known != true) }
    }
}
