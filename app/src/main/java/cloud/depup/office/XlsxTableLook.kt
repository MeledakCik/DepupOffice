package cloud.depup.office

/**
 * Perkiraan rupa gaya Tabel Excel bawaan ("Format as Table": TableStyleLight/Medium/Dark1–28) — kepala berwarna &
 * baris belang. Dipakai BERSAMA oleh pratinjau ([XlsxHtml], jadi CSS) dan editor ([SheetData.look], jadi lapisan di atas gaya sel),
 * sehingga warna tabel di keduanya sama persis. Murni (tanpa Android), diuji di XlsxTableLookTest.
 */
object XlsxTableLook {
    /** Satu bagian tabel. Warna RGB (tanpa alfa); null = tidak diatur. Garis = [Border]. */
    class Part(
        val fill: Int? = null,
        val color: Int? = null,
        val bold: Boolean = false,
        val border: Int = 0,
        val borderBottom: Int = 0,
        val borderTop: Int = 0
    ) {
        fun css(): String = buildString {
            if (bold) append("font-weight:bold;")
            color?.let { append("color:").append(hex(it)).append(';') }
            fill?.let { append("background:").append(hex(it)).append(';') }
            if (border != 0) append("border:1px solid ").append(hex(Border.rgb(border))).append(';')
            if (borderBottom != 0) append("border-bottom:1px solid ").append(hex(Border.rgb(borderBottom))).append(';')
            if (borderTop != 0) append("border-top:2px double ").append(hex(Border.rgb(borderTop))).append(';')
        }

        /** [o] menimpa bagian ini (baris belang di atas isi tabel). */
        fun plus(o: Part?): Part = if (o == null) this else Part(
            o.fill ?: fill, o.color ?: color, bold || o.bold,
            if (o.border != 0) o.border else border, if (o.borderBottom != 0) o.borderBottom else borderBottom,
            if (o.borderTop != 0) o.borderTop else borderTop
        )
    }

    class Look(val header: Part, val band: Part?, val body: Part, val total: Part) {
        val banded: Part = body.plus(band)
    }

    private val overs = java.util.IdentityHashMap<Part, HashMap<CellStyle, CellStyle>>()

    /** Gaya sel [st] di atas bagian tabel [p]: format yang diatur langsung di sel tetap menang. Hasilnya dipakai ulang. */
    @Synchronized fun over(st: CellStyle, p: Part): CellStyle {
        if (overs.size > 256) overs.clear()
        return overs.getOrPut(p) { HashMap() }.getOrPut(st) {
            fun argb(rgb: Int?) = rgb?.let { (0xFF shl 24) or (it and 0xFFFFFF) } ?: 0
            CellStyle.intern(st.copy(
                fill = if (st.fill != 0) st.fill else argb(p.fill),
                // warna teks tabel (mis. putih di kepala berwarna) berlaku bila sel tidak punya warna teks sendiri
                color = if (st.color != 0) st.color else argb(p.color),
                bold = st.bold || p.bold,
                bL = if (st.bL != 0) st.bL else p.border,
                bR = if (st.bR != 0) st.bR else p.border,
                bT = if (st.bT != 0) st.bT else if (p.borderTop != 0) p.borderTop else p.border,
                bB = if (st.bB != 0) st.bB else if (p.borderBottom != 0) p.borderBottom else p.border
            ))
        }
    }

    private const val WHITE = 0xFFFFFF
    private const val BLACK = 0x000000
    private fun hex(rgb: Int) = "#%06x".format(rgb and 0xFFFFFF)

    /**
     * Rupa untuk gaya bernama [name] (null bila bukan gaya bawaan). [theme] = warna tema Excel menurut indeks
     * (0 lt1, 1 dk1, 2 lt2, 3 dk2, 4–9 accent1–6), RGB.
     */
    fun of(name: String?, theme: (Int) -> Int?): Look? {
        val m = Regex("TableStyle(Light|Medium|Dark)(\\d+)").find(name ?: "TableStyleMedium2") ?: return null
        val kind = m.groupValues[1]; val num = m.groupValues[2].toInt()
        val k = (num - 1) % 7
        val accent = (if (k == 0) (theme(1) ?: 0) else (theme(3 + k) ?: 0x4472C4)) and 0xFFFFFF
        val group = (num - 1) / 7
        fun t(v: Float) = OxUtil.tint(accent, v)
        fun line(rgb: Int) = Border.of(Border.THIN, rgb)
        val total = Part(bold = true, borderTop = Border.of(Border.DOUBLE, accent))
        return when (kind) {
            "Light" -> when (group) {
                0 -> Look(Part(bold = true, borderBottom = line(accent)), Part(fill = t(0.8f)), Part(), total)
                1 -> Look(Part(bold = true, color = WHITE, fill = accent), null, Part(borderBottom = line(t(0.4f))), total)
                else -> Look(Part(bold = true, border = line(accent)), Part(fill = t(0.8f)), Part(border = line(accent)), total)
            }
            "Medium" -> when (group) {
                0 -> Look(Part(bold = true, color = WHITE, fill = accent), Part(fill = t(0.8f)), Part(borderBottom = line(t(0.4f))), total)
                1 -> Look(Part(bold = true, color = WHITE, fill = BLACK), Part(fill = t(0.6f)), Part(fill = t(0.8f)), total)
                2 -> Look(Part(bold = true, color = WHITE, fill = accent, border = line(WHITE)), Part(fill = t(0.6f)), Part(fill = t(0.8f), border = line(WHITE)), total)
                else -> Look(Part(bold = true), Part(fill = t(0.6f)), Part(fill = t(0.8f), border = line(t(0.4f))), total)
            }
            else -> when (group) {
                0 -> Look(Part(bold = true, color = WHITE, fill = BLACK), Part(fill = OxUtil.tint(accent, -0.25f), color = WHITE), Part(fill = accent, color = WHITE), total)
                else -> Look(Part(bold = true, color = WHITE, fill = BLACK), Part(fill = t(0.4f)), Part(fill = t(0.6f)), total)
            }
        }
    }

    /** Bagian untuk baris [r] tabel (indeks 0-based) dengan rentang baris [r0]..[r1]. */
    fun partFor(look: Look, r: Int, r0: Int, r1: Int, headerRows: Int, totalRows: Int, stripes: Boolean): Part = when {
        r < r0 + headerRows -> look.header
        totalRows > 0 && r > r1 - totalRows -> look.total
        stripes && look.band != null && (r - r0 - headerRows) % 2 == 0 -> look.banded
        else -> look.body
    }
}
