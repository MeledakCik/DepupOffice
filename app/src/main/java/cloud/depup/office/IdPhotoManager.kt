package cloud.depup.office

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.net.Uri
import android.view.Gravity
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import java.io.File
import java.io.FileOutputStream
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Pemindai Pasfoto & Ubah Warna Latar (ID Photo Maker & Background Changer).
 * Memotong pasfoto ukuran 2x3, 3x4, 4x6, mengubah latar belakang (Merah, Biru, Putih), dan menata ke lembar A4 siap cetak.
 */
object IdPhotoManager {

    val COLOR_RED = 0xFFD32F2F.toInt()     // Merah pasfoto resmi
    val COLOR_BLUE = 0xFF1976D2.toInt()    // Biru pasfoto resmi
    val COLOR_WHITE = 0xFFFFFFFF.toInt()   // Putih pasfoto/visa/paspor
    val COLOR_GREY = 0xFFE0E0E0.toInt()    // Abu netral

    enum class AspectRatio(val label: String, val w: Int, val h: Int) {
        SIZE_2X3("2 × 3 cm", 2, 3),
        SIZE_3X4("3 × 4 cm", 3, 4),
        SIZE_4X6("4 × 6 cm", 4, 6),
        SQUARE("1 × 1 (Persegi)", 1, 1)
    }

    /**
     * Cari kedua mata dengan pendeteksi wajah bawaan Android (offline, tanpa unduhan). null = tidak ada wajah tegak
     * yang yakin dikenali. Foto beberapa orang: dipakai wajah terbesar.
     */
    private fun findEyes(src: Bitmap): IdPhotoCore.Eyes? = try {
        val s = min(1f, 640f / max(src.width, src.height))
        val w = ((src.width * s).toInt() / 2 * 2).coerceAtLeast(2)      // pendeteksi mensyaratkan lebar genap & RGB_565
        val h = (src.height * s).toInt().coerceAtLeast(2)
        val small = Bitmap.createBitmap(w, h, Bitmap.Config.RGB_565)
        Canvas(small).drawBitmap(src, null, Rect(0, 0, w, h), Paint(Paint.FILTER_BITMAP_FLAG))
        val faces = arrayOfNulls<android.media.FaceDetector.Face>(4)
        val n = android.media.FaceDetector(w, h, faces.size).findFaces(small, faces)
        small.recycle()
        val f = faces.take(n).filterNotNull().filter { it.confidence() >= 0.4f }.maxByOrNull { it.eyesDistance() }
        f?.let {
            val m = android.graphics.PointF().also(it::getMidPoint)
            IdPhotoCore.Eyes(m.x * src.width / w, m.y * src.height / h, it.eyesDistance() * src.width / w)
        }
    } catch (_: Exception) { null }

    private class Made(val bmp: Bitmap, val cleanBg: Boolean)

    private fun make(src: Bitmap, aspect: AspectRatio, color: Int?, tol: Int, eyes: IdPhotoCore.Eyes?): Made {
        val b = IdPhotoCore.crop(src.width, src.height, aspect.w, aspect.h, eyes)
        val px = IntArray(b.w * b.h)
        src.getPixels(px, 0, b.w, b.x, b.y, b.w, b.h)
        if (color == null) return Made(Bitmap.createBitmap(px, b.w, b.h, Bitmap.Config.ARGB_8888), true)
        val r = IdPhotoCore.replaceBackground(px, b.w, b.h, color, tol)
        return Made(Bitmap.createBitmap(r.pixels, b.w, b.h, Bitmap.Config.ARGB_8888), r.ok)
    }

    /**
     * Buat lembar A4 berisi deretan pasfoto siap cetak, UKURAN FISIK TEPAT: lembar = A4 penuh (21 × 29,7 cm) pada
     * [dpi] tertentu, pasfoto = ukuran cm-nya pada DPI yang sama. Dicetak "pas halaman" di A4, pasfoto 3×4 benar-benar
     * 3×4 cm. (Dulu lembar 150 DPI tetapi pasfoto digambar seolah ±250 DPI → hasil cetak ±1,7× terlalu besar.)
     */
    fun createA4PrintSheet(pasfoto: Bitmap, aspect: AspectRatio): Bitmap {
        val dpi = if (Perf.low) 200f else 300f
        fun cm(v: Float) = (v / 2.54f * dpi).roundToInt()
        val a4W = cm(21f)
        val a4H = cm(29.7f)
        val sheet = Bitmap.createBitmap(a4W, a4H, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(sheet)
        canvas.drawColor(Color.WHITE)

        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = Color.LTGRAY
            strokeWidth = 1f
        }

        // ukuran cm sebenarnya; "1 × 1 (Persegi)" dicetak 3 × 3 cm
        val (wCm, hCm) = when (aspect) {
            AspectRatio.SIZE_2X3 -> 2f to 3f
            AspectRatio.SIZE_3X4 -> 3f to 4f
            AspectRatio.SIZE_4X6 -> 4f to 6f
            AspectRatio.SQUARE -> 3f to 3f
        }
        val pW = cm(wCm)
        val pH = cm(hCm)
        val gap = cm(0.3f)          // jarak potong antar-foto
        val margin = cm(1f)         // tepi aman printer
        val cols = ((a4W - 2 * margin + gap) / (pW + gap)).coerceAtLeast(1)
        val rows = ((a4H - 2 * margin + gap) / (pH + gap)).coerceAtLeast(1)

        val marginX = (a4W - (cols * pW + (cols - 1) * gap)) / 2
        val marginY = (a4H - (rows * pH + (rows - 1) * gap)) / 2

        for (r in 0 until rows) {
            for (c in 0 until cols) {
                val left = marginX + c * (pW + gap)
                val top = marginY + r * (pH + gap)
                val dstRect = Rect(left, top, left + pW, top + pH)
                canvas.drawBitmap(pasfoto, null, dstRect, paint)
                canvas.drawRect(dstRect, borderPaint)
            }
        }

        return sheet
    }


