package cloud.depup.office

import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.zip.Deflater

/**
 * Simpan perubahan PDF dengan MENAMBAH di ujung berkas ("incremental update", ISO 32000-1 §7.5.6): byte aslinya tidak
 * disentuh, hanya objek yang berubah yang ditulis di belakangnya. Dibanding [PdfSave.write] (tulis ulang semuanya):
 *  - tanda tangan digital yang sudah ada tetap bisa diperiksa terhadap versi yang ditandatangani,
 *  - bagian yang tidak dimengerti Depup mustahil ikut rusak, dan
 *  - berkas puluhan MB selesai seketika karena tidak diurai & ditulis lagi satu per satu.
 * Berkas terkunci tetap terkunci: tambahan dienkripsi dengan kunci yang sama ([PdfFile.seal]).
 */
object PdfAppend {

    /** Tabel acuan rusak (disusun ulang saat dibuka) tidak punya pijakan untuk ditambah: pakai [PdfSave.write]. */
    fun can(f: PdfFile): Boolean = f.startXref >= 0 && f.trailer["Root"] is PRef

    /** Tulis [f] + perubahan dari [edit] ke [out]. Berkas yang tidak bisa ditambah ditulis ulang utuh. */
    fun write(f: PdfFile, out: OutputStream, edit: (PdfSave.Ctx) -> Unit) {
        if (!can(f)) { if (f.encrypted) throw PdfException("PDF terkunci ini rusak, jadi tidak bisa disimpan tanpa membuka kuncinya"); PdfSave.write(f, out, null, edit); return }
        val ctx = PdfSave.Ctx(f)
        edit(ctx)
        val w = PdfSave.Counting(out)
        w.write(f.data)
        if (ctx.objs.isEmpty()) { out.flush(); return }
        val last = f.data[f.data.size - 1].toInt()
        if (last != 10 && last != 13) w.ascii("\n")

        val rnd = SecureRandom()
        val offs = java.util.TreeMap<Int, Long>()
        for (n in ctx.objs.keys.sorted()) {
            offs[n] = w.n
            val g = f.genOf(n)
            w.obj(n, g, ctx.objs[n]) { b, str -> f.seal(b, n, g, str, rnd) }
        }

        val tr = PDict()
        for (k in listOf("Root", "Info", "Encrypt")) f.trailer[k]?.let { tr[k] = it }
        ctx.infoRef?.let { tr["Info"] = it }
        // bagian pertama ID tetap (kunci enkripsi diturunkan darinya), bagian kedua menandai versi baru
        val id = (f.res(f.trailer["ID"]) as? List<*>)?.mapNotNull { it as? PStr }
        val fresh = MessageDigest.getInstance("MD5").run { update(w.n.toString().toByteArray()); update(ByteArray(16).also { rnd.nextBytes(it) }); digest() }
        tr["ID"] = listOf(id?.firstOrNull() ?: PStr(fresh, true), PStr(fresh, true))
        tr["Prev"] = f.startXref.toLong()

        val at = w.n
        if (f.xrefStream) {
            val me = ctx.size
            offs[me] = at
            tr["Type"] = PName("XRef"); tr["Size"] = me + 1L; tr["W"] = listOf(1L, 8L, 2L); tr["Filter"] = PName("FlateDecode")
            val index = ArrayList<Any?>(); val body = ByteArrayOutputStream()
            for (run in runs(offs.keys)) {
                index.add(run.first.toLong()); index.add((run.last - run.first + 1).toLong())
                for (n in run) {
                    val o = offs.getValue(n); val g = f.genOf(n)
                    body.write(1); for (i in 7 downTo 0) body.write((o shr (8 * i)).toInt() and 0xFF); body.write(g shr 8); body.write(g)
                }
            }
            tr["Index"] = index
            w.obj(me, 0, PStream(tr, deflate(body.toByteArray())), null)   // tabel acuan tidak pernah dienkripsi
        } else {
            tr["Size"] = ctx.size.toLong()
            val sb = StringBuilder("xref\n0 1\n0000000000 65535 f\r\n")
            for (run in runs(offs.keys)) {
                sb.append(run.first).append(' ').append(run.last - run.first + 1).append('\n')
                for (n in run) sb.append(pad(offs.getValue(n), 10)).append(' ').append(pad(f.genOf(n).toLong(), 5)).append(" n\r\n")
            }
            w.ascii(sb.append("trailer\n").toString())
            w.write(PdfSave.bytes(tr, null))
            w.ascii("\n")
        }
        w.ascii("startxref\n$at\n%%EOF\n")
        out.flush()
    }

    /** Angka berjarak tetap; tanpa String.format karena %d mengikuti digit bahasa HP (٠١٢…). */
    private fun pad(v: Long, n: Int) = v.toString().padStart(n, '0')

    /** Nomor berurutan dikelompokkan: 4,5,6,9 → 4..6, 9..9. */
    internal fun runs(nums: Collection<Int>): List<IntRange> {
        val out = ArrayList<IntRange>()
        var a = 0; var b = -1
        for (n in nums) if (b >= a && n == b + 1) b = n else { if (b >= a) out.add(a..b); a = n; b = n }
        if (b >= a) out.add(a..b)
        return out
    }

    fun deflate(b: ByteArray): ByteArray {
        val d = Deflater(Deflater.BEST_COMPRESSION)
        try {
            d.setInput(b); d.finish()
            val out = ByteArrayOutputStream(b.size / 3 + 64); val buf = ByteArray(8192)
            while (!d.finished()) out.write(buf, 0, d.deflate(buf))
            return out.toByteArray()
        } finally { d.end() }
    }

    /** Stream baru yang dirapatkan (yang sangat pendek dibiarkan: hasil rapatannya malah lebih besar). */
    fun stream(body: ByteArray, dict: PDict = PDict()): PStream =
        if (body.size < 80) PStream(dict, body) else PStream(dict.also { it["Filter"] = PName("FlateDecode") }, deflate(body))
}
