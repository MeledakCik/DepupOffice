package cloud.depup.office

import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/*
 * Mesin dokumen Word (.docx) untuk editor ala Word.
 *
 * Prinsip utama: berkas asli TIDAK ditulis ulang dari nol. Dokumen dibaca sebagai token XML yang
 * menyimpan teks mentahnya; saat menyimpan, hanya bagian yang benar-benar diubah pengguna yang
 * disunting (teks, format karakter, format paragraf, paragraf/tabel/gambar baru atau yang dihapus,
 * pengaturan halaman). Semua yang lain (tema, header/footer, kotak teks, field, bookmark, komentar,
 * font tertanam, dsb.) keluar persis seperti aslinya.
 *
 * Berkas ini sengaja tanpa dependensi Android supaya bisa diuji di JVM biasa.
 */

// =============================================================================================
// Format
// =============================================================================================

/** Format karakter langsung (null = ikut gaya). Ukuran dalam setengah-poin seperti di Word. */
data class CharFmt(
    val b: Boolean? = null,
    val i: Boolean? = null,
    val u: Boolean? = null,
    val s: Boolean? = null,
    val color: Int? = null,  // ARGB; AUTO = otomatis
    val bg: Int? = null,     // ARGB stabilo/latar; NONE = tanpa stabilo (eksplisit)
    val sz: Int? = null,
    val font: String? = null,
    val va: Int? = null,     // 0 normal, 1 superskrip, 2 subskrip
    // --- yang menempel di huruf selain bentuknya (lihat DocxMarks.kt) ---
    /** Tujuan tautan: alamat, atau `#penanda` di dokumen ini. */
    val link: String? = null,
    /** Komentar yang menyorot huruf ini (id percakapan, urut naik); null = tidak ada. */
    val cm: List<Int>? = null,
    /** Huruf ini ([NOTE_CHAR]) adalah nomor catatan. */
    val note: NoteRef? = null,
    /** Huruf ini ([NOTE_CHAR]) adalah isi otomatis kop/kaki, mis. nomor halaman: instruksinya (lihat [DocField]). */
    val fld: String? = null,
    // --- perubahan yang dilacak (lihat DocxRevs.kt)
    val ins: Rev? = null,
    /** Huruf ini dihapus, tetapi penghapusannya belum diterima. */
    val del: Rev? = null,
    val was: FmtRev? = null
) {
    fun over(o: CharFmt?): CharFmt = if (o == null) this else CharFmt(
        o.b ?: b, o.i ?: i, o.u ?: u, o.s ?: s, o.color ?: color, o.bg ?: bg, o.sz ?: sz, o.font ?: font, o.va ?: va,
        o.link ?: link, o.cm ?: cm, o.note ?: note, o.fld ?: fld, o.ins ?: ins, o.del ?: del, o.was ?: was
    )

    /** Bentuk hurufnya saja, tanpa tautan/komentar/nomor catatan dan tanpa tanda perubahan. */
    val look: CharFmt get() = if (link == null && cm == null && note == null && fld == null && !tracked) this else copy(link = null, cm = null, note = null, fld = null, ins = null, del = null, was = null)
    val tracked: Boolean get() = ins != null || del != null || was != null
    fun sameLook(o: CharFmt) = b == o.b && i == o.i && u == o.u && s == o.s && color == o.color && bg == o.bg && sz == o.sz && font == o.font && va == o.va

    /** Tautan & komentar [o] dipasang ke bentuk huruf ini. */
    fun marked(o: CharFmt): CharFmt = if (link == o.link && cm == o.cm && note == o.note && fld == o.fld && ins == o.ins && del == o.del && was == o.was) this
        else copy(link = o.link, cm = o.cm, note = o.note, fld = o.fld, ins = o.ins, del = o.del, was = o.was)

    fun plusCm(id: Int): CharFmt = if (cm?.contains(id) == true) this else copy(cm = ((cm ?: emptyList()) + id).sorted())
    fun minusCm(id: Int): CharFmt = if (cm?.contains(id) != true) this else copy(cm = (cm - id).ifEmpty { null })

    companion object {
        const val AUTO = 0x00000001
        const val NONE = 0x00000000
        val EMPTY = CharFmt()
    }
}

/** Format paragraf langsung (null = ikut gaya). Satuan twip (1/20 pt). firstLine negatif = gantung. */
data class ParaFmt(
    val style: String? = null,
    val align: Int? = null,      // 0 kiri, 1 tengah, 2 kanan, 3 rata kiri-kanan
    val line: Int? = null,       // 240 = 1,0 baris (lineRule auto)
    val lineRule: String? = null,
    val before: Int? = null,
    val after: Int? = null,
    val left: Int? = null,
    val right: Int? = null,
    val firstLine: Int? = null,
    val numId: Int? = null,      // 0 = tanpa daftar (eksplisit)
    val ilvl: Int? = null,
    /** w:contextualSpacing — spasi atas/bawah diabaikan di antara paragraf bergaya sama (hanya dibaca). */
    val contextual: Boolean? = null,
    val tabs: List<TabStop>? = null,
    val edges: ParaEdges? = null,
    /** Tingkat kerangka 0–8 (9 = teks isi), bila ditulis langsung. */
    val outline: Int? = null,
    /** w:pageBreakBefore: paragraf ini selalu mulai di halaman baru (sering dari gaya judul babnya). */
    val newPage: Boolean? = null
) {
    fun over(o: ParaFmt): ParaFmt = ParaFmt(
        o.style ?: style, o.align ?: align, o.line ?: line, if (o.line != null) o.lineRule else lineRule,
        o.before ?: before, o.after ?: after, o.left ?: left, o.right ?: right, o.firstLine ?: firstLine,
        o.numId ?: numId, if (o.numId != null) o.ilvl else ilvl, o.contextual ?: contextual,
        TabStop.merge(tabs, o.tabs), o.edges ?: edges, o.outline ?: outline, o.newPage ?: newPage
    )
}

/** Ukuran halaman & margin dalam twip. */
data class PageSetup(val w: Int, val h: Int, val landscape: Boolean, val top: Int, val right: Int, val bottom: Int, val left: Int) {
    val textWidth: Int get() = (w - left - right).coerceAtLeast(1440)
}

// =============================================================================================
// Model yang dipakai editor
// =============================================================================================

sealed class EBlock {
    abstract fun deepCopy(): EBlock
    /**
     * Salinan BEKU untuk riwayat urungkan. Teks & larik format DIBAGI (keduanya tidak pernah diubah di tempat — selalu
     * diganti utuh), dan blok yang tidak berubah sejak titik urungkan sebelumnya memakai salinan beku yang SAMA.
     * Dulu tiap titik urungkan menyalin seluruh dokumen (larik format per huruf ikut disalin): dokumen 3 MB terasa
     * tersendat tiap mulai mengetik, dan 60 titik urungkan = 60 salinan dokumen di memori.
     */
    abstract fun freeze(): EBlock
    /** Pada salinan beku: blok hidup asalnya (untuk mengurungkan di tempat tanpa membangun ulang tampilan). */
    @JvmField var src: EBlock? = null
}

/**
 * Gambar yang sudah ada di dokumen. Tidak pernah diubah di tempat: edit = objek baru lewat [with] (urungkan membandingkan
 * identitas). Saat disimpan hanya atribut yang berubah yang ditulis ke XML aslinya ([Patcher]).
 */
/** Letak gambar mengambang (wp:anchor), EMU; [hAlign]/[vAlign] menggantikan jaraknya bila ada. */
data class PicAnchor(val hRel: String = "column", val hOff: Long = 0, val hAlign: String? = null, val vRel: String = "paragraph", val vOff: Long = 0, val vAlign: String? = null, val behind: Boolean = false, val wrap: String = "")

class ImgRef(
    val rId: String, val runStart: Int, val runEnd: Int, val cx: Long, val cy: Long, val crop: Crop = Crop.NONE,
    /** Satu gambar biasa berukuran jelas (bukan VML, grup, atau bentuk): ukuran & potongan bisa diubah. */
    val editable: Boolean = false,
    /** Isi gambarnya juga boleh diganti/diputar (bukan SVG dan belum diputar/dibalik lewat atribut Word). */
    val bakeable: Boolean = false,
    /** Isi baru; null = berkas media asli. */
    val media: PicMedia? = null,
    val style: PicStyle = PicStyle.NONE,
    /** Keterangan untuk pembaca layar (teks alternatif). */
    val alt: String = "",
    /** null = menempel di baris teks (inline). */
    val anchor: PicAnchor? = null,
    /** Ditambahkan / dihapus sebagai perubahan terlacak. */
    val ins: Rev? = null, val del: Rev? = null
) {
    fun tracked(ins: Rev?, del: Rev?) = ImgRef(rId, runStart, runEnd, cx, cy, crop, editable, bakeable, media, style, alt, anchor, ins, del)
    fun with(cx: Long = this.cx, cy: Long = this.cy, crop: Crop = this.crop, media: PicMedia? = this.media, style: PicStyle = this.style, alt: String = this.alt) =
        ImgRef(rId, runStart, runEnd, cx, cy, crop, editable, bakeable, media, style, alt, anchor, ins, del)
}

class EPara(
    /** id paragraf asli; -1 = paragraf baru. */
    val origin: Int,
    var text: String,
    var fmts: Array<CharFmt>,
    var pf: ParaFmt,
    /** Paragraf asli yang menjadi acuan format untuk paragraf baru (mis. hasil Enter). */
    var tpl: Int = origin
) : EBlock() {
    var images: MutableList<ImgRef> = ArrayList()
    var hasObject = false
    /** Diawali ganti halaman (w:br): isinya di halaman baru. Tanpa isi, barisnya tetap di halaman lama. */
    var pageBreak = false
    /** Diakhiri ganti halaman: paragraf ini di halaman lama, yang sesudahnya di halaman baru. */
    var breakAfter = false
    /** Paragraf pembawa pemisah bagian (section) tidak boleh dihapus. */
    var locked = false
    /** Komentar yang menempel di paragraf ini tanpa menyorot satu huruf pun. Tidak pernah diubah di tempat. */
    var points: List<Int> = emptyList()
    /** Nama penanda (bookmark) di paragraf ini: tujuan tautan dalam dokumen. Tidak pernah diubah di tempat. */
    var marks: List<String> = emptyList()
    /** Akhir paragraf ini ditambahkan / dihapus sebagai perubahan terlacak: tanpa itu, ia menyatu dengan paragraf sesudahnya. */
    var markIns: Rev? = null
    var markDel: Rev? = null
    /** Format paragraf sebelum perubahan terlacak. */
    var pfWas: ParaRev? = null
    /** Ganti halaman di paragraf ini ditambahkan / dihapus sebagai perubahan terlacak. */
    var brkIns: Rev? = null
    var brkDel: Rev? = null
    /** Tanda perubahan [o] disalin ke sini. */
    fun trace(o: EPara) { markIns = o.markIns; markDel = o.markDel; pfWas = o.pfWas; brkIns = o.brkIns; brkDel = o.brkDel }

    private var liveOf: Array<CharFmt>? = null
    private var liveIn: String? = null
    private var liveNow = ""
    /** Teks tanpa yang sudah dihapus. */
    val live: String get() {
        val f = fmts; if (liveOf === f && liveIn === text) return liveNow
        val t = if (f.none { it.del != null }) text else buildString(text.length) { for (k in text.indices) if (f.getOrNull(k)?.del == null) append(text[k]) }
        liveOf = f; liveIn = text; liveNow = t; return t
    }
    /** Paragraf ini seperti setelah semua penghapusannya diterima. */
    fun final(): EPara = if (brkDel == null && fmts.none { it.del != null }) this else EPara(origin, live, fmts.filter { it.del == null }.toTypedArray(), pf, tpl).also { it.images = images; it.hasObject = hasObject; it.pageBreak = pageBreak && brkDel == null; it.breakAfter = breakAfter && brkDel == null; it.locked = locked; it.points = points; it.marks = marks }
    /** Seluruh isinya beserta batas akhirnya sudah dihapus. */
    val erased: Boolean get() = markDel != null && images.all { it.del != null } && !hasObject && (!pageBreak && !breakAfter || brkDel != null) && (text.isEmpty() || fmts.all { it.del != null })
    /** Ada perubahan terlacak yang belum diputuskan di paragraf ini. */
    val revised: Boolean get() = markIns != null || markDel != null || pfWas != null || brkIns != null || brkDel != null || fmts.any { it.tracked } || images.any { it.ins != null || it.del != null }

    override fun deepCopy(): EPara = EPara(origin, text, fmts.copyOf(), pf, tpl).also {
        it.images = ArrayList(images); it.hasObject = hasObject; it.pageBreak = pageBreak; it.breakAfter = breakAfter; it.locked = locked; it.points = points; it.marks = marks
        it.trace(this)
    }

    /** Komentar & nomor catatan yang ada di paragraf ini, urut kemunculannya. Dihitung sekali per larik format. */
    class Anno(val cms: List<Int>, val notes: List<NoteRef>)
    private var annoOf: Array<CharFmt>? = null
    private var annoNow: Anno = NO_ANNO
    fun anno(): Anno {
        val f = fmts
        if (annoOf === f) return annoNow
        var c: LinkedHashSet<Int>? = null; var n: ArrayList<NoteRef>? = null; var last: CharFmt? = null
        for (x in f) {
            if (x === last && x.note == null) continue
            last = x
            x.cm?.let { (c ?: LinkedHashSet<Int>().also { s -> c = s }).addAll(it) }
            x.note?.let { (n ?: ArrayList<NoteRef>().also { s -> n = s }).add(it) }
        }
        val a = if (c == null && n == null) NO_ANNO else Anno(c?.toList() ?: emptyList(), n ?: emptyList())
        annoOf = f; annoNow = a
        return a
    }

    /** Salinan beku terakhir paragraf hidup ini (dipakai ulang selama isinya belum berubah). */
    @JvmField var frozen: EPara? = null

    /** Isi sama persis dengan [o] (perbandingan identitas — murah). */
    fun sameAs(o: EPara): Boolean {
        if (o.text !== text || o.fmts !== fmts || o.pf !== pf || o.tpl != tpl || o.pageBreak != pageBreak || o.breakAfter != breakAfter || o.hasObject != hasObject || o.locked != locked || o.points != points || o.marks != marks || o.markIns != markIns || o.markDel != markDel || o.pfWas != pfWas || o.brkIns != brkIns || o.brkDel != brkDel) return false
        val a = o.images; val b = images
        if (a.size != b.size) return false
        for (i in a.indices) if (a[i] !== b[i]) return false
        return true
    }

    override fun freeze(): EPara {
        frozen?.let { if (it.sameAs(this)) return it }
        return EPara(origin, text, fmts, pf, tpl).also {
            it.images = if (images.isEmpty()) ArrayList(0) else ArrayList(images); it.hasObject = hasObject; it.pageBreak = pageBreak; it.breakAfter = breakAfter; it.locked = locked
            it.points = points; it.marks = marks; it.trace(this)
            it.src = this; frozen = it
        }
    }

    companion object {
        private val NO_ANNO = Anno(emptyList(), emptyList())
        fun blank(tpl: Int, pf: ParaFmt, fmt: CharFmt = CharFmt.EMPTY, text: String = "") =
            EPara(-1, text, Array(text.length) { fmt }, pf, tpl)
    }
}

class ECell(
    val origin: Int,
    val paras: MutableList<EPara>,
    val span: Int = 1,
    val vCont: Boolean = false,
    val fill: Int? = null,
    /** Sel asli acuan properti (tcPr) untuk sel baru. */
    val tplCell: Int = origin,
    /** Sel berisi tabel bersarang: hanya teks/format yang bisa diubah, bukan jumlah paragraf. */
    val locked: Boolean = false,
    /** Letak isi di selnya: 0 atas, 1 tengah, 2 bawah. */
    val vAlign: Int = 0,
    /** Garis sel ini sendiri (top, left, bottom, right); null di dalamnya = tanpa garis. Hanya dibaca untuk kop & kaki. */
    val lines: Map<String, ParaLine?>? = null
) {
    /** Sel ini ditambahkan / dihapus sebagai perubahan terlacak (kolomnya disisipkan atau dibuang); berkasnya hanya menampung salah satu. */
    var ins: Rev? = null
    var del: Rev? = null
    fun deepCopy() = ECell(origin, paras.mapTo(ArrayList()) { it.deepCopy() }, span, vCont, fill, tplCell, locked, vAlign, lines).also { it.ins = ins; it.del = del }
    @JvmField var frozen: ECell? = null
    fun freeze(): ECell {
        val f = frozen
        if (f != null && f.paras.size == paras.size && f.ins == ins && f.del == del) { var same = true; for (i in paras.indices) if (paras[i].freeze() !== f.paras[i]) { same = false; break }; if (same) return f }
        return ECell(origin, paras.mapTo(ArrayList(paras.size)) { it.freeze() }, span, vCont, fill, tplCell, locked, vAlign, lines).also { it.ins = ins; it.del = del; frozen = it }
    }
}

class ERow(val origin: Int, val cells: MutableList<ECell>, val tplRow: Int = origin, /** Tinggi paling sedikit (twip), dari berkasnya. */ val minH: Int = 0) {
    /** Baris ini ditambahkan / dihapus sebagai perubahan terlacak. */
    var ins: Rev? = null
    var del: Rev? = null
    fun deepCopy() = ERow(origin, cells.mapTo(ArrayList()) { it.deepCopy() }, tplRow, minH).also { it.ins = ins; it.del = del }
    @JvmField var frozen: ERow? = null
    fun freeze(): ERow {
        val f = frozen
        if (f != null && f.cells.size == cells.size && f.ins == ins && f.del == del) { var same = true; for (i in cells.indices) if (cells[i].freeze() !== f.cells[i]) { same = false; break }; if (same) return f }
        return ERow(origin, cells.mapTo(ArrayList(cells.size)) { it.freeze() }, tplRow, minH).also { it.ins = ins; it.del = del; frozen = it }
    }
}

/** Rupa tabel: jarak isi sel dari tepinya (twip), dan di kop & kaki juga garis tiap sisinya (null = menurut gayanya). */
class TableLook(val padL: Int, val padR: Int, val lines: Map<String, ParaLine?>?, val padT: Int = 0, val padB: Int = 0)

class ETable(
    val origin: Int,
    val rows: MutableList<ERow>,
    var grid: MutableList<Int>,
    /** Tanpa sel gabungan: baris/kolom boleh ditambah/dihapus. */
    val simple: Boolean,
    val bordered: Boolean = true,
    /** Posisi tabel di halaman: 0 kiri, 1 tengah, 2 kanan. */
    val align: Int = 0,
    val look: TableLook? = null
) : EBlock() {
    override fun deepCopy() = ETable(origin, rows.mapTo(ArrayList()) { it.deepCopy() }, ArrayList(grid), simple, bordered, align, look)
    @JvmField var frozen: ETable? = null
    override fun freeze(): ETable {
        val f = frozen
        if (f != null && f.grid == grid && f.rows.size == rows.size) { var same = true; for (i in rows.indices) if (rows[i].freeze() !== f.rows[i]) { same = false; break }; if (same) return f }
        return ETable(origin, rows.mapTo(ArrayList(rows.size)) { it.freeze() }, ArrayList(grid), simple, bordered, align, look).also { it.src = this; frozen = it }
    }
}

/** Gambar baru yang disisipkan pengguna (satu paragraf rata tengah). */
class EImage(
    val bytes: ByteArray, val ext: String, val wPx: Int, val hPx: Int, var widthFrac: Float = 0.6f,
    val crop: Crop = Crop.NONE,
    /** Tarikan tinggi terhadap proporsi asli (1 = proporsional). */
    val stretch: Float = 1f,
    /** 0 kiri, 1 tengah, 2 kanan. */
    val align: Int = 1,
    val style: PicStyle = PicStyle.NONE,
    val alt: String = "",
    /** Warna yang sudah dioleskan ke [bytes], dan gambar sebelum diolesi ([raw]) supaya bisa disetel ulang. */
    val tone: Tone = Tone.NONE, val raw: PicMedia? = null,
    /** Disisipkan / dihapus sebagai perubahan terlacak. */
    val ins: Rev? = null, val del: Rev? = null
) : EBlock() {
    /** Tinggi ÷ lebar yang tampil (sesudah dipotong & ditarik). */
    val ratio: Float get() = (hPx * crop.h) / (wPx.coerceAtLeast(1) * crop.w) * stretch
    fun with(widthFrac: Float = this.widthFrac, crop: Crop = this.crop, stretch: Float = this.stretch, align: Int = this.align, media: PicMedia? = null,
             style: PicStyle = this.style, alt: String = this.alt) =
        if (media != null) EImage(media.bytes, media.ext, media.wPx, media.hPx, widthFrac, crop, stretch, align, style, alt, media.tone, media.src, ins, del)
        else EImage(bytes, ext, wPx, hPx, widthFrac, crop, stretch, align, style, alt, tone, raw, ins, del)
    fun tracked(ins: Rev?, del: Rev? = null) = EImage(bytes, ext, wPx, hPx, widthFrac, crop, stretch, align, style, alt, tone, raw, ins, del)
    override fun deepCopy() = with()
    override fun freeze() = with().also { it.src = this }
}

/** Pemisah halaman baru. */
class EBreak(/** Disisipkan / dihapus sebagai perubahan terlacak. */ val ins: Rev? = null, val del: Rev? = null) : EBlock() {
    override fun deepCopy() = EBreak(ins, del)
    override fun freeze() = EBreak(ins, del).also { it.src = this }
}

/** Gaya bawaan yang bisa dipilih di galeri gaya. */
enum class StdStyle(val label: String, val wordName: String) {
    NORMAL("Normal", "Normal"),
    TITLE("Judul Dokumen", "Title"),
    SUBTITLE("Subjudul", "Subtitle"),
    H1("Judul 1", "heading 1"),
    H2("Judul 2", "heading 2"),
    H3("Judul 3", "heading 3"),
    QUOTE("Kutipan", "Quote")
}

// =============================================================================================
// Dokumen
// =============================================================================================