    /**
     * Tampilkan dialog pembuat pasfoto.
     */
    fun showDialog(activity: AppCompatActivity, onPickImage: (cb: (Uri) -> Unit) -> Unit) {
        onPickImage { uri ->
            activity.work("Mencari posisi wajah…", {
                val raw = Pdf.decode(activity, uri, 1600) ?: error("Gagal memuat foto")
                raw to findEyes(raw)
            }) { res ->
                res.onSuccess { (raw, eyes) -> showEditorSheet(activity, raw, eyes) }
                    .onFailure { activity.toast("Gagal membaca file foto") }
            }
        }
    }

    private fun showEditorSheet(activity: AppCompatActivity, photo: Bitmap, eyes: IdPhotoCore.Eyes?) {
        var aspect = AspectRatio.SIZE_3X4
        var color: Int? = COLOR_RED
        var tol = 50
        // pratinjau dihitung dari foto kecil (cepat & hemat memori); hasil simpan/cetak dari foto penuh
        val k = min(1f, 800f / max(photo.width, photo.height))
        val small = if (k < 1f) Bitmap.createScaledBitmap(photo, (photo.width * k).roundToInt().coerceAtLeast(1), (photo.height * k).roundToInt().coerceAtLeast(1), true) else photo
        val smallEyes = eyes?.let { IdPhotoCore.Eyes(it.x * k, it.y * k, it.dist * k) }
        var turn = 0                 // hasil hitungan lama yang datang terlambat dibuang

        activity.sheet { body, dismiss ->
            activity.sheetHeader(
                body, R.drawable.ic_user, C.ACCENT, C.BLUE_BG,
                "Pembuat Pasfoto", "Pilih ukuran, lalu warna latar", dismiss
            )
            val pad = activity.vbox().apply { setPadding(activity.dp(16), 0, activity.dp(16), activity.dp(20)) }

            // bingkai (radius 16, jarak 8) + foto bersudut konsentris (16 − 8) — dulu foto bersudut siku di bingkai bulat
            val previewFrame = android.widget.FrameLayout(activity).apply {
                background = activity.shape(C.SURFACE2, 16)
                setPadding(activity.dp(8), activity.dp(8), activity.dp(8), activity.dp(8))
            }
            val ivPreview = ZoomImageView(activity).apply {
                contentDescription = "Pratinjau pasfoto"
                outlineProvider = object : android.view.ViewOutlineProvider() {
                    override fun getOutline(v: View, o: android.graphics.Outline) { o.setContinuousRect(0, 0, v.width, v.height, activity.dp(concentric(16, 8)).toFloat(), clip = true) }
                }
                clipToOutline = true
            }
            previewFrame.addView(ivPreview, android.widget.FrameLayout.LayoutParams(-1, -1))
            pad.add(previewFrame, h = activity.dp(300))
            val note = activity.tv("", 12f, C.MUTED).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
            pad.add(note, top = 8)

            fun refresh() {
                val mine = ++turn
                val a = aspect; val c = color; val t = tol
                Perf.io.execute {
                    val m = try { make(small, a, c, t, smallEyes) } catch (_: Throwable) { null }
                    activity.runOnUiThread {
                        if (mine != turn || activity.isFinishing) return@runOnUiThread
                        if (m == null) { activity.toast("Foto tidak dapat diolah"); return@runOnUiThread }
                        ivPreview.setImageBitmap(m.bmp)
                        note.text = listOfNotNull(
                            if (eyes != null) "Wajah ditemukan, posisi kepala diatur otomatis." else "Wajah tidak terdeteksi, foto dipotong dari tengah. Pakai foto tegak menghadap kamera agar lebih tepat.",
                            if (!m.cleanBg) "Latar foto ini kurang polos. Periksa tepi rambut dan bahu, geser pengatur di bawah, atau pilih Asli." else null
                        ).joinToString(" ")
                    }
                }
            }

            /** Deretan pilihan; yang terpilih selalu mengikuti ketukan terakhir. */
            fun <T> choices(items: List<Pair<String, T>>, picked: () -> T, tint: (T) -> Int, pick: (T) -> Unit): View {
                val row = activity.hbox()
                val views = ArrayList<Pair<android.widget.TextView, T>>()
                fun paint() = views.forEach { (v, x) ->
                    val on = x == picked()
                    val bg = if (on) tint(x) else C.SURFACE2
                    v.background = activity.shape(bg, 100, if (on) C.ACCENT else C.LINE, 1)
                    v.setTextColor(if (!on) C.TEXT else if (Color.luminance(bg) > 0.5f) Color.BLACK else Color.WHITE)
                    v.isSelected = on
                }
                items.forEach { (label, x) ->
                    val v = activity.tv(label, 13f, C.TEXT, true).apply {
                        gravity = Gravity.CENTER
                        minHeight = activity.dp(48)
                        setPadding(activity.dp(14), 0, activity.dp(14), 0)
                        setOnClickListener { pick(x); paint(); refresh() }
                    }
                    views.add(v to x)
                    row.add(v, w = WRAP, side = 3)
                }
                paint()
                return android.widget.HorizontalScrollView(activity).apply { isHorizontalScrollBarEnabled = false; addView(row) }
            }

            pad.add(activity.tv("Ukuran Pasfoto", 13f, C.TEXT, true), top = 12)
            pad.add(choices(AspectRatio.values().map { it.label to it }, { aspect }, { C.ACCENT }) { aspect = it }, top = 6)

            pad.add(activity.tv("Warna Latar Belakang", 13f, C.TEXT, true), top = 12)
            pad.add(choices(listOf<Pair<String, Int?>>("Merah" to COLOR_RED, "Biru" to COLOR_BLUE, "Putih" to COLOR_WHITE, "Abu" to COLOR_GREY, "Asli" to null),
                { color }, { it ?: C.ACCENT }) { color = it }, top = 6)

            pad.add(activity.tv("Jangkauan Hapus Latar", 13f, C.TEXT, true), top = 12)
            pad.add(activity.tv("Geser ke kanan bila latar lama masih tersisa, ke kiri bila baju atau rambut ikut terhapus.", 12f, C.MUTED), top = 2)
            pad.add(android.widget.SeekBar(activity).apply {
                max = 100; progress = tol
                val tint = android.content.res.ColorStateList.valueOf(C.ACCENT)
                progressTintList = tint; thumbTintList = tint
                progressBackgroundTintList = android.content.res.ColorStateList.valueOf(C.LINE_STRONG)
                contentDescription = "Jangkauan hapus latar"
                minimumHeight = activity.dp(48)
                setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
                    private var dragging = false
                    override fun onProgressChanged(s: android.widget.SeekBar, p: Int, fromUser: Boolean) { tol = p; if (fromUser && !dragging) refresh() }
                    override fun onStartTrackingTouch(s: android.widget.SeekBar) { dragging = true }
                    override fun onStopTrackingTouch(s: android.widget.SeekBar) { dragging = false; refresh() }
                })
            }, top = 4)

