package cloud.depup.office

/**
 * Lebar kolom tabel di editor Word. Dulu tiap kolom dipaksa minimal 56dp: tabel dengan kolom sempit (mis. "No.")
 * jadi lebih lebar dari area tulis dan kolom terakhir terpotong, padahal di mode baca utuh.
 */
object TableFit {
    /**
     * [grid] = lebar kolom (twip) dari dokumen, [cols] = jumlah kolom menurut isi barisnya, [pxPerTwip] = skala kertas,
     * [avail] = lebar area tulis (px). Hasil: px per kolom, skala asli kertas, jumlahnya TIDAK PERNAH melebihi [avail].
     */
    fun columns(grid: List<Int>, cols: Int, pxPerTwip: Float, avail: Int): List<Int> {
        val n = maxOf(grid.size, cols, 1)
        val room = avail.coerceAtLeast(n)
        // kisi hilang / kurang kolom (sebagian aplikasi menulis gridCol tanpa lebar): kolom itu dapat lebar rata-rata
        val known = grid.filter { it > 0 }
        val mean = if (known.isEmpty()) 1.0 else known.average()
        val w = DoubleArray(n) { i -> grid.getOrNull(i)?.takeIf { it > 0 }?.toDouble() ?: mean }
        val sum = w.sum()
        val total = if (known.isEmpty()) room.toDouble() else minOf(room.toDouble(), sum * pxPerTwip).coerceAtLeast(n.toDouble())
        // dibulatkan dari posisi tepi (bukan per kolom) supaya jumlahnya tepat dan garis antarbaris selalu sejajar
        var acc = 0.0
        var prev = 0
        val out = ArrayList<Int>(n)
        for (i in 0 until n) {
            acc += w[i]
            val edge = Math.round(total * acc / sum).toInt().coerceIn(prev + 1, maxOf(prev + 1, total.toInt() - (n - 1 - i)))
            out.add(edge - prev)
            prev = edge
        }
        return out
    }
}