class DocxDocument private constructor(
    private val src: File,
    private val mainPart: String,
    private val docXml: String,
    private val docCharset: java.nio.charset.Charset,
    /** Dokumen pemilik bila ini isi kop/kaki halaman; null = dokumen utama. */
    val host: DocxDocument? = null
) {
    val body: MutableList<EBlock> = ArrayList()
    lateinit var styles: Styles; private set
    lateinit var numbering: Numbering; private set
    var page: PageSetup? = null
    private var origPage: PageSetup? = null
    private val rels = HashMap<String, String>() // rId -> target (relatif terhadap folder part utama)
    private var stylesPart: String? = null
    private var numberingPart: String? = null
    private val mainDir get() = mainPart.substringBeforeLast('/', "")

    // ---- tautan, komentar, catatan (lihat DocxMarks.kt)
    /** Alamat tautan ke luar dokumen: id relasi → alamat. */
    private val extern = LinkedHashMap<String, String>()
    /** Berkas pendukung menurut jenis relasinya (comments, footnotes, settings, …). */
    private val partOf = HashMap<String, String>()
    /** Komentar dokumen beserta balasannya. Diganti utuh, tidak pernah diubah di tempat. */
    var comments: List<DocComment> = emptyList()
    /** Isi catatan kaki & akhir. Diganti utuh, tidak pernah diubah di tempat. */
    var notes: Map<NoteRef, DocNote> = emptyMap()
    private var fileCms: List<DocComment> = emptyList()
    private var fileNotes: Map<NoteRef, DocNote> = emptyMap()
    /** Percakapan & catatan yang rujukannya di luar isi utama (mis. komentar di dalam catatan kaki): tetap disimpan. */
    private var farCms: Set<Int> = emptySet()
    private var farNotes: Set<NoteRef> = emptySet()
    private var footNum = NoteNumbering.FOOT
    private var endNum = NoteNumbering.END
    private var nextCm = 0
    private var nextNote = intArrayOf(1, 1)

    // ---- kop & kaki halaman (lihat DocxKop.kt)
    /** Perubahan berikutnya dilacak. Ikut tersimpan di berkasnya, sama seperti di Word. */
    var tracking = false
    private var fileTracking = false
    /** Berkasnya hanya boleh disunting dengan perubahan terlacak, sampai proteksinya ([lock]) dibuka di sesi ini. */
    var trackingForced = false; private set
    var lock: DocxProtect.Prot? = null; private set
    fun freeTracking() { trackingForced = false }
    /** Perubahan yang tidak punya tempat di model: format tabel & halaman ([restForm]), dan yang ada di kotak teks, catatan, atau sel gabungan ([restText]). */
    var restForm = false; get() = field && !flat; private set
    var restText = false; private set
    /** Perubahan format tabel & halaman sudah diterima semuanya: catatannya dibuang saat menyimpan. */
    var flat = false; get() = host?.flat ?: field

    /** Kop mana yang tampil di mana. Diganti utuh, tidak pernah diubah di tempat. */
    var kop = KopState(listOf(KopSect()))
    internal var fileKop = kop; private set
    /** Aturan jarak antarparagraf dokumen ini. */
    var spacing = SpaceRule(); private set
    /** Isi kop & kaki menurut kuncinya: nama berkasnya, atau "+n" untuk yang baru dibuat. */
    private val stories = LinkedHashMap<String, DocxDocument>()
    val storyKeys: Set<String> get() = stories.keys
    fun story(key: String?): DocxDocument? = key?.let { stories[it] }
    /** Isi kop di [slot] bagian [k]; null = kosong. */
    fun storyAt(k: Int, slot: KopSlot): DocxDocument? = story(kop.ref(k, slot))

    /** Gambar & tautan yang sudah diberi id tetapi belum ada di berkas: isi kop salinan atau buatan [KopXml]. */
    private var carry: PartWriter? = null
    /** Berkas kop yang disalin: relasinya ikut disalin saat disimpan. */
    private var copyOf: String? = null

    /** Isi kop/kaki yang baru, kosong atau berisi [xml] dengan gambar [media]; tampil setelah kuncinya dipasang ke [kop]. */
    internal fun newStory(foot: Boolean, xml: String? = null, media: List<PartWriter.Media> = emptyList()): String {
        val root = if (foot) "ftr" else "hdr"
        val st = styles.builtin(if (foot) "footer" else "header")
        return addStory("$XML_HEAD<w:$root xmlns:w=\"${AnnoXml.NS_W}\" xmlns:r=\"${AnnoXml.NS_R}\">${xml ?: "<w:p><w:pPr><w:pStyle w:val=\"${XmlLite.esc(st)}\"/></w:pPr></w:p>"}</w:$root>") {
            if (media.isNotEmpty()) it.carry = PartWriter().also { c -> c.media.addAll(media) }
        }
    }

    /** Isi kop [xml] yang hanya untuk dicontohkan: tidak menjadi bagian dokumen. */
    internal fun looseStory(xml: String, media: List<PartWriter.Media>): DocxDocument =
        DocxDocument(src, "contoh", "$XML_HEAD<w:hdr xmlns:w=\"${AnnoXml.NS_W}\" xmlns:r=\"${AnnoXml.NS_R}\">$xml</w:hdr>", Charsets.UTF_8, this).also { d -> d.carry = PartWriter().also { it.media.addAll(media) }; d.loadStory(null) }

    /** Salinan isi kop [key] dalam keadaan sekarang, sebagai kop tersendiri. */
    fun copyStory(key: String): String {
        val s = stories.getValue(key)
        val sp = PartWriter(s.extern, "c${stories.size}_")
        val xml = s.patched(sp)
        return addStory(XML_HEAD + xml.substring(xml.indexOf("<", xml.indexOf("?>").let { if (it < 0) 0 else it + 2 }))) { d ->
            d.rels.putAll(s.rels); d.extern.putAll(s.extern)
            d.copyOf = s.copyOf ?: s.mainPart.takeIf { !key.startsWith("+") }
            d.carry = PartWriter().also { c -> s.carry?.let { o -> c.media.addAll(o.media); c.links.putAll(o.links) }; c.media.addAll(sp.media); c.links.putAll(sp.links) }
            for ((url, id) in d.carry!!.links) d.extern[id] = url
        }
    }

    private fun addStory(xml: String, more: (DocxDocument) -> Unit): String {
        val key = "+${stories.keys.count { it.startsWith("+") } + 1}"
        stories[key] = DocxDocument(src, (if (mainDir.isEmpty()) "" else "$mainDir/") + key, xml, Charsets.UTF_8, this).also { more(it); it.loadStory(null) }
        return key
    }

    private fun loadStory(z: ZipFile?) {
        val h = host!!
        styles = h.styles; numbering = h.numbering; page = h.page; origPage = page; spacing = h.spacing
        if (z != null) readPart(z, relsPath())?.let { r ->
            for (t in XmlLite.tokenize(r)) if ((t.kind == XTok.EMPTY || t.kind == XTok.START) && XmlLite.local(t.name) == "Relationship") {
                val id = XmlLite.attr(t.raw, "Id") ?: continue; val target = XmlLite.attr(t.raw, "Target") ?: continue
                if (XmlLite.attr(t.raw, "TargetMode") == "External") { if (XmlLite.attr(t.raw, "Type").orEmpty().endsWith("/hyperlink")) extern[id] = target } else rels[id] = target
            }
        }
        body.addAll(parsed().buildModel(styles))
    }

    /** Kop & kaki yang ada di berkas. Berkas kop yang rusak dianggap tidak ada; isinya tetap utuh di dokumen. */
    private fun loadKop(z: ZipFile, p: Parsed) {
        fun open(id: String): String? {
            val name = resolve(mainDir, rels[id] ?: return null)
            if (name !in stories) {
                val xml = try { readPart(z, name) } catch (_: Exception) { null } ?: return null
                val cs = z.getInputStream(z.getEntry(name)).use { s -> charsetOf(byteArrayOf(s.read().toByte(), s.read().toByte())) }
                stories[name] = try { DocxDocument(src, name, xml, cs, this).also { it.loadStory(z) } } catch (_: Exception) { return null }
            }
            return name
        }
        val l = p.sects.map { s ->
            fun m(n: String, d: Int) = if (s.pgMar < 0) d else XmlLite.attr(p.toks[s.pgMar].raw, Fmt.q(p.w, n))?.toDoubleOrNull()?.toInt() ?: d
            val own = LinkedHashMap<KopSlot, String>()
            for ((slot, id) in s.refs) open(id)?.let { own[slot] = it }
            KopSect(own, s.titlePg, s.numStart, s.numFmt, m("header", 720), m("footer", 720), s.type == "continuous", when (s.type) { "oddPage" -> 1; "evenPage" -> 2; else -> 0 })
        }
        val set = try { readPart(z, partOf["settings"]) } catch (_: Exception) { null }
        spacing = SpaceRule.of(set)
        val even = try { set?.let { x -> Parsed(x).let { q -> q.toks.firstOrNull { it.kind != XTok.END && XmlLite.local(it.name) == "evenAndOddHeaders" }?.let { !Fmt.isOff(XmlLite.attr(it.raw, Fmt.q(q.w, "val"))) } } } ?: false } catch (_: Exception) { false }
        // tanpa pengaturan bagian di akhir dokumen: bagian terakhirnya tetap ada, dengan ukuran bawaan
        kop = KopState(if (p.bodySectPr < 0) l + KopSect() else l, even)
        fileKop = kop
    }

    /** Nomor bagian tiap blok isi dokumen: bertambah sesudah paragraf pembawa pemisah bagian. */
    fun sectionAfter(b: EBlock): Boolean = b is EPara && b.locked

    // ---- kerangka dokumen & daftar isi

    /** Judul-judul di isi dokumen, urut, dengan nomor daftarnya. */
    fun headings(from: Int = 1, to: Int = 9): List<Heading> {
        val ps = allParas()
        val lv = IntArray(ps.size) { i -> ps[i].pf.let { f -> f.outline?.let { if (it in 0..8) it + 1 else 0 } ?: styles.outline(f.style) } }
        if (lv.none { it in from..to }) return emptyList()
        val labels = listLabels()
        return ps.indices.mapNotNull { i ->
            if (lv[i] !in from..to) return@mapNotNull null
            val raw = ps[i].live.replace(NOTE_CHAR.toString(), "").trim(); val t = raw.replace(Regex("[\\n\\t ]+"), " ").trim()
            if (t.isEmpty()) return@mapNotNull null
            val auto = labels[ps[i]].orEmpty().trim()
            // nomor yang diketik lalu diberi tab ("BAB I⇥Pendahuluan"): di daftar isi tetap dua kolom, seperti di Word
            val cut = if (auto.isEmpty()) raw.indexOf('\t') else -1; val own = if (cut in 1..14) raw.substring(0, cut).replace('\n', ' ').trim() else ""
            if (own.isEmpty() || t.length <= own.length) Heading(ps[i], lv[i], auto, t) else Heading(ps[i], lv[i], own, t.substring(own.length).trim())
        }
    }

    private val openFields: Set<Int> by lazy { parsed().openAfter }

    /** Indeks terdekat ≥ [i] di isi dokumen tempat blok baru tidak jatuh di tengah field orang lain (daftar gambar, indeks). */
    fun freeSpot(i: Int): Int {
        var k = i
        while (k in 1 until body.size) {
            val at = (k - 1 downTo 0).firstOrNull { (body[it] as? EPara)?.origin?.let { o -> o >= 0 } ?: true } ?: return k
            val b = body[at]
            if (b is EPara && b.origin in openFields) k++ else return k
        }
        return k
    }

    /** Penanda `_Toc…` judul [e]; dibuat bila belum ada. */
    fun tocMark(e: EPara): String {
        e.marks.firstOrNull { it.startsWith("_Toc") }?.let { return it }
        val taken = allParas().flatMapTo(HashSet()) { it.marks }
        var n = 200000000 + (e.text.hashCode() and 0x3FFFFFF)
        while ("_Toc$n" in taken || docXml.contains("\"_Toc$n\"")) n++
        return "_Toc$n".also { e.marks = e.marks + it }
    }

    /** Isi daftar isi berbentuk [spec] menurut judul-judul sekarang; nomor halamannya dari [page] (judul, penandanya), atau dari [old] bila tidak diketahui. */
    fun tocEntries(spec: TocSpec, old: List<TocEntry> = emptyList(), page: (Heading, String) -> String? = { _, _ -> null }): List<TocEntry> {
        val had = old.filter { it.place.isNotEmpty() }.associateBy { it.place }
        return headings(spec.from, spec.to).map { h ->
            // satu judul bisa membawa beberapa penanda dari pembaruan yang lalu: yang sudah dirujuk daftar ini dipakai terus
            val m = h.para.marks.firstOrNull { it in had } ?: tocMark(h.para); val was = had[m]
            // teksnya masih sama: pembagian nomor & judulnya dipertahankan seperti di berkasnya
            val same = was != null && was.level == h.level && sameHead(was.num, was.title, h.num, h.title)
            TocEntry(h.level, if (same) was!!.num else h.num, if (same) was!!.title else h.title, if (!spec.pages) "" else page(h, m) ?: was?.page ?: "", m)
        }
    }

    private fun sameHead(num: String, title: String, num2: String, title2: String): Boolean {
        fun flat(a: String, b: String) = (a + b).filterNot { it.isWhitespace() || it == '\u00A0' }
        return flat(num, title).equals(flat(num2, title2), true)
    }

    /** Daftar isi [t] masih sesuai dengan judul-judul dokumen (nomor halaman tidak diperiksa). Tidak mengubah apa pun. */
    fun tocFresh(t: EToc): Boolean {
        val h = headings(t.spec.from, t.spec.to)
        return h.size == t.entries.size && h.indices.all { i -> val e = t.entries[i]; h[i].level == e.level && sameHead(h[i].num, h[i].title, e.num, e.title) }
    }

    /** Daftar isi [t] sebagai paragraf biasa: tampilannya sama, tetapi tidak lagi mengikuti judulnya. */
    fun tocTexts(t: EToc): List<EPara> {
        val width = page?.textWidth ?: 9026; val gaps = tocGaps(t.entries)
        return t.entries.map { e ->
            val st = styles.use("toc ${e.level}"); val left = styles.paraBase(st).left ?: 0
            val s = (if (e.num.isEmpty()) "" else e.num + "\t") + e.title + if (t.spec.pages) "\t" + e.page else ""
            EPara(-1, s, Array(s.length) { CharFmt.EMPTY }, ParaFmt(style = st, tabs = listOfNotNull(TabStop(left + gaps[e.level], TabStop.LEFT).takeIf { e.num.isNotEmpty() }, TabStop(width, TabStop.RIGHT, t.spec.leader).takeIf { t.spec.pages }).ifEmpty { null }))
        }
    }

    /** Jarak (twip) dari nomor judul ke judulnya untuk tiap tingkat daftar isi: cukup bagi nomor terlebar di tingkat itu, jadi judul-judulnya sejajar. */
    internal fun tocGaps(l: List<TocEntry>): IntArray {
        val wide = DoubleArray(10)
        for (e in l) if (e.num.isNotEmpty()) wide[e.level] = maxOf(wide[e.level], TocGap.em(e.num))
        return IntArray(10) { if (wide[it] == 0.0) 0 else TocGap.twips(it, wide[it], (styles.runBase(styles.builtin("toc $it")).sz ?: 22) / 2f) }
    }

    /** Tingkat judul [e]; 0 = teks biasa. */
    fun levelOf(e: EPara): Int = e.pf.outline?.let { if (it in 0..8) it + 1 else 0 } ?: styles.outline(e.pf.style)

    /** Jadikan [e] judul tingkat [level] (0 = teks biasa) tanpa mengubah rupanya; paragraf yang sudah bergaya Judul berganti ke gaya tingkat itu. */
    fun setLevel(e: EPara, level: Int) {
        val own = styles.outline(e.pf.style)
        if (level in 1..3 && own > 0 && e.pf.outline == null) { e.pf = e.pf.copy(style = styleId(listOf(StdStyle.H1, StdStyle.H2, StdStyle.H3)[level - 1])); return }
        e.pf = e.pf.copy(outline = if (level == own) null else if (level == 0) 9 else level - 1)
    }

    /** Baris-baris yang tampaknya judul di dokumen yang judulnya hanya ditebalkan atau dibesarkan. */
    fun guessHeadings(): List<Pair<EPara, HeadingGuess.Hit>> {
        val ps = allParas(); val inBody = body.filterIsInstance<EPara>().toHashSet()
        val lines = ps.map { e ->
            val base = runBase(e.pf); val on = e.text.indices.filter { !e.text[it].isWhitespace() }
            HeadingGuess.Line(e.live.replace(NOTE_CHAR.toString(), ""), on.isNotEmpty() && on.count { (e.fmts.getOrNull(it)?.b ?: base.b) == true } * 10 >= on.size * 9,
                on.maxOfOrNull { e.fmts.getOrNull(it)?.sz ?: base.sz ?: 22 } ?: base.sz ?: 22, effPara(e.pf).align == 1, levelOf(e) > 0, (effPara(e.pf).numId ?: 0) > 0, e !in inBody)
        }
        return HeadingGuess.find(lines).map { ps[it.at] to it }
    }
    /** Id semua komentar di berkas asli. */
    internal val fileComments: Set<Int> get() = fileCms.mapTo(HashSet()) { it.id }

    companion object {
        const val REL_STYLES = "http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles"
        const val REL_NUMBERING = "http://schemas.openxmlformats.org/officeDocument/2006/relationships/numbering"
        internal const val REL_OFFICE = "http://schemas.openxmlformats.org/officeDocument/2006/relationships/"
        private const val XML_HEAD = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n"
        private const val NO_RELS = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"></Relationships>"""
        const val REL_IMAGE = "http://schemas.openxmlformats.org/officeDocument/2006/relationships/image"

        /** null bila bukan .docx yang valid. */
        fun open(src: File): DocxDocument? = try {
            ZipFile(src).use { z ->
                val main = findMainPart(z)
                val bytes = z.getEntry(main)?.let { e -> z.getInputStream(e).use { it.readBytes() } } ?: return null
                val cs = charsetOf(bytes)
                val d = DocxDocument(src, main, String(bytes, cs), cs)
                d.load(z)
                d
            }
        } catch (_: Exception) { null }

        private fun findMainPart(z: ZipFile): String {
            val r = z.getEntry("_rels/.rels")?.let { e -> z.getInputStream(e).use { String(it.readBytes(), Charsets.UTF_8) } }
            if (r != null) {
                for (t in XmlLite.tokenize(r)) if ((t.kind == XTok.EMPTY || t.kind == XTok.START) && XmlLite.local(t.name) == "Relationship") {
                    val type = XmlLite.attr(t.raw, "Type").orEmpty()
                    if (type.endsWith("/officeDocument")) {
                        val target = XmlLite.attr(t.raw, "Target")?.removePrefix("/") ?: continue
                        if (z.getEntry(target) != null) return target
                    }
                }
            }
            return "word/document.xml"
        }

        internal fun charsetOf(b: ByteArray): java.nio.charset.Charset = when {
            b.size >= 2 && b[0] == 0xFE.toByte() && b[1] == 0xFF.toByte() -> Charsets.UTF_16BE
            b.size >= 2 && b[0] == 0xFF.toByte() && b[1] == 0xFE.toByte() -> Charsets.UTF_16LE
            else -> Charsets.UTF_8
        }

        internal fun resolve(dir: String, target: String): String {
            if (target.startsWith("/")) return target.removePrefix("/")
            val parts = ArrayList<String>()
            if (dir.isNotEmpty()) parts.addAll(dir.split('/'))
            for (seg in target.split('/')) when (seg) {
                ".." -> if (parts.isNotEmpty()) parts.removeAt(parts.lastIndex)
                ".", "" -> {}
                else -> parts.add(seg)
            }
            return parts.joinToString("/")
        }
    }

    private fun readPart(z: ZipFile, name: String?): String? =
        name?.let { z.getEntry(it) }?.let { e -> z.getInputStream(e).use { val b = Files.readCapped(it); String(b, charsetOf(b)) } }

    private fun relsPath() = (if (mainDir.isEmpty()) "" else "$mainDir/") + "_rels/" + mainPart.substringAfterLast('/') + ".rels"

    private fun load(z: ZipFile) {
        readPart(z, relsPath())?.let { r ->
            for (t in XmlLite.tokenize(r)) if ((t.kind == XTok.EMPTY || t.kind == XTok.START) && XmlLite.local(t.name) == "Relationship") {
                val id = XmlLite.attr(t.raw, "Id") ?: continue
                val target = XmlLite.attr(t.raw, "Target") ?: continue
                val type = XmlLite.attr(t.raw, "Type").orEmpty()
                if (XmlLite.attr(t.raw, "TargetMode") == "External") { if (type.endsWith("/hyperlink")) extern[id] = target; continue }
                rels[id] = target
                partOf.putIfAbsent(type.substringAfterLast('/'), resolve(mainDir, target))
                if (type == REL_STYLES) stylesPart = resolve(mainDir, target)
                if (type == REL_NUMBERING) numberingPart = resolve(mainDir, target)
            }
        }
        styles = Styles.parse(readPart(z, stylesPart))
        numbering = Numbering.parse(readPart(z, numberingPart))
        // berkas pendukung yang rusak tidak boleh menggagalkan pembukaan dokumennya
        fun part(kind: String) = try { readPart(z, partOf[kind]) } catch (_: Exception) { null }
        try { part("comments")?.let { fileCms = AnnoXml.comments(Parsed(it), part("commentsExtended")) } } catch (_: Exception) {}
        for (end in listOf(false, true)) try {
            part(if (end) "endnotes" else "footnotes")?.let { x ->
                val np = Parsed(x); if (REV_TAG.containsMatchIn(x)) restText = true
                fileNotes = fileNotes + AnnoXml.notes(np, end).associateBy { it.ref }
                nextNote[if (end) 1 else 0] = maxOf(1, AnnoXml.lastNoteId(np, end) + 1)
            }
        } catch (_: Exception) {}
        try { part("settings")?.let { x -> trackingForced = KopXml.tracksOnly(x); if (trackingForced) lock = DocxProtect.parse(x); fileTracking = trackingForced || KopXml.has(x, "trackRevisions"); tracking = fileTracking } } catch (_: Exception) {}
        try { part("settings")?.let { footNum = AnnoXml.numbering(it, false, footNum); endNum = AnnoXml.numbering(it, true, endNum) } } catch (_: Exception) {}
        val p = parsed(); restForm = p.restForm; restText = restText || p.restText
        page = p.pageSetup()
        origPage = page
        body.addAll(p.buildModel(styles))
        if (body.any { t -> t is ETable && !t.simple && t.rows.any { r -> r.cells.any { it.ins != null || it.del != null } } }) restText = true
        if (p.customNotes.isNotEmpty()) fileNotes = fileNotes.mapValues { (r, n) -> if (r in p.customNotes) n.copy(custom = true) else n }
        comments = fileCms; notes = fileNotes
        val seenC = HashSet<Int>(); val seenN = HashSet<NoteRef>()
        for (e in allParas()) { e.anno().let { seenC.addAll(it.cms); seenN.addAll(it.notes) }; seenC.addAll(e.points) }
        farCms = fileCms.filter { it.parent < 0 && it.id !in seenC }.mapTo(HashSet()) { it.id }
        farNotes = fileNotes.keys.filterTo(HashSet()) { it !in seenN && it in p.noteTok }
        loadKop(z, p)
        nextCm = (fileCms.maxOfOrNull { it.id } ?: -1).coerceAtLeast(p.cmAt.keys.maxOrNull() ?: -1) + 1
        for (r in fileNotes.keys + p.noteTok.keys) { val k = if (r.end) 1 else 0; if (r.id >= nextNote[k]) nextNote[k] = r.id + 1 }
    }

    private val REV_TAG = Regex("<\\w+:(ins|del) ")
    private fun parsed() = Parsed(docXml, extern::get, fileCms.filter { it.parent < 0 }.mapTo(HashSet()) { it.id }, live = host != null, revs = true)

    // ---------------------------------------------------------------------------------------
    // Tautan, komentar, catatan
    // ---------------------------------------------------------------------------------------

    /**
     * Di berkas, sebuah komentar menempel pada SATU rentang utuh dari huruf pertama sampai huruf terakhirnya. Yang
     * disisipkan di tengahnya (paragraf baru, nomor catatan, tempelan) ikut terkomentari, sama seperti di Word; tanpa
     * ini layar dan berkas hasil simpan berbeda. Mengembalikan paragraf yang berubah.
     */
    fun joinComments(): List<EPara> {
        if (comments.isEmpty()) return emptyList()
        val ps = allParas()
        val from = LinkedHashMap<Int, Int>(); val to = HashMap<Int, Int>()
        ps.forEachIndexed { i, e -> for (id in e.anno().cms) { from.putIfAbsent(id, i); to[id] = i } }
        val out = LinkedHashSet<EPara>()
        for ((id, a) in from) {
            val z = to.getValue(id)
            for (i in a..z) {
                val e = ps[i]
                val x = if (i == a) e.fmts.indexOfFirst { it.cm?.contains(id) == true } else 0
                val y = if (i == z) e.fmts.indexOfLast { it.cm?.contains(id) == true } else e.fmts.lastIndex
                if ((x..y).all { e.fmts[it].cm?.contains(id) == true }) continue
                e.fmts = Array(e.fmts.size) { k -> if (k in x..y) e.fmts[k].plusCm(id) else e.fmts[k] }
                out.add(e)
            }
        }
        return out.toList()
    }

    /** Komentar yang teksnya masih ada, urut dokumen; tiap percakapan diikuti balasannya. */
    fun liveComments(): List<DocComment> {
        if (comments.isEmpty()) return emptyList()
        val roots = comments.filter { it.parent < 0 }.associateBy { it.id }
        val kids = comments.filter { it.parent >= 0 }.groupBy { it.parent }
        val order = LinkedHashSet<Int>()
        for (e in allParas()) { order.addAll(e.anno().cms); order.addAll(e.points) }
        order.addAll(farCms)
        val out = ArrayList<DocComment>(comments.size)
        for (id in order) { out.add(roots[id] ?: continue); kids[id]?.let { out.addAll(it) } }
        return out
    }

    /** Percakapan [root] berada di luar isi yang bisa disunting di sini (mis. di dalam catatan kaki). */
    fun isFar(root: Int) = root in farCms

    fun newCommentId(): Int { nextCm = maxOf(nextCm, (comments.maxOfOrNull { it.id } ?: -1) + 1); return nextCm++ }
    fun newNoteRef(end: Boolean): NoteRef { val k = if (end) 1 else 0; return NoteRef(end, nextNote[k]++) }

    /** Nomor yang tampil untuk tiap catatan, urut kemunculannya di dokumen (catatan bertanda sendiri: teks kosong). */
    fun noteLabels(): Map<NoteRef, String> {
        val out = LinkedHashMap<NoteRef, String>()
        val n = intArrayOf(footNum.start, endNum.start)
        for (e in allParas()) {
            for (r in e.anno().notes) {
                if (r in out) continue
                val k = if (r.end) 1 else 0
                out[r] = if (notes[r]?.custom == true) "" else (if (r.end) endNum else footNum).label(n[k]++)
            }
            if (e.locked) { if (footNum.perSection) n[0] = footNum.start; if (endNum.perSection) n[1] = endNum.start }
        }
        return out
    }

    /** Bentuk huruf tautan & nomor catatan di dokumen ini (dari gayanya, atau bawaan Word). */
    fun linkLook(): CharFmt = styles.charStyle(styles.builtin("Hyperlink"))

    /** Judul dokumen yang bisa dituju tautan. */
    class Place(val para: EPara, val title: String, val level: Int)
    fun places(): List<Place> = allParas().mapNotNull { e ->
        val l = levelOf(e).let { if (it == 0 && e.pf.outline == null) styles.headingLevel(e.pf.style) else it }
        val t = e.live.replace(NOTE_CHAR.toString(), "").replace('\n', ' ').trim()
        if (l > 0 && t.isNotEmpty()) Place(e, t, l) else null
    }

    /** Paragraf yang dituju `#nama`; null = bagiannya sudah tidak ada. */
    fun placeOf(url: String): EPara? {
        val n = url.removePrefix("#")
        val ps = allParas()
        if (n.equals("_top", true) || n.isEmpty()) return ps.firstOrNull()
        return ps.firstOrNull { e -> e.marks.any { it.equals(n, true) } }
    }

    /** Alamat `#nama` untuk paragraf [e]; penandanya dibuat bila belum ada. */
    fun linkTo(e: EPara): String {
        val have = e.marks.firstOrNull { !it.startsWith("_GoBack") }
        if (have != null) return "#$have"
        val taken = allParas().flatMapTo(HashSet()) { p -> p.marks.map { it.lowercase() } }
        val n = DocLinks.placeName(e.live.replace(NOTE_CHAR, ' ')) { it.lowercase() in taken || docXml.contains("\"$it\"") }
        e.marks = e.marks + n
        return "#$n"
    }

    // ---------------------------------------------------------------------------------------
    // Layanan untuk editor
    // ---------------------------------------------------------------------------------------

    /** Pengenal gambar [rId] yang sama di seluruh dokumen: id relasi sendiri hanya unik di dalam satu berkas (isi, atau satu kop). */
    fun imageKey(rId: String): String = carry?.media?.firstOrNull { it.rId == rId }?.let { "m${System.identityHashCode(it.bytes)}" } ?: rels[rId]?.let { resolve(mainDir, it) } ?: rId

    /** Byte gambar asli berdasarkan id relasi (r:embed). */
    fun imageBytes(rId: String): ByteArray? {
        carry?.media?.firstOrNull { it.rId == rId }?.let { return it.bytes }
        val target = rels[rId] ?: return null
        val name = resolve(mainDir, target)
        return try { ZipFile(src).use { z -> z.getEntry(name)?.let { e -> z.getInputStream(e).use { Files.readCapped(it) } } } } catch (_: Exception) { null }
    }

    /** id gaya untuk gaya bawaan; bila belum ada di dokumen, definisinya akan ditambahkan saat simpan. */
    fun styleId(s: StdStyle): String? {
        if (s == StdStyle.NORMAL) return styles.defaultPara ?: styles.byName("Normal")
        return styles.byName(s.wordName) ?: styles.addStd(s)
    }

    /** Gaya paragraf efektif (gaya + format langsung). */
    fun effPara(pf: ParaFmt): ParaFmt {
        val base = styles.paraBase(pf.style)
        var e = base.over(pf)
        val nid = e.numId
        if (nid != null && nid > 0 && pf.left == null && pf.firstLine == null) {
            numbering.level(nid, e.ilvl ?: 0)?.let { l ->
                if (base.left == null) e = e.copy(left = l.left ?: e.left, firstLine = l.firstLine ?: e.firstLine)
            }
        }
        return e
    }

    /** Format karakter dasar sebuah paragraf (dari gaya), semua nilai terisi. */
    fun runBase(pf: ParaFmt): CharFmt = styles.runBase(pf.style)

    fun numIdFor(bullet: Boolean): Int = numbering.ensureOwn(bullet)

    fun isBulletList(numId: Int?): Boolean = numId != null && numId > 0 && numbering.isBullet(numId)

    /** Semua paragraf (termasuk di dalam sel tabel) dalam urutan dokumen. */
    fun allParas(): List<EPara> {
        val out = ArrayList<EPara>()
        for (b in body) when (b) {
            is EPara -> out.add(b)
            is ETable -> b.rows.forEach { r -> r.cells.forEach { c -> out.addAll(c.paras) } }
            else -> {}
        }
        return out
    }
    val tocs: List<EToc> get() = body.filterIsInstance<EToc>()

    /** Label nomor/poin daftar untuk tiap paragraf (null bila bukan daftar). */
    fun listLabels(): Map<EPara, String> {
        val ps = allParas()
        val labels = numbering.labels(ps.map { effPara(it.pf) })
        val out = HashMap<EPara, String>()
        ps.forEachIndexed { i, p -> labels[i]?.let { out[p] = it } }
        return out
    }

    // ---------------------------------------------------------------------------------------
    // Simpan
    // ---------------------------------------------------------------------------------------

    fun save(out: File) {
        val tmp = File(out.parentFile, out.name + ".part")
        try {
            ZipFile(src).use { z ->
                val existing = z.entries().toList().map { it.name }.toSet()
                val ct = readPart(z, "[Content_Types].xml") ?: ""
                var ctNew = ct
                var relsNew = readPart(z, relsPath()) ?: NO_RELS
                val dir = if (mainDir.isEmpty()) "" else "$mainDir/"

                val replace = HashMap<String, ByteArray>()
                val added = LinkedHashMap<String, ByteArray>()
                val dropped = HashSet<String>()

                // kop & kaki baru: nama berkas & id relasinya ditetapkan dulu, karena ditulis di pengaturan bagian
                val live = kop.used.filter { it in stories }
                val relOf = HashMap<String, String>(); val nameOf = HashMap<String, String>()
                for ((id, t) in rels) resolve(mainDir, t).let { if (it in live) relOf.putIfAbsent(it, id) }
                for (k in live) if (k.startsWith("+")) {
                    val base = if (stories.getValue(k).isFoot) "footer" else "header"
                    var n = 1; while ("$dir$base$n.xml" in existing || "$dir$base$n.xml" in nameOf.values) n++
                    val id = PartWriter.freeId(relsNew, "rIdDp" + base.replaceFirstChar { it.uppercase() })
                    nameOf[k] = "$dir$base$n.xml"; relOf[k] = id
                    relsNew = PartWriter.addRel(relsNew, id, REL_OFFICE + base, "$base$n.xml")
                    ctNew = PartWriter.addOverride(ctNew, "/$dir$base$n.xml", "application/vnd.openxmlformats-officedocument.wordprocessingml.$base+xml")
                }

                val parts = PartWriter(extern)
                val p = parsed()
                Patcher(p, this, parts, relOf::get).apply()
                val newDoc = p.render()
                val anno = annoParts(parts)
                replace[mainPart] = newDoc.toByteArray(docCharset)

                // komentar & catatan: hanya berkas yang isinya berubah
                for ((kind, make, type, ct1) in anno) {
                    val name = partOf[kind]?.takeIf { it in existing }
                    val old = readPart(z, name)
                    val xml = make(z) ?: continue
                    if (xml == old) continue
                    if (name != null) { replace[name] = xml.toByteArray(z.getInputStream(z.getEntry(name)).use { s -> charsetOf(byteArrayOf(s.read().toByte(), s.read().toByte())) }); continue }
                    var file = "$kind.xml"; var n = 1
                    while ((if (mainDir.isEmpty()) "" else "$mainDir/") + file in existing) file = "$kind${n++}.xml"
                    val full = (if (mainDir.isEmpty()) "" else "$mainDir/") + file
                    added[full] = xml.toByteArray(Charsets.UTF_8)
                    ctNew = PartWriter.addOverride(ctNew, "/$full", ct1)
                    relsNew = PartWriter.addRel(relsNew, PartWriter.freeId(relsNew, "rIdDp" + kind.replaceFirstChar { it.uppercase() }), type, file)
                }

                // isi kop & kaki: hanya yang berubah atau baru
                val usedStyles = HashSet(styles.used); val usedNums = HashSet(numbering.used)
                live.forEachIndexed { i, k ->
                    val s = stories.getValue(k)
                    val sp = PartWriter(s.extern, "k${i + 1}_")
                    val xml = s.patched(sp)
                    usedStyles.addAll(styles.used); usedNums.addAll(numbering.used)
                    val name = nameOf[k] ?: k
                    if (k in nameOf) added[name] = xml.toByteArray(Charsets.UTF_8) else if (xml != s.docXml) replace[name] = xml.toByteArray(s.docCharset)
                    fun relsOf(n: String) = n.substringBeforeLast('/', "").let { if (it.isEmpty()) "" else "$it/" } + "_rels/" + n.substringAfterLast('/') + ".rels"
                    val rp = relsOf(name)
                    val old = readPart(z, rp)
                    var rn = old ?: s.copyOf?.let { readPart(z, relsOf(it)) } ?: NO_RELS
                    val base = rn
                    s.carry?.let { c -> for ((url, id) in c.links) if (xml.contains("\"$id\"")) rn = PartWriter.addRel(rn, id, AnnoXml.REL_LINK, url, external = true) }
                    for ((url, id) in sp.links) rn = PartWriter.addRel(rn, id, AnnoXml.REL_LINK, url, external = true)
                    for (id in s.extern.keys) if (s.docXml.contains("\"$id\"") && !xml.contains("\"$id\"")) rn = PartWriter.dropRel(rn, id)
                    for (m in sp.media + s.carry?.media.orEmpty().filter { xml.contains("\"${it.rId}\"") }) {
                        val at = name.substringBeforeLast('/', "").let { if (it.isEmpty()) "" else "$it/" }
                        added["${at}media/${m.file}"] = m.bytes
                        rn = PartWriter.addRel(rn, m.rId, REL_IMAGE, "media/" + m.file)
                        ctNew = PartWriter.addDefault(ctNew, m.ext, if (m.ext == "png") "image/png" else "image/jpeg")
                    }
                    if (old == null) { if (rn != NO_RELS) added[rp] = rn.toByteArray(Charsets.UTF_8) } else if (rn != base) replace[rp] = rn.toByteArray(Charsets.UTF_8)
                }
                styles.used = usedStyles; numbering.used = usedNums
                // kop yang dihapus tidak ditinggal di berkas
                for (k in fileKop.used) if (k !in live && k in existing) {
                    dropped.add(k); dropped.add(k.substringBeforeLast('/', "").let { if (it.isEmpty()) "" else "$it/" } + "_rels/" + k.substringAfterLast('/') + ".rels")
                    for ((id, t) in rels) if (resolve(mainDir, t) == k) relsNew = PartWriter.dropRel(relsNew, id)
                    ctNew = PartWriter.dropOverride(ctNew, "/$k")
                }
                // gambar yang hanya dipakai kop yang dihapus (mis. logo) ikut dibuang
                if (dropped.isNotEmpty()) {
                    fun targets(rp: String): List<String> {
                        val d = rp.substringBeforeLast("_rels/").removeSuffix("/")
                        return XmlLite.tokenize(readPart(z, rp) ?: return emptyList()).mapNotNull { t ->
                            if ((t.kind == XTok.EMPTY || t.kind == XTok.START) && XmlLite.local(t.name) == "Relationship" && XmlLite.attr(t.raw, "TargetMode") != "External") XmlLite.attr(t.raw, "Target")?.let { resolve(d, it) } else null
                        }
                    }
                    val kept = existing.filter { it.endsWith(".rels") && it !in dropped }.flatMapTo(HashSet()) { targets(it) }
                    dropped.filter { it.endsWith(".rels") && it in existing }.flatMap { targets(it) }.forEach { if (it !in kept && it.contains("media/")) dropped.add(it) }
                }
                if (kop.evenOdd != fileKop.evenOdd || tracking != fileTracking) {
                    val sn = partOf["settings"]?.takeIf { it in existing }
                    var set = readPart(z, sn)
                    if (kop.evenOdd != fileKop.evenOdd) set = KopXml.settings(set, kop.evenOdd)
                    if (tracking != fileTracking) set = KopXml.tracking(set, tracking)
                    val xml = set!!
                    if (sn != null) replace[sn] = xml.toByteArray(z.getInputStream(z.getEntry(sn)).use { s -> charsetOf(byteArrayOf(s.read().toByte(), s.read().toByte())) })
                    else {
                        added["${dir}settings.xml"] = xml.toByteArray(Charsets.UTF_8)
                        ctNew = PartWriter.addOverride(ctNew, "/${dir}settings.xml", "application/vnd.openxmlformats-officedocument.wordprocessingml.settings+xml")
                        relsNew = PartWriter.addRel(relsNew, PartWriter.freeId(relsNew, "rIdDpSettings"), AnnoXml.REL_SETTINGS, "settings.xml")
                    }
                }

                // Gaya & penomoran baru
                val numAdd = numbering.pendingXml()
                val stylesAdd = styles.pendingXml()

                if (stylesAdd != null) {
                    val sp = stylesPart
                    if (sp != null && sp in existing) replace[sp] = Styles.inject(readPart(z, sp)!!, stylesAdd).toByteArray(Charsets.UTF_8)
                    else {
                        val name = (if (mainDir.isEmpty()) "" else "$mainDir/") + "styles.xml"
                        added[name] = Styles.fresh(stylesAdd).toByteArray(Charsets.UTF_8)
                        ctNew = PartWriter.addOverride(ctNew, "/$name", "application/vnd.openxmlformats-officedocument.wordprocessingml.styles+xml")
                        relsNew = PartWriter.addRel(relsNew, PartWriter.freeId(relsNew, "rIdDpStyles"), REL_STYLES, "styles.xml")
                    }
                }
                if (numAdd != null) {
                    val np = numberingPart
                    if (np != null && np in existing) replace[np] = Numbering.inject(readPart(z, np)!!, numAdd).toByteArray(Charsets.UTF_8)
                    else {
                        val name = (if (mainDir.isEmpty()) "" else "$mainDir/") + "numbering.xml"
                        added[name] = Numbering.fresh(numAdd).toByteArray(Charsets.UTF_8)
                        ctNew = PartWriter.addOverride(ctNew, "/$name", "application/vnd.openxmlformats-officedocument.wordprocessingml.numbering+xml")
                        relsNew = PartWriter.addRel(relsNew, PartWriter.freeId(relsNew, "rIdDpNumbering"), REL_NUMBERING, "numbering.xml")
                    }
                }
                for ((url, id) in parts.links) relsNew = PartWriter.addRel(relsNew, id, AnnoXml.REL_LINK, url, external = true)
                // alamat yang tidak lagi ditautkan dari mana pun tidak ditinggal di berkas
                for (id in extern.keys) if (docXml.contains("\"$id\"") && !newDoc.contains("\"$id\"")) relsNew = PartWriter.dropRel(relsNew, id)
                for (m in parts.media) {
                    val name = (if (mainDir.isEmpty()) "" else "$mainDir/") + "media/" + m.file
                    added[name] = m.bytes
                    relsNew = PartWriter.addRel(relsNew, m.rId, REL_IMAGE, "media/" + m.file)
                    ctNew = PartWriter.addDefault(ctNew, m.ext, if (m.ext == "png") "image/png" else "image/jpeg")
                }
                if (ctNew != ct) replace["[Content_Types].xml"] = ctNew.toByteArray(Charsets.UTF_8)
                val rp = relsPath()
                val relsOld = readPart(z, rp)
                if (relsOld == null) { if (relsNew.contains("<Relationship ")) added[rp] = relsNew.toByteArray(Charsets.UTF_8) }
                else if (relsNew != relsOld) replace[rp] = relsNew.toByteArray(Charsets.UTF_8)

                ZipOutputStream(FileOutputStream(tmp).buffered()).use { zo ->
                    val seen = HashSet<String>()
                    for (e in z.entries()) {
                        if (!seen.add(e.name) || e.name in dropped) continue
                        val ne = ZipEntry(e.name)
                        if (e.time > 0) ne.time = e.time
                        zo.putNextEntry(ne)
                        val rep = replace[e.name]
                        if (rep != null) zo.write(rep) else if (!e.isDirectory) z.getInputStream(e).use { it.copyTo(zo) }
                        zo.closeEntry()
                    }
                    for ((n, b) in added) if (seen.add(n)) {
                        zo.putNextEntry(ZipEntry(n)); zo.write(b); zo.closeEntry()
                    }
                }
            }
            // rename menimpa berkas lama secara ATOMIK (dulu berkas lama dihapus dulu: bila aplikasi mati di antara
            // hapus & ganti nama, dokumen hilang). Hapus+salin hanya cadangan bila rename gagal.
            // Modul 11: validasi paket (zip terbaca + word/document.xml ada) → fsync → ganti atomik; gagal = berkas lama utuh
            Durable.commit(tmp, out, Durable.validZip("word/document.xml"))
        } catch (t: Throwable) {
            tmp.delete(); throw t
        }
    }

    /** Isi kop/kaki ini (bukan halaman, bukan catatan) sesudah disunting. */
    private fun patched(parts: PartWriter): String {
        page = host!!.page; origPage = page
        val p = parsed()
        Patcher(p, this, parts).apply()
        return p.render()
    }
    /** Isi kaki halaman (bukan kop). */
    val isFoot by lazy { XmlLite.local(XmlLite.tokenize(docXml.take(4000)).firstOrNull { it.kind == XTok.START || it.kind == XTok.EMPTY }?.name.orEmpty()) == "ftr" }
    /** Tidak ada apa pun yang tampil di kop/kaki ini. */
    val blank: Boolean get() = body.all { b -> b is EPara && b.text.isBlank() && b.images.isEmpty() && !b.hasObject && b.pf.edges?.any != true }

    private class AnnoPart(val kind: String, val make: (ZipFile) -> String?, val type: String, val ct: String) {
        operator fun component1() = kind; operator fun component2() = make; operator fun component3() = type; operator fun component4() = ct
    }

    /** Berkas komentar & catatan yang perlu ditulis untuk keadaan dokumen sekarang. */
    private fun annoParts(parts: PartWriter): List<AnnoPart> {
        val out = ArrayList<AnnoPart>()
        val patcher = { q: Parsed -> q.resolve(styles); Patcher(q, this, parts) }
        val cms = liveComments()
        if (cms.toSet() != fileCms.toSet()) {
            val fresh = cms.any { c -> c.id !in fileComments }
            val ts = if (fresh) styles.use("annotation text") else null
            val rs = if (fresh) styles.use("annotation reference") else null
            var made: AnnoXml.Out? = null
            fun made(z: ZipFile) = made ?: AnnoXml.writeComments(readPart(z, partOf["comments"]), readPart(z, partOf["commentsExtended"]), readPart(z, partOf["commentsIds"]),
                readPart(z, partOf["commentsExtensible"]), fileCms, cms, patcher, ts, rs) { docXml.contains(it) }.also { made = it }
            out.add(AnnoPart("comments", { made(it).main }, AnnoXml.REL_COMMENTS, AnnoXml.CT_COMMENTS))
            out.add(AnnoPart("commentsExtended", { made(it).ext }, AnnoXml.REL_EXT, AnnoXml.CT_EXT))
            out.add(AnnoPart("commentsIds", { made(it).ids }, "", ""))
            out.add(AnnoPart("commentsExtensible", { made(it).cex }, "", ""))
        }
        val used = LinkedHashSet<NoteRef>(farNotes)
        for (e in allParas()) used.addAll(e.anno().notes)
        for (end in listOf(false, true)) {
            val old = fileNotes.filterKeys { it.end == end }
            val now = LinkedHashMap<NoteRef, DocNote>()
            // catatan asli yang memang tak pernah dirujuk dibiarkan; yang rujukannya dihapus ikut dibuang
            for ((r, n) in old) if (r in used || r in orphanNotes) now[r] = notes[r] ?: n
            for (r in used) if (r.end == end && r !in now) notes[r]?.let { now[r] = it }
            if (now.values.toSet() == old.values.toSet()) continue
            val fresh = now.keys.any { it !in old }
            val kind = if (end) "endnotes" else "footnotes"
            val ts = if (fresh) styles.use(if (end) "endnote text" else "footnote text") else null
            val rs = if (fresh) styles.use(if (end) "endnote reference" else "footnote reference") else null
            out.add(AnnoPart(kind, { z -> AnnoXml.writeNotes(readPart(z, partOf[kind]), end, old, now, patcher, ts, rs) }, if (end) AnnoXml.REL_END else AnnoXml.REL_FOOT, if (end) AnnoXml.CT_END else AnnoXml.CT_FOOT))
        }
        return out
    }

    /** Catatan yang di berkas aslinya pun tidak dirujuk dari isi dokumen. */
    private val orphanNotes: Set<NoteRef> by lazy { val p = parsed(); fileNotes.keys.filterTo(HashSet()) { it !in p.noteTok } }

    internal fun pageChanged() = page != null && page != origPage

    // ---------------------------------------------------------------------------------------
    // Ekspor HTML (untuk cetak / simpan PDF)
    // ---------------------------------------------------------------------------------------

    fun toHtml(title: String, imageData: (ByteArray) -> String?): String {
        val pg = page ?: PageSetup(11906, 16838, false, 1440, 1440, 1440, 1440)
        fun mm(tw: Int) = "%.1fmm".format(java.util.Locale.US, tw / 1440.0 * 25.4)
        val labels = listLabels()
        val noteNo = noteLabels()
        val sb = StringBuilder()
        sb.append("<!DOCTYPE html><html><head><meta charset=\"utf-8\"><title>").append(XmlLite.esc(title)).append("</title><style>")
            .append("@page{size:${mm(pg.w)} ${mm(pg.h)};margin:${mm(pg.top)} ${mm(pg.right)} ${mm(pg.bottom)} ${mm(pg.left)}}")
            .append("body{margin:0;color:#000}p{margin:0;white-space:pre-wrap;word-wrap:break-word}")
            .append("table{border-collapse:collapse;margin:2pt 0}td{vertical-align:top;padding:1pt 4pt}")
            .append(".pb{page-break-after:always;height:0}img{max-width:100%}a{color:inherit;text-decoration:none}")
            .append(".notes{font-size:10pt;margin-top:12pt}.notes hr{width:33%;margin:0 0 4pt;border:0;border-top:0.5pt solid #000}.notes p{line-height:1.17}</style></head><body>")
        fun para(own: EPara) {
            if (own.erased) return
            val p = own.final()
            val e = effPara(p.pf)
            val base = runBase(p.pf)
            val css = StringBuilder()
            css.append("text-align:").append(when (e.align) { 1 -> "center"; 2 -> "right"; 3 -> "justify"; else -> "left" }).append(';')
            css.append("margin-top:${(e.before ?: 0) / 20.0}pt;margin-bottom:${(e.after ?: 0) / 20.0}pt;")
            css.append("margin-left:${(e.left ?: 0) / 20.0}pt;margin-right:${(e.right ?: 0) / 20.0}pt;text-indent:${(e.firstLine ?: 0) / 20.0}pt;")
            val line = e.line ?: 240
            if (e.lineRule == null || e.lineRule == "auto") css.append("line-height:${"%.2f".format(java.util.Locale.US, line / 240.0 * 1.17)};")
            else css.append("line-height:${line / 20.0}pt;")
            if (p.pageBreak || e.newPage == true) sb.append("<div class=\"pb\"></div>")
            sb.append("<p style=\"").append(css).append("\">")
            for (n in p.marks) sb.append("<a id=\"").append(XmlLite.esc(n)).append("\"></a>")
            labels[own]?.let { sb.append("<span style=\"").append(runCss(base, base)).append("\">").append(XmlLite.esc(it)).append("&#160;</span>") }
            var k = 0
            while (k < p.text.length) {
                var j = k + 1
                val f = p.fmts[k]
                if (f.note != null) {
                    sb.append("<sup style=\"").append(runCss(base, base.over(f.look).copy(va = 0))).append("font-size:smaller\">").append(XmlLite.esc(noteNo[f.note].orEmpty())).append("</sup>")
                    k = j; continue
                }
                while (j < p.text.length && p.fmts[j] == f) j++
                val href = f.link?.let { if (it.startsWith("#")) it else OxUtil.safeHref(it) }
                if (href != null) sb.append("<a href=\"").append(XmlLite.esc(href)).append("\">")
                sb.append("<span style=\"").append(runCss(base, base.over(f))).append("\">")
                    .append(XmlLite.esc(p.text.substring(k, j)).replace("\n", "<br>").replace("\t", "&emsp;")).append("</span>")
                if (href != null) sb.append("</a>")
                k = j
            }
            if (p.text.isEmpty()) sb.append("<span style=\"").append(runCss(base, base)).append("\">&#8203;</span>")
            for (im in p.images) if (im.del == null) (im.media?.bytes ?: imageBytes(im.rId))?.let { b -> imageData(b)?.let { d ->
                if (!im.editable) sb.append("<img src=\"").append(d).append("\" style=\"width:${im.cx / 12700.0}pt\">")
                else sb.append(picHtml(d, im.cx / 12700.0, im.cy / 12700.0, im.crop, im.style)) } }
            sb.append("</p>")
            if (p.breakAfter) sb.append("<div class=\"pb\"></div>")
        }
        for (b in body) when (b) {
            is EPara -> para(b)
            is EToc -> b.entries.forEach { e ->
                sb.append("<p style=\"margin:0 0 5pt ${(e.level - 1) * 11}pt\">").append(XmlLite.esc(listOf(e.num, e.title).filter { it.isNotEmpty() }.joinToString(" ")))
                if (e.page.isNotEmpty()) sb.append(" &hellip; ").append(XmlLite.esc(e.page))
                sb.append("</p>")
            }
            is ETable -> {
                val total = b.grid.sum().coerceAtLeast(1)
                sb.append("<table style=\"width:${total / 20.0}pt\">")
                for (r in b.rows) {
                    if (r.del != null) continue
                    sb.append("<tr>")
                    for (c in r.cells) {
                        if (c.del != null) continue
                        if (c.vCont) { sb.append("<td style=\"").append(if (b.bordered) "border:0.5pt solid #000;" else "").append("\"></td>"); continue }
                        sb.append("<td colspan=\"${c.span}\" style=\"").append(if (b.bordered) "border:0.5pt solid #000;" else "")
                        c.fill?.let { sb.append("background:").append(cssColor(it)).append(';') }
                        sb.append("\">")
                        c.paras.forEach { para(it) }
                        sb.append("</td>")
                    }
                    sb.append("</tr>")
                }
                sb.append("</table>")
            }
            is EImage -> if (b.del == null) imageData(b.bytes)?.let {
                val wPt = pg.textWidth / 20.0 * b.widthFrac
                sb.append("<p style=\"text-align:${when (b.align) { 0 -> "left"; 2 -> "right"; else -> "center" }}\">").append(picHtml(it, wPt, wPt * b.ratio, b.crop, b.style)).append("</p>")
            }
            is EBreak -> if (b.del == null) sb.append("<div class=\"pb\"></div>")
        }
        if (noteNo.isNotEmpty()) {
            sb.append("<div class=\"notes\"><hr>")
            for ((r, no) in noteNo) sb.append("<p>").append(if (no.isEmpty()) "" else "<sup>${XmlLite.esc(no)}</sup> ").append(XmlLite.esc(notes[r]?.text.orEmpty()).replace("\n", "<br>")).append("</p>")
            sb.append("</div>")
        }
        return sb.append("</body></html>").toString()
    }

    /** Gambar berukuran [w]×[h] pt; bagian di luar [c] disembunyikan bingkainya. */
    private fun picHtml(src: String, w: Double, h: Double, c: Crop, st: PicStyle): String {
        if (!st.plain) return st.html(src, w, h, c, "inline-block")
        fun n(v: Double) = "%.2f".format(java.util.Locale.US, v)
        if (c.none) return "<img src=\"$src\" style=\"width:${n(w)}pt;height:${n(h)}pt\">"
        val fw = w / c.w; val fh = h / c.h
        return "<span style=\"display:inline-block;overflow:hidden;width:${n(w)}pt;height:${n(h)}pt\"><img src=\"$src\" style=\"display:block;max-width:none;" +
            "width:${n(fw)}pt;height:${n(fh)}pt;margin-left:${n(-fw * c.l)}pt;margin-top:${n(-fh * c.t)}pt\"></span>"
    }

    private fun cssColor(c: Int) = "#%06X".format(c and 0xFFFFFF)

    private fun runCss(base: CharFmt, f: CharFmt): String {
        val sb = StringBuilder()
        sb.append("font-size:${(f.sz ?: 22) / 2.0}pt;")
        f.font?.let { sb.append("font-family:'").append(it.replace("'", "")).append("',").append(Fonts2.generic(it)).append(';') }
        if (f.b == true) sb.append("font-weight:bold;")
        if (f.i == true) sb.append("font-style:italic;")
        val deco = listOfNotNull(if (f.u == true) "underline" else null, if (f.s == true) "line-through" else null)
        if (deco.isNotEmpty()) sb.append("text-decoration:").append(deco.joinToString(" ")).append(';')
        f.color?.let { if (it != CharFmt.AUTO) sb.append("color:").append(cssColor(it)).append(';') }
        f.bg?.let { if (it != CharFmt.NONE) sb.append("background:").append(cssColor(it)).append(';') }
        when (f.va) { 1 -> sb.append("vertical-align:super;font-size:smaller;"); 2 -> sb.append("vertical-align:sub;font-size:smaller;") }
        return sb.toString()
    }
}