            /** Simpan persis pilihan yang tampil di layar, dihitung ulang bila pratinjau belum menyusul. */
            fun finish(save: (Bitmap, AspectRatio) -> Unit) {
                val a = aspect; val c = color; val t = tol
                turn++
                dismiss()
                activity.work("Menyiapkan pasfoto…", { make(photo, a, c, t, eyes).bmp }) { r ->
                    r.onSuccess { save(it, a) }.onFailure { activity.toast("Foto tidak dapat diolah") }
                }
            }
            pad.add(activity.hbox().apply {
                add(activity.btn("Simpan 1 Pasfoto", false, C.ACCENT) { finish { b, a -> saveSingle(activity, b, a) } }, w = 0, weight = 1f)
                add(activity.btn("Cetak Lembar A4", true, C.ACCENT, R.drawable.ic_print) { finish { b, a -> saveA4Sheet(activity, b, a) } }, w = 0, weight = 1f, side = 8)
            }, top = 16)
            body.add(pad)
            refresh()
        }
    }

    @SuppressLint("ThreadConstraint")
    private fun saveSingle(activity: AppCompatActivity, bmp: Bitmap, aspect: AspectRatio) {
        val name = "Pasfoto_${aspect.label.replace(" ", "")}_${System.currentTimeMillis()}"
        val out = Files.namedOut(activity, name, "png")
        FileOutputStream(out).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        activity.toast("Pasfoto disimpan ke Documents/DepUp Office/Gambar")
        activity.showImagePreviewDialog(bmp, "Pasfoto ${aspect.label}")
    }

    @SuppressLint("ThreadConstraint")
    private fun saveA4Sheet(activity: AppCompatActivity, bmp: Bitmap, aspect: AspectRatio) {
        val a4Bmp = createA4PrintSheet(bmp, aspect)
        val name = "Pasfoto_A4_${aspect.label.replace(" ", "")}_${System.currentTimeMillis()}"
        val out = Files.namedOut(activity, name, "png")
        FileOutputStream(out).use { a4Bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        activity.toast("Lembar A4 disimpan di Documents/DepUp Office/Gambar. Cetak di kertas A4 dengan \"pas halaman\" (tanpa skala tambahan) agar ukuran pasfoto tepat.")
        activity.showImagePreviewDialog(a4Bmp, "Lembar Cetak A4 ${aspect.label}")
    }
}