/** Pemetaan nama font Word ke keluarga umum. */
object Fonts2 {
    fun generic(name: String?): String {
        val f = name?.lowercase().orEmpty()
        return when {
            listOf("courier", "consolas", "mono", "lucida console").any { f.contains(it) } -> "monospace"
            f.contains("sans") -> "sans-serif"
            listOf("times", "cambria", "georgia", "garamond", "book", "serif", "palatino", "century").any { f.contains(it) } -> "serif"
            else -> "sans-serif"
        }
    }
}

// =============================================================================================
// Tokenizer XML ringan
// =============================================================================================

internal class XTok(val kind: Int, var raw: String, val name: String) {
    companion object { const val START = 0; const val END = 1; const val EMPTY = 2; const val TEXT = 3; const val OTHER = 4 }
}

internal object XmlLite {
    /** Pola atribut dikompilasi sekali (dulu per pemanggilan — per sel tabel / paragraf). */
    private val ATTR = Regex("([A-Za-z_][\\w:.-]*)\\s*=\\s*(\"([^\"]*)\"|'([^']*)')")
    private val localAttr = java.util.concurrent.ConcurrentHashMap<String, Regex>()

    fun tokenize(s: String): ArrayList<XTok> {
        val out = ArrayList<XTok>(s.length / 12 + 16)
        var i = 0
        val n = s.length
        while (i < n) {
            if (s[i] != '<') {
                val j = s.indexOf('<', i).let { if (it < 0) n else it }
                out.add(XTok(XTok.TEXT, s.substring(i, j), ""))
                i = j
                continue
            }
            val end: Int
            when {
                s.startsWith("<!--", i) -> { end = idx(s, "-->", i, n) + 3; out.add(XTok(XTok.OTHER, s.substring(i, minOf(end, n)), "")) }
                s.startsWith("<![CDATA[", i) -> { end = idx(s, "]]>", i, n) + 3; out.add(XTok(XTok.TEXT, s.substring(i, minOf(end, n)), "")) }
                s.startsWith("<?", i) -> { end = idx(s, "?>", i, n) + 2; out.add(XTok(XTok.OTHER, s.substring(i, minOf(end, n)), "")) }
                s.startsWith("<!", i) -> { end = idx(s, ">", i, n) + 1; out.add(XTok(XTok.OTHER, s.substring(i, minOf(end, n)), "")) }
                else -> {
                    var j = i + 1
                    var q = 0.toChar()
                    while (j < n) {
                        val c = s[j]
                        if (q.code != 0) { if (c == q) q = 0.toChar() }
                        else if (c == '"' || c == '\'') q = c
                        else if (c == '>') break
                        j++
                    }
                    end = minOf(j + 1, n)
                    val raw = s.substring(i, end)
                    if (raw.startsWith("</")) out.add(XTok(XTok.END, raw, raw.substring(2, raw.length - 1).trim()))
                    else {
                        var k = 1
                        while (k < raw.length && !raw[k].isWhitespace() && raw[k] != '/' && raw[k] != '>') k++
                        out.add(XTok(if (raw.endsWith("/>")) XTok.EMPTY else XTok.START, raw, raw.substring(1, k)))
                    }
                }
            }
            i = minOf(end, n)
        }
        return out
    }

    private fun idx(s: String, what: String, from: Int, n: Int): Int = s.indexOf(what, from).let { if (it < 0) n - what.length else it }

    /** Atribut tag sebagai peta berurutan (nilai masih ter-escape). */
    fun attrs(raw: String): LinkedHashMap<String, String> {
        val m = LinkedHashMap<String, String>()
        val re = ATTR
        val body = raw.removePrefix("<").removeSuffix(">").removeSuffix("/")
        val sp = body.indexOfFirst { it.isWhitespace() }
        if (sp < 0) return m
        for (mt in re.findAll(body.substring(sp))) m[mt.groupValues[1]] = mt.groups[3]?.value ?: mt.groups[4]?.value ?: ""
        return m
    }

    fun tag(name: String, attrs: Map<String, String>, empty: Boolean): String {
        val sb = StringBuilder("<").append(name)
        for ((k, v) in attrs) sb.append(' ').append(k).append("=\"").append(v).append('"')
        return sb.append(if (empty) "/>" else ">").toString()
    }

    fun attr(raw: String, qname: String): String? {
        var from = 0
        while (true) {
            val i = raw.indexOf(qname, from)
            if (i < 0) return null
            from = i + qname.length
            if (i == 0 || !raw[i - 1].isWhitespace()) continue
            var j = from
            while (j < raw.length && raw[j].isWhitespace()) j++
            if (j >= raw.length || raw[j] != '=') continue
            j++
            while (j < raw.length && raw[j].isWhitespace()) j++
            if (j >= raw.length) return null
            val q = raw[j]
            if (q != '"' && q != '\'') continue
            val e = raw.indexOf(q, j + 1)
            if (e < 0) return null
            return decode(raw.substring(j + 1, e))
        }
    }

    /** Atribut dengan nama lokal tertentu, apa pun prefiksnya (mis. r:embed). */
    fun attrLocal(raw: String, local: String): String? {
        val re = localAttr.getOrPut(local) { Regex("\\s([\\w.-]+:)?" + Regex.escape(local) + "\\s*=\\s*(\"([^\"]*)\"|'([^']*)')") }
        val m = re.find(raw) ?: return null
        return decode(m.groups[3]?.value ?: m.groups[4]?.value ?: "")
    }

    fun decode(s: String): String {
        if (s.startsWith("<![CDATA[")) return s.removePrefix("<![CDATA[").removeSuffix("]]>")
        if (s.indexOf('&') < 0) return s
        val sb = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '&') {
                val semi = s.indexOf(';', i)
                if (semi > i) {
                    val ent = s.substring(i + 1, semi)
                    val rep: String? = when {
                        ent == "lt" -> "<"; ent == "gt" -> ">"; ent == "amp" -> "&"
                        ent == "quot" -> "\""; ent == "apos" -> "'"
                        ent.startsWith("#x") || ent.startsWith("#X") -> ent.substring(2).toIntOrNull(16)?.let { runCatching { String(Character.toChars(it)) }.getOrNull() }
                        ent.startsWith("#") -> ent.substring(1).toIntOrNull()?.let { runCatching { String(Character.toChars(it)) }.getOrNull() }
                        else -> null
                    }
                    if (rep != null) { sb.append(rep); i = semi + 1; continue }
                }
            }
            sb.append(c); i++
        }
        return sb.toString()
    }

    fun esc(s: String): String {
        val sb = StringBuilder(s.length + 8)
        for (c in s) when {
            c == '&' -> sb.append("&amp;")
            c == '<' -> sb.append("&lt;")
            c == '>' -> sb.append("&gt;")
            c == '"' -> sb.append("&quot;")
            c.code < 0x20 && c != '\t' && c != '\n' && c != '\r' -> {}
            c == '\uFFFE' || c == '\uFFFF' -> {}
            else -> sb.append(c)
        }
        return sb.toString()
    }

    fun local(name: String): String = name.substringAfter(':')
    fun prefix(name: String): String = if (name.indexOf(':') >= 0) name.substringBefore(':') else ""

    /** Anak langsung sebuah elemen (sebagai potongan XML mentah). */
    class Elem(val open: String, val close: String, val children: MutableList<Pair<String, String>>, val name: String)

    fun parseElem(raw: String): Elem? {
        if (raw.isBlank()) return null
        val toks = tokenize(raw)
        val first = toks.firstOrNull { it.kind == XTok.START || it.kind == XTok.EMPTY } ?: return null
        if (first.kind == XTok.EMPTY) return Elem(first.raw.removeSuffix("/>").trimEnd() + ">", "</${first.name}>", ArrayList(), first.name)
        val kids = ArrayList<Pair<String, String>>()
        var depth = 0
        var cur: StringBuilder? = null
        var curName = ""
        var close = "</${first.name}>"
        for (k in toks.indices) {
            val t = toks[k]
            if (t === first) { depth = 1; continue }
            if (depth == 0) continue
            when (t.kind) {
                XTok.START -> {
                    if (depth == 1) { cur = StringBuilder(); curName = t.name }
                    cur?.append(t.raw); depth++
                }
                XTok.EMPTY -> if (depth == 1) kids.add(t.name to t.raw) else cur?.append(t.raw)
                XTok.END -> {
                    depth--
                    if (depth == 0) { close = t.raw; continue }
                    cur?.append(t.raw)
                    if (depth == 1 && cur != null) { kids.add(curName to cur.toString()); cur = null }
                }
                else -> if (depth > 1) cur?.append(t.raw)
            }
        }
        return Elem(first.raw, close, kids, first.name)
    }
}

// =============================================================================================
// Format <-> XML
// =============================================================================================

internal object Fmt {
    fun isOff(v: String?) = v == "0" || v.equals("false", true) || v.equals("off", true) || v == "none"
    fun q(w: String, l: String) = if (w.isEmpty()) l else "$w:$l"
    fun hex(c: Int) = "%06X".format(c and 0xFFFFFF)
    fun parseHex(v: String?): Int? {
        if (v == null || v.length != 6 || v.equals("auto", true)) return null
        return v.toIntOrNull(16)?.let { 0xFF000000.toInt() or it }
    }

    val HIGHLIGHT = linkedMapOf(
        "yellow" to 0xFFFFFF00.toInt(), "green" to 0xFF00FF00.toInt(), "cyan" to 0xFF00FFFF.toInt(),
        "magenta" to 0xFFFF00FF.toInt(), "blue" to 0xFF0000FF.toInt(), "red" to 0xFFFF0000.toInt(),
        "darkBlue" to 0xFF000080.toInt(), "darkCyan" to 0xFF008080.toInt(), "darkGreen" to 0xFF008000.toInt(),
        "darkMagenta" to 0xFF800080.toInt(), "darkRed" to 0xFF800000.toInt(), "darkYellow" to 0xFF808000.toInt(),
        "darkGray" to 0xFF808080.toInt(), "lightGray" to 0xFFC0C0C0.toInt(), "black" to 0xFF000000.toInt(), "white" to 0xFFFFFFFF.toInt()
    )

    fun jcOf(v: String?): Int? = when (v) {
        "center" -> 1; "right", "end" -> 2; "both", "distribute", "justify" -> 3; "left", "start" -> 0; else -> null
    }

    private fun num(v: String?): Int? = v?.toDoubleOrNull()?.toInt()

    /** Satu garis tepi paragraf, tabel, atau sel; null = tanpa garis. */
    fun lineOf(raw: String, w: String): ParaLine? {
        fun a(n: String) = XmlLite.attr(raw, q(w, n))
        val v = a("val") ?: "none"
        return if (v == "nil" || v == "none") null else ParaLine(v, num(a("sz")) ?: 4, num(a("space")) ?: 0, parseHex(a("color")))
    }

    /** Format langsung dari isi <w:rPr> (hanya anak langsung). */
    fun parseRPr(toks: List<XTok>, range: IntRange?, w: String): Pair<CharFmt, String?> {
        if (range == null) return CharFmt.EMPTY to null
        var f = CharFmt.EMPTY
        var rStyle: String? = null
        var depth = 0
        for (k in range) {
            val t = toks[k]
            when (t.kind) {
                XTok.START, XTok.EMPTY -> {
                    if (depth == 1 && XmlLite.prefix(t.name) == w) {
                        fun v() = XmlLite.attr(t.raw, q(w, "val"))
                        when (XmlLite.local(t.name)) {
                            "rStyle" -> rStyle = v()
                            "b" -> f = f.copy(b = !isOff(v()))
                            "i" -> f = f.copy(i = !isOff(v()))
                            "strike" -> f = f.copy(s = !isOff(v()))
                            "u" -> f = f.copy(u = v()?.let { it != "none" } ?: true)
                            "color" -> { val vv = v(); f = f.copy(color = parseHex(vv) ?: if (vv == "auto") CharFmt.AUTO else f.color) }
                            "sz" -> num(v())?.let { f = f.copy(sz = it) }
                            "rFonts" -> (XmlLite.attr(t.raw, q(w, "ascii")) ?: XmlLite.attr(t.raw, q(w, "hAnsi")))?.let { f = f.copy(font = it) }
                            "highlight" -> { val vv = v(); f = f.copy(bg = if (vv == "none") CharFmt.NONE else HIGHLIGHT[vv] ?: f.bg) }
                            "shd" -> if (f.bg == null) parseHex(XmlLite.attr(t.raw, q(w, "fill")))?.let { f = f.copy(bg = it) }
                            "vertAlign" -> f = f.copy(va = when (v()) { "superscript" -> 1; "subscript" -> 2; else -> 0 })
                        }
                    }
                    if (t.kind == XTok.START) depth++
                }
                XTok.END -> depth--
            }
        }
        return f to rStyle
    }

    /** Format paragraf langsung dari <w:pPr>. */
    fun parsePPr(toks: List<XTok>, range: IntRange?, w: String): Pair<ParaFmt, Boolean> {
        if (range == null) return ParaFmt() to false
        var f = ParaFmt()
        var sect = false
        var depth = 0
        var inNum = false
        var inside = ""
        for (k in range) {
            val t = toks[k]
            when (t.kind) {
                XTok.START, XTok.EMPTY -> {
                    val l = XmlLite.local(t.name)
                    val isW = XmlLite.prefix(t.name) == w
                    if (isW && depth == 1) {
                        fun a(n: String) = XmlLite.attr(t.raw, q(w, n))
                        when (l) {
                            "pStyle" -> f = f.copy(style = a("val"))
                            "jc" -> f = f.copy(align = jcOf(a("val")))
                            "spacing" -> {
                                // spasi otomatis (gaya HTML) = 14 pt, sama dengan Word & mode baca
                                fun auto(n: String) = a(n).let { it == "1" || it == "true" || it == "on" }
                                f = f.copy(
                                    before = if (auto("beforeAutospacing")) 280 else num(a("before")) ?: f.before,
                                    after = if (auto("afterAutospacing")) 280 else num(a("after")) ?: f.after,
                                    line = num(a("line")) ?: f.line, lineRule = if (a("line") != null) (a("lineRule") ?: "auto") else f.lineRule
                                )
                            }
                            "contextualSpacing" -> f = f.copy(contextual = a("val").let { it == null || it == "1" || it == "true" || it == "on" })
                            "ind" -> {
                                val left = num(a("left") ?: a("start"))
                                val right = num(a("right") ?: a("end"))
                                val first = num(a("firstLine"))
                                val hang = num(a("hanging"))
                                f = f.copy(left = left ?: f.left, right = right ?: f.right, firstLine = hang?.let { -it } ?: first ?: f.firstLine)
                            }
                            "sectPr" -> sect = true
                            "outlineLvl" -> f = f.copy(outline = num(a("val")))
                            "pageBreakBefore" -> f = f.copy(newPage = !isOff(a("val")))
                            "tabs" -> if (t.kind == XTok.START) { inside = l; f = f.copy(tabs = emptyList()) }
                            "pBdr" -> if (t.kind == XTok.START) { inside = l; f = f.copy(edges = ParaEdges()) }
                            "numPr" -> { inNum = t.kind == XTok.START; if (!inNum) f = f.copy(numId = null) }
                        }
                    } else if (isW && depth == 2 && inNum) {
                        when (l) {
                            "numId" -> f = f.copy(numId = num(XmlLite.attr(t.raw, q(w, "val"))) ?: 0)
                            "ilvl" -> f = f.copy(ilvl = num(XmlLite.attr(t.raw, q(w, "val"))))
                        }
                    } else if (isW && depth == 2 && inside.isNotEmpty()) {
                        fun a(n: String) = XmlLite.attr(t.raw, q(w, n))
                        if (inside == "tabs") { if (l == "tab") f = f.copy(tabs = f.tabs.orEmpty() + TabStop(num(a("pos")) ?: 0, when (a("val")) {
                            "center" -> TabStop.CENTER; "right", "end" -> TabStop.RIGHT; "decimal" -> TabStop.DECIMAL; "clear" -> TabStop.CLEAR; else -> TabStop.LEFT }, TabStop.leaderOf(a("leader")))) }
                        else {
                            val e = lineOf(t.raw, w)
                            val b = f.edges ?: ParaEdges()
                            when (l) { "top" -> f = f.copy(edges = b.copy(top = e)); "bottom" -> f = f.copy(edges = b.copy(bottom = e)); "left", "start" -> f = f.copy(edges = b.copy(left = e))
                                "right", "end" -> f = f.copy(edges = b.copy(right = e)); "between" -> f = f.copy(edges = b.copy(between = e)) }
                        }
                    }
                    if (t.kind == XTok.START) depth++
                }
                XTok.END -> { depth--; if (depth == 1) { inNum = false; inside = "" } }
            }
        }
        if (f.numId != null && f.ilvl == null) f = f.copy(ilvl = 0)
        return f to sect
    }

    private val RPR_ORDER = listOf(
        "rStyle", "rFonts", "b", "bCs", "i", "iCs", "caps", "smallCaps", "strike", "dstrike", "outline", "shadow",
        "emboss", "imprint", "noProof", "snapToGrid", "vanish", "webHidden", "color", "spacing", "w", "kern",
        "position", "sz", "szCs", "highlight", "u", "effect", "bdr", "shd", "fitText", "vertAlign", "rtl", "cs",
        "em", "lang", "eastAsianLayout", "specVanish", "oMath"
    )
    private val PPR_ORDER = listOf(
        "pStyle", "keepNext", "keepLines", "pageBreakBefore", "framePr", "widowControl", "numPr",
        "suppressLineNumbers", "pBdr", "shd", "tabs", "suppressAutoHyphens", "kinsoku", "wordWrap", "overflowPunct",
        "topLinePunct", "autoSpaceDE", "autoSpaceDN", "bidi", "adjustRightInd", "snapToGrid", "spacing", "ind",
        "contextualSpacing", "mirrorIndents", "suppressOverlap", "jc", "textDirection", "textAlignment",
        "textboxTightWrap", "outlineLvl", "divId", "cnfStyle", "rPr", "sectPr"
    )

    private fun order(list: List<String>, w: String, name: String): Int {
        val l = XmlLite.local(name)
        if (XmlLite.prefix(name) != w) return 900
        if (l == "rPrChange" || l == "pPrChange") return 1000
        val i = list.indexOf(l)
        return if (i < 0) 500 else i
    }

    private fun emit(e: XmlLite.Elem, list: List<String>, w: String): String {
        if (e.children.isEmpty()) return ""
        val sorted = e.children.withIndex().sortedWith(compareBy({ order(list, w, it.value.first) }, { it.index })).map { it.value }
        val sb = StringBuilder(e.open)
        sorted.forEach { sb.append(it.second) }
        return sb.append(e.close).toString()
    }

    private fun set(e: XmlLite.Elem, w: String, l: String, xml: String?) {
        e.children.removeAll { it.first == q(w, l) }
        if (xml != null) e.children.add(q(w, l) to xml)
    }

    private fun getRaw(e: XmlLite.Elem, w: String, l: String) = e.children.firstOrNull { it.first == q(w, l) }?.second

    /** rPr dengan gaya huruf [style] (null = tanpa gaya huruf). */
    fun withStyle(raw: String, style: String?, w: String): String {
        val e = XmlLite.parseElem(raw) ?: XmlLite.Elem("<${q(w, "rPr")}>", "</${q(w, "rPr")}>", ArrayList(), q(w, "rPr"))
        set(e, w, "rStyle", style?.let { "<${q(w, "rStyle")} ${q(w, "val")}=\"${XmlLite.esc(it)}\"/>" })
        return emit(e, RPR_ORDER, w)
    }

    /** Ubah properti yang dikelola dari [from] menjadi [to]; properti lain dibiarkan apa adanya. */
    fun rprWith(raw: String, from: CharFmt, to: CharFmt, w: String): String {
        if (from.sameLook(to)) return raw
        val e = XmlLite.parseElem(raw) ?: XmlLite.Elem("<${q(w, "rPr")}>", "</${q(w, "rPr")}>", ArrayList(), q(w, "rPr"))
        fun tg(l: String, v: String?) = if (v == null) "<${q(w, l)}/>" else "<${q(w, l)} ${q(w, "val")}=\"$v\"/>"
        if (from.b != to.b) { set(e, w, "b", to.b?.let { if (it) tg("b", null) else tg("b", "0") }); set(e, w, "bCs", to.b?.let { if (it) tg("bCs", null) else tg("bCs", "0") }) }
        if (from.i != to.i) { set(e, w, "i", to.i?.let { if (it) tg("i", null) else tg("i", "0") }); set(e, w, "iCs", to.i?.let { if (it) tg("iCs", null) else tg("iCs", "0") }) }
        if (from.u != to.u) set(e, w, "u", to.u?.let { tg("u", if (it) "single" else "none") })
        if (from.s != to.s) set(e, w, "strike", to.s?.let { if (it) tg("strike", null) else tg("strike", "0") })
        if (from.color != to.color) set(e, w, "color", to.color?.let { tg("color", if (it == CharFmt.AUTO) "auto" else hex(it)) })
        if (from.sz != to.sz) { set(e, w, "sz", to.sz?.let { tg("sz", "$it") }); set(e, w, "szCs", to.sz?.let { tg("szCs", "$it") }) }
        if (from.va != to.va) set(e, w, "vertAlign", to.va?.let { tg("vertAlign", when (it) { 1 -> "superscript"; 2 -> "subscript"; else -> "baseline" }) })
        if (from.bg != to.bg) {
            set(e, w, "highlight", null); set(e, w, "shd", null)
            to.bg?.let { c ->
                val name = if (c == CharFmt.NONE) "none" else HIGHLIGHT.entries.firstOrNull { it.value == c }?.key
                if (name != null) set(e, w, "highlight", tg("highlight", name))
                else set(e, w, "shd", "<${q(w, "shd")} ${q(w, "val")}=\"clear\" ${q(w, "color")}=\"auto\" ${q(w, "fill")}=\"${hex(c)}\"/>")
            }
        }
        if (from.font != to.font) {
            val old = getRaw(e, w, "rFonts")
            val at = old?.let { XmlLite.attrs(it) } ?: LinkedHashMap()
            listOf("asciiTheme", "hAnsiTheme", "cstheme").forEach { at.remove(q(w, it)) }
            if (to.font == null) listOf("ascii", "hAnsi", "cs").forEach { at.remove(q(w, it)) }
            else {
                val v = XmlLite.esc(to.font)
                at[q(w, "ascii")] = v; at[q(w, "hAnsi")] = v; at[q(w, "cs")] = v
            }
            set(e, w, "rFonts", if (at.isEmpty()) null else XmlLite.tag(q(w, "rFonts"), at, true))
        }
        return emit(e, RPR_ORDER, w)
    }

    fun pprWith(raw: String, from: ParaFmt, to: ParaFmt, w: String): String {
        if (from == to) return raw
        val e = XmlLite.parseElem(raw) ?: XmlLite.Elem("<${q(w, "pPr")}>", "</${q(w, "pPr")}>", ArrayList(), q(w, "pPr"))
        if (from.style != to.style) set(e, w, "pStyle", to.style?.let { "<${q(w, "pStyle")} ${q(w, "val")}=\"${XmlLite.esc(it)}\"/>" })
        if (from.numId != to.numId || from.ilvl != to.ilvl) set(e, w, "numPr", to.numId?.let {
            "<${q(w, "numPr")}><${q(w, "ilvl")} ${q(w, "val")}=\"${to.ilvl ?: 0}\"/><${q(w, "numId")} ${q(w, "val")}=\"$it\"/></${q(w, "numPr")}>"
        })
        if (from.newPage != to.newPage) set(e, w, "pageBreakBefore", to.newPage?.let { "<${q(w, "pageBreakBefore")}${if (it) "" else " ${q(w, "val")}=\"0\""}/>" })
        if (from.align != to.align) set(e, w, "jc", to.align?.let {
            "<${q(w, "jc")} ${q(w, "val")}=\"${when (it) { 1 -> "center"; 2 -> "right"; 3 -> "both"; else -> "left" }}\"/>"
        })
        if (from.before != to.before || from.after != to.after || from.line != to.line || from.lineRule != to.lineRule) {
            val at = getRaw(e, w, "spacing")?.let { XmlLite.attrs(it) } ?: LinkedHashMap()
            fun put(k: String, v: Any?) { if (v == null) at.remove(q(w, k)) else at[q(w, k)] = v.toString() }
            if (from.before != to.before) { put("before", to.before); at.remove(q(w, "beforeAutospacing")); at.remove(q(w, "beforeLines")) }
            if (from.after != to.after) { put("after", to.after); at.remove(q(w, "afterAutospacing")); at.remove(q(w, "afterLines")) }
            if (from.line != to.line || from.lineRule != to.lineRule) { put("line", to.line); put("lineRule", if (to.line == null) null else (to.lineRule ?: "auto")) }
            set(e, w, "spacing", if (at.isEmpty()) null else XmlLite.tag(q(w, "spacing"), at, true))
        }
        if (from.left != to.left || from.right != to.right || from.firstLine != to.firstLine) {
            val at = getRaw(e, w, "ind")?.let { XmlLite.attrs(it) } ?: LinkedHashMap()
            val lk = if (at.containsKey(q(w, "start"))) "start" else "left"
            val rk = if (at.containsKey(q(w, "end"))) "end" else "right"
            if (from.left != to.left) { if (to.left == null) at.remove(q(w, lk)) else at[q(w, lk)] = "${to.left}"; at.remove(q(w, "leftChars")); at.remove(q(w, "startChars")) }
            if (from.right != to.right) { if (to.right == null) at.remove(q(w, rk)) else at[q(w, rk)] = "${to.right}"; at.remove(q(w, "rightChars")); at.remove(q(w, "endChars")) }
            if (from.firstLine != to.firstLine) {
                listOf("firstLine", "hanging", "firstLineChars", "hangingChars").forEach { at.remove(q(w, it)) }
                to.firstLine?.let { if (it < 0) at[q(w, "hanging")] = "${-it}" else at[q(w, "firstLine")] = "$it" }
            }
            set(e, w, "ind", if (at.isEmpty()) null else XmlLite.tag(q(w, "ind"), at, true))
        }
        if (from.tabs != to.tabs) set(e, w, "tabs", to.tabs?.takeIf { it.isNotEmpty() }?.let { l -> tabsXml(l, w) })
        if (from.edges != to.edges) set(e, w, "pBdr", to.edges?.takeIf { it.any || it.between != null }?.let { b ->
            fun x(n: String, g: ParaLine?) = if (g == null) "" else "<${q(w, n)} ${q(w, "val")}=\"${g.style}\" ${q(w, "sz")}=\"${g.sz}\" ${q(w, "space")}=\"${g.space}\" ${q(w, "color")}=\"${g.color?.let(::hex) ?: "auto"}\"/>"
            "<${q(w, "pBdr")}>${x("top", b.top)}${x("left", b.left)}${x("bottom", b.bottom)}${x("right", b.right)}${x("between", b.between)}</${q(w, "pBdr")}>"
        })
        if (from.outline != to.outline) set(e, w, "outlineLvl", to.outline?.let { "<${q(w, "outlineLvl")} ${q(w, "val")}=\"$it\"/>" })
        return emit(e, PPR_ORDER, w)
    }

    fun tabsXml(l: List<TabStop>, w: String): String = "<${q(w, "tabs")}>" + l.sortedBy { it.pos }.joinToString("") { t ->
        "<${q(w, "tab")} ${q(w, "val")}=\"${t.word}\"" + (if (t.leader > 0) " ${q(w, "leader")}=\"${TabStop.leaderWord(t.leader)}\"" else "") + " ${q(w, "pos")}=\"${t.pos}\"/>"
    } + "</${q(w, "tabs")}>"

    /** Urutan anak w:sectPr menurut skema. */
    private val SECT_ORDER = listOf("headerReference", "footerReference", "footnotePr", "endnotePr", "type", "pgSz", "pgMar", "paperSrc", "pgBorders", "lnNumType", "pgNumType", "cols",
        "formProt", "vAlign", "noEndnote", "titlePg", "textDirection", "bidi", "rtlGutter", "docGrid", "printerSettings", "sectPrChange")

    /** [raw] (w:sectPr) dengan kop & penomoran [to]; [rel] = id relasi tiap isi kop. Yang tidak berubah tidak disentuh. */
    fun sectWith(raw: String, from: KopSect, to: KopSect, w: String, nsR: String?, rel: (String) -> String?): String {
        val e = XmlLite.parseElem(raw) ?: XmlLite.Elem("<${q(w, "sectPr")}>", "</${q(w, "sectPr")}>", ArrayList(), q(w, "sectPr"))
        if (from.own != to.own) {
            e.children.removeAll { it.first == q(w, "headerReference") || it.first == q(w, "footerReference") }
            for ((slot, key) in to.own.entries.sortedBy { it.key.ordinal }.reversed()) rel(key)?.let { id ->
                val n = q(w, if (slot.foot) "footerReference" else "headerReference")
                e.children.add(0, n to "<$n ${if (nsR == null) "xmlns:r=\"${AnnoXml.NS_R}\" " else ""}${q(w, "type")}=\"${slot.type}\" ${nsR ?: "r"}:id=\"$id\"/>")
            }
        }
        if (from.titlePg != to.titlePg) set(e, w, "titlePg", if (to.titlePg) "<${q(w, "titlePg")}/>" else null)
        if (from.start != to.start || from.fmt != to.fmt) {
            val at = getRaw(e, w, "pgNumType")?.let { XmlLite.attrs(it) } ?: LinkedHashMap()
            if (from.fmt != to.fmt) { if (to.fmt == "decimal") at.remove(q(w, "fmt")) else at[q(w, "fmt")] = to.fmt }
            if (from.start != to.start) { if (to.start == null) at.remove(q(w, "start")) else at[q(w, "start")] = "${to.start}" }
            set(e, w, "pgNumType", if (at.isEmpty()) null else XmlLite.tag(q(w, "pgNumType"), at, true))
        }
        if (from.head != to.head || from.foot != to.foot) getRaw(e, w, "pgMar")?.let { m ->
            val at = XmlLite.attrs(m); at[q(w, "header")] = "${to.head}"; at[q(w, "footer")] = "${to.foot}"
            set(e, w, "pgMar", XmlLite.tag(q(w, "pgMar"), at, true))
        }
        return emit(e, SECT_ORDER, w)
    }
}

// =============================================================================================
// Gaya (styles.xml)
// =============================================================================================

class Styles private constructor(private val w: String) {
    internal class Def(val id: String, val name: String, val type: String, val basedOn: String?, val rp: CharFmt, val pf: ParaFmt)

    private val defs = LinkedHashMap<String, Def>()
    private var defaults = CharFmt.EMPTY
    private var defaultsPf = ParaFmt()
    var defaultPara: String? = null; private set
    private val pending = LinkedHashMap<String, String>() // id -> XML

    companion object {
        private val HARD = CharFmt(false, false, false, false, CharFmt.AUTO, CharFmt.NONE, 20, null, 0)

        fun parse(xml: String?): Styles {
            if (xml == null) return Styles("w")
            val toks = XmlLite.tokenize(xml)
            val w = mainPrefix(toks)
            val st = Styles(w)
            val stack = ArrayList<Int>()
            var curStart = -1
            for (i in toks.indices) {
                val t = toks[i]
                when (t.kind) {
                    XTok.START -> {
                        stack.add(i)
                        if (XmlLite.local(t.name) == "style") curStart = i
                    }
                    XTok.END -> {
                        val s = stack.removeLastOrNull() ?: continue
                        val l = XmlLite.local(t.name)
                        val par = stack.lastOrNull()?.let { XmlLite.local(toks[it].name) }
                        if (l == "rPr" && par == "rPrDefault") st.defaults = Fmt.parseRPr(toks, s..i, w).first
                        if (l == "pPr" && par == "pPrDefault") st.defaultsPf = Fmt.parsePPr(toks, s..i, w).first
                        if (l == "style" && curStart >= 0) { st.readStyle(toks, curStart..i); curStart = -1 }
                    }
                    XTok.EMPTY -> if (XmlLite.local(t.name) == "style") st.readStyle(toks, i..i)
                }
            }
            return st
        }

        /** Sisipkan definisi gaya baru sebelum </w:styles>. */
        fun inject(xml: String, add: String): String {
            val toks = XmlLite.tokenize(xml)
            val w = mainPrefix(toks)
            val end = toks.indexOfLast { it.kind == XTok.END && XmlLite.local(it.name) == "styles" }
            if (end < 0) return xml
            val sb = StringBuilder()
            toks.forEachIndexed { i, t -> if (i == end) sb.append(add.replace("w:", if (w.isEmpty()) "" else "$w:")); sb.append(t.raw) }
            return sb.toString()
        }

        fun fresh(add: String): String =
            "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?><w:styles xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\">" +
                "<w:docDefaults><w:rPrDefault><w:rPr><w:rFonts w:ascii=\"Calibri\" w:hAnsi=\"Calibri\" w:cs=\"Calibri\"/><w:sz w:val=\"22\"/><w:szCs w:val=\"22\"/></w:rPr></w:rPrDefault>" +
                "<w:pPrDefault><w:pPr><w:spacing w:after=\"120\"/></w:pPr></w:pPrDefault></w:docDefaults>" +
                "<w:style w:type=\"paragraph\" w:default=\"1\" w:styleId=\"Normal\"><w:name w:val=\"Normal\"/><w:qFormat/></w:style>" +
                add + "</w:styles>"
    }

    private fun readStyle(toks: List<XTok>, r: IntRange) {
        val open = toks[r.first]
        val type = XmlLite.attr(open.raw, Fmt.q(w, "type")) ?: "paragraph"
        val id = XmlLite.attr(open.raw, Fmt.q(w, "styleId")) ?: return
        val isDefault = XmlLite.attr(open.raw, Fmt.q(w, "default")).let { it == "1" || it == "true" }
        var name = id; var based: String? = null
        var rp = CharFmt.EMPTY; var pf = ParaFmt()
        var depth = 0
        var sub = -1
        for (k in r) {
            val t = toks[k]
            when (t.kind) {
                XTok.START, XTok.EMPTY -> {
                    if (depth == 1) {
                        when (XmlLite.local(t.name)) {
                            "name" -> name = XmlLite.attr(t.raw, Fmt.q(w, "val")) ?: name
                            "basedOn" -> based = XmlLite.attr(t.raw, Fmt.q(w, "val"))
                        }
                        if (t.kind == XTok.START) sub = k
                    }
                    if (t.kind == XTok.START) depth++
                }
                XTok.END -> {
                    depth--
                    if (depth == 1 && sub >= 0) {
                        when (XmlLite.local(t.name)) {
                            "rPr" -> rp = Fmt.parseRPr(toks, sub..k, w).first
                            "pPr" -> pf = Fmt.parsePPr(toks, sub..k, w).first
                        }
                        sub = -1
                    }
                }
            }
        }
        defs[id] = Def(id, name, type, based, rp, pf)
        if (isDefault && type == "paragraph") defaultPara = id
    }

    fun byName(name: String): String? =
        defs.values.firstOrNull { it.type == "paragraph" && it.name.equals(name, true) }?.id
            ?: defs.values.firstOrNull { it.type == "paragraph" && it.id.equals(name.replace(" ", ""), true) }?.id

    fun name(id: String?): String = defs[id ?: defaultPara ?: ""]?.name ?: id ?: "Normal"

    private fun chain(id: String?): List<Def> {
        val out = ArrayList<Def>()
        var cur = id ?: defaultPara
        var guard = 0
        while (cur != null && guard++ < 20) {
            val d = defs[cur] ?: break
            out.add(0, d)
            cur = d.basedOn
        }
        return out
    }

    /** Format karakter dasar untuk paragraf bergaya [styleId] (semua nilai terisi). */
    fun runBase(styleId: String?): CharFmt {
        var f = HARD.over(defaults)
        for (d in chain(styleId)) f = f.over(d.rp)
        return f
    }

    fun paraBase(styleId: String?): ParaFmt {
        var f = ParaFmt(align = 0, line = 240, lineRule = "auto", before = 0, after = 0).over(defaultsPf)
        for (d in chain(styleId)) f = f.over(d.pf)
        return f.copy(style = styleId)
    }

    /** Format dari gaya karakter (rStyle). */
    fun charStyle(id: String?): CharFmt {
        if (id == null) return CharFmt.EMPTY
        var f = CharFmt.EMPTY
        for (d in chain(id)) f = f.over(d.rp)
        return f
    }

    fun headingLevel(id: String?): Int {
        for (d in chain(id).asReversed()) {
            val n = d.name.lowercase()
            if (n == "title") return 1
            if (n.startsWith("heading")) return n.removePrefix("heading").trim().toIntOrNull() ?: 1
        }
        return 0
    }

    /** Tingkat kerangka 1–9 gaya [id] (Judul 1 = 1); 0 = teks isi. Beda dengan [headingLevel]: gaya "Title" bukan judul bab. */
    fun outline(id: String?): Int {
        for (d in chain(id).asReversed()) {
            d.pf.outline?.let { return if (it in 0..8) it + 1 else 0 }
            val n = d.name.lowercase()
            if (n.startsWith("heading ")) return n.removePrefix("heading ").trim().toIntOrNull()?.takeIf { it in 1..9 } ?: 0
        }
        return 0
    }

    /** id gaya bernama [name] dan berjenis [type] (paragraph/character). */
    fun byName(name: String, type: String): String? = defs.values.firstOrNull { it.type == type && it.name.equals(name, true) }?.id

    /** Gaya tautan Word ("Hyperlink" / "FollowedHyperlink"). */
    fun isLinkStyle(id: String?): Boolean = id != null && defs[id]?.name.let { it.equals("Hyperlink", true) || it.equals("FollowedHyperlink", true) }

    /** Gaya paragraf bawaan untuk kop, kaki, dan daftar isi ("header", "footer", "toc 1"…"toc 9", "TOC Heading"). */
    private fun builtinPara(name: String): String {
        byName(name, "paragraph")?.let { return it }
        val lv = if (name.startsWith("toc ")) name.removePrefix("toc ").toInt() else 0
        val base = when { lv > 0 -> "TOC$lv"; name == "TOC Heading" -> "TOCHeading"; else -> name.replaceFirstChar { it.uppercase() } }
        var id = base; var n = 1
        while (defs.containsKey(id)) id = base + "Dp" + n++
        // judul daftar isi berbentuk seperti Judul 1, tetapi bukan bagian dari kerangka dokumen
        val on = if (name == "TOC Heading") byName("heading 1") ?: addStd(StdStyle.H1) else defaultPara
        val pf = when {
            lv > 0 -> ParaFmt(after = 100, left = if (lv > 1) 220 * (lv - 1) else null)
            name == "TOC Heading" -> ParaFmt(outline = 9)
            else -> ParaFmt(before = 0, after = 0, line = 240, lineRule = "auto", tabs = listOf(TabStop(4513, TabStop.CENTER), TabStop(9026, TabStop.RIGHT)))
        }
        val next = if (lv > 0 || name == "TOC Heading") defaultPara else null
        defs[id] = Def(id, name, "paragraph", on, CharFmt.EMPTY, pf)
        pending[id] = "<w:style w:type=\"paragraph\" w:styleId=\"$id\"><w:name w:val=\"$name\"/>" + (if (on != null) "<w:basedOn w:val=\"${XmlLite.esc(on)}\"/>" else "") +
            (if (next != null) "<w:next w:val=\"${XmlLite.esc(next)}\"/>" else "") + (if (lv > 0) "<w:autoRedefine/>" else "") +
            "<w:uiPriority w:val=\"${if (next != null) 39 else 99}\"/><w:unhideWhenUsed/>" + (if (name == "TOC Heading") "<w:qFormat/>" else "") + Fmt.pprWith("", ParaFmt(), pf, "w") + "</w:style>"
        return id
    }

    /** Gaya bawaan Word untuk tautan, komentar, dan catatan; ditambahkan ke dokumen bila belum ada. */
    internal fun builtin(name: String): String {
        if (name == "header" || name == "footer" || name == "TOC Heading" || name.startsWith("toc ")) return builtinPara(name)
        val para = name.endsWith(" text")
        byName(name, if (para) "paragraph" else "character")?.let { return it }
        val base = when (name) {
            "Hyperlink" -> "Hyperlink"
            "annotation reference" -> "CommentReference"; "annotation text" -> "CommentText"
            "footnote reference" -> "FootnoteReference"; "footnote text" -> "FootnoteText"
            "endnote reference" -> "EndnoteReference"; else -> "EndnoteText"
        }
        var id = base; var n = 1
        while (defs.containsKey(id)) id = base + "Dp" + n++
        val basedOn = if (para) defaultPara else defs.values.firstOrNull { it.type == "character" && it.name.equals("Default Paragraph Font", true) }?.id
        val rp = when (name) {
            "Hyperlink" -> CharFmt(color = 0xFF0563C1.toInt(), u = true)
            "annotation reference" -> CharFmt(sz = 16)
            "footnote reference", "endnote reference" -> CharFmt(va = 1)
            else -> CharFmt(sz = 20)
        }
        val body = when (name) {
            "Hyperlink" -> "<w:unhideWhenUsed/><w:rPr><w:color w:val=\"0563C1\" w:themeColor=\"hyperlink\"/><w:u w:val=\"single\"/></w:rPr>"
            "annotation reference" -> "<w:semiHidden/><w:unhideWhenUsed/><w:rPr><w:sz w:val=\"16\"/><w:szCs w:val=\"16\"/></w:rPr>"
            "footnote reference", "endnote reference" -> "<w:semiHidden/><w:unhideWhenUsed/><w:rPr><w:vertAlign w:val=\"superscript\"/></w:rPr>"
            else -> "<w:unhideWhenUsed/><w:pPr><w:spacing w:before=\"0\" w:after=\"0\" w:line=\"240\" w:lineRule=\"auto\"/></w:pPr><w:rPr><w:sz w:val=\"20\"/><w:szCs w:val=\"20\"/></w:rPr>"
        }
        defs[id] = Def(id, name, if (para) "paragraph" else "character", basedOn, rp, if (para) ParaFmt(before = 0, after = 0, line = 240, lineRule = "auto") else ParaFmt())
        pending[id] = "<w:style w:type=\"${if (para) "paragraph" else "character"}\" w:styleId=\"$id\"><w:name w:val=\"$name\"/>" +
            (if (basedOn != null) "<w:basedOn w:val=\"${XmlLite.esc(basedOn)}\"/>" else "") + "<w:uiPriority w:val=\"99\"/>$body</w:style>"
        return id
    }

    internal fun addStd(s: StdStyle): String {
        val id = when (s) {
            StdStyle.TITLE -> "Title"; StdStyle.SUBTITLE -> "Subtitle"; StdStyle.H1 -> "Heading1"
            StdStyle.H2 -> "Heading2"; StdStyle.H3 -> "Heading3"; StdStyle.QUOTE -> "Quote"; StdStyle.NORMAL -> "Normal"
        }.let { base -> var c = base; var n = 1; while (defs.containsKey(c) && defs[c]?.name?.equals(s.wordName, true) != true) c = base + "Dp" + n++; c }
        if (defs.containsKey(id)) return id
        val basedOn = defaultPara
        val (rp, pf, ppr, rpr) = when (s) {
            StdStyle.TITLE -> Quad(CharFmt(sz = 52, color = 0xFF17365D.toInt()), ParaFmt(after = 300, contextual = true),
                "<w:spacing w:after=\"300\"/><w:contextualSpacing/>", "<w:color w:val=\"17365D\"/><w:kern w:val=\"28\"/><w:sz w:val=\"52\"/><w:szCs w:val=\"52\"/>")
            StdStyle.SUBTITLE -> Quad(CharFmt(i = true, sz = 26, color = 0xFF5A5A5A.toInt()), ParaFmt(after = 160),
                "<w:spacing w:after=\"160\"/>", "<w:i/><w:color w:val=\"5A5A5A\"/><w:sz w:val=\"26\"/><w:szCs w:val=\"26\"/>")
            StdStyle.H1 -> Quad(CharFmt(b = true, sz = 32, color = 0xFF2F5496.toInt()), ParaFmt(before = 240, after = 80),
                "<w:keepNext/><w:keepLines/><w:spacing w:before=\"240\" w:after=\"80\"/><w:outlineLvl w:val=\"0\"/>", "<w:b/><w:bCs/><w:color w:val=\"2F5496\"/><w:sz w:val=\"32\"/><w:szCs w:val=\"32\"/>")
            StdStyle.H2 -> Quad(CharFmt(b = true, sz = 26, color = 0xFF2F5496.toInt()), ParaFmt(before = 160, after = 60),
                "<w:keepNext/><w:keepLines/><w:spacing w:before=\"160\" w:after=\"60\"/><w:outlineLvl w:val=\"1\"/>", "<w:b/><w:bCs/><w:color w:val=\"2F5496\"/><w:sz w:val=\"26\"/><w:szCs w:val=\"26\"/>")
            StdStyle.H3 -> Quad(CharFmt(b = true, sz = 24, color = 0xFF1F3763.toInt()), ParaFmt(before = 120, after = 40),
                "<w:keepNext/><w:keepLines/><w:spacing w:before=\"120\" w:after=\"40\"/><w:outlineLvl w:val=\"2\"/>", "<w:b/><w:bCs/><w:color w:val=\"1F3763\"/><w:sz w:val=\"24\"/><w:szCs w:val=\"24\"/>")
            StdStyle.QUOTE -> Quad(CharFmt(i = true, color = 0xFF404040.toInt()), ParaFmt(before = 120, after = 120, left = 864, right = 864, align = 1),
                "<w:spacing w:before=\"120\" w:after=\"120\"/><w:ind w:left=\"864\" w:right=\"864\"/><w:jc w:val=\"center\"/>", "<w:i/><w:iCs/><w:color w:val=\"404040\"/>")
            StdStyle.NORMAL -> Quad(CharFmt.EMPTY, ParaFmt(), "", "")
        }
        defs[id] = Def(id, s.wordName, "paragraph", basedOn, rp, pf)
        pending[id] = "<w:style w:type=\"paragraph\" w:styleId=\"$id\"><w:name w:val=\"${s.wordName}\"/>" +
            (if (basedOn != null) "<w:basedOn w:val=\"${XmlLite.esc(basedOn)}\"/><w:next w:val=\"${XmlLite.esc(basedOn)}\"/>" else "") +
            "<w:uiPriority w:val=\"9\"/><w:qFormat/><w:pPr>$ppr</w:pPr><w:rPr>$rpr</w:rPr></w:style>"
        return id
    }

    private data class Quad(val a: CharFmt, val b: ParaFmt, val c: String, val d: String)

    /** Gaya bawaan [name] yang pasti ikut ditulis bila belum ada di dokumen. */
    internal fun use(name: String): String = builtin(name).also { used = used + it }

    /** XML gaya yang perlu ditambahkan, hanya untuk gaya yang benar-benar dipakai. */
    internal var used: Set<String> = emptySet()
    internal fun pendingXml(): String? {
        // gaya yang menjadi dasar gaya terpakai ikut ditulis
        val need = LinkedHashSet<String>()
        for (id in used) { var d: String? = id; while (d != null && need.add(d)) d = defs[d]?.basedOn }
        val x = pending.filterKeys { it in need }.values.joinToString("")
        return x.ifEmpty { null }
    }
}

// =============================================================================================
// Penomoran / daftar (numbering.xml)
// =============================================================================================

class Numbering private constructor() {
    class Lvl(val fmt: String, val text: String, val start: Int, val left: Int?, val firstLine: Int?)

    private val abstracts = HashMap<Int, HashMap<Int, Lvl>>()
    private val nums = HashMap<Int, Int>()
    private var maxAbs = 0
    private var maxNum = 0
    private var ownBullet = -1
    private var ownDecimal = -1
    internal var used: Set<Int> = emptySet()

    companion object {
        fun parse(xml: String?): Numbering {
            val n = Numbering()
            if (xml == null) return n
            val toks = XmlLite.tokenize(xml)
            val w = mainPrefix(toks)
            var curAbs = -1; var curNum = -1; var lvl = -1
            var fmt = "decimal"; var text = "%1."; var start = 1; var left: Int? = null; var first: Int? = null
            for (t in toks) {
                if (t.kind != XTok.START && t.kind != XTok.EMPTY && t.kind != XTok.END) continue
                val l = XmlLite.local(t.name)
                fun v(a: String = "val") = XmlLite.attr(t.raw, Fmt.q(w, a))
                if (t.kind == XTok.END) {
                    if (l == "lvl" && curAbs >= 0 && lvl >= 0) n.abstracts.getOrPut(curAbs) { HashMap() }[lvl] = Lvl(fmt, text, start, left, first)
                    if (l == "abstractNum") curAbs = -1
                    if (l == "num") curNum = -1
                    continue
                }
                when (l) {
                    "abstractNum" -> { curAbs = v("abstractNumId")?.toIntOrNull() ?: -1; n.maxAbs = maxOf(n.maxAbs, curAbs) }
                    "lvl" -> { lvl = v("ilvl")?.toIntOrNull() ?: 0; fmt = "decimal"; text = "%${lvl + 1}."; start = 1; left = null; first = null }
                    "numFmt" -> fmt = v() ?: fmt
                    "lvlText" -> text = v() ?: ""
                    "start" -> start = v()?.toIntOrNull() ?: 1
                    "ind" -> {
                        left = (v("left") ?: v("start"))?.toDoubleOrNull()?.toInt()
                        first = v("hanging")?.toDoubleOrNull()?.toInt()?.let { -it } ?: v("firstLine")?.toDoubleOrNull()?.toInt()
                    }
                    "num" -> { curNum = v("numId")?.toIntOrNull() ?: -1; n.maxNum = maxOf(n.maxNum, curNum) }
                    "abstractNumId" -> if (curNum >= 0) v()?.toIntOrNull()?.let { n.nums[curNum] = it }
                }
            }
            return n
        }

        fun inject(xml: String, add: Pair<String, String>): String {
            val toks = XmlLite.tokenize(xml)
            val w = mainPrefix(toks)
            fun fix(s: String) = s.replace("w:", if (w.isEmpty()) "" else "$w:")
            val firstNum = toks.indexOfFirst { (it.kind == XTok.START || it.kind == XTok.EMPTY) && XmlLite.local(it.name) == "num" && XmlLite.prefix(it.name) == w }
            val end = toks.indexOfLast { it.kind == XTok.END && XmlLite.local(it.name) == "numbering" }
            if (end < 0) return xml
            val absAt = if (firstNum >= 0) firstNum else end
            val sb = StringBuilder()
            toks.forEachIndexed { i, t ->
                if (i == absAt) sb.append(fix(add.first))
                if (i == end) sb.append(fix(add.second))
                sb.append(t.raw)
            }
            return sb.toString()
        }

        fun fresh(add: Pair<String, String>) =
            "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?><w:numbering xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\">" +
                add.first + add.second + "</w:numbering>"

        private val BULLETS = listOf("•", "◦", "▪")
        private val DEC = listOf("decimal" to "%1.", "lowerLetter" to "%2.", "lowerRoman" to "%3.")
    }

    fun level(numId: Int, ilvl: Int): Lvl? = nums[numId]?.let { abstracts[it]?.get(ilvl) }

    fun isBullet(numId: Int): Boolean = level(numId, 0)?.fmt == "bullet"

    internal fun ensureOwn(bullet: Boolean): Int {
        if (bullet && ownBullet > 0) return ownBullet
        if (!bullet && ownDecimal > 0) return ownDecimal
        val abs = ++maxAbs + 900
        val num = ++maxNum
        maxAbs = abs
        val m = HashMap<Int, Lvl>()
        for (l in 0..8) m[l] = if (bullet) Lvl("bullet", BULLETS[l % 3], 1, 720 * (l + 1), -360)
        else Lvl(DEC[l % 3].first, "%${l + 1}.", 1, 720 * (l + 1), -360)
        abstracts[abs] = m
        nums[num] = abs
        if (bullet) ownBullet = num else ownDecimal = num
        ownAbs[num] = abs
        return num
    }

    private val ownAbs = HashMap<Int, Int>()

    internal fun pendingXml(): Pair<String, String>? {
        val ids = ownAbs.keys.filter { it in used }
        if (ids.isEmpty()) return null
        val a = StringBuilder(); val n = StringBuilder()
        for (num in ids) {
            val abs = ownAbs.getValue(num)
            a.append("<w:abstractNum w:abstractNumId=\"$abs\"><w:multiLevelType w:val=\"hybridMultilevel\"/>")
            for ((l, lv) in abstracts.getValue(abs).toSortedMap()) {
                a.append("<w:lvl w:ilvl=\"$l\"><w:start w:val=\"1\"/><w:numFmt w:val=\"${lv.fmt}\"/><w:lvlText w:val=\"${XmlLite.esc(lv.text)}\"/>")
                    .append("<w:lvlJc w:val=\"left\"/><w:pPr><w:ind w:left=\"${lv.left}\" w:hanging=\"360\"/></w:pPr></w:lvl>")
            }
            a.append("</w:abstractNum>")
            n.append("<w:num w:numId=\"$num\"><w:abstractNumId w:val=\"$abs\"/></w:num>")
        }
        return a.toString() to n.toString()
    }

    /** Label tiap paragraf (null = bukan daftar). Penghitung per numId, direset untuk level lebih dalam. */
    fun labels(eff: List<ParaFmt>): List<String?> {
        val counters = HashMap<Int, IntArray>()
        return eff.map { pf ->
            val id = pf.numId ?: return@map null
            if (id <= 0) return@map null
            val lv = (pf.ilvl ?: 0).coerceIn(0, 8)
            val l = level(id, lv) ?: return@map null
            val abs = nums[id] ?: return@map null
            val c = counters.getOrPut(abs) { IntArray(9) { -1 } }
            for (k in 0 until lv) if (c[k] < 0) c[k] = (level(id, k)?.start ?: 1)
            c[lv] = if (c[lv] < 0) l.start else c[lv] + 1
            for (k in lv + 1 until 9) c[k] = -1
            if (l.fmt == "bullet") return@map bulletChar(l.text)
            if (l.fmt == "none") return@map ""
            var s = l.text
            for (k in 0..lv) {
                val lk = level(id, k) ?: continue
                s = s.replace("%${k + 1}", fmtNum(c[k].coerceAtLeast(lk.start), lk.fmt))
            }
            s
        }
    }

    private fun bulletChar(t: String): String {
        val c = t.firstOrNull() ?: return "•"
        return when {
            c.code in 0xF000..0xF0FF -> if (c.code == 0xF0A7) "▪" else "•"
            c == 'o' -> "◦"
            c == '§' -> "▪"
            else -> t
        }
    }

    private fun fmtNum(n: Int, fmt: String): String = when (fmt) {
        "lowerLetter" -> letters(n).lowercase()
        "upperLetter" -> letters(n)
        "lowerRoman" -> roman(n).lowercase()
        "upperRoman" -> roman(n)
        "decimalZero" -> if (n < 10) "0$n" else "$n"
        else -> "$n"
    }

    private fun letters(n: Int): String { if (n <= 0) return "$n"; val ch = 'A' + (n - 1) % 26; return ch.toString().repeat((n - 1) / 26 + 1) }

    private fun roman(n: Int): String {
        if (n <= 0 || n > 3999) return "$n"
        val v = intArrayOf(1000, 900, 500, 400, 100, 90, 50, 40, 10, 9, 5, 4, 1)
        val s = arrayOf("M", "CM", "D", "CD", "C", "XC", "L", "XL", "X", "IX", "V", "IV", "I")
        var x = n; val sb = StringBuilder()
        for (i in v.indices) while (x >= v[i]) { sb.append(s[i]); x -= v[i] }
        return sb.toString()
    }
}

internal fun mainPrefix(toks: List<XTok>): String {
    val root = toks.firstOrNull { it.kind == XTok.START || it.kind == XTok.EMPTY } ?: return "w"
    val ns = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
    val m = Regex("xmlns(?::([A-Za-z0-9_.-]+))?\\s*=\\s*[\"']" + Regex.escape(ns) + "[\"']").find(root.raw)
    return m?.groupValues?.get(1) ?: XmlLite.prefix(root.name).ifEmpty { "w" }
}

// =============================================================================================
// Bagian-bagian paket tambahan (gambar baru, relasi, content types)
// =============================================================================================

/** [extern]: tautan yang sudah ada di berkas (id relasi → alamat), dipakai ulang bila alamatnya sama. */
internal class PartWriter(private val extern: Map<String, String> = emptyMap(), /** Pembeda nama gambar antarberkas yang ditulis bersamaan. */ val tag: String = "") {
    class Media(val rId: String, val file: String, val ext: String, val bytes: ByteArray)
    val media = ArrayList<Media>()
    /** Tautan baru: alamat → id relasi. */
    val links = LinkedHashMap<String, String>()
    private var n = 0
    private val idOf by lazy { HashMap<String, String>().also { m -> extern.forEach { (id, u) -> m.putIfAbsent(u, id) } } }

    fun linkId(url: String): String {
        idOf[url]?.let { return it }
        val u = DocLinks.safeTarget(url)
        return idOf[u] ?: links.getOrPut(u) { do n++ while (extern.containsKey("rIdDpLink$n")); "rIdDpLink$n" }
    }

    companion object {
        fun freeId(rels: String, base: String): String {
            var id = base; var n = 1
            while (rels.contains("Id=\"$id\"")) id = base + n++
            return id
        }

        /** Buang relasi [id]. */
        fun dropRel(rels: String, id: String): String {
            val sb = StringBuilder(rels.length)
            var skip = false
            for (t in XmlLite.tokenize(rels)) {
                if (skip) { if (t.kind == XTok.END && XmlLite.local(t.name) == "Relationship") skip = false; continue }
                if ((t.kind == XTok.EMPTY || t.kind == XTok.START) && XmlLite.local(t.name) == "Relationship" && XmlLite.attr(t.raw, "Id") == id) { skip = t.kind == XTok.START; continue }
                sb.append(t.raw)
            }
            return sb.toString()
        }

        fun addRel(rels: String, id: String, type: String, target: String, external: Boolean = false): String {
            val end = rels.lastIndexOf("</Relationships>")
            val r = "<Relationship Id=\"$id\" Type=\"$type\" Target=\"${if (external) XmlLite.esc(target) else target}\"${if (external) " TargetMode=\"External\"" else ""}/>"
            if (end < 0) {
                val selfClose = Regex("<Relationships([^>]*)/>").find(rels)
                return if (selfClose != null) rels.replaceRange(selfClose.range, "<Relationships${selfClose.groupValues[1]}>$r</Relationships>") else rels
            }
            return rels.substring(0, end) + r + rels.substring(end)
        }

        fun addOverride(ct: String, part: String, type: String): String {
            if (ct.contains("PartName=\"$part\"")) return ct
            val end = ct.lastIndexOf("</Types>")
            return if (end < 0) ct else ct.substring(0, end) + "<Override PartName=\"$part\" ContentType=\"$type\"/>" + ct.substring(end)
        }

        fun dropOverride(ct: String, part: String): String = ct.replace(Regex("<Override\\b[^>]*PartName=\"" + Regex.escape(part) + "\"[^>]*?(/>|>\\s*</Override>)"), "")

        fun addDefault(ct: String, ext: String, type: String): String {
            if (Regex("Extension=\"(?i:$ext)\"").containsMatchIn(ct)) return ct
            val end = ct.lastIndexOf("</Types>")
            return if (end < 0) ct else ct.substring(0, end) + "<Default Extension=\"$ext\" ContentType=\"$type\"/>" + ct.substring(end)
        }
    }
}

// =============================================================================================
// Parsing struktur document.xml
// =============================================================================================

internal class Atom(val tok: Int, val off: Int, val run: Int)

/** Pembungkus perubahan terlacak ([tag] = ins, del, moveFrom, atau moveTo) dari token [start] sampai [end]. [par]: token pembuka induknya. */
internal class RevWrap(val tag: String, val rev: Rev, val start: Int, val par: Int) { var end = -1; var gone = false; val cuts get() = tag == "del" || tag == "moveFrom" }

internal class RInfo(val start: Int) {
    var end = start
    /** rPr pengganti untuk seluruh run ini; null = seperti di berkasnya. */
    var now: String? = null
    /** Token w:rPrChange di dalam rPr-nya, dan bentuk huruf sebelumnya. */
    var chg = -1
    var was: FmtRev? = null
    /** Token pembuka elemen induknya. */
    var par = -1
    var rPr: IntRange? = null
    var direct = CharFmt.EMPTY
    var rStyle: String? = null
    var merged = CharFmt.EMPTY
    var hasDrawing = false
    val blips = ArrayList<String>()
    var cx = 0L; var cy = 0L
    var pics = 0
    var crop = Crop.NONE
    var style = PicStyle.NONE
    var lnW = 0f
    var alt = ""
    /** Bahan letak gambar mengambang; null = gambar biasa di baris teks. */
    var anchor: PicAnchor? = null
    /** VML / grup / bentuk: susunannya tidak sederhana. */
    var complex = false
    /** SVG, atau sudah diputar/dibalik lewat atribut Word. */
    var fixed = false
}

internal class PInfo(val id: Int, val start: Int, val emptyTag: Boolean) {
    var end = start
    var editable = true
    var bodyLevel = false
    val atoms = ArrayList<Atom>()
    val text = StringBuilder()
    var pPr: IntRange? = null
    var direct = ParaFmt()
    var hasSect = false
    var markRPr: IntRange? = null
    var firstRun = -1
    var anyRun = -1
    var hasObject = false
    /** Ganti halaman di dalam paragraf: tokennya, banyaknya huruf sebelumnya, dan apakah ada gambar sebelumnya. */
    class Brk(val tok: Int, val at: Int, val pic: Boolean, val ins: Rev? = null, val del: Rev? = null)
    val brks = ArrayList<Brk>(0)
    var sawPic = false
    /** Ganti halaman di ujung sesudah isi paragraf; [leadBrks] = sisanya. */
    val tailBrks get() = shown.filter { it.at == text.length && (it.pic || text.isNotBlank()) }
    val leadBrks get() = shown - tailBrks.toSet()
    /** Semua ganti halamannya bertanda sama, jadi bisa diputuskan sekaligus; kalau tidak, yang sudah dihapus dilewati. */
    val brkOne get() = brks.isNotEmpty() && brks.all { it.ins == brks[0].ins && it.del == brks[0].del }
    private val shown: List<Brk> get() = if (brkOne) brks else brks.filter { it.del == null }
    val brkIns get() = if (brkOne) brks[0].ins else null
    val brkDel get() = if (brkOne) brks[0].del else null
    val images = ArrayList<ImgRef>()
    var cell = -1
    /** Rentang huruf bertautan/berkomentar, nomor catatan (indeks huruf), komentar tanpa sorotan, dan nama penanda. */
    val segs = ArrayList<Seg>(0)
    val notes = ArrayList<Pair<Int, NoteRef>>(0)
    /** Isi otomatis (nomor halaman, …) menurut indeks hurufnya; hanya di kop & kaki. */
    val flds = ArrayList<Pair<Int, FldAt>>(0)
    /** Huruf pengganti di paragraf ini beserta penandanya (catatan atau instruksi isi otomatis). */
    val tags: List<Pair<Int, Any>> get() = if (flds.isEmpty()) notes else (notes + flds.map { it.first to it.second.instr }).sortedBy { it.first }
    val points = ArrayList<Int>(0)
    val marks = ArrayList<String>(0)
    /** Perubahan terlacak: pembungkusnya, rentang hurufnya, tanda di akhir paragraf, dan format sebelumnya. */
    val wraps = ArrayList<RevWrap>(0)
    class RevSeg(val from: Int, var to: Int, val ins: Rev?, val del: Rev?)
    val revs = ArrayList<RevSeg>(0)
    var markIns: Rev? = null
    var markDel: Rev? = null
    var chg = -1
    var was: ParaRev? = null

    fun linkAt(k: Int): LinkAt? { for (s in segs) if (k >= s.from && k < s.to) return s.link; return null }
}

internal class CInfo(val id: Int, val start: Int) {
    var end = start
    var tcPr: IntRange? = null
    var tcW = -1
    var span = 1
    var vCont = false
    var hasVMerge = false
    var fill: Int? = null
    var nested = false
    var ins: Rev? = null
    var del: Rev? = null
    val paras = ArrayList<Int>()
    var vAlign = 0
    var lines: HashMap<String, ParaLine?>? = null
}

internal class RowInfo(val id: Int, val start: Int) {
    var end = start
    var trPr: IntRange? = null
    var minH = 0
    var ins: Rev? = null
    var del: Rev? = null
    val cells = ArrayList<Int>()
}

internal class TInfo(val id: Int, val start: Int) {
    var end = start
    val gridToks = ArrayList<Int>()
    val grid = ArrayList<Int>()
    var gridEnd = -1
    val rows = ArrayList<Int>()
    var bordered = false
    var align = 0
    var padL = 108; var padR = 108; var padT = 0; var padB = 0
    var lines: HashMap<String, ParaLine?>? = null
}

/** Satu isi otomatis di berkas: token pembuka … penutupnya. [whole] = elemennya sendiri tidak berbagi run dengan teks lain. */
internal class FldAt(val instr: String, val start: Int, val end: Int, val simple: Boolean)

internal class SectInfo(val start: Int) {
    var end = start
    var pgSz = -1; var pgMar = -1
    /** Rujukan kop/kaki: tempatnya → id relasi. */
    val refs = LinkedHashMap<KopSlot, String>()
    var titlePg = false; var numStart: Int? = null; var numFmt = "decimal"; var type = "nextPage"
}

/** Daftar isi di berkas: paragraf [first]..[last] (id), dan pembungkus w:sdt-nya bila ada. [tail]: penutup field-nya berada di paragraf biasa sesudahnya. */
internal class TocInfo(val first: Int, val last: Int, val spec: TocSpec, val sdt: IntRange?, val tail: Boolean, /** Token penutup field-nya. */ val end: Int)

/** [url]: id relasi → alamat tautan; [roots]: id komentar yang memulai percakapan (sorotan balasan sama dengan induknya). */
/** [live]: isi otomatis yang dikenal menjadi satu huruf pengganti (kop & kaki), bukan teks hasil terakhirnya. */
internal class Parsed(xml: String, private val url: (String) -> String? = { null }, private val roots: Set<Int> = emptySet(), private val live: Boolean = false, /** Teks yang dihapus ikut dibaca, dengan tandanya; tanpa ini ia dilewati. */ private val revs: Boolean = false) {
    companion object { /** Catatan perubahan format yang tidak punya tempat di model. */ val FORMS = setOf("tblPrChange", "trPrChange", "tcPrChange", "sectPrChange", "tblGridChange", "tblPrExChange") }
    var restForm = false; private set
    var restText = false; private set
    val toks = XmlLite.tokenize(xml)
    val w = mainPrefix(toks)
    val paras = ArrayList<PInfo>()
    val runs = ArrayList<RInfo>()
    val cells = ArrayList<CInfo>()
    val rowsI = ArrayList<RowInfo>()
    val tables = ArrayList<TInfo>()
    val sects = ArrayList<SectInfo>()
    val order = ArrayList<Any>() // PInfo / TInfo tingkat body
    var bodySectPr = -1
    var bodyEnd = -1
    val tOwner = HashMap<Int, Int>() // TEXT -> token <w:t>
    val tRun = HashMap<Int, Int>()   // TEXT -> run
    val links = ArrayList<LinkAt>()
    val cmAt = HashMap<Int, CmAt>()
    /** Penanda (bookmark) → tokennya, id terbesar yang terpakai, dan catatan bernomor sendiri. */
    val markTok = HashMap<String, Int>()
    var markId = 0
    val customNotes = HashSet<NoteRef>()
    /** Semua nomor catatan di dokumen, termasuk yang di luar isi utama (kotak teks): token rujukannya. */
    val noteTok = HashMap<NoteRef, Int>()
    /** Pembungkus perubahan terlacak menurut token pembukanya, dan penanda rentang tiap teks yang dipindah menurut namanya. */
    val wrapOpens = HashMap<Int, RevWrap>()
    val moves = LinkedHashMap<String, ArrayList<Int>>()
    /** Tanda awal, pemisah, dan akhir tiap field, serta token teks instruksinya. */
    class FieldAt(val ends: IntArray, val instr: List<Int>)
    val fields = ArrayList<FieldAt>()
    val tocs = ArrayList<TocInfo>()
    /** Paragraf yang diikuti lanjutan field-nya: sisipan tepat sesudahnya akan jatuh di dalam field itu (mis. daftar gambar). */
    val openAfter = HashSet<Int>()
    /** Paragraf → daftar isi yang memuatnya. */
    val tocOf = HashMap<Int, Int>()

    init { walk() }

    /** Field Word yang sedang dibaca. */
    private class Fld(val begin: Int, val run: Int, val para: PInfo?) { val instr = StringBuilder(); val toks = ArrayList<Int>(); var link: LinkAt? = null; var body = false; var sep = -1; var auto = false; var at = 0 }

    /** Penutup tiap field yang dibuka dan ditutup di paragraf yang sama. */
    private fun fieldEnds(): Map<Int, Int> {
        val out = HashMap<Int, Int>(); val open = ArrayList<Int>()
        toks.forEachIndexed { i, t ->
            if (t.kind == XTok.TEXT || XmlLite.prefix(t.name) != w) return@forEachIndexed
            val l = XmlLite.local(t.name)
            if (t.kind == XTok.END) { if (l == "p") open.clear() } else if (l == "fldChar") when (XmlLite.attr(t.raw, Fmt.q(w, "fldCharType"))) { "begin" -> open.add(i); "end" -> open.removeLastOrNull()?.let { out[it] = i } }
        }
        return out
    }

    private fun walk() {
        val stack = ArrayList<String>()
        val pStack = ArrayList<PInfo>()
        val runStack = ArrayList<Int>()
        var skip = 0
        var tblDepth = 0
        var table: TInfo? = null
        var row: RowInfo? = null
        var cell: CInfo? = null
        var curT = -1
        val rPrStarts = ArrayList<Int>()
        var pPrStart = -1
        var tcPrStart = -1
        var trPrStart = -1
        var sect: SectInfo? = null
        val at = ArrayList<Int>()                 // token pembuka tiap elemen di [stack]
        val open = ArrayList<Fld>()
        val linkStack = ArrayList<LinkAt>()
        var curInstr = -1
        var hid = 0                               // di dalam teks yang sudah dihapus (lacak perubahan)
        val revStack = ArrayList<RevWrap>(); var insNow: Rev? = null; var delNow: Rev? = null
        var moveFrom: Pair<String?, String>? = null; var moveTo: Pair<String?, String>? = null
        fun revNow() { insNow = revStack.lastOrNull { !it.cuts }?.rev; delNow = revStack.lastOrNull { it.cuts }?.rev }
        var hush = 0                              // di dalam hasil isi otomatis: teksnya diganti satu huruf
        val ends = if (live) fieldEnds() else emptyMap()
        val sdts = ArrayList<Int>(); var tocSdt: IntRange? = null; var tocSdtAt = -1
        class TocF(val f: Fld, val end: PInfo?, val tok: Int, val inside: List<Fld>)
        val tocF = ArrayList<TocF>()
        var posOf = ""                            // sedang membaca wp:positionH / wp:positionV
        var openCm: List<Int>? = null
        val covered = HashSet<Int>()
        val simpleAuto = ArrayList<Int>(); val tocSdts = ArrayList<IntRange>()
        val looseMarks = ArrayList<String>()
        // sorotan komentar hanya berlaku bila penutupnya memang ada (sesudah pembukanya)
        val closeAt = HashMap<Int, Int>()
        if (roots.isNotEmpty()) toks.forEachIndexed { i, t -> if (t.kind != XTok.TEXT && t.kind != XTok.END && XmlLite.local(t.name) == "commentRangeEnd") XmlLite.attr(t.raw, Fmt.q(w, "id"))?.toIntOrNull()?.let { closeAt[it] = i } }

        fun side(l: String) = when (l) { "start" -> "left"; "end" -> "right"; else -> l }
        fun parentL(n: Int = 1): String? = stack.getOrNull(stack.size - n)?.let { if (XmlLite.prefix(it) == w) XmlLite.local(it) else "~" + XmlLite.local(it) }

        fun newP(i: Int, emptyTag: Boolean): PInfo {
            val p = PInfo(paras.size, i, emptyTag)
            p.editable = skip == 0
            if (p.editable && looseMarks.isNotEmpty()) { p.marks.addAll(looseMarks); looseMarks.clear() }
            paras.add(p)
            if (p.editable) {
                val c = cell
                if (tblDepth >= 1 && c != null) {
                    c.paras.add(p.id); p.cell = c.id
                    if (tblDepth >= 2) c.nested = true
                } else if (tblDepth == 0 && pStack.isEmpty()) { p.bodyLevel = true; order.add(p) }
            }
            return p
        }

        fun addAtom(p: PInfo, a: Atom, ch: Char) {
            if (hid > 0 && !revs || hush > 0 || live && open.any { !it.body }) return       // hasil field di dalam instruksi field lain tidak tampil
            if (p.firstRun < 0) p.firstRun = a.run
            val lk = linkStack.lastOrNull(); val cm = openCm
            if (lk != null || cm != null) {
                val k = p.atoms.size
                val s = p.segs.lastOrNull()
                if (s != null && s.to == k && s.link === lk && s.cm === cm) s.to++ else p.segs.add(Seg(k, k + 1, lk, cm))
                lk?.paras?.add(p.id)
                if (cm != null) covered.addAll(cm)
            }
            if (insNow != null || delNow != null) {
                val k = p.atoms.size; val s = p.revs.lastOrNull()
                if (s != null && s.to == k && s.ins === insNow && s.del === delNow) s.to++ else p.revs.add(PInfo.RevSeg(k, k + 1, insNow, delNow))
            }
            p.atoms.add(a); p.text.append(ch)
        }
        fun mark(t: XTok, l: String) = XmlLite.attr(t.raw, Fmt.q(w, l))?.toIntOrNull()
        fun auto(p: PInfo, instr: String, from: Int, to: Int, run: Int, simple: Boolean) {
            if (hid > 0 || hush > 0 || open.any { !it.body && it.begin != from }) return
            p.flds.add(p.atoms.size to FldAt(instr, from, to, simple)); addAtom(p, Atom(from, -1, run), NOTE_CHAR)
        }

        for (i in toks.indices) {
            val t = toks[i]
            when (t.kind) {
                XTok.START, XTok.EMPTY -> {
                    val isWn = XmlLite.prefix(t.name) == w
                    val l = XmlLite.local(t.name)
                    val par = parentL(1)
                    val p = pStack.lastOrNull()
                    val start = t.kind == XTok.START
                    if (isWn) when (l) {
                        "p" -> { val np = newP(i, !start); if (start) pStack.add(np) }
                        "r" -> if (start) { runs.add(RInfo(i).also { it.par = at.lastOrNull() ?: -1 }); runStack.add(runs.lastIndex) }
                        "hyperlink" -> if (start) {
                            val id = XmlLite.attrLocal(t.raw, "id")
                            linkStack.add(LinkAt(LinkAt.ELEM, i, DocLinks.join(id?.let(url).orEmpty(), XmlLite.attr(t.raw, Fmt.q(w, "anchor")).orEmpty())).also { it.par = at.lastOrNull() ?: -1; links.add(it) })
                        }
                        "fldSimple" -> if (start) {
                            val ins = XmlLite.attr(t.raw, Fmt.q(w, "instr"))
                            var z = i + 1; while (z < toks.size && !(toks[z].kind == XTok.END && toks[z].name == t.name)) z++
                            val run = (i + 1 until minOf(z, toks.size)).any { toks[it].kind == XTok.START && toks[it].name == Fmt.q(w, "r") }
                            if (live && p != null && run && hush == 0 && ins != null && DocField.of(XmlLite.decode(ins)) != null) { auto(p, XmlLite.decode(ins).trim(), i, z, runs.size, true); hush++; simpleAuto.add(i) }
                            else ins?.let(DocLinks::ofField)?.let { u -> linkStack.add(LinkAt(LinkAt.SIMPLE, i, u).also { it.par = at.lastOrNull() ?: -1; links.add(it) }) }
                        }
                        "ptab" -> if (live && par == "r" && p != null) runStack.lastOrNull()?.let { r -> auto(p, DocField.gap(XmlLite.attr(t.raw, Fmt.q(w, "alignment")) ?: "left", XmlLite.attr(t.raw, Fmt.q(w, "leader"))), i, i, r, false) }
                        "pgNum" -> if (live && par == "r" && p != null) runStack.lastOrNull()?.let { r -> auto(p, DocField.PAGE, i, i, r, false) }
                        "sdt" -> if (start) sdts.add(i)
                        "docPartGallery" -> if (XmlLite.attr(t.raw, Fmt.q(w, "val")).equals("Table of Contents", true)) tocSdtAt = sdts.lastOrNull() ?: -1
                        "fldChar" -> if (par == "r") when (XmlLite.attr(t.raw, Fmt.q(w, "fldCharType"))) {
                            "begin" -> open.add(Fld(i, runStack.lastOrNull() ?: -1, p).also { it.at = p?.atoms?.size ?: 0 })
                            "separate" -> open.lastOrNull()?.let { f ->
                                f.body = true; f.sep = i
                                val z = ends[f.begin]
                                if (z != null && p != null && f.para === p && f.run >= 0 && hush == 0 && open.none { it !== f && !it.body } && DocField.of(f.instr.toString()) != null) {
                                    auto(p, f.instr.toString().trim(), f.begin, z, f.run, false); f.auto = true; hush++
                                } else
                                if (f.toks.isNotEmpty()) DocLinks.ofField(f.instr.toString())?.let { u -> f.link = LinkAt(LinkAt.FIELD, f.begin, u).also { it.sep = i; it.instr = f.toks; linkStack.add(it) } }
                            }
                            "end" -> open.removeLastOrNull()?.let { f ->
                                if (f.auto) hush--
                                else if (live && f.sep < 0 && p != null && f.para === p && f.run >= 0 && hush == 0 && open.none { !it.body } && DocField.of(f.instr.toString()) != null) auto(p, f.instr.toString().trim(), f.begin, i, f.run, false)
                                if (!live && f.sep >= 0 && f.instr.length < 400 && f.instr.trimStart().startsWith("TOC", true)) tocF.add(TocF(f, p, i, open.toList()))
                                if (f.para != null && p != null && f.para !== p) for (x in f.para.id until p.id) openAfter.add(x)
                                fields.add(FieldAt(intArrayOf(f.begin, f.sep, i), f.toks))
                                f.link?.let { it.end = i; links.add(it); linkStack.remove(it) }
                            }
                        }
                        "instrText" -> if (start) curInstr = i
                        "ins", "del", "moveFrom", "moveTo" -> {
                            val cut = l == "del" || l == "moveFrom"; if (start && cut) hid++
                            if (revs) {
                                fun rev() = RevXml.of(t.raw, w, if (l == "moveFrom") moveFrom?.second.orEmpty() else if (l == "moveTo") moveTo?.second.orEmpty() else null)
                                // di dalam kotak teks: bukan milik paragraf tempat kotaknya menempel
                                if (skip > 0 && par != "numPr") { if (start || par == "rPr" || par == "trPr") restText = true }
                                else if (par == "rPr") { if (parentL(2) == "pPr" && p != null) { if (cut) p.markDel = rev() else p.markIns = rev() } }
                                else if (par == "trPr") { if (tblDepth != 1) restText = true else row?.let { r -> if (cut) r.del = rev() else r.ins = rev() } }
                                else if (start && p != null && par != "numPr") { val x = RevWrap(l, rev(), i, at.lastOrNull() ?: -1); revStack.add(x); p.wraps.add(x); wrapOpens[i] = x; revNow() }
                            }
                        }
                        "moveFromRangeStart" -> moveFrom = XmlLite.attr(t.raw, Fmt.q(w, "id")) to XmlLite.decode(XmlLite.attr(t.raw, Fmt.q(w, "name")).orEmpty()).also { moves.getOrPut(it) { ArrayList() }.add(i) }
                        "moveToRangeStart" -> moveTo = XmlLite.attr(t.raw, Fmt.q(w, "id")) to XmlLite.decode(XmlLite.attr(t.raw, Fmt.q(w, "name")).orEmpty()).also { moves.getOrPut(it) { ArrayList() }.add(i) }
                        "moveFromRangeEnd" -> { moveFrom?.let { if (it.first == XmlLite.attr(t.raw, Fmt.q(w, "id"))) { moves[it.second]?.add(i); moveFrom = null } } }
                        "moveToRangeEnd" -> { moveTo?.let { if (it.first == XmlLite.attr(t.raw, Fmt.q(w, "id"))) { moves[it.second]?.add(i); moveTo = null } } }
                        in FORMS -> restForm = true
                        "rPrChange" -> if (revs && start && par == "rPr" && parentL(2) == "r") runStack.lastOrNull()?.let { runs[it].chg = i }
                        "pPrChange" -> if (revs && start && par == "pPr" && parentL(2) == "p") p?.chg = i
                        "footnoteReference", "endnoteReference" -> if (par == "r" && p != null && (hid == 0 || revs)) mark(t, "id")?.let { id ->
                            val ref = NoteRef(l == "endnoteReference", id)
                            noteTok.putIfAbsent(ref, i)
                            if (!Fmt.isOff(XmlLite.attr(t.raw, Fmt.q(w, "customMarkFollows")) ?: "0")) customNotes.add(ref)
                            runStack.lastOrNull()?.let { p.notes.add(p.atoms.size to ref); addAtom(p, Atom(i, -1, it), NOTE_CHAR) }
                        }
                        "commentRangeStart" -> mark(t, "id")?.let { id ->
                            cmAt.getOrPut(id) { CmAt() }.let { if (it.start < 0) it.start = i }
                            if (id in roots && skip == 0 && (closeAt[id] ?: -1) > i && openCm?.contains(id) != true) openCm = ((openCm ?: emptyList()) + id).sorted()
                        }
                        "commentRangeEnd" -> mark(t, "id")?.let { id ->
                            cmAt.getOrPut(id) { CmAt() }.end = i
                            openCm?.let { o -> if (id in o) openCm = (o - id).ifEmpty { null } }
                        }
                        "commentReference" -> mark(t, "id")?.let { id ->
                            cmAt.getOrPut(id) { CmAt() }.let { if (it.ref < 0) { it.ref = i; it.run = runStack.lastOrNull() ?: -1; it.para = pStack.firstOrNull()?.id ?: -1 } }
                        }
                        "bookmarkStart" -> {
                            mark(t, "id")?.let { if (it > markId) markId = it }
                            XmlLite.attr(t.raw, Fmt.q(w, "name"))?.takeIf { it != "_GoBack" }?.let { n ->
                                if (markTok.putIfAbsent(n, i) == null) { val host = pStack.firstOrNull(); if (host == null) looseMarks.add(n) else if (host.editable) host.marks.add(n) }
                            }
                        }
                        "rPr" -> if (start) rPrStarts.add(i) else {
                            if (par == "r") runStack.lastOrNull()?.let { runs[it].rPr = i..i }
                            if (par == "pPr" && p != null) p.markRPr = i..i
                        }
                        "pPr" -> if (par == "p" && p != null) { if (start) pPrStart = i else p.pPr = i..i }
                        "t" -> if (par == "r" && start) curT = i
                        "delText" -> if (revs && par == "r" && start) curT = i
                        "tab" -> if (par == "r" && p != null) runStack.lastOrNull()?.let { addAtom(p, Atom(i, -1, it), '\t') }
                        "cr" -> if (par == "r" && p != null) runStack.lastOrNull()?.let { addAtom(p, Atom(i, -1, it), '\n') }
                        "noBreakHyphen" -> if (par == "r" && p != null) runStack.lastOrNull()?.let { addAtom(p, Atom(i, -1, it), '-') }
                        "br" -> if (par == "r" && p != null) {
                            val type = XmlLite.attr(t.raw, Fmt.q(w, "type"))
                            if (type == "page" || type == "column") { if (hid == 0 || revs) p.brks.add(PInfo.Brk(i, p.text.length, p.sawPic, insNow, delNow)) }
                            else runStack.lastOrNull()?.let { addAtom(p, Atom(i, -1, it), '\n') }
                        }
                        "drawing", "pict", "object" -> { p?.sawPic = true; runStack.lastOrNull()?.let { runs[it].hasDrawing = true } }
                        "txbxContent" -> if (start) { skip++; p?.hasObject = true }
                        "tbl" -> if (start) {
                            tblDepth++
                            if (tblDepth == 1 && skip == 0 && pStack.isEmpty()) {
                                table = TInfo(tables.size, i).also { tables.add(it) }
                                if (cell == null) order.add(table!!)
                            }
                        }
                        "tblStyle" -> if (tblDepth == 1) table?.bordered = !live || !XmlLite.attr(t.raw, Fmt.q(w, "val")).equals("TableNormal", true)
                        // di kop, tabel bergaya yang garisnya dimatikan memang tak bergaris (penata letak logo & teks)
                        "tblBorders" -> if (tblDepth == 1 && live && start && par == "tblPr") table?.bordered = false
                        "jc" -> if (tblDepth == 1 && par == "tblPr") table?.align = when (XmlLite.attr(t.raw, Fmt.q(w, "val"))) {
                            "center" -> 1; "right", "end" -> 2; else -> 0
                        }
                        "gridCol" -> if (tblDepth == 1 && par == "tblGrid") table?.let { tb ->
                            tb.gridToks.add(i); tb.grid.add(XmlLite.attr(t.raw, Fmt.q(w, "w"))?.toDoubleOrNull()?.toInt() ?: 0)
                        }
                        "tr" -> if (tblDepth == 1 && start) table?.let { tb -> row = RowInfo(rowsI.size, i).also { rowsI.add(it); tb.rows.add(it.id) } }
                        "trHeight" -> if (tblDepth == 1 && par == "trPr") row?.minH = XmlLite.attr(t.raw, Fmt.q(w, "val"))?.toDoubleOrNull()?.toInt() ?: 0
                        "trPr" -> if (tblDepth == 1 && par == "tr") { if (start) trPrStart = i else row?.trPr = i..i }
                        "tc" -> if (tblDepth == 1 && start) row?.let { r -> cell = CInfo(cells.size, i).also { cells.add(it); r.cells.add(it.id) } }
                        "tcPr" -> if (tblDepth == 1 && par == "tc") { if (start) tcPrStart = i else cell?.tcPr = i..i }
                        "sectPr" -> if (par == "body" || par == "pPr") { if (par == "body") bodySectPr = i; sect = SectInfo(i).also { sects.add(it) }; if (!start) sect = null; if (par == "pPr") p?.hasSect = true }
                        "headerReference", "footerReference" -> if (par == "sectPr") sect?.let { s ->
                            val ty = XmlLite.attr(t.raw, Fmt.q(w, "type")) ?: "default"
                            if (ty == "default" || ty == "first" || ty == "even") XmlLite.attrLocal(t.raw, "id")?.let { s.refs[KopSlot.of(l == "footerReference", ty)] = it }
                        }
                        "titlePg" -> if (par == "sectPr") sect?.titlePg = !Fmt.isOff(XmlLite.attr(t.raw, Fmt.q(w, "val")))
                        "type" -> if (par == "sectPr") sect?.type = XmlLite.attr(t.raw, Fmt.q(w, "val")) ?: "nextPage"
                        "pgNumType" -> if (par == "sectPr") sect?.let { s -> s.numStart = mark(t, "start"); s.numFmt = XmlLite.attr(t.raw, Fmt.q(w, "fmt")) ?: "decimal" }
                        "pgSz" -> if (par == "sectPr") sect?.pgSz = i
                        "pgMar" -> if (par == "sectPr") sect?.pgMar = i
                    }
                    // Gambar (a:blip r:embed / v:imagedata r:id)
                    if (skip == 0 && (l == "blip" || l == "imagedata")) runStack.lastOrNull()?.let { ri ->
                        (XmlLite.attrLocal(t.raw, "embed") ?: XmlLite.attrLocal(t.raw, "id"))?.let { runs[ri].blips.add(it) }
                    }
                    if (skip == 0) runStack.lastOrNull()?.let { ri ->
                        val r = runs[ri]
                        when (l) {
                            "pic" -> if (start) r.pics++
                            "imagedata", "wgp", "wsp", "wpc", "grpSp" -> r.complex = true
                            "svgBlip" -> r.fixed = true
                            "docPr" -> r.alt = XmlLite.attr(t.raw, "descr").orEmpty()
                            "prstGeom" -> if (par == "~spPr") r.style = r.style.copy(shape = PicStyle.shapeOf(XmlLite.attr(t.raw, "prst")))
                            "custGeom" -> if (par == "~spPr") r.style = r.style.copy(shape = PicStyle.OTHER)
                            "gd" -> if (parentL(2) == "~prstGeom" && r.style.shape == PicStyle.ROUND)
                                PicStyle.radiusOf(XmlLite.attr(t.raw, "fmla"))?.let { v -> r.style = r.style.copy(radius = v) }
                            "ln" -> if (par == "~spPr") r.lnW = (XmlLite.attr(t.raw, "w")?.toFloatOrNull() ?: 9525f) / 12700f
                            "solidFill" -> if (par == "~ln") r.style = r.style.copy(lineW = r.lnW)
                            "srgbClr" -> if (par == "~solidFill" && parentL(2) == "~ln") Fmt.parseHex(XmlLite.attr(t.raw, "val"))?.let { v -> r.style = r.style.copy(lineColor = v and 0xFFFFFF) }
                            "outerShdw" -> if (par == "~effectLst") r.style = r.style.copy(shadow = true)
                            "alphaModFix" -> if (par == "~blip") r.style = r.style.copy(alpha = ((XmlLite.attr(t.raw, "amt")?.toFloatOrNull() ?: 100000f) / 100000f).coerceIn(0f, 1f))
                            "srcRect" -> if (par == "~blipFill") r.crop = Crop.of(XmlLite.attr(t.raw, "l"), XmlLite.attr(t.raw, "t"), XmlLite.attr(t.raw, "r"), XmlLite.attr(t.raw, "b"))
                            "xfrm" -> if ((XmlLite.attr(t.raw, "rot") ?: "0") != "0" || XmlLite.attr(t.raw, "flipH").let { it == "1" || it == "true" } ||
                                XmlLite.attr(t.raw, "flipV").let { it == "1" || it == "true" }) r.fixed = true
                        }
                    }
                    if (skip == 0 && !isWn) runStack.lastOrNull()?.let { ri ->
                        val r = runs[ri]
                        when (l) {
                            "anchor" -> if (start) r.anchor = PicAnchor(behind = XmlLite.attr(t.raw, "behindDoc").let { it == "1" || it == "true" })
                            "positionH" -> { posOf = "H"; r.anchor = r.anchor?.copy(hRel = XmlLite.attr(t.raw, "relativeFrom") ?: "column") }
                            "positionV" -> { posOf = "V"; r.anchor = r.anchor?.copy(vRel = XmlLite.attr(t.raw, "relativeFrom") ?: "paragraph") }
                            "wrapNone", "wrapSquare", "wrapTight", "wrapThrough", "wrapTopAndBottom" -> r.anchor = r.anchor?.copy(wrap = l.removePrefix("wrap"))
                        }
                    }
                    if (l == "extent" && skip == 0) runStack.lastOrNull()?.let { ri ->
                        runs[ri].cx = XmlLite.attr(t.raw, "cx")?.toLongOrNull() ?: 0; runs[ri].cy = XmlLite.attr(t.raw, "cy")?.toLongOrNull() ?: 0
                    }
                    if (l == "Fallback" && start) skip++
                    if (isWn) {
                        if (par == "tcPr" && parentL(2) == "tc" && tblDepth == 1) cell?.let { c ->
                            when (l) {
                                "gridSpan" -> c.span = XmlLite.attr(t.raw, Fmt.q(w, "val"))?.toIntOrNull()?.coerceAtLeast(1) ?: 1
                                "vMerge" -> { c.hasVMerge = true; c.vCont = XmlLite.attr(t.raw, Fmt.q(w, "val")) != "restart" }
                                "shd" -> c.fill = Fmt.parseHex(XmlLite.attr(t.raw, Fmt.q(w, "fill")))
                                "tcW" -> c.tcW = i
                                "cellMerge" -> restText = true
                                "cellIns" -> if (revs) c.ins = RevXml.of(t.raw, w)
                                "cellDel" -> if (revs) c.del = RevXml.of(t.raw, w)
                                "vAlign" -> c.vAlign = when (XmlLite.attr(t.raw, Fmt.q(w, "val"))) { "center" -> 1; "bottom" -> 2; else -> 0 }
                            }
                        }
                        if (par == "tblCellMar" && tblDepth == 1 && parentL(2) == "tblPr") XmlLite.attr(t.raw, Fmt.q(w, "w"))?.toDoubleOrNull()?.toInt()?.let { v -> when (side(l)) { "left" -> table?.padL = v; "right" -> table?.padR = v; "top" -> table?.padT = v; "bottom" -> table?.padB = v } }
                        if (live && tblDepth == 1) when (par) {
                            "tblBorders" -> table?.let { b -> b.lines = (b.lines ?: HashMap()).also { it[side(l)] = Fmt.lineOf(t.raw, w) } }
                            "tcBorders" -> cell?.let { b -> b.lines = (b.lines ?: HashMap()).also { it[side(l)] = Fmt.lineOf(t.raw, w) } }
                        }
                        if (par == "tblBorders" && tblDepth == 1) {
                            val v = XmlLite.attr(t.raw, Fmt.q(w, "val"))
                            if (v != null && v != "nil" && v != "none") table?.bordered = true
                        }
                    }
                    if (start) { stack.add(t.name); at.add(i) }
                }
                XTok.END -> {
                    val isWn = XmlLite.prefix(t.name) == w
                    val l = XmlLite.local(t.name)
                    if (stack.isNotEmpty()) { stack.removeAt(stack.lastIndex); at.removeAt(at.lastIndex) }
                    val par = parentL(1)
                    if (isWn) when (l) {
                        "hyperlink" -> linkStack.lastOrNull { it.kind == LinkAt.ELEM }?.let { it.end = i; linkStack.remove(it) }
                        "sdt" -> sdts.removeLastOrNull()?.let { s -> if (s == tocSdtAt) { tocSdt = s..i; tocSdtAt = -1; tocSdts.add(s..i) } }
                        "fldSimple" -> if (simpleAuto.isNotEmpty()) { simpleAuto.removeAt(simpleAuto.lastIndex); hush-- } else linkStack.lastOrNull { it.kind == LinkAt.SIMPLE }?.let { it.end = i; linkStack.remove(it) }
                        "instrText" -> curInstr = -1
                        "ins", "del", "moveFrom", "moveTo" -> { if (l == "del" || l == "moveFrom") hid--; revStack.lastOrNull()?.takeIf { revs && skip == 0 && it.tag == l && par != "rPr" && par != "trPr" && par != "numPr" }?.let { it.end = i; revStack.removeAt(revStack.lastIndex); revNow() } }
                        "p" -> pStack.removeLastOrNull()?.let { it.end = i }
                        "r" -> {
                            val ri = runStack.removeLastOrNull()
                            val p = pStack.lastOrNull()
                            if (ri != null) {
                                val r = runs[ri]; r.end = i
                                if (p != null) {
                                    if (p.anyRun < 0 && r.rPr != null) p.anyRun = ri
                                    if (r.blips.isNotEmpty()) {
                                        val ok = r.blips.size == 1 && r.pics == 1 && !r.complex && r.cx > 0 && r.cy > 0
                                        r.blips.forEach { p.images.add(ImgRef(it, r.start, i, r.cx, r.cy, if (ok) r.crop else Crop.NONE, ok, ok && !r.fixed, null, if (ok) r.style else PicStyle.NONE, r.alt, if (ok) r.anchor else null, insNow, delNow)) }
                                    }
                                    else if (r.hasDrawing) p.hasObject = true
                                }
                            }
                        }
                        "rPr" -> {
                            val s = rPrStarts.removeLastOrNull() ?: -1
                            if (s >= 0) {
                                if (par == "r") runStack.lastOrNull()?.let { runs[it].rPr = s..i }
                                if (par == "pPr") pStack.lastOrNull()?.markRPr = s..i
                            }
                        }
                        "pPr" -> if (par == "p" && pPrStart >= 0) { pStack.lastOrNull()?.pPr = pPrStart..i; pPrStart = -1 }
                        "t", "delText" -> curT = -1
                        "txbxContent" -> skip--
                        "tbl" -> { if (tblDepth == 1) { table?.end = i; table = null; row = null; cell = null }; tblDepth-- }
                        "tblGrid" -> if (tblDepth == 1) table?.gridEnd = i
                        "tr" -> if (tblDepth == 1) { row?.end = i; row = null }
                        "trPr" -> if (tblDepth == 1 && trPrStart >= 0) { row?.trPr = trPrStart..i; trPrStart = -1 }
                        "tc" -> if (tblDepth == 1) { cell?.end = i; cell = null }
                        "tcPr" -> if (tblDepth == 1 && tcPrStart >= 0) { cell?.tcPr = tcPrStart..i; tcPrStart = -1 }
                        "sectPr" -> { sect?.end = i; sect = null }
                        "body", "hdr", "ftr" -> bodyEnd = i
                    }
                    if (l == "positionH" || l == "positionV") posOf = ""
                    if (l == "Fallback") skip--
                }
                XTok.TEXT -> {
                    val p = pStack.lastOrNull()
                    val ri = runStack.lastOrNull()
                    if (posOf.isNotEmpty() && ri != null && t.raw.isNotBlank()) runs[ri].let { r ->
                        val v = t.raw.trim(); val n = v.toLongOrNull()
                        r.anchor = if (posOf == "H") r.anchor?.let { if (n != null) it.copy(hOff = n) else it.copy(hAlign = v) } else r.anchor?.let { if (n != null) it.copy(vOff = n) else it.copy(vAlign = v) }
                    }
                    if (curInstr >= 0) open.lastOrNull()?.let { if (!it.body) { it.instr.append(XmlLite.decode(t.raw)); it.toks.add(i) } }
                    if (curT >= 0 && p != null && ri != null && (hid == 0 || revs)) {
                        tOwner[i] = curT; tRun[i] = ri
                        val s = XmlLite.decode(t.raw)
                        for (k in s.indices) addAtom(p, Atom(i, k, ri), s[k])
                    }
                }
            }
        }
        for (p in paras) {
            val (f, sect) = Fmt.parsePPr(toks, p.pPr, w)
            p.direct = f; if (sect) p.hasSect = true
            if (p.chg >= 0) p.was = inner(p.chg, p.pPr, "pPr").let { r -> ParaRev(RevXml.of(toks[p.chg].raw, w), Fmt.parsePPr(toks, r, w).first, if (r == null) null else rangeRaw(r)) }
        }
        // di dalam field lain = bukan daftar isi tersendiri, kecuali field luarnya rusak (tidak pernah ditutup)
        for (t in tocF) if (t.inside.all { it in open }) toc(t.f, t.end, t.tok, tocSdts)
        // field tautan yang tidak pernah ditutup (berkas rusak): isinya teks biasa
        val torn = open.mapNotNullTo(HashSet()) { it.link }
        if (torn.isNotEmpty()) for (p in paras) for (k in p.segs.indices) p.segs[k].let { if (it.link in torn) p.segs[k] = Seg(it.from, it.to, null, it.cm) }
        // komentar tanpa satu huruf pun di sorotannya: menempel di paragraf rujukannya
        for ((id, c) in cmAt) if (id in roots && id !in covered) paras.getOrNull(c.para)?.let { if (it.editable && (it.bodyLevel || it.cell >= 0)) it.points.add(id) }
        paras.forEach { if (it.points.size > 1) it.points.sort() }
    }

    /** Field [f] yang ditutup token [tok] di paragraf [end]: dicatat sebagai daftar isi bila ia memang sendirian di paragraf-paragrafnya. */
    private fun toc(f: Fld, end: PInfo?, tok: Int, sdts: List<IntRange>) {
        val spec = TocSpec.of(f.instr.toString()) ?: return
        val a = f.para ?: return; var z = end ?: return
        if (!a.editable || !z.editable || !a.bodyLevel || !z.bodyLevel || f.at != 0) return
        val i = order.indexOf(a); var j = order.indexOf(z)
        if (i < 0 || j < i || j - i > 5000) return
        // penutupnya sering berada di awal paragraf isi berikutnya: paragraf itu tetap paragraf biasa
        val tail = z.hasSect || z.atoms.any { it.tok > tok }
        if (tail) { if (j == i || z.atoms.any { it.tok < tok }) return; z = order[--j] as? PInfo ?: return }
        val ps = (i..j).map { order[it] as? PInfo ?: return }
        if (ps.any { it.hasSect || it.images.isNotEmpty() || it.hasObject || it.id in tocOf }) return
        ps.forEach { tocOf[it.id] = tocs.size }
        tocs.add(TocInfo(a.id, z.id, spec, sdts.firstOrNull { a.start in it && z.end in it }, tail, tok))
    }

    /** Format tiap huruf paragraf [p] (gaya huruf + format langsung) beserta tautan, komentar, dan nomor catatannya. */
    fun fmtsOf(p: PInfo): Array<CharFmt> {
        val out = Array(p.atoms.size) { runs[p.atoms[it].run].merged }
        for (s in p.segs) {
            if (s.link?.url == null && s.cm == null) continue
            var last: CharFmt? = null; var made: CharFmt = CharFmt.EMPTY
            for (k in s.from until s.to) { val f = out[k]; if (f !== last) { last = f; made = f.copy(link = s.link?.url, cm = s.cm) }; out[k] = made }
        }
        for ((k, ref) in p.notes) out[k] = out[k].copy(note = ref)
        for ((k, d) in p.flds) out[k] = out[k].copy(fld = d.instr)
        for (s in p.revs) { var last: CharFmt? = null; var made = CharFmt.EMPTY; for (k in s.from until s.to) { val f = out[k]; if (f !== last) { last = f; made = f.copy(ins = s.ins, del = s.del) }; out[k] = made } }
        return out
    }

    fun pageSetup(): PageSetup? {
        val s = sects.lastOrNull { it.pgSz >= 0 } ?: return null
        val sz = toks[s.pgSz].raw
        fun a(raw: String, n: String) = XmlLite.attr(raw, Fmt.q(w, n))?.toDoubleOrNull()?.toInt()
        val pw = a(sz, "w") ?: 11906; val ph = a(sz, "h") ?: 16838
        val land = XmlLite.attr(sz, Fmt.q(w, "orient")) == "landscape"
        val m = if (s.pgMar >= 0) toks[s.pgMar].raw else ""
        return PageSetup(pw, ph, land, a(m, "top") ?: 1440, a(m, "right") ?: 1440, a(m, "bottom") ?: 1440, a(m, "left") ?: 1440)
    }

    /** Unsur [name] di dalam elemen yang dibuka token [at], paling jauh sampai akhir [end]. */
    private fun inner(at: Int, end: IntRange?, name: String): IntRange? {
        val q = Fmt.q(w, name); val stop = end?.last ?: return null; val a = (at + 1..stop).firstOrNull { toks[it].kind != XTok.TEXT } ?: return null; if (toks[a].name != q) return null
        if (toks[a].kind == XTok.EMPTY) return a..a; var d = 0; for (k in a..stop) if (toks[k].name == q) { if (toks[k].kind == XTok.START) d++ else if (toks[k].kind == XTok.END && --d == 0) return a..k }; return null
    }

    /** Hitung format tiap run (gaya huruf + format langsung). */
    fun resolve(styles: Styles) {
        for (r in runs) {
            val (d, rs) = Fmt.parseRPr(toks, r.rPr, w)
            r.direct = d; r.rStyle = rs
            r.merged = styles.charStyle(rs).over(d)
            if (r.chg >= 0) {
                if (r.was == null) r.was = inner(r.chg, r.rPr, "rPr").let { x -> val (o, os) = Fmt.parseRPr(toks, x, w); FmtRev(RevXml.of(toks[r.chg].raw, w), styles.charStyle(os).over(o), if (x == null) null else rangeRaw(x)) }
                r.merged = r.merged.copy(was = r.was)
            }
        }
    }

    /** Daftar isi ke-[k] seperti tertulis di berkas. */
    fun tocBlock(k: Int, styles: Styles): EToc {
        val ti = tocs[k]
        val out = ArrayList<TocEntry>()
        var leader = -1
        for (o in order) {
            val p = o as? PInfo ?: continue
            if (tocOf[p.id] != k) continue
            val t = p.text.toString().replace('\n', ' ').trim(' ')
            if (t.isBlank()) continue
            val lv = Regex("toc ?(\\d)", RegexOption.IGNORE_CASE).find(styles.name(p.direct.style))?.groupValues?.get(1)?.toInt() ?: (1 + (p.direct.left ?: 0) / 220).coerceIn(1, 9)
            val cells = t.split('\t').let { if (ti.spec.pages && it.size > 1 && it.last().isBlank()) it.dropLast(1) + "" else it }
            val page = if (ti.spec.pages && cells.size > 1 && cells.last().trim().length <= 12) cells.last().trim() else ""
            val rest = if (page.isEmpty() && (cells.size < 2 || cells.last().isNotEmpty())) cells else cells.dropLast(1)
            val num = if (rest.size > 1 && rest[0].length <= 14) rest[0].trim() else ""
            val place = p.segs.firstNotNullOfOrNull { it.link?.url?.takeIf { u -> u.startsWith("#") } }?.drop(1)
                ?: (p.start..p.end).firstNotNullOfOrNull { i -> if (toks[i].kind == XTok.TEXT) Regex("PAGEREF\\s+(\\S+)").find(toks[i].raw)?.groupValues?.get(1) else null }.orEmpty()
            if (leader < 0) (styles.paraBase(p.direct.style).over(p.direct).tabs?.lastOrNull { it.kind == TabStop.RIGHT })?.let { leader = it.leader }
            out.add(TocEntry(lv, num, (if (num.isEmpty()) rest else rest.drop(1)).joinToString(" ").trim(), page, place))
        }
        // kalimat pengganti ("Belum ada judul…", "No table of contents entries found.") bukan isi daftarnya
        if (out.size == 1 && out[0].let { it.place.isEmpty() && it.page.isEmpty() && it.num.isEmpty() } && order.none { o -> o is PInfo && tocOf[o.id] == k && styles.name(o.direct.style).startsWith("toc ", true) }) out.clear()
        return EToc(k, out, if (leader >= 0) ti.spec.copy(leader = leader) else ti.spec)
    }

    /** Rentang token daftar isi ke-[k]. */
    fun tocRange(k: Int) = tocs[k].let { paras[it.first].start..paras[it.last].end }

    fun buildModel(styles: Styles): List<EBlock> {
        resolve(styles)
        fun para(p: PInfo): EPara {
            val e = EPara(p.id, p.text.toString(), fmtsOf(p), p.direct)
            e.images = ArrayList(p.images); e.hasObject = p.hasObject; e.locked = p.hasSect
            if (p.brks.isNotEmpty()) { e.breakAfter = p.tailBrks.isNotEmpty(); e.pageBreak = p.leadBrks.isNotEmpty(); e.brkIns = p.brkIns; e.brkDel = p.brkDel }
            if (p.points.isNotEmpty()) e.points = p.points.toList()
            if (p.marks.isNotEmpty()) e.marks = p.marks.toList()
            e.markIns = p.markIns; e.markDel = p.markDel; e.pfWas = p.was
            return e
        }
        return order.mapNotNull { o ->
            when (o) {
                is PInfo -> { val k = tocOf[o.id]; if (k == null) para(o) else if (tocs[k].first == o.id) tocBlock(k, styles) else null }
                is TInfo -> {
                    val rws = o.rows.map { rowsI[it] }
                    val simple = o.grid.isNotEmpty() && rws.all { r -> r.cells.size == o.grid.size && r.cells.all { cells[it].span == 1 && !cells[it].hasVMerge } }
                    ETable(o.id, rws.mapTo(ArrayList()) { r ->
                        ERow(r.id, r.cells.mapTo(ArrayList()) { ci ->
                            val c = cells[ci]
                            ECell(c.id, c.paras.mapTo(ArrayList()) { para(paras[it]) }, c.span, c.vCont, c.fill, c.id, c.nested, c.vAlign, c.lines).also { x -> x.ins = c.ins; x.del = c.del }
                        }, minH = r.minH).also { x -> x.ins = r.ins; x.del = r.del }
                    }, ArrayList(o.grid), simple, o.bordered, o.align, TableLook(o.padL, o.padR, if (live) o.lines else null, o.padT, o.padB))
                }
                else -> error("?")
            }
        }
    }

    // --------------------------------------------------------------------------------------
    // Status patch
    // --------------------------------------------------------------------------------------

    val before = HashMap<Int, StringBuilder>()
    val after = HashMap<Int, StringBuilder>()
    val del = BooleanArray(toks.size)
    val repl = HashMap<Int, String>()
    /** Token atom (tab/br) yang dihapus: isinya tidak ditulis, tetapi sisipan di sekitarnya tetap. */
    val blank = HashSet<Int>()
    /** Per token TEXT: hapus per karakter, override rPr per karakter, sisipan per offset. */
    val tDel = HashMap<Int, BooleanArray>()
    val tOvr = HashMap<Int, Array<String?>>()
    val tIns = HashMap<Int, HashMap<Int, MutableList<Em>>>()
    /** XML setingkat run (penanda komentar, pembungkus tautan) tepat sebelum / sesudah huruf asli yang tetap ada. */
    val tPre = HashMap<Int, HashMap<Int, String>>()
    val tPost = HashMap<Int, HashMap<Int, String>>()

    /** Satu huruf yang ditulis di dalam run ([ov] = rPr pengganti), atau [xml] setingkat run yang memecahnya. */
    class Em(val ch: Char, val ov: String?, val xml: String? = null)

    fun before(i: Int): StringBuilder = before.getOrPut(i) { StringBuilder() }
    fun after(i: Int): StringBuilder = after.getOrPut(i) { StringBuilder() }
    fun delRange(r: IntRange) { for (k in r) if (k in del.indices) del[k] = true }
    fun replRange(r: IntRange, xml: String) { delRange(r); repl[r.first] = xml }

    fun wq(l: String) = if (w.isEmpty()) l else "$w:$l"
    fun tOpen() = "<${wq("t")} xml:space=\"preserve\">"
    fun tClose() = "</${wq("t")}>"

    fun charXml(c: Char): String = when (c) {
        '\n' -> tClose() + "<${wq("br")}/>" + tOpen()
        '\t' -> tClose() + "<${wq("tab")}/>" + tOpen()
        '\r' -> ""
        else -> XmlLite.esc(c.toString())
    }

    /**
     * Isi di dalam <w:t> yang terbuka pada run berformat [orig]; rPr pengganti dan XML setingkat run memecah run. [head] /
     * [tail] = false: pembuka / penutup run-nya tidak ditulis di luar sini, supaya tidak tertinggal run kosong.
     */
    fun emitInRun(seq: List<Em>, orig: String, head: Boolean = true, tail: Boolean = true): String {
        val sb = StringBuilder()
        var open = head
        var cur: String? = null
        fun shut() { if (open) { sb.append(tClose()).append("</${wq("r")}>"); open = false } }
        fun reopen(ov: String?) { sb.append("<${wq("r")}>").append(ov ?: orig).append(tOpen()); open = true; cur = ov }
        for (e in seq) {
            if (e.xml != null) { shut(); sb.append(e.xml); continue }
            if (open && e.ov != cur) shut()
            if (!open) reopen(e.ov)
            sb.append(charXml(e.ch))
        }
        if (!tail) { shut(); return sb.toString() }
        if (cur != null) shut()
        if (!open) reopen(null)
        return sb.toString()
    }

    /** XML setingkat run di dalam run yang terbuka (di luar <w:t>): run ditutup lalu dibuka lagi dengan format yang sama. */
    fun splitRun(xml: String, orig: String) = "</${wq("r")}>$xml<${wq("r")}>$orig"

    fun rangeRaw(r: IntRange?): String {
        if (r == null) return ""
        val sb = StringBuilder()
        for (k in r) sb.append(toks[k].raw)
        return sb.toString()
    }

    private val STRIP = setOf("ins", "del", "moveFrom", "moveTo", "rPrChange", "pPrChange", "sectPr", "pageBreakBefore")

    /** Salin rentang token tanpa sub-pohon yang tidak boleh diduplikasi. */
    fun copyRange(r: IntRange?, strip: Set<String> = STRIP): String {
        if (r == null) return ""
        val sb = StringBuilder()
        var skipDepth = 0
        for (i in r) {
            val t = toks[i]
            val drop = XmlLite.prefix(t.name) == w && XmlLite.local(t.name) in strip
            when {
                skipDepth > 0 -> { if (t.kind == XTok.START) skipDepth++ else if (t.kind == XTok.END) skipDepth-- }
                drop && t.kind == XTok.START -> skipDepth = 1
                drop && t.kind == XTok.EMPTY -> {}
                else -> sb.append(t.raw)
            }
        }
        return sb.toString()
    }

    /** Ada teks yang baru dihapus atau batal dihapus secara terlacak: nama unsur teksnya dirapikan di akhir (lihat [RevXml.mend]). */
    var mend = false

    fun render(): String {
        val sb = StringBuilder()
        val preserve = HashSet<Int>()
        for (i in tDel.keys + tOvr.keys + tIns.keys + tPre.keys + tPost.keys) tOwner[i]?.let { preserve.add(it) }
        val shut = HashSet<Int>()                 // penutup run yang sudah ditulis bersama isinya
        for (i in toks.indices) {
            repl[i]?.let { sb.append(it) }
            if (del[i]) continue
            val t = toks[i]
            before[i]?.let { sb.append(it) }
            when {
                i in blank || i in shut -> {}
                i in preserve -> sb.append("<${t.name} xml:space=\"preserve\">")
                t.kind == XTok.TEXT && (tDel.containsKey(i) || tOvr.containsKey(i) || tIns.containsKey(i) || tPre.containsKey(i) || tPost.containsKey(i)) -> {
                    val s = XmlLite.decode(t.raw)
                    val d = tDel[i]; val o = tOvr[i]; val ins = tIns[i]; val pre = tPre[i]; val post = tPost[i]
                    val seq = ArrayList<Em>(s.length + 8)
                    for (k in 0..s.length) {
                        ins?.get(k)?.let { seq.addAll(it) }
                        if (k < s.length && (d == null || !d[k])) {
                            pre?.get(k)?.let { seq.add(Em(' ', null, it)) }
                            seq.add(Em(s[k], o?.get(k)))
                            post?.get(k)?.let { seq.add(Em(' ', null, it)) }
                        }
                    }
                    val run = tRun[i]?.let { runs[it] }; val orig = run?.now ?: rangeRaw(run?.rPr)
                    // run yang bagian depan atau belakangnya diganti seluruhnya tidak meninggalkan run kosong berformat lama
                    var head = true; var tail = true
                    if (run != null && !del[run.start]) {
                        if (seq.firstOrNull().let { it == null || it.ov != null || it.xml != null }) {
                            val h = toks[run.start].raw + orig + "<${toks[tOwner[i]!!].name} xml:space=\"preserve\">"
                            if (sb.length >= h.length && sb.lastIndexOf(h) == sb.length - h.length) { sb.setLength(sb.length - h.length); head = false }
                        }
                        if ((seq.isEmpty() && !head || seq.isNotEmpty() && seq.last().let { it.ov != null || it.xml != null }) && i + 2 == run.end && toks[i + 1].kind == XTok.END && !del[i + 1] && !del[i + 2] && before[i + 1] == null && after[i + 1] == null && before[i + 2] == null) { tail = false; shut.add(i + 1); shut.add(i + 2) }
                    }
                    sb.append(emitInRun(seq, orig, head, tail))
                }
                else -> sb.append(t.raw)
            }
            after[i]?.let { sb.append(it) }
        }
        return if (mend) RevXml.mend(sb, w) else sb.toString()
    }
}

// =============================================================================================
// Patcher: menerapkan model editor ke token XML asli
// =============================================================================================

internal class Patcher(private val p: Parsed, private val doc: DocxDocument, private val parts: PartWriter, private val kopRel: (String) -> String? = { null }) {
    private companion object { val HAD = listOf(-1) }
    private val w = p.w
    private var imgN = 0
    private val usedStyles = HashSet<String>()
    private val usedNums = HashSet<Int>()

    /** Penanda (komentar, bookmark) yang ditulis baru di sebuah paragraf, menurut indeks huruf barunya. */
    private class Marks {
        val pre = HashMap<Int, StringBuilder>(); val post = HashMap<Int, StringBuilder>()
        val head = StringBuilder(); val tail = StringBuilder()
    }
    private val marksOf = java.util.IdentityHashMap<EPara, Marks>()
    private fun marks(e: EPara) = marksOf.getOrPut(e) { Marks() }

    /** Catatan perubahan format tabel & halaman sudah diterima: hilang sebelum apa pun disalin darinya. */
    private fun flatten() { var i = 0; while (i < p.toks.size) { val t = p.toks[i]; if (t.kind != XTok.TEXT && t.kind != XTok.END && XmlLite.local(t.name) in Parsed.FORMS) { val z = if (t.kind == XTok.EMPTY) i else closeAt(i); for (k in i..z) { p.toks[k].raw = ""; p.del[k] = true }; i = z + 1 } else i++ } }

    fun apply() {
        if (doc.flat) flatten()
        p.resolve(doc.styles) // isi format gabungan per run
        // emoji (dua huruf UTF-16) tidak boleh terbelah format, tautan, atau komentar
        for (e in doc.allParas()) for (k in 1 until minOf(e.text.length, e.fmts.size))
            if (e.text[k].isLowSurrogate() && e.text[k - 1].isHighSurrogate() && e.fmts[k] != e.fmts[k - 1]) e.fmts = e.fmts.copyOf().also { it[k] = it[k - 1] }

        val presentP = HashSet<Int>(); val presentT = HashSet<Int>(); val presentR = HashSet<Int>(); val presentC = HashSet<Int>()
        fun markPara(e: EPara) { if (e.origin >= 0) presentP.add(e.origin); e.pf.style?.let { usedStyles.add(it) }; e.pf.numId?.let { usedNums.add(it) } }
        for (b in doc.body) when (b) {
            is EPara -> markPara(b)
            is EToc -> if (b.origin >= 0) p.tocOf.forEach { (id, k) -> if (k == b.origin) presentP.add(id) }
            is ETable -> {
                if (b.origin >= 0) presentT.add(b.origin)
                b.rows.forEach { r -> if (r.origin >= 0) presentR.add(r.origin); r.cells.forEach { c -> if (c.origin >= 0) presentC.add(c.origin); c.paras.forEach(::markPara) } }
            }
            else -> {}
        }
        doc.styles.used = usedStyles
        doc.numbering.used = usedNums

        // Penghapusan
        for (t in p.tables) if (t.id !in presentT && p.order.contains(t)) p.delRange(t.start..t.end)
        for (r in p.rowsI) if (r.id !in presentR) p.delRange(r.start..r.end)
        for (c in p.cells) if (c.id !in presentC) p.delRange(c.start..c.end)
        for (pi in p.paras) {
            if (!pi.editable || pi.id in presentP) continue
            if (!pi.bodyLevel && pi.cell < 0) continue
            if (pi.hasSect) { editPara(pi, EPara(pi.id, "", emptyArray(), pi.direct)); continue }
            p.delRange(pi.start..pi.end)
        }
        // Gambar asli yang dihapus dari paragraf
        for (b in doc.allParas()) if (b.origin >= 0) {
            val orig = p.paras[b.origin].images
            for (im in orig) {
                val now = b.images.firstOrNull { it.runStart == im.runStart }
                if (now == null) p.delRange(im.runStart..im.runEnd) else if (im.editable) patchPic(im, now)
            }
        }
        // pengaturan bagian berada di dalam w:pPr yang bisa ikut ditulis ulang: diubah lebih dulu
        planPage()
        planKop()
        // daftar isi yang dihapus: pembungkusnya ikut dibuang bila tidak ada lagi isinya; yang berubah ditulis ulang utuh
        val tocs = doc.tocs
        for (k in p.tocs.indices) {
            val now = tocs.firstOrNull { it.origin == k }
            val sd = p.tocs[k].sdt
            if (now == null) { if (sd != null && p.paras.none { it.start in sd && it.id in presentP }) p.delRange(sd) }
            else {
                // penutupnya di paragraf sesudahnya: tetap dipakai, kecuali paragraf itu dihapus
                val tail = p.tocs[k].tail && !p.del[p.tocs[k].end]
                if (now.same(p.tocBlock(k, doc.styles)) && (tail || !p.tocs[k].tail)) continue
                p.replRange(p.tocRange(k), tocXml(now, true, tail)); if (tail) heldEnds.add(p.tocs[k].end)
            }
        }
        mendFields()
        // teks pindahan yang sudah diputuskan semuanya tidak lagi butuh penanda rentangnya
        if (p.moves.isNotEmpty()) {
            val left = HashSet<String>(); for (e in doc.allParas()) { for (f in e.fmts) { f.ins?.move?.let { left.add(it) }; f.del?.move?.let { left.add(it) } }; e.markIns?.move?.let { left.add(it) }; e.markDel?.move?.let { left.add(it) } }
            for ((n, l) in p.moves) if (n !in left) l.forEach(::dropElem)
        }
        planComments()
        planPlaces()
        planWideLinks()

        // Body
        flush(doc.body, { b ->
            when (b) {
                is EPara -> if (b.origin >= 0) p.paras[b.origin].let { it.start..it.end } else null
                is ETable -> if (b.origin >= 0) p.tables[b.origin].let { it.start..it.end } else null
                is EToc -> if (b.origin >= 0) p.tocRange(b.origin) else null
                else -> null
            }
        }, ::blockXml, if (p.bodySectPr >= 0) p.bodySectPr else p.bodyEnd)

        for (b in doc.body) when (b) {
            is EPara -> if (b.origin >= 0) editPara(p.paras[b.origin], b)
            is ETable -> if (b.origin >= 0) editTable(p.tables[b.origin], b)
            else -> {}
        }

    }

    /** Ukuran halaman & margin baru, ditulis ke pengaturan tiap bagian. */
    private fun planPage() {
        val pg = doc.page?.takeIf { doc.pageChanged() } ?: return
        for (s in p.sects) {
            if (s.pgSz >= 0) {
                val t = p.toks[s.pgSz]; val a = XmlLite.attrs(t.raw)
                a[Fmt.q(w, "w")] = "${pg.w}"; a[Fmt.q(w, "h")] = "${pg.h}"
                if (pg.landscape) a[Fmt.q(w, "orient")] = "landscape" else a.remove(Fmt.q(w, "orient"))
                t.raw = XmlLite.tag(t.name, a, true)
            }
            if (s.pgMar >= 0) {
                val t = p.toks[s.pgMar]; val a = XmlLite.attrs(t.raw)
                a[Fmt.q(w, "top")] = "${pg.top}"; a[Fmt.q(w, "right")] = "${pg.right}"
                a[Fmt.q(w, "bottom")] = "${pg.bottom}"; a[Fmt.q(w, "left")] = "${pg.left}"
                t.raw = XmlLite.tag(t.name, a, true)
            }
        }
    }

    /** Pengaturan kop & penomoran tiap bagian. */
    private fun planKop() {
        if (doc.kop == doc.fileKop) return
        doc.kop.sects.forEachIndexed { i, s ->
            val o = doc.fileKop.sects.getOrNull(i) ?: KopSect()
            if (s == o) return@forEachIndexed
            val si = p.sects.getOrNull(i)
            if (si == null) {
                // dokumen tanpa pengaturan bagian: dibuat, dengan ukuran halaman yang dipakai penyunting
                val pg = doc.page ?: PageSetup(11906, 16838, false, 1440, 1440, 1440, 1440)
                fun a(n: String, v: Any) = "${Fmt.q(w, n)}=\"$v\""
                val raw = "<${p.wq("sectPr")}><${p.wq("pgSz")} ${a("w", pg.w)} ${a("h", pg.h)}${if (pg.landscape) " " + a("orient", "landscape") else ""}/><${p.wq("pgMar")} ${a("top", pg.top)} ${a("right", pg.right)} " +
                    "${a("bottom", pg.bottom)} ${a("left", pg.left)} ${a("header", s.head)} ${a("footer", s.foot)} ${a("gutter", 0)}/></${p.wq("sectPr")}>"
                if (p.bodyEnd >= 0) p.before(p.bodyEnd).append(Fmt.sectWith(raw, o, s, w, nsR, kopRel))
                return@forEachIndexed
            }
            // ditulis ke tokennya langsung: pengaturan bagian berada di dalam w:pPr yang bisa ikut ditulis ulang
            val x = Fmt.sectWith(p.rangeRaw(si.start..si.end), o, s, w, nsR, kopRel)
            p.toks[si.start].raw = x
            for (k in si.start + 1..si.end) p.toks[k].raw = ""
        }
    }

    // ---- daftar isi

    /** Paragraf-paragraf daftar isi [t]; [old]: bentuk baris daftar aslinya dipertahankan; [open]: penutup field-nya sudah ada di paragraf sesudahnya. */
    private fun tocXml(t: EToc, old: Boolean, open: Boolean): String {
        val width = doc.page?.textWidth ?: 9026
        val r = p.wq("r"); val r0 = "<$r><${p.wq("rPr")}><${p.wq("noProof")}/></${p.wq("rPr")}>"
        fun fld(k: String) = "$r0<${p.wq("fldChar")} ${Fmt.q(w, "fldCharType")}=\"$k\"/></$r>"
        fun ins(s: String) = "$r0<${p.wq("instrText")} xml:space=\"preserve\">${XmlLite.esc(s)}</${p.wq("instrText")}></$r>"
        fun txt(s: String) = "$r0<${p.wq("t")} xml:space=\"preserve\">${XmlLite.esc(s)}</${p.wq("t")}></$r>"
        val tab = "$r0<${p.wq("tab")}/></$r>"
        val head = fld("begin") + ins(t.spec.instr) + fld("separate")
        val orig = if (!old) emptyList() else p.paras.filter { p.tocOf[it.id] == t.origin }
        val tpl = HashMap<Int, PInfo>()
        for (o in orig) Regex("toc ?(\\d)", RegexOption.IGNORE_CASE).find(doc.styles.name(o.direct.style))?.let { m -> tpl.putIfAbsent(m.groupValues[1].toInt(), o) }
        val sb = StringBuilder(); val gaps = doc.tocGaps(t.entries)
        t.entries.forEachIndexed { i, e ->
            val o = tpl[e.level]
            val st = o?.direct?.style ?: doc.styles.builtin("toc ${e.level}")
            usedStyles.add(st)
            val base = doc.styles.paraBase(st)
            val left = (o?.direct?.left ?: base.left ?: 0)
            val stops = ArrayList<TabStop>()
            if (e.num.isNotEmpty()) stops.add(TabStop(left + gaps[e.level], TabStop.LEFT))
            if (t.spec.pages) stops.add(TabStop(width, TabStop.RIGHT, t.spec.leader))
            val from = o?.direct ?: ParaFmt()
            val ppr = Fmt.pprWith(p.copyRange(o?.pPr), from, from.copy(style = st, tabs = stops.ifEmpty { null }, numId = null, ilvl = null), w)
            sb.append("<${p.wq("p")}>").append(ppr)
            if (i == 0) sb.append(head)
            if (e.place.isNotEmpty()) sb.append("<${p.wq("hyperlink")} ${Fmt.q(w, "anchor")}=\"${XmlLite.esc(e.place)}\" ${Fmt.q(w, "history")}=\"1\">")
            if (e.num.isNotEmpty()) sb.append(txt(e.num)).append(tab)
            sb.append(txt(e.title))
            if (t.spec.pages) {
                sb.append(tab)
                if (e.place.isNotEmpty()) sb.append(fld("begin")).append(ins(" PAGEREF ${e.place} \\h ")).append(fld("separate")).append(txt(e.page)).append(fld("end")) else sb.append(txt(e.page))
            }
            if (e.place.isNotEmpty()) sb.append("</${p.wq("hyperlink")}>")
            sb.append("</${p.wq("p")}>")
        }
        if (t.entries.isEmpty()) sb.append("<${p.wq("p")}>").append(head).append(txt("Belum ada judul di dokumen ini.")).append(if (open) "" else fld("end")).append("</${p.wq("p")}>")
        else if (!open) sb.append("<${p.wq("p")}>").append(fld("end")).append("</${p.wq("p")}>")
        return sb.toString()
    }

    /** Daftar isi baru beserta judulnya, dibungkus seperti buatan Word supaya tombol "Perbarui Tabel" muncul di sana. */
    private fun newTocXml(t: EToc, title: EPara?): String =
        "<${p.wq("sdt")}><${p.wq("sdtPr")}><${p.wq("docPartObj")}><${p.wq("docPartGallery")} ${Fmt.q(w, "val")}=\"Table of Contents\"/><${p.wq("docPartUnique")}/></${p.wq("docPartObj")}></${p.wq("sdtPr")}>" +
            "<${p.wq("sdtContent")}>${title?.let(::newParaXml) ?: ""}${tocXml(t, false, false)}</${p.wq("sdtContent")}></${p.wq("sdt")}>"

    private val anyNewToc by lazy { doc.tocs.any { it.origin < 0 } }

    /** Judul "Daftar Isi" baru tepat di atas daftar isi baru: ditulis di dalam pembungkus yang sama. */
    private fun titleOf(t: EToc): EPara? = (doc.body.getOrNull(doc.body.indexOf(t) - 1) as? EPara)?.takeIf { t.origin < 0 && it.origin < 0 && it.pf.outline == null && doc.styles.name(it.pf.style).equals("TOC Heading", true) }

    private fun <T> flush(items: List<T>, range: (T) -> IntRange?, xml: (T) -> String, fallback: Int) {
        var anchor = -1
        val pending = StringBuilder()
        for (it in items) {
            val r = range(it)
            if (r == null) { pending.append(xml(it)); continue }
            if (pending.isNotEmpty()) {
                if (anchor >= 0) p.after(anchor).append(pending) else p.before(r.first).append(pending)
                pending.setLength(0)
            }
            anchor = r.last
        }
        if (pending.isNotEmpty()) {
            if (anchor >= 0) p.after(anchor).append(pending) else if (fallback >= 0) p.before(fallback).append(pending)
        }
    }

    private fun blockXml(b: EBlock): String = when (b) {
        is EPara -> if (anyNewToc && (doc.body.getOrNull(doc.body.indexOf(b) + 1) as? EToc)?.let(::titleOf) === b) "" else newParaXml(b)
        is EToc -> newTocXml(b, titleOf(b))
        is ETable -> newTableXml(b)
        is EImage -> imageXml(b)
        is EBreak -> "<${p.wq("p")}>${revMark(b.ins, b.del)}${revOpen(b.ins, b.del)}$breakRun${revClose(b.ins, b.del)}</${p.wq("p")}>"
    }

    // ------------------------------- paragraf --------------------------------------------

    /** Bahan format untuk run baru: rPr mentah, gaya huruf, format langsung. [full] = rPr run itu apa adanya, dengan jejak perubahannya. */
    private class Tpl(val raw: String, val sid: String?, val direct: CharFmt, val full: String = raw) { val memo = HashMap<CharFmt, String>() }
    private val tpls = HashMap<Int, Tpl>()
    private fun tplRun(ri: Int): Tpl = tpls.getOrPut(ri) { p.runs[ri].let { Tpl(p.copyRange(it.rPr), it.rStyle, it.direct, p.rangeRaw(it.rPr)) } }

    // ---- perubahan terlacak

    private var revId = -1
    /** Id perubahan berikutnya: belum dipakai perubahan atau penanda lain di berkas ini. */
    private fun nextRev(): Int {
        if (revId < 0) { val q = Fmt.q(w, "id"); revId = p.toks.maxOf { t -> if (t.kind == XTok.TEXT || t.kind == XTok.END || !t.raw.contains(q)) 0 else XmlLite.attr(t.raw, q)?.toIntOrNull()?.takeIf { it in 0..1_000_000_000 } ?: 0 } }
        return ++revId
    }
    private fun revAttrs(r: Rev) = "${Fmt.q(w, "id")}=\"${nextRev()}\" ${Fmt.q(w, "author")}=\"${XmlLite.esc(r.author)}\"" + (r.date?.let { " ${Fmt.q(w, "date")}=\"${XmlLite.esc(it)}\"" } ?: "")
    private fun sameRev(a: CharFmt?, b: CharFmt?) = a?.ins == b?.ins && a?.del == b?.del
    /** Sedang menulis paragraf baru: teks pindahan yang terbawa ke sana berada di luar penanda rentangnya, jadi ditulis sebagai tambahan atau hapusan biasa. */
    private var loose = false
    private fun insTag(r: Rev) = p.wq(if (r.move != null && !loose) "moveTo" else "ins")
    private fun delTag(r: Rev) = p.wq(if (r.move != null && !loose) "moveFrom" else "del")
    private fun revOpen(i: Rev?, d: Rev?): String { if (d != null) p.mend = true; return (i?.let { "<${insTag(it)} ${revAttrs(it)}>" } ?: "") + (d?.let { "<${delTag(it)} ${revAttrs(it)}>" } ?: "") }
    private fun revClose(i: Rev?, d: Rev?) = (d?.let { "</${delTag(it)}>" } ?: "") + (i?.let { "</${insTag(it)}>" } ?: "")
    private fun markXml(i: Rev?, d: Rev?) = (i?.let { "<${insTag(it)} ${revAttrs(it)}/>" } ?: "") + (d?.let { "<${delTag(it)} ${revAttrs(it)}/>" } ?: "")
    private fun rowMark(i: Rev?, d: Rev?) = (i?.let { "<${p.wq("ins")} ${revAttrs(it)}/>" } ?: "") + (d?.let { "<${p.wq("del")} ${revAttrs(it)}/>" } ?: "")
    /** pPr [raw] milik [e] (berformat [now]) dengan tanda perubahan di akhir paragrafnya dan format sebelumnya. [had]: yang sudah tertulis di [raw]. */
    private fun revised(raw: String, e: EPara, had: PInfo?): String {
        val mark = if (e.markIns == had?.markIns && e.markDel == had?.markDel) null else markXml(e.markIns, e.markDel)
        val w0 = e.pfWas; val chg = if (w0 == had?.was) null else if (w0 == null) "" else
            "<${p.wq("pPrChange")} ${revAttrs(w0.rev)}>${w0.raw ?: RevXml.plain(Fmt.pprWith(RevXml.para(raw, "", "", w), e.pf, w0.old, w), w)}</${p.wq("pPrChange")}>"
        return if (mark == null && chg == null) raw else RevXml.para(raw, mark, chg, w)
    }

    /**
     * Pembungkus perubahan di paragraf ini dibongkar: hurufnya dibungkus lagi menurut tandanya sekarang oleh [editText], dan
     * isi yang bukan huruf (gambar, tanda field, rumus) dibungkus lagi sendiri-sendiri di sini.
     */
    private fun unwrap(pi: PInfo, e: EPara) {
        val pics = HashMap<Int, ImgRef>(); for (im in e.images) pics[im.runStart] = im
        val had = HashMap<Int, ImgRef>(); for (im in pi.images) had[im.runStart] = im
        val brk = pi.brkOne && (e.brkIns != pi.brkIns || e.brkDel != pi.brkDel)
        if (pi.wraps.isEmpty() && !brk && pics.all { (k, im) -> had[k].let { it == null || it.ins == im.ins && it.del == im.del } }) return
        // sisipan yang sudah menempel tepat sebelum pembungkusnya (mis. ganti halaman baru) tidak ikut hilang
        fun drop(i: Int) { p.before.remove(i)?.let { p.repl[i] = it.toString() + (p.repl[i] ?: "") }; p.del[i] = true }
        for (h in pi.wraps) if (h.end >= 0) { drop(h.start); drop(h.end); h.gone = true; if (h.cuts) p.mend = true }
        val texty = pi.atoms.mapTo(HashSet()) { p.runs[it.run].start }
        fun around(i: Int, z: Int): Pair<Rev?, Rev?> { var a: Rev? = null; var b: Rev? = null; for (h in pi.wraps) if (h.start < i && h.end > z) { if (h.cuts) b = h.rev else a = h.rev }; return a to b }
        var i = pi.start + 1
        while (i < pi.end) {
            val t = p.toks[i]; val l = XmlLite.local(t.name)
            if (t.kind == XTok.START && (t.name == Fmt.q(w, "r") || l == "oMath" || l == "oMathPara")) {
                val z = closeAt(i); val im = pics[i]
                val (a, b) = if (im != null) im.ins to im.del else if (pi.brkOne && pi.brks.any { it.tok in i..z }) e.brkIns to e.brkDel else around(i, z)
                if (i !in texty && (a != null || b != null) && !p.del[i]) { p.before(i).append(revOpen(a, b)); p.after(z).append(revClose(a, b)) }
                i = z + 1; continue
            }
            if (t.name == Fmt.q(w, "pPr") && t.kind == XTok.START) { i = closeAt(i) + 1; continue }
            i++
        }
    }
    /** Token penutup elemen yang dibuka di [i], menghitung elemen senama yang bersarang. */
    private fun closeAt(i: Int): Int { val n = p.toks[i].name; var d = 0; for (k in i until p.toks.size) if (p.toks[k].name == n) { if (p.toks[k].kind == XTok.START) d++ else if (p.toks[k].kind == XTok.END && --d == 0) return k }; return i }
    private fun tplPara(pi: PInfo?): Tpl = when {
        pi != null && pi.firstRun >= 0 -> tplRun(pi.firstRun)
        pi != null && pi.anyRun >= 0 -> tplRun(pi.anyRun)
        pi?.markRPr != null -> Fmt.parseRPr(p.toks, pi.markRPr, w).let { (d, s) -> Tpl(p.copyRange(pi.markRPr), s, d) }
        else -> Tpl("", null, CharFmt.EMPTY)
    }

    /**
     * rPr untuk huruf berformat [want] dengan bahan [t]. [had]: huruf acuannya dulu bagian dari tautan. Gaya huruf ikut
     * diperhitungkan: tautan baru memakai gaya "Hyperlink", tautan yang dilepas kehilangan gayanya, dan nilai "ikut
     * paragraf" ditulis tersurat bila gaya hurufnya menentukan lain.
     */
    private fun rpr(t: Tpl, had: Boolean, want: CharFmt, pf: ParaFmt): String {
        val x = want.was ?: return looks(t, had, want, pf)
        val old = x.raw ?: looks(t, had, x.old.copy(link = want.link), pf).ifEmpty { "<${p.wq("rPr")}/>" }
        return RevXml.run(looks(t, had, want, pf), "<${p.wq("rPrChange")} ${revAttrs(x.rev)}>$old</${p.wq("rPrChange")}>", w)
    }
    private fun looks(t: Tpl, had: Boolean, want: CharFmt, pf: ParaFmt): String {
        val linked = want.link != null
        val key = want.copy(link = if (linked) "+" else null, cm = if (had) HAD else null, note = null, fld = null, ins = null, del = null, was = null)
        return t.memo.getOrPut(key) {
            val hyper = doc.styles.isLinkStyle(t.sid)
            val sid = when {
                hyper && had && !linked -> null
                !hyper && !had && linked -> doc.styles.builtin("Hyperlink").let { l -> val s = doc.styles.charStyle(l); if (want.color == s.color && want.u == s.u) l else t.sid }
                else -> t.sid
            }
            sid?.let { usedStyles.add(it) }
            val s = doc.styles.charStyle(sid)
            val b = doc.styles.runBase(pf.style)
            fun <T> need(d: T?, s: T?, x: T?, b: T?): T? = if ((d ?: s) == x) d else if (x == null) (if (s == null) null else b) else if (x == s) null else x
            val d = t.direct
            val n = CharFmt(need(d.b, s.b, want.b, b.b), need(d.i, s.i, want.i, b.i), need(d.u, s.u, want.u, b.u), need(d.s, s.s, want.s, b.s),
                need(d.color, s.color, want.color, b.color), need(d.bg, s.bg, want.bg, b.bg), need(d.sz, s.sz, want.sz, b.sz), need(d.font, s.font, want.font, b.font), need(d.va, s.va, want.va, b.va))
            Fmt.rprWith(if (sid == t.sid) t.raw else Fmt.withStyle(t.raw, sid, w), d, n, w)
        }
    }

    private val emptyT = p.tOpen() + p.tClose()

    /** Run nomor catatan [ref], seukuran teks di sekitarnya. */
    private fun noteRun(ref: NoteRef, t: Tpl): String {
        val st = doc.styles.builtin(if (ref.end) "endnote reference" else "footnote reference").also { usedStyles.add(it) }
        val raw = Fmt.rprWith(Fmt.withStyle(t.raw, st, w), CharFmt(va = t.direct.va, u = t.direct.u), CharFmt.EMPTY, w)
        // tanda buatan sendiri (mis. "*") ditulis sesudahnya sebagai huruf biasa: tetap tidak ikut dinomori
        val own = if (doc.notes[ref]?.custom == true) "${Fmt.q(w, "customMarkFollows")}=\"1\" " else ""
        return "<${p.wq("r")}>$raw<${p.wq(if (ref.end) "endnoteReference" else "footnoteReference")} $own${Fmt.q(w, "id")}=\"${ref.id}\"/></${p.wq("r")}>"
    }

    /** Isi otomatis [instr] (nomor halaman, …) berbentuk huruf [raw]. */
    private fun fieldRuns(instr: String, raw: String): String {
        val d = DocField.of(instr) ?: return ""
        fun x(s: String) = "<${p.wq("r")}>$raw$s</${p.wq("r")}>"
        if (d.kind == DocField.Kind.GAP) return x("<${p.wq("ptab")} ${Fmt.q(w, "relativeTo")}=\"margin\" ${Fmt.q(w, "alignment")}=\"${listOf("left", "center", "right")[d.gapSide]}\" ${Fmt.q(w, "leader")}=\"${TabStop.leaderWord(d.gapLeader)}\"/>")
        fun c(k: String) = x("<${p.wq("fldChar")} ${Fmt.q(w, "fldCharType")}=\"$k\"/>")
        return c("begin") + x("<${p.wq("instrText")} xml:space=\"preserve\"> ${XmlLite.esc(d.instr)} </${p.wq("instrText")}>") + c("separate") +
            x("<${p.wq("t")} xml:space=\"preserve\">${XmlLite.esc(d.label(PageCtx(1, name = "Dokumen")))}</${p.wq("t")}>") + c("end")
    }

    /** Run-run baru untuk huruf [from]..<[to] paragraf [e], lengkap dengan tautan, komentar, dan nomor catatannya. */
    private fun runsXml(e: EPara, from: Int, to: Int, t: Tpl, had: Boolean, mk: Marks?): String {
        val sb = StringBuilder()
        fun f(j: Int) = e.fmts.getOrElse(j) { CharFmt.EMPTY }
        var link: String? = null
        var rv: CharFmt? = null
        var k = from
        while (k < to) {
            val g = f(k)
            if (rv != null && (g.link != link || !sameRev(g, rv))) { sb.append(revClose(rv.ins, rv.del)); rv = null }
            if (g.link != link) { if (link != null) sb.append(linkClose(false)); link = g.link; if (link != null) sb.append(linkOpen(link, false)) }
            if (rv == null && (g.ins != null || g.del != null)) { sb.append(revOpen(g.ins, g.del)); rv = g }
            mk?.pre?.get(k)?.let { sb.append(it) }
            var j = k + 1
            if (e.text[k] == NOTE_CHAR) { g.note?.let { sb.append(noteRun(it, t)) } ?: g.fld?.let { sb.append(fieldRuns(it, rpr(t, had, g, e.pf))) } }
            else {
                while (j < to && e.text[j] != NOTE_CHAR && f(j) == g && mk?.pre?.containsKey(j) != true && mk?.post?.containsKey(j - 1) != true) j++
                sb.append("<${p.wq("r")}>").append(rpr(t, had, g, e.pf)).append(p.tOpen())
                for (c in e.text.substring(k, j)) sb.append(p.charXml(c))
                sb.append(p.tClose()).append("</${p.wq("r")}>")
            }
            mk?.post?.get(j - 1)?.let { sb.append(it) }
            k = j
        }
        if (rv != null) sb.append(revClose(rv.ins, rv.del))
        if (link != null) sb.append(linkClose(false))
        return sb.toString()
    }

    /** pPr paragraf baru yang isinya hanya perubahan terlacak itu sendiri. */
    private fun revMark(i: Rev?, d: Rev?, inner: String = "") = if (i == null && d == null && inner.isEmpty()) "" else "<${p.wq("pPr")}>$inner${if (i == null && d == null) "" else "<${p.wq("rPr")}>${markXml(i, d)}</${p.wq("rPr")}>"}</${p.wq("pPr")}>"
    /** Ganti halaman milik [e], dengan tanda perubahannya. */
    private fun breakOf(e: EPara) = revOpen(e.brkIns, e.brkDel) + breakRun + revClose(e.brkIns, e.brkDel)
    private val breakRun = "<${p.wq("r")}><${p.wq("br")} ${Fmt.q(w, "type")}=\"page\"/></${p.wq("r")}>"

    private fun newParaXml(e: EPara): String { loose = true; try { return freshPara(e) } finally { loose = false } }
    private fun freshPara(e: EPara): String {
        val tpl = p.paras.getOrNull(e.tpl)
        val pPr = revised(Fmt.pprWith(p.copyRange(tpl?.pPr), tpl?.direct ?: ParaFmt(), e.pf, w), e, null)
        val br = if (e.pageBreak || e.breakAfter) breakOf(e) else ""
        val mk = marksOf[e]
        return "<${p.wq("p")}>$pPr${mk?.head ?: ""}${if (e.pageBreak) br else ""}${runsXml(e, 0, e.text.length, tplPara(tpl), false, mk)}${if (e.breakAfter) br else ""}${mk?.tail ?: ""}</${p.wq("p")}>"
    }

    // ---- tautan

    private val nsR = p.toks.firstOrNull { it.kind == XTok.START }?.let { Regex("xmlns:([A-Za-z0-9_.-]+)\\s*=\\s*[\"']" + Regex.escape(AnnoXml.NS_R) + "[\"']").find(it.raw)?.groupValues?.get(1) }

    /** Pembuka tautan; [field] = bentuk field, untuk teks di dalam perubahan yang dilacak (di sana w:hyperlink tidak sah). */
    private fun linkOpen(url: String, field: Boolean): String {
        val r = p.wq("r")
        return when {
            field -> "<$r><${p.wq("fldChar")} ${Fmt.q(w, "fldCharType")}=\"begin\"/></$r><$r><${p.wq("instrText")} xml:space=\"preserve\">${XmlLite.esc(DocLinks.toField(url))}</${p.wq("instrText")}></$r>" +
                "<$r><${p.wq("fldChar")} ${Fmt.q(w, "fldCharType")}=\"separate\"/></$r>"
            url.startsWith("#") -> "<${p.wq("hyperlink")} ${Fmt.q(w, "anchor")}=\"${XmlLite.esc(url.drop(1))}\" ${Fmt.q(w, "history")}=\"1\">"
            else -> "<${p.wq("hyperlink")}${if (nsR == null) " xmlns:r=\"${AnnoXml.NS_R}\"" else ""} ${nsR ?: "r"}:id=\"${parts.linkId(url)}\" ${Fmt.q(w, "history")}=\"1\">"
        }
    }
    private fun linkClose(field: Boolean) = if (field) "<${p.wq("r")}><${p.wq("fldChar")} ${Fmt.q(w, "fldCharType")}=\"end\"/></${p.wq("r")}>" else "</${p.wq("hyperlink")}>"

    /** Hapus elemen tanpa isi yang dibuka di token [i] (`<a/>` atau `<a></a>`). */
    private fun dropElem(i: Int) {
        p.del[i] = true
        if (p.toks[i].kind != XTok.START) return
        var k = i + 1
        while (k < p.toks.size) { p.del[k] = true; if (p.toks[k].kind == XTok.END && p.toks[k].name == p.toks[i].name) break; k++ }
    }

    /** Buang run [ri] bila isinya tinggal rPr. */
    private fun tidyRun(ri: Int) {
        val r = p.runs.getOrNull(ri) ?: return
        for (k in r.start + 1 until r.end) if (!p.del[k] && r.rPr?.contains(k) != true && !(p.toks[k].kind == XTok.TEXT && p.toks[k].raw.isBlank())) return
        p.delRange(r.start..r.end)
    }

    /** Run terdalam yang memuat token [tok]; -1 = di luar run. */
    private fun runOf(tok: Int): Int {
        var lo = 0; var hi = p.runs.lastIndex; var best = -1
        while (lo <= hi) { val m = (lo + hi) ushr 1; if (p.runs[m].start <= tok) { best = m; lo = m + 1 } else hi = m - 1 }
        while (best >= 0 && p.runs[best].end < tok) best--
        return best
    }

    /** Terapkan keputusan untuk pembungkus [h]: tujuan baru, atau dibongkar (isinya tetap). */
    private fun settle(h: LinkAt) {
        if (h.gone) {
            if (h.kind == LinkAt.FIELD) {
                val runs = LinkedHashSet<Int>()
                for (i in listOf(h.start, h.sep, h.end)) { runs.add(runOf(i)); dropElem(i) }
                for (i in h.instr) { runs.add(runOf(i)); for (k in i - 1..i + 1) p.del[k] = true }
                runs.forEach(::tidyRun)
            } else { p.del[h.start] = true; p.del[h.end] = true }
            return
        }
        val url = h.now
        if (url == null || url == h.url) return
        val t = p.toks[h.start]
        when (h.kind) {
            LinkAt.FIELD -> h.instr.forEachIndexed { k, i -> p.toks[i].raw = if (k == 0) XmlLite.esc(DocLinks.toField(url)) else "" }
            LinkAt.SIMPLE -> t.raw = XmlLite.tag(t.name, XmlLite.attrs(t.raw).also { it[Fmt.q(w, "instr")] = XmlLite.esc(DocLinks.toField(url)) }, false)
            else -> {
                val a = XmlLite.attrs(t.raw)
                val rk = a.keys.firstOrNull { it != Fmt.q(w, "id") && XmlLite.local(it) == "id" } ?: "${nsR ?: "r"}:id"
                a.remove(rk); a.remove(Fmt.q(w, "anchor")); a.remove(Fmt.q(w, "docLocation"))
                // keterangan melayang yang memuat alamat lama akan menyesatkan
                val tip = a[Fmt.q(w, "tooltip")]?.let { XmlLite.decode(it) }
                if (tip != null && h.url != null && tip.contains(h.url)) a.remove(Fmt.q(w, "tooltip"))
                val n = LinkedHashMap<String, String>()
                if (url.startsWith("#")) n[Fmt.q(w, "anchor")] = XmlLite.esc(url.drop(1))
                else { if (nsR == null && "xmlns:r" !in a) n["xmlns:r"] = AnnoXml.NS_R; n[rk] = parts.linkId(url) }
                n.putAll(a)
                t.raw = XmlLite.tag(t.name, n, false)
            }
        }
    }

    /** Field yang sebagian tandanya terhapus bersama paragrafnya (mis. baris pertama daftar isi): sisanya ikut dibuang, hasilnya tetap teks. */
    private val heldEnds = HashSet<Int>()
    private fun mendFields() {
        for (f in p.fields) {
            if (f.ends[2] in heldEnds) continue
            val a = f.ends.filter { it >= 0 }
            if (a.none { p.del[it] } || a.all { p.del[it] }) continue
            val runs = LinkedHashSet<Int>()
            for (i in a) if (!p.del[i]) { runs.add(runOf(i)); dropElem(i) }
            for (i in f.instr) if (!p.del[i]) { runs.add(runOf(i)); for (k in i - 1..i + 1) p.del[k] = true }
            runs.forEach(::tidyRun)
        }
    }

    /** Paragraf yang harus ditulis ulang karena tautan lintas paragrafnya dibongkar. */
    private val relink = HashSet<Int>()

    /** Tautan (field) yang membentang beberapa paragraf diputuskan bersama, sebelum paragrafnya disunting satu per satu. */
    private fun planWideLinks() {
        val wide = p.links.filter { it.paras.size > 1 }
        if (wide.isEmpty()) return
        val model = HashMap<Int, EPara>()
        for (e in doc.allParas()) if (e.origin >= 0) model[e.origin] = e
        for (h in wide) {
            val want = HashSet<String?>()
            if (p.del[h.start] || p.del[h.sep] || p.del[h.end]) want.addAll(listOf(null, "")) // sebagian field ikut terhapus: dibungkus ulang
            for (id in h.paras) {
                val e = model[id] ?: continue
                val map = alignOf(p.paras[id], e).oldToNew
                for (s in p.paras[id].segs) if (s.link === h) for (k in s.from until s.to) if (map[k] >= 0) want.add(e.fmts[map[k]].link)
            }
            val u = want.singleOrNull()
            if (want.size == 1 && u == h.url) continue
            if (u != null) h.now = u else { h.gone = true; h.now = null; relink.addAll(h.paras) }
            settle(h)
        }
    }

    // ---- penyelarasan teks lama -> baru

    private val aligned = java.util.IdentityHashMap<EPara, TextDiff.Result>()

    private fun alignOf(pi: PInfo, e: EPara): TextDiff.Result = aligned.getOrPut(e) { align(pi.text.toString(), pi.tags, e.text, e.fmts) }

    /** [TextDiff.align] yang membedakan nomor catatan & isi otomatis satu dengan lainnya (semuanya huruf yang sama di dalam teks). */
    private fun align(ot: String, on: List<Pair<Int, Any>>, nt: String, nf: Array<CharFmt>): TextDiff.Result {
        if (on.isEmpty() && nt.indexOf(NOTE_CHAR) < 0) return TextDiff.align(ot, nt)
        val ids = HashMap<Any, Char>()
        fun key(r: Any) = ids.getOrPut(r) { (0xE000 + ids.size % 0x1900).toChar() }
        fun tag(f: CharFmt?): Any? = f?.note ?: f?.fld
        val a = ot.toCharArray(); val an = arrayOfNulls<Any>(a.size)
        for ((k, r) in on) { a[k] = key(r); an[k] = r }
        val b = nt.toCharArray()
        for (j in b.indices) tag(nf.getOrNull(j))?.let { b[j] = key(it) }
        val r = TextDiff.align(String(a), String(b))
        // huruf biasa yang kebetulan sama dengan kunci: pasangannya dilepas (dihapus + disisipkan)
        var ok = true
        for (k in a.indices) { val j = r.oldToNew[k]; if (j >= 0 && tag(nf.getOrNull(j)) != an[k]) { r.oldToNew[k] = -1; ok = false } }
        if (ok) return r
        val taken = BooleanArray(b.size); val ins = ArrayList<TextDiff.Ins>()
        for (j in r.oldToNew) if (j >= 0) taken[j] = true
        var at = 0; var j = 0
        for (k in 0..a.size) {
            val stop = if (k == a.size) b.size else r.oldToNew[k]
            if (stop < 0) continue
            if (j < stop) ins.add(TextDiff.Ins(at, j, stop))
            j = stop + 1; at = k + 1
        }
        return TextDiff.Result(r.oldToNew, ins)
    }

    // ---- komentar & penanda

    /** Buang penanda komentar [ids] dari isi dokumen. */
    private fun dropComments(ids: Set<Int>) {
        if (ids.isEmpty()) return
        for (i in p.toks.indices) {
            val t = p.toks[i]
            if (p.del[i] || t.kind == XTok.TEXT || t.kind == XTok.END || !t.name.contains("comment")) continue
            val l = XmlLite.local(t.name)
            if (l != "commentRangeStart" && l != "commentRangeEnd" && l != "commentReference" || XmlLite.attr(t.raw, Fmt.q(w, "id"))?.toIntOrNull() !in ids) continue
            dropElem(i)
            if (l == "commentReference") tidyRun(runOf(i))
        }
    }

    private fun startXml(ids: List<Int>) = ids.joinToString("") { "<${p.wq("commentRangeStart")} ${Fmt.q(w, "id")}=\"$it\"/>" }
    private fun endXml(ids: List<Int>, range: Boolean = true): String {
        val st = doc.styles.builtin("annotation reference").also { usedStyles.add(it) }
        val r = p.wq("r")
        return ids.joinToString("") { id ->
            (if (range) "<${p.wq("commentRangeEnd")} ${Fmt.q(w, "id")}=\"$id\"/>" else "") +
                "<$r><${p.wq("rPr")}><${p.wq("rStyle")} ${Fmt.q(w, "val")}=\"${XmlLite.esc(st)}\"/></${p.wq("rPr")}><${p.wq("commentReference")} ${Fmt.q(w, "id")}=\"$id\"/></$r>"
        }
    }

    /**
     * Penanda komentar. Yang asli dibiarkan selama masih mengapit huruf yang sama; selain itu (ujungnya terhapus,
     * paragrafnya digabung, teks ditambah tepat di tepinya) penanda satu percakapan ditulis ulang di tempat barunya.
     */
    private fun planComments() {
        val live = doc.liveComments()
        dropComments(doc.fileComments - live.mapTo(HashSet()) { it.id })
        if (live.isEmpty()) return
        class Cov(val fp: Int, val fj: Int) { var lp = fp; var lj = fj }
        val ps = doc.allParas()
        val cov = HashMap<Int, Cov>()
        val point = HashMap<Int, EPara>()
        for ((x, e) in ps.withIndex()) {
            e.points.forEach { point.putIfAbsent(it, e) }
            if (e.anno().cms.isEmpty()) continue
            for (j in e.fmts.indices) e.fmts[j].cm?.forEach { id -> cov.getOrPut(id) { Cov(x, j) }.let { it.lp = x; it.lj = j } }
        }
        val back = java.util.IdentityHashMap<EPara, IntArray>()
        /** Token huruf asli di posisi [j]; -1 = huruf baru. */
        fun tok(e: EPara, j: Int): Int {
            val pi = p.paras.getOrNull(e.origin) ?: return -1
            val k = back.getOrPut(e) { IntArray(e.text.length) { -1 }.also { b -> alignOf(pi, e).oldToNew.forEachIndexed { k, n -> if (n >= 0) b[n] = k } } }[j]
            return if (k < 0) -1 else pi.atoms[k].tok
        }
        val redo = HashSet<Int>()
        val write = ArrayList<() -> Unit>()
        for (root in live) if (root.parent < 0) {
            val kids = live.filter { it.parent == root.id }.map { it.id }
            val all = listOf(root.id) + kids
            val m = p.cmAt[root.id]
            val c = cov[root.id]
            val here = point[root.id]
            var ok = m != null && m.ref >= 0 && !p.del[m.ref]
            if (c != null) {
                if (ok) {
                    var bx = c.fp; var bj = c.fj - 1
                    while (bj < 0 && bx > 0) { bx--; bj = ps[bx].text.length - 1 }
                    var ax = c.lp; var aj = c.lj + 1
                    while (ax < ps.size && aj >= ps[ax].text.length) { ax++; aj = 0 }
                    ok = m!!.start >= 0 && m.end >= 0 && !p.del[m.start] && !p.del[m.end] && tok(ps[c.fp], c.fj) > m.start && tok(ps[c.lp], c.lj).let { it >= 0 && it < m.end } &&
                        (bj < 0 || tok(ps[bx], bj).let { it >= 0 && it < m.start }) && (ax >= ps.size || tok(ps[ax], aj) > m.end)
                }
                if (!ok) { redo.addAll(all); write.add { marks(ps[c.fp]).pre.getOrPut(c.fj) { StringBuilder() }.append(startXml(all)); marks(ps[c.lp]).post.getOrPut(c.lj) { StringBuilder() }.append(endXml(all)) } }
            } else if (here != null) {
                ok = ok && m!!.para == here.origin
                if (!ok) { redo.addAll(all); write.add { marks(here).tail.append(startXml(all)).append(endXml(all)) } }
            }
            // balasan baru menempel di penanda percakapannya yang tetap ada
            if (ok) {
                val add = kids.filter { p.cmAt[it]?.ref.let { r -> r == null || r < 0 } }
                if (add.isEmpty()) continue
                var last = m!!.run
                for (id in kids) p.cmAt[id]?.run?.let { if (it >= 0 && (last < 0 || p.runs[it].end > p.runs[last].end)) last = it }
                val range = m.start >= 0 && m.end >= 0
                if (range) p.after(m.start).append(startXml(add))
                if (last >= 0) p.after(p.runs[last].end).append(endXml(add, range))
            }
        }
        dropComments(redo)
        write.forEach { it() }
    }

    /** Penanda tujuan tautan yang belum ada di berkas (dibuat pengguna, atau pindah karena paragrafnya digabung). */
    private fun planPlaces() {
        val done = HashSet<String>()
        val home = HashMap<String, Int>(); for (q in p.paras) for (n in q.marks) home.putIfAbsent(n, q.id)
        for (e in doc.allParas()) for (n in e.marks) {
            val t = p.markTok[n]
            if (!done.add(n)) continue
            if (t != null && !p.del[t]) {
                val h = home[n]
                if (h == null || h == e.origin) continue
                // teksnya pindah ke paragraf lain (Enter di awal judul): penandanya ikut, bukan tertinggal di baris kosongnya
                dropElem(t)
            }
            // sisa penutup penanda lama yang pembukanya ikut terhapus
            if (t != null) XmlLite.attr(p.toks[t].raw, Fmt.q(w, "id"))?.let { old ->
                for (i in t until p.toks.size) if (!p.del[i] && XmlLite.local(p.toks[i].name) == "bookmarkEnd" && p.toks[i].kind != XTok.END && XmlLite.attr(p.toks[i].raw, Fmt.q(w, "id")) == old) { dropElem(i); break }
            }
            val id = ++p.markId
            marks(e).head.append("<${p.wq("bookmarkStart")} ${Fmt.q(w, "id")}=\"$id\" ${Fmt.q(w, "name")}=\"${XmlLite.esc(n)}\"/>")
            marks(e).tail.append("<${p.wq("bookmarkEnd")} ${Fmt.q(w, "id")}=\"$id\"/>")
        }
    }

    // ---- sunting paragraf asli

    /** XML tepat sebelum token [i], juga bila token itu sudah dihapus. */
    private fun put(i: Int, xml: CharSequence) { if (p.del[i]) p.repl[i] = (p.repl[i] ?: "") + xml else p.before(i).append(xml) }

    private fun editPara(pi: PInfo, e: EPara) {
        // ganti halaman yang dihapus di editor
        if (pi.brks.isNotEmpty()) for (b in (if (e.pageBreak) emptyList() else pi.leadBrks) + (if (e.breakAfter) emptyList() else pi.tailBrks)) { dropElem(b.tok); tidyRun(runOf(b.tok)) }
        // ganti halaman yang ikut paragraf lain ketika digabung
        var lead = e.pageBreak && pi.leadBrks.isEmpty(); var tail = e.breakAfter && pi.tailBrks.isEmpty()
        // ganti halamannya ditandai (atau tandanya diputuskan): yang serumah dengan huruf ditulis sebagai run sendiri
        val brkChanged = pi.brkOne && (e.brkIns != pi.brkIns || e.brkDel != pi.brkDel)
        if (brkChanged && pi.brks.any { b -> runOf(b.tok).let { r -> pi.atoms.any { it.run == r } } }) { for (b in pi.brks) { dropElem(b.tok); tidyRun(runOf(b.tok)) }; lead = e.pageBreak; tail = e.breakAfter }
        if ((lead || tail) && pi.emptyTag) { val t = p.toks[pi.start]; t.raw = newParaXml(e); return }
        if (lead) put((pi.pPr?.last ?: pi.start) + 1, breakOf(e))
        val mk = marksOf[e]
        val origFmts = p.fmtsOf(pi)
        val pfChanged = e.pf != pi.direct
        val textChanged = !pi.text.contentEquals(e.text) || !origFmts.contentEquals(e.fmts) || pi.id in relink
        val revChanged = e.markIns != pi.markIns || e.markDel != pi.markDel || e.pfWas != pi.was
        // gambar yang hilang juga: pembungkus perubahannya tidak boleh tertinggal kosong
        val picChanged = pi.images.any { o -> e.images.firstOrNull { it.runStart == o.runStart }.let { if (it == null) o.ins != null || o.del != null else it.ins != o.ins || it.del != o.del } }
        if (!pfChanged && !revChanged && !picChanged && !textChanged && !brkChanged && mk == null) { if (tail) p.before(pi.end).append(breakOf(e)); return }

        if (pi.emptyTag) {
            val t = p.toks[pi.start]
            t.raw = t.raw.removeSuffix("/>").trimEnd() + ">" + revised(Fmt.pprWith("", ParaFmt(), e.pf, w), e, null) + (mk?.head ?: "") +
                runsXml(e, 0, e.text.length, Tpl("", null, CharFmt.EMPTY), false, mk) + (mk?.tail ?: "") + "</${t.name}>"
            return
        }
        if (pfChanged || revChanged) {
            val newPPr = revised(Fmt.pprWith(p.rangeRaw(pi.pPr), pi.direct, e.pf, w), e, pi)
            val r = pi.pPr
            if (r != null) p.replRange(r, newPPr) else if (newPPr.isNotEmpty()) p.after(pi.start).append(newPPr)
        }
        if (textChanged || picChanged || brkChanged || mk != null && (mk.pre.isNotEmpty() || mk.post.isNotEmpty())) {
            unwrap(pi, e)
            if (pi.atoms.isNotEmpty()) editText(pi, e, origFmts, mk)
            else if (e.text.isNotEmpty()) p.before(pi.end).append(runsXml(e, 0, e.text.length, tplPara(pi), false, mk))
        }
        if (mk != null) {
            if (mk.head.isNotEmpty()) put((pi.pPr?.last ?: pi.start) + 1, mk.head)
            if (mk.tail.isNotEmpty()) p.before(pi.end).append(mk.tail)
        }
        if (tail) p.before(pi.end).append(breakOf(e))
    }

    private fun editText(pi: PInfo, e: EPara, of: Array<CharFmt>, mk: Marks?) {
        val d = alignOf(pi, e)
        val n = pi.atoms.size; val m = e.text.length
        val fa = arrayOfNulls<FldAt>(n); for ((k, x) in pi.flds) fa[k] = x
        fun f(j: Int) = e.fmts.getOrElse(j) { CharFmt.EMPTY }

        // 1. Pembungkus tautan asli: tetap, ganti tujuan, atau dibongkar
        val lk = arrayOfNulls<LinkAt>(n)
        for (s in pi.segs) if (s.link != null) for (k in s.from until s.to) lk[k] = s.link
        for (h in pi.segs.mapNotNullTo(LinkedHashSet()) { it.link }) {
            if (h.paras.size > 1) continue
            // tautan rusak (alamatnya tidak ada di berkas): dibuka hanya bila tautan baru dibuat di paragraf ini
            if (h.url == null) { if (e.fmts.any { it.link != null }) { h.gone = true; settle(h) }; continue }
            val from = lk.indexOf(h); val to = lk.lastIndexOf(h) + 1
            val want = HashSet<String?>()
            for (k in from until to) d.oldToNew[k].let { if (it >= 0) want.add(f(it).link) }
            for (x in d.inserts) if (x.at in from + 1 until to) for (j in x.from until x.to) want.add(f(j).link)
            // seluruh teksnya diganti: penggantinya di tepi tetap di dalam tautan bila memang bertujuan sama
            if (want.isEmpty()) want.add(if (d.inserts.any { x -> (x.at == from || x.at == to) && (x.from until x.to).any { h.url != null && f(it).link == h.url } }) h.url else null)
            val u = want.singleOrNull()
            if (want.size == 1 && u == h.url) continue
            h.now = u; h.gone = u == null
            settle(h)
        }
        fun wrap(k: Int): LinkAt? = lk.getOrNull(k)?.takeIf { !it.gone && it.now != null }

        // 2. Tempat tiap sisipan: di run huruf sebelah kiri/kanannya, atau di luar pembungkus tautan yang berbeda tujuan
        val host = IntArray(m) { -1 }
        for (k in 0 until n) d.oldToNew[k].let { if (it >= 0) host[it] = k }
        val left = HashMap<Int, ArrayList<IntRange>>(); val right = HashMap<Int, ArrayList<IntRange>>()
        fun at(from: Int, to: Int, k: Int, after: Boolean) {
            if (from >= to) return
            (if (after) right else left).getOrPut(k) { ArrayList() }.add(from until to)
            for (j in from until to) host[j] = k
        }
        for (x in d.inserts) {
            val l = x.at - 1; val r = x.at
            val wl = wrap(l); val wr = wrap(r)
            if (wl === wr) {
                when {
                    l >= 0 && d.oldToNew[l] < 0 -> at(x.from, x.to, l, true)
                    r < n && d.oldToNew[r] < 0 -> at(x.from, x.to, r, false)
                    l >= 0 -> at(x.from, x.to, l, true)
                    else -> at(x.from, x.to, 0, false)
                }
                continue
            }
            var a = x.from; var b = x.to
            if (wl != null) while (a < b && f(a).link == wl.now) a++
            if (wr != null) while (b > a && f(b - 1).link == wr.now) b--
            at(x.from, a, l, true)
            if (a < b) when {
                wl == null && l >= 0 -> at(a, b, l, true)
                wr == null && r < n -> at(a, b, r, false)
                else -> {
                    val near = if (wl != null) l else r
                    val xml = runsXml(e, a, b, tplRun(pi.atoms[near].run), true, mk)
                    val h = (wl ?: wr)!!
                    if (wl != null) p.after(if (h.kind == LinkAt.FIELD) p.runs[runOf(h.end)].end else h.end).append(xml)
                    else p.before(if (h.kind == LinkAt.FIELD) p.runs[runOf(h.start)].start else h.start).append(xml)
                }
            }
            at(b, x.to, r, false)
        }

        // 3. Tautan baru membungkus run-run bersaudara yang berurutan
        val pre = arrayOfNulls<String>(m); val post = arrayOfNulls<String>(m)
        fun run(j: Int) = pi.atoms[host[j]].run
        var j = 0
        while (j < m) {
            val u = f(j).link
            if (u == null || host[j] < 0 || wrap(host[j]) != null) { j++; continue }
            val par = parentOf(run(j))
            var x = j + 1
            while (x < m && f(x).link == u && host[x] >= 0 && wrap(host[x]) == null && (run(x) == run(x - 1) || parentOf(run(x)) == par && joined(run(x - 1), run(x)))) x++
            when (XmlLite.local(p.toks.getOrNull(par)?.name.orEmpty())) {
                "p", "sdtContent", "smartTag", "customXml", "fldSimple", "dir", "bdo" -> { pre[j] = linkOpen(u, false); post[x - 1] = linkClose(false) }
                "ins", "moveTo" -> { pre[j] = linkOpen(u, true); post[x - 1] = linkClose(true) }
            }
            j = x
        }
        // 3b. Perubahan terlacak membungkus run-run bersaudara yang berurutan, di dalam tautannya
        j = 0
        while (j < m) {
            val g = f(j)
            if (g.ins == null && g.del == null || host[j] < 0) { j++; continue }
            val par = parentOf(run(j))
            var x = j + 1
            while (x < m && sameRev(f(x), g) && host[x] >= 0 && pre[x] == null && post[x - 1] == null && (run(x) == run(x - 1) || parentOf(run(x)) == par && beside(run(x - 1), run(x)))) x++
            pre[j] = (pre[j] ?: "") + revOpen(g.ins, g.del); post[x - 1] = revClose(g.ins, g.del) + (post[x - 1] ?: "")
            j = x
        }
        if (mk != null) for (k in 0 until m) if (host[k] >= 0) {
            mk.pre[k]?.let { pre[k] = it.toString() + (pre[k] ?: "") }
            mk.post[k]?.let { post[k] = (post[k] ?: "") + it }
        }

        // Penanda di awal/akhir run ditulis di luar run-nya, bukan memecahnya
        if (pre.any { it != null } || post.any { it != null }) {
            val first = LinkedHashMap<Int, Int>(); val last = LinkedHashMap<Int, Int>()
            fun seen(x: Int) { if (fa[host[x]] != null) return; val r = run(x); first.putIfAbsent(r, x); last[r] = x }
            for (k in 0 until n) { left[k]?.forEach { it.forEach(::seen) }; d.oldToNew[k].let { if (it >= 0) seen(it) }; right[k]?.forEach { it.forEach(::seen) } }
            val all = HashSet<Int>(); val live = HashSet<Int>()
            pi.atoms.forEachIndexed { k, a -> all.add(a.tok); if (d.oldToNew[k] >= 0) live.add(a.tok) }
            // isi lain di run yang sama (gambar) tetap ikut bila tanda perubahannya memang untuk seluruh run itu
            fun whole(r: Int, x: Int): Boolean { val o = pi.atoms.indexOfFirst { it.run == r }; return o >= 0 && (f(x).ins != null || f(x).del != null) && sameRev(of[o], f(x)) && sameRev(f(first[r]!!), f(last[r]!!)) }
            for ((r, x) in first) if (pre[x] != null && (whole(r, x) || bare(r, p.runs[r].start + 1, pi.atoms[host[x]].tok, all, live))) { p.before(p.runs[r].start).append(pre[x]); pre[x] = null }
            for ((r, x) in last) if (post[x] != null && (whole(r, x) || bare(r, pi.atoms[host[x]].tok + 1, p.runs[r].end, all, live))) { p.after(p.runs[r].end).append(post[x]); post[x] = null }
        }

        // Run yang semua hurufnya berganti format dengan cara yang sama: rPr-nya yang diganti, tanpa memecahnya. Run yang juga
        // memuat isi otomatis (nomor halaman) tidak ikut: bentuk isi otomatis itu bisa berbeda.
        val whole = HashMap<Int, CharFmt>(); val shared = (0 until n).filter { fa[it] != null }.mapTo(HashSet()) { pi.atoms[it].run }
        fun same(a: CharFmt, b: CharFmt) = a.sameLook(b) && a.was == b.was && (a.link == null) == (b.link == null)
        for ((r, ks) in (0 until n).filter { d.oldToNew[it] >= 0 && pi.atoms[it].run !in shared }.groupBy { pi.atoms[it].run }) {
            val x = f(d.oldToNew[ks[0]]); val o = of[ks[0]]
            if (same(x, o) || ks.any { !same(f(d.oldToNew[it]), x) || (of[it].link == null) != (o.link == null) }) continue
            val t = tplRun(r); val raw = rpr(t, o.link != null, x, e.pf); if (raw == t.full) continue
            val run = p.runs[r]; val at = run.rPr
            if (at != null) p.replRange(at, raw) else if (raw.isNotEmpty()) p.after(run.start).insert(0, raw)
            run.now = raw; tpls[r] = Tpl(t.raw, t.sid, t.direct, raw); whole[r] = x
        }
        /** rPr pengganti untuk huruf berformat [want] di run [r]; null = sama dengan run-nya. */
        fun over(r: Int, had: Boolean, want: CharFmt): String? { whole[r]?.let { if (same(it, want)) return null }; val t = tplRun(r); return rpr(t, had, want, e.pf).takeIf { it != t.full } }

        // 4. Tulis. Isi otomatis yang dihapus atau berganti bentuk huruf dibuang dulu dari tokennya; yang berganti ditulis ulang.
        val again = BooleanArray(n)
        for (k in 0 until n) fa[k]?.let { x ->
            val j1 = d.oldToNew[k]
            if (j1 < 0) dropField(x) else if ((x.start != x.end || DocField.of(x.instr)?.kind != DocField.Kind.GAP) && (!f(j1).sameLook(of[k]) || (f(j1).link == null) != (of[k].link == null))) { dropField(x); again[k] = true }
        }
        fun insert(r: IntRange, k: Int, after: Boolean) {
            val a = pi.atoms[k]
            val t = tplRun(a.run); val had = of[k].link != null
            fa[k]?.let { fx ->
                val sb = StringBuilder(); var x = r.first
                while (x <= r.last) {
                    pre[x]?.let { sb.append(it) }
                    val g = f(x); var y = x + 1
                    if (e.text[x] == NOTE_CHAR) { g.note?.let { sb.append(noteRun(it, t)) } ?: g.fld?.let { sb.append(fieldRuns(it, rpr(t, had, g, e.pf))) } }
                    else {
                        while (y <= r.last && e.text[y] != NOTE_CHAR && f(y) == g && pre[y] == null && post[y - 1] == null) y++
                        sb.append("<${p.wq("r")}>").append(rpr(t, had, g, e.pf)).append(p.tOpen())
                        for (c in e.text.substring(x, y)) sb.append(p.charXml(c))
                        sb.append(p.tClose()).append("</${p.wq("r")}>")
                    }
                    post[y - 1]?.let { sb.append(it) }
                    x = y
                }
                beside(fx, after, sb.toString().replace(emptyT, ""), t.raw); return
            }
            val seq = ArrayList<Parsed.Em>(r.last - r.first + 3)
            for (x in r) {
                pre[x]?.let { seq.add(Parsed.Em(' ', null, it)) }
                if (e.text[x] == NOTE_CHAR) { f(x).note?.let { seq.add(Parsed.Em(' ', null, noteRun(it, t))) } ?: f(x).fld?.let { seq.add(Parsed.Em(' ', null, fieldRuns(it, rpr(t, had, f(x), e.pf)))) } }
                else seq.add(Parsed.Em(e.text[x], over(a.run, had, f(x))))
                post[x]?.let { seq.add(Parsed.Em(' ', null, it)) }
            }
            if (a.off >= 0) p.tIns.getOrPut(a.tok) { HashMap() }.getOrPut(if (after) a.off + 1 else a.off) { ArrayList() }.addAll(seq)
            else (if (after) p.after(a.tok) else p.before(a.tok)).append((p.tOpen() + p.emitInRun(seq, t.full) + p.tClose()).replace(emptyT, ""))
        }
        for (k in 0 until n) {
            val a = pi.atoms[k]
            left[k]?.forEach { insert(it, k, false) }
            val x = d.oldToNew[k]
            val fx = fa[k]
            if (fx != null) {
                if (x >= 0) {
                    val raw = tplRun(a.run).raw
                    pre[x]?.let { beside(fx, false, it, raw) }
                    if (again[k]) beside(fx, false, fieldRuns(fx.instr, rpr(tplRun(a.run), of[k].link != null, f(x), e.pf)), raw)
                    post[x]?.let { beside(fx, true, it, raw) }
                }
            } else if (x < 0) {
                if (a.off >= 0) p.tDel.getOrPut(a.tok) { BooleanArray(XmlLite.decode(p.toks[a.tok].raw).length) }[a.off] = true else p.blank.add(a.tok)
            } else {
                val want = f(x)
                if (a.off >= 0 && (!want.sameLook(of[k]) || (want.link == null) != (of[k].link == null) || want.was != of[k].was)) {
                    over(a.run, of[k].link != null, want)?.let { p.tOvr.getOrPut(a.tok) { arrayOfNulls(XmlLite.decode(p.toks[a.tok].raw).length) }[a.off] = it }
                }
                if (a.off >= 0) { pre[x]?.let { p.tPre.getOrPut(a.tok) { HashMap() }[a.off] = it }; post[x]?.let { p.tPost.getOrPut(a.tok) { HashMap() }[a.off] = it } }
                else { val raw = tplRun(a.run).full; pre[x]?.let { p.before(a.tok).append(p.splitRun(it, raw)) }; post[x]?.let { p.after(a.tok).append(p.splitRun(it, raw)) } }
            }
            right[k]?.forEach { insert(it, k, true) }
        }
    }

    /** Token penutup elemen yang dibuka di [i]. */
    private fun closeOf(i: Int): Int { if (p.toks[i].kind != XTok.START) return i; var k = i + 1; while (k < p.toks.size && !(p.toks[k].kind == XTok.END && p.toks[k].name == p.toks[i].name)) k++; return k }

    /** Buang isi otomatis [x] beserta teks hasilnya; teks lain yang serun dengannya tetap. */
    private fun dropField(x: FldAt) {
        if (x.simple || x.start == x.end) { p.delRange(x.start..closeOf(x.end)); if (!x.simple) tidyRun(runOf(x.start)); return }
        val a = runOf(x.start); val z = runOf(x.end)
        if (a == z) { p.delRange(x.start..closeOf(x.end)); tidyRun(a); return }
        p.delRange(x.start until p.runs[a].end)
        for (ri in a + 1 until z) p.delRange(p.runs[ri].start..p.runs[ri].end)
        p.delRange((p.runs[z].rPr?.last ?: p.runs[z].start) + 1..closeOf(x.end))
        tidyRun(a); tidyRun(z)
    }

    /** Tulis [xml] (run-run utuh) tepat sebelum/sesudah isi otomatis [x]; run-nya dipecah bila memuat teks lain. */
    private fun beside(x: FldAt, after: Boolean, xml: String, raw: String) {
        if (xml.isEmpty()) return
        if (x.simple) { put(if (after) x.end + 1 else x.start, xml); return }
        val tok = if (after) closeOf(x.end) else x.start
        val r = p.runs[runOf(if (after) x.end else x.start)]
        fun idle(i: Int) = p.del[i] || r.rPr?.contains(i) == true || p.toks[i].kind == XTok.TEXT && p.toks[i].raw.isBlank()
        val alone = if (after) (tok + 1 until r.end).all(::idle) else (r.start + 1 until tok).all(::idle)
        if (alone) put(if (after) r.end + 1 else r.start, xml) else put(if (after) tok + 1 else tok, p.splitRun(xml, raw))
    }

    private val linkOpens by lazy { HashMap<Int, LinkAt>().also { m -> p.links.forEach { if (it.kind != LinkAt.FIELD) m[it.start] = it } } }

    /** Token pembuka induk run [ri], menembus pembungkus tautan yang dibongkar. */
    private fun parentOf(ri: Int): Int {
        var q = p.runs[ri].par
        while (true) q = linkOpens[q]?.takeIf { it.gone }?.par ?: p.wrapOpens[q]?.takeIf { it.gone }?.par ?: return q
    }

    /** Dua run bersaudara boleh dibungkus bersama: di antaranya tidak ada tautan atau awal/akhir field. */
    private fun joined(a: Int, b: Int): Boolean {
        for (i in p.runs[a].end + 1 until p.runs[b].start) if (!p.del[i]) when (XmlLite.local(p.toks[i].name)) { "hyperlink", "fldChar", "fldSimple" -> return false }
        return true
    }

    /** Run [b] tepat sesudah [a]: di antaranya tidak ada gambar, rumus, atau tanda field, yang tanda perubahannya diatur sendiri (lihat [unwrap]). */
    private fun beside(a: Int, b: Int): Boolean {
        for (i in p.runs[a].end + 1 until p.runs[b].start) if (!p.del[i] && p.toks[i].kind == XTok.START) { val l = XmlLite.local(p.toks[i].name); if (l == "r" || l == "oMath" || l == "oMathPara" || l == "hyperlink" || l == "fldSimple" || l == "sdt") return false }
        return true
    }

    /** Tidak ada isi yang ikut tertulis di token [from]..<[to] milik run [r]. [all]/[live]: token huruf semua / yang masih ada. */
    private fun bare(r: Int, from: Int, to: Int, all: Set<Int>, live: Set<Int>): Boolean {
        val rp = p.runs[r].rPr
        for (i in from until to) {
            if (p.del[i] || rp != null && i in rp || i in all && i !in live) continue
            val t = p.toks[i]
            if (t.kind == XTok.TEXT && t.raw.isBlank() && i !in live) continue
            val l = XmlLite.local(t.name)
            if (t.kind == XTok.TEXT || i in live || l != "t" && l != "lastRenderedPageBreak") return false
        }
        return true
    }

    // ---- isi komentar / catatan

    /** Ganti isi satu komentar/catatan: paragraf, format, dan tautan yang tidak berubah tetap seperti aslinya. */
    fun retext(item: AnnoXml.Item, text: String) {
        val ps = item.paras
        if (ps.isEmpty()) return
        val old = item.text
        val new = old.takeWhile { it == ' ' || it == '\t' || it == '\n' } + text
        val fm = ArrayList<CharFmt>(old.length)
        val sep = HashMap<Int, Int>()          // posisi pemisah paragraf → paragraf sesudahnya
        ps.forEachIndexed { i, pi -> if (i > 0) { sep[fm.size] = i; fm.add(CharFmt.EMPTY) }; fm.addAll(p.fmtsOf(pi)) }
        val back = IntArray(new.length) { -1 }
        TextDiff.align(old, new).oldToNew.forEachIndexed { k, j -> if (j >= 0) back[j] = k }
        val out = ArrayList<EPara>()
        var origin = 0
        val sb = StringBuilder(); val fs = ArrayList<CharFmt>()
        fun close() {
            val o = ps.getOrNull(origin)
            out.add(EPara(o?.id ?: -1, sb.toString(), fs.toTypedArray(), (o ?: ps.first()).direct, o?.id ?: out.lastOrNull()?.tpl ?: ps.first().id))
            sb.setLength(0); fs.clear()
        }
        for (j in new.indices) {
            val k = back[j]
            if (new[j] == '\n' && (k < 0 || k in sep)) { close(); origin = if (k < 0) -1 else sep[k]!!; continue }
            sb.append(new[j])
            fs.add(if (k >= 0) fm[k] else {
                val a = back.getOrElse(j - 1) { -1 }.let { if (it >= 0 && it !in sep) fm[it] else fs.lastOrNull() }
                val b = back.getOrElse(j + 1) { -1 }.let { if (it >= 0 && it !in sep) fm[it] else null }
                (a ?: b ?: CharFmt.EMPTY).let { f -> if (f.link != null && b?.link != f.link) f.copy(link = null, color = null, u = null) else f }.let { if (it.note != null) it.look else it }
            })
        }
        close()
        val stay = out.mapTo(HashSet()) { it.origin }
        for (pi in ps) if (pi.id !in stay) p.delRange(pi.start..pi.end)
        flush(out, { e -> if (e.origin >= 0) p.paras[e.origin].let { it.start..it.end } else null }, ::newParaXml, item.at.last)
        for (e in out) if (e.origin >= 0) editPara(p.paras[e.origin], e)
    }

    // ------------------------------- tabel -----------------------------------------------

    private fun tcPrXml(tplCell: Int, width: Int, fill: Int?): String {
        val c = p.cells.getOrNull(tplCell)
        val raw = c?.tcPr?.let { p.copyRange(it, setOf("vMerge", "tcPrChange", "gridSpan", "cellIns", "cellDel", "cellMerge")) }
        val e = raw?.let { XmlLite.parseElem(it) } ?: XmlLite.Elem("<${p.wq("tcPr")}>", "</${p.wq("tcPr")}>", ArrayList(), p.wq("tcPr"))
        e.children.removeAll { XmlLite.local(it.first) == "tcW" }
        e.children.add(0, p.wq("tcW") to "<${p.wq("tcW")} ${Fmt.q(w, "w")}=\"$width\" ${Fmt.q(w, "type")}=\"dxa\"/>")
        if (fill != null && e.children.none { XmlLite.local(it.first) == "shd" })
            e.children.add(p.wq("shd") to "<${p.wq("shd")} ${Fmt.q(w, "val")}=\"clear\" ${Fmt.q(w, "color")}=\"auto\" ${Fmt.q(w, "fill")}=\"${Fmt.hex(fill)}\"/>")
        val sb = StringBuilder(e.open); e.children.forEach { sb.append(it.second) }; return sb.append(e.close).toString()
    }

    private fun cellParasXml(c: ECell): String =
        if (c.paras.isEmpty()) "<${p.wq("p")}/>" else c.paras.joinToString("") { newParaXml(it) }

    private fun newCellXml(c: ECell, width: Int): String =
        "<${p.wq("tc")}>${tcPrXml(c.tplCell, width, c.fill).let { if (c.ins == null && c.del == null) it else RevXml.cell(it, cellMark(c), w) }}${cellParasXml(c)}</${p.wq("tc")}>"
    /** Satu sel hanya boleh memuat satu tanda: yang disisipkan lalu dihapus orang lain tercatat sebagai dihapus. */
    private fun cellMark(c: ECell) = (c.ins?.takeIf { c.del == null }?.let { "<${p.wq("cellIns")} ${revAttrs(it)}/>" } ?: "") + (c.del?.let { "<${p.wq("cellDel")} ${revAttrs(it)}/>" } ?: "")

    private fun newRowXml(r: ERow, grid: List<Int>): String {
        val tplRow = p.rowsI.getOrNull(r.tplRow)
        val trPr = tplRow?.trPr?.let { p.copyRange(it, setOf("ins", "del", "trPrChange", "tblHeader")) } ?: ""
        val sb = StringBuilder("<${p.wq("tr")}>").append(if (r.ins == null && r.del == null) trPr else RevXml.row(trPr, rowMark(r.ins, r.del), w))
        r.cells.forEachIndexed { i, c -> sb.append(newCellXml(c, grid.getOrElse(i) { grid.lastOrNull() ?: 2000 })) }
        return sb.append("</${p.wq("tr")}>").toString()
    }

    private fun newTableXml(t: ETable): String {
        val W = { l: String -> p.wq(l) }
        val a = { l: String -> Fmt.q(w, l) }
        val bd = listOf("top", "left", "bottom", "right", "insideH", "insideV").joinToString("") {
            "<${W(it)} ${a("val")}=\"single\" ${a("sz")}=\"4\" ${a("space")}=\"0\" ${a("color")}=\"000000\"/>"
        }
        val sb = StringBuilder("<${W("tbl")}><${W("tblPr")}><${W("tblW")} ${a("w")}=\"${t.grid.sum()}\" ${a("type")}=\"dxa\"/>")
            .append("<${W("tblBorders")}>$bd</${W("tblBorders")}><${W("tblLayout")} ${a("type")}=\"fixed\"/>")
            .append("<${W("tblCellMar")}><${W("left")} ${a("w")}=\"108\" ${a("type")}=\"dxa\"/><${W("right")} ${a("w")}=\"108\" ${a("type")}=\"dxa\"/></${W("tblCellMar")}>")
            .append("</${W("tblPr")}><${W("tblGrid")}>")
        t.grid.forEach { sb.append("<${W("gridCol")} ${a("w")}=\"$it\"/>") }
        sb.append("</${W("tblGrid")}>")
        for (r in t.rows) {
            sb.append("<${W("tr")}>"); if (r.ins != null || r.del != null) sb.append(RevXml.row("", rowMark(r.ins, r.del), w))
            r.cells.forEachIndexed { i, c ->
                sb.append("<${W("tc")}><${W("tcPr")}><${W("tcW")} ${a("w")}=\"${t.grid.getOrElse(i) { 2000 }}\" ${a("type")}=\"dxa\"/>")
                c.fill?.let { sb.append("<${W("shd")} ${a("val")}=\"clear\" ${a("color")}=\"auto\" ${a("fill")}=\"${Fmt.hex(it)}\"/>") }
                sb.append(cellMark(c)).append("</${W("tcPr")}>").append(cellParasXml(c)).append("</${W("tc")}>")
            }
            sb.append("</${W("tr")}>")
        }
        return sb.append("</${W("tbl")}>").toString()
    }

    private fun editTable(ti: TInfo, t: ETable) {
        // Lebar kolom berubah (tambah/hapus kolom) -> tulis ulang tblGrid & tcW
        val gridChanged = t.grid != ti.grid
        if (gridChanged && ti.gridEnd >= 0) {
            ti.gridToks.forEach { p.delRange(it..it) }
            p.before(ti.gridEnd).append(t.grid.joinToString("") { "<${p.wq("gridCol")} ${Fmt.q(w, "w")}=\"$it\"/>" })
        }
        flush(t.rows, { r -> if (r.origin >= 0) p.rowsI[r.origin].let { it.start..it.end } else null }, { newRowXml(it, t.grid) }, ti.end)
        for (r in t.rows) if (r.origin >= 0) {
            val ri = p.rowsI[r.origin]
            if (r.ins != ri.ins || r.del != ri.del) {
                val x = RevXml.row(p.rangeRaw(ri.trPr), rowMark(r.ins, r.del), w); val o = ri.trPr
                if (o != null) p.replRange(o, x) else { var k = ri.start; if (p.toks.getOrNull(k + 1)?.name == Fmt.q(w, "tblPrEx")) k = if (p.toks[k + 1].kind == XTok.EMPTY) k + 1 else closeAt(k + 1); p.after(k).append(x) }
            }
            flush(r.cells, { c -> if (c.origin >= 0) p.cells[c.origin].let { it.start..it.end } else null }, { c ->
                newCellXml(c, t.grid.getOrElse(r.cells.indexOf(c)) { 2000 })
            }, p.rowsI[r.origin].end)
            r.cells.forEachIndexed { ci, c ->
                if (c.origin < 0) return@forEachIndexed
                val info = p.cells[c.origin]
                if (gridChanged && t.simple && info.tcW >= 0) {
                    val tok = p.toks[info.tcW]; val at = XmlLite.attrs(tok.raw)
                    at[Fmt.q(w, "w")] = "${t.grid.getOrElse(ci) { 2000 }}"; at[Fmt.q(w, "type")] = "dxa"
                    tok.raw = XmlLite.tag(tok.name, at, true)
                }
                if (c.ins != info.ins || c.del != info.del) { val x = RevXml.cell(p.rangeRaw(info.tcPr), cellMark(c), w); val o = info.tcPr; if (o != null) p.replRange(o, x) else p.after(info.start).append(x) }
                flush(c.paras, { e -> if (e.origin >= 0) p.paras[e.origin].let { it.start..it.end } else null }, ::newParaXml, info.end)
                c.paras.forEach { if (it.origin >= 0) editPara(p.paras[it.origin], it) }
            }
        }
    }

    // ------------------------------- gambar ----------------------------------------------

    /** Daftarkan berkas media baru; hasilnya (id relasi, nama berkas). */
    private fun addMedia(bytes: ByteArray, extName: String): Pair<String, String> {
        imgN++
        val ext = if (extName.equals("png", true)) "png" else "jpeg"
        val rId = "rIdDpImg${System.nanoTime() % 100000}$imgN"
        val file = "depup_img_${System.currentTimeMillis()}_${parts.tag}$imgN.$ext"
        parts.media.add(PartWriter.Media(rId, file, ext, bytes))
        return rId to file
    }

    /**
     * Tulis perubahan gambar yang sudah ada langsung ke XML-nya: ukuran, potongan, isi. Atribut lain (posisi, bungkus teks,
     * bingkai, efek) dan gambar yang tidak diubah tidak tersentuh. Isi mc:Fallback dibiarkan.
     */
    private fun patchPic(o: ImgRef, im: ImgRef) {
        val resized = im.cx != o.cx || im.cy != o.cy
        val cropped = im.crop != o.crop
        val rid = im.media?.let { addMedia(it.bytes, it.ext).first }
        val lookOld = o.style; val look = im.style
        val framed = look.lineW != lookOld.lineW || look.shadow != lookOld.shadow
        if (!resized && !cropped && rid == null && look == lookOld && im.alt == o.alt) return
        val extra = "<wp:effectExtent l=\"${look.effectEmu}\" t=\"${look.effectEmu}\" r=\"${look.effectEmu}\" b=\"${look.effectEmu}\"/>"
        var hasExtra = false; var extentEnd = -1; var wp = "wp:"; var spPr = -1
        val stack = ArrayList<String>()
        var srcDone = !cropped
        var fill = -1; var blipEnd = -1; var pfx = "a:"
        for (i in im.runStart..im.runEnd) {
            val t = p.toks[i]
            when (t.kind) {
                XTok.START, XTok.EMPTY -> {
                    val l = XmlLite.local(t.name)
                    val par = stack.lastOrNull()
                    val empty = t.kind == XTok.EMPTY
                    if ("Fallback" !in stack) when (l) {
                        "extent" -> { if (resized) size(t, im, empty); wp = t.name.removeSuffix("extent"); if (empty) extentEnd = i }
                        "effectExtent" -> if (framed) {
                            hasExtra = true
                            t.raw = XmlLite.tag(t.name, XmlLite.attrs(t.raw).also { a -> for (k in listOf("l", "t", "r", "b")) a[k] = "${look.effectEmu}" }, empty)
                        }
                        "docPr" -> if (im.alt != o.alt) t.raw = XmlLite.tag(t.name, XmlLite.attrs(t.raw).also { a -> a["descr"] = XmlLite.esc(im.alt) }, empty)
                        "spPr" -> if (spPr < 0) spPr = i
                        "ext" -> if (resized && par == "xfrm") size(t, im, empty)
                        "blip" -> {
                            pfx = t.name.substringBefore(':', "").let { if (it.isEmpty()) "" else "$it:" }
                            if (empty) blipEnd = i
                            if (rid != null) {
                                val a = XmlLite.attrs(t.raw)
                                a.keys.firstOrNull { it.substringAfter(':') == "embed" }?.let { a[it] = rid; t.raw = XmlLite.tag(t.name, a, empty) }
                            }
                            if (look.alpha != lookOld.alpha) {
                                if (empty) { if (look.alpha < 1f) { t.raw = XmlLite.tag(t.name, XmlLite.attrs(t.raw), false); p.after(i).append(look.alphaXml(pfx)).append("</${t.name}>") } }
                                else { kids(i).first.filter { it.name == "alphaModFix" }.forEach { p.delRange(it.at) }; p.after(i).append(look.alphaXml(pfx)) }
                            }
                        }
                        "srcRect" -> if (cropped && par == "blipFill") { t.raw = XmlLite.tag(t.name, im.crop.attrs(), empty); srcDone = true }
                        "stretch", "tile" -> if (par == "blipFill" && fill < 0) fill = i
                    }
                    if (!empty) stack.add(l)
                }
                XTok.END -> { val l = stack.removeLastOrNull(); if (l == "blip") blipEnd = i; if (l == "extent") extentEnd = i }
                // ukuran relatif (wp14) mengalahkan wp:extent: dinolkan supaya ukuran baru berlaku
                XTok.TEXT -> if (resized && stack.lastOrNull().let { it == "pctWidth" || it == "pctHeight" }) t.raw = "0"
            }
        }
        if (!srcDone) {
            val x = XmlLite.tag(pfx + "srcRect", im.crop.attrs(), true)
            if (fill >= 0) p.before(fill).append(x) else if (blipEnd >= 0) p.after(blipEnd).append(x)
        }
        if (framed && !hasExtra && extentEnd >= 0) p.after(extentEnd).append(extra.replace("wp:", wp))
        if (spPr >= 0) patchLook(spPr, lookOld, look, pfx)
    }

    private class Kid(val name: String, val at: IntRange)

    /** Anak langsung elemen di token [open], dan indeks token penutupnya ([open] sendiri bila kosong). */
    private fun kids(open: Int): Pair<List<Kid>, Int> {
        val out = ArrayList<Kid>()
        if (p.toks[open].kind == XTok.EMPTY) return out to open
        var depth = 0; var from = -1; var i = open + 1
        while (i < p.toks.size) {
            val t = p.toks[i]
            when (t.kind) {
                XTok.START -> { if (depth == 0) from = i; depth++ }
                XTok.EMPTY -> if (depth == 0) out.add(Kid(XmlLite.local(t.name), i..i))
                XTok.END -> { if (depth == 0) return out to i; depth--; if (depth == 0) out.add(Kid(XmlLite.local(t.name), from..i)) }
            }
            i++
        }
        return out to open
    }

    /** Bentuk, garis, dan bayangan di pic:spPr: hanya elemen yang berubah diganti, urutannya mengikuti skema Word. */
    private fun patchLook(sp: Int, o: PicStyle, n: PicStyle, a: String) {
        val geom = n.shape != PicStyle.OTHER && (n.shape != o.shape || (n.shape == PicStyle.ROUND && n.radius != o.radius))
        val line = n.lineW != o.lineW || (n.lineW > 0f && n.lineColor != o.lineColor)
        val shade = n.shadow != o.shadow
        if (!geom && !line && !shade) return
        val t = p.toks[sp]
        if (t.kind == XTok.EMPTY) {
            t.raw = XmlLite.tag(t.name, XmlLite.attrs(t.raw), false)
            p.after(sp).append(n.geomXml(a)).append(if (line) n.lineXml(a) else "").append(if (n.shadow) "<${a}effectLst>${n.shadowXml(a)}</${a}effectLst>" else "").append("</${t.name}>")
            return
        }
        val (all, end) = kids(sp)
        fun rank(k: String) = when (k) { "xfrm" -> 0; "custGeom", "prstGeom" -> 1; "ln" -> 3; "effectLst", "effectDag" -> 4; "scene3d" -> 5; "sp3d" -> 6; "extLst" -> 7; else -> 2 }
        val gone = HashSet<Kid>()
        fun drop(k: Kid) { gone.add(k); p.delRange(k.at) }
        if (geom) all.filter { rank(it.name) == 1 }.forEach(::drop)
        if (line) all.filter { it.name == "ln" }.forEach(::drop)
        val fx = all.firstOrNull { it.name == "effectLst" }
        val inside = fx != null && p.toks[fx.at.first].kind == XTok.START
        if (shade && fx != null && !inside && n.shadow) drop(fx)
        fun put(r: Int, xml: String) { p.before(all.firstOrNull { it !in gone && rank(it.name) > r }?.at?.first ?: end).append(xml) }
        if (geom) put(1, n.geomXml(a))
        if (line) put(3, n.lineXml(a))
        if (shade) {
            if (inside) {
                val (k, e) = kids(fx!!.at.first)
                k.filter { it.name == "outerShdw" }.forEach { p.delRange(it.at) }
                if (n.shadow) p.before(k.firstOrNull { it.name in setOf("prstShdw", "reflection", "softEdge") }?.at?.first ?: e).append(n.shadowXml(a))
            } else if (n.shadow) put(4, "<${a}effectLst>${n.shadowXml(a)}</${a}effectLst>")
        }
    }

    private fun size(t: XTok, im: ImgRef, empty: Boolean) {
        val a = XmlLite.attrs(t.raw)
        if ("cx" !in a) return
        a["cx"] = "${im.cx}"; a["cy"] = "${im.cy}"
        t.raw = XmlLite.tag(t.name, a, empty)
    }

    private fun imageXml(img: EImage): String {
        val (rId, file) = addMedia(img.bytes, img.ext)
        val textW = (doc.page?.textWidth ?: 9026).toLong() * 635 // twip -> EMU
        val cx = (textW * img.widthFrac.coerceIn(0.03f, 1f)).toLong()
        val cy = (cx * img.ratio.toDouble()).toLong().coerceAtLeast(1)
        val src = if (img.crop.none) "" else XmlLite.tag("a:srcRect", img.crop.attrs(), true)
        val st = img.style
        val fxExtent = if (st.effectEmu == 0L) "" else st.effectEmu.let { "<wp:effectExtent l=\"$it\" t=\"$it\" r=\"$it\" b=\"$it\"/>" }
        val descr = if (img.alt.isBlank()) "" else " descr=\"${XmlLite.esc(img.alt)}\""
        val jc = when (img.align) { 0 -> "left"; 2 -> "right"; else -> "center" }
        val id = 30000 + imgN
        return "<${p.wq("p")}><${p.wq("pPr")}><${p.wq("jc")} ${Fmt.q(w, "val")}=\"$jc\"/>${if (img.ins == null && img.del == null) "" else "<${p.wq("rPr")}>${markXml(img.ins, img.del)}</${p.wq("rPr")}>"}</${p.wq("pPr")}>${revOpen(img.ins, img.del)}<${p.wq("r")}><${p.wq("drawing")}>" +
            "<wp:inline xmlns:wp=\"http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing\" distT=\"0\" distB=\"0\" distL=\"0\" distR=\"0\">" +
            "<wp:extent cx=\"$cx\" cy=\"$cy\"/>$fxExtent<wp:docPr id=\"$id\" name=\"Gambar $id\"$descr/>" +
            "<a:graphic xmlns:a=\"http://schemas.openxmlformats.org/drawingml/2006/main\"><a:graphicData uri=\"http://schemas.openxmlformats.org/drawingml/2006/picture\">" +
            "<pic:pic xmlns:pic=\"http://schemas.openxmlformats.org/drawingml/2006/picture\"><pic:nvPicPr><pic:cNvPr id=\"$id\" name=\"$file\"/><pic:cNvPicPr/></pic:nvPicPr>" +
            "<pic:blipFill><a:blip xmlns:r=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships\" r:embed=\"$rId\"" + (if (st.alpha < 1f) ">${st.alphaXml("a:")}</a:blip>" else "/>") + "$src<a:stretch><a:fillRect/></a:stretch></pic:blipFill>" +
            "<pic:spPr><a:xfrm><a:off x=\"0\" y=\"0\"/><a:ext cx=\"$cx\" cy=\"$cy\"/></a:xfrm>" + st.geomXml("a:") + (if (st.lineW > 0f) st.lineXml("a:") else "") + (if (st.shadow) "<a:effectLst>${st.shadowXml("a:")}</a:effectLst>" else "") + "</pic:spPr></pic:pic>" +
            "</a:graphicData></a:graphic></wp:inline></${p.wq("drawing")}></${p.wq("r")}>${revClose(img.ins, img.del)}</${p.wq("p")}>"
    }
}

// =============================================================================================
// Diff karakter (Myers) dengan pemetaan posisi lama -> baru
// =============================================================================================

internal object TextDiff {
    private const val MAX_D = 1500

    class Ins(val at: Int, val from: Int, val to: Int)
    class Result(val oldToNew: IntArray, val inserts: List<Ins>)

    fun align(a: String, b: String): Result {
        val map = IntArray(a.length) { -1 }
        val ins = ArrayList<Ins>()
        var pre = 0
        while (pre < a.length && pre < b.length && a[pre] == b[pre]) pre++
        if (pre > 0 && pre < a.length && a[pre - 1].isHighSurrogate()) pre--
        var suf = 0
        while (suf < a.length - pre && suf < b.length - pre && a[a.length - 1 - suf] == b[b.length - 1 - suf]) suf++
        if (suf > 0 && a[a.length - suf].isLowSurrogate()) suf--
        for (k in 0 until pre) map[k] = k
        for (k in 0 until suf) map[a.length - suf + k] = b.length - suf + k
        val aa = a.substring(pre, a.length - suf)
        val bb = b.substring(pre, b.length - suf)
        if (aa.isEmpty() && bb.isEmpty()) return Result(map, ins)
        if (aa.isEmpty()) { ins.add(Ins(pre, pre, pre + bb.length)); return Result(map, ins) }
        if (bb.isEmpty()) return Result(map, ins)

        val ops = myers(aa, bb)
        if (ops == null) { ins.add(Ins(pre, pre, pre + bb.length)); return Result(map, ins) }
        var curAt = -1; var curFrom = -1; var curTo = -1
        for (op in ops) {
            when (op[0]) {
                0 -> map[pre + op[1]] = pre + op[2]
                2 -> {
                    val at = pre + op[1]; val y = pre + op[2]
                    if (at == curAt && y == curTo) curTo++
                    else { if (curAt >= 0) ins.add(Ins(curAt, curFrom, curTo)); curAt = at; curFrom = y; curTo = y + 1 }
                }
            }
        }
        if (curAt >= 0) ins.add(Ins(curAt, curFrom, curTo))
        return Result(map, ins)
    }

    /** Operasi maju: [0,x,y] tetap, [1,x,-] hapus, [2,x,y] sisip b[y] sebelum a[x]. */
    private fun myers(a: String, b: String): List<IntArray>? {
        val n = a.length; val m = b.length
        val max = n + m
        val off = max + 1
        val v = IntArray(2 * max + 3)
        val trace = ArrayList<IntArray>()
        var found = -1
        loop@ for (d in 0..max) {
            if (d > MAX_D) return null
            trace.add(v.copyOfRange(off - d - 1, off + d + 2))
            var k = -d
            while (k <= d) {
                var x = if (k == -d || (k != d && v[off + k - 1] < v[off + k + 1])) v[off + k + 1] else v[off + k - 1] + 1
                var y = x - k
                while (x < n && y < m && a[x] == b[y]) { x++; y++ }
                v[off + k] = x
                if (x >= n && y >= m) { found = d; break@loop }
                k += 2
            }
        }
        if (found < 0) return null
        val ops = ArrayList<IntArray>()
        var x = n; var y = m
        for (d in found downTo 1) {
            val snap = trace[d]
            fun vv(k: Int) = snap[k + d + 1]
            val k = x - y
            val prevK = if (k == -d || (k != d && vv(k - 1) < vv(k + 1))) k + 1 else k - 1
            val prevX = vv(prevK)
            val prevY = prevX - prevK
            while (x > prevX && y > prevY) { x--; y--; ops.add(intArrayOf(0, x, y)) }
            if (x == prevX) ops.add(intArrayOf(2, x, prevY)) else ops.add(intArrayOf(1, prevX, -1))
            x = prevX; y = prevY
        }
        while (x > 0 && y > 0) { x--; y--; ops.add(intArrayOf(0, x, y)) }
        ops.reverse()
        return ops
    }
}
