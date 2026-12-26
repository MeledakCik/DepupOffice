package cloud.depup.office

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.net.Uri
import android.text.InputType
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.appcompat.app.AppCompatActivity
import java.io.File
import kotlin.math.max
import kotlin.math.min

/** Kertas tanda tangan. Hasilnya goresan ([FormInk]), bukan foto: tetap tajam saat dicetak sebesar apa pun. */
@SuppressLint("ViewConstructor")
class InkPad(ctx: Context) : View(ctx) {
    private class Line(val pts: ArrayList<Float>, val path: Path, var color: Int)
    private val lines = ArrayList<Line>()
    private var cur: Line? = null
    var onChange: ((empty: Boolean) -> Unit)? = null
    var color = 0xFF0B1F6B.toInt()
        set(v) { field = v; for (l in lines) l.color = v; invalidate() }
    var thick = dp(3).toFloat()
        set(v) { field = v; paint.strokeWidth = v; invalidate() }
    val empty get() = lines.isEmpty()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = thick; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val rule = Paint().apply { color = 0x22000000 }
    private val note = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 13f * resources.displayMetrics.scaledDensity; typeface = Fonts.body(ctx); color = 0xFF8B8780.toInt(); textAlign = Paint.Align.CENTER }

    init { background = ctx.shape(Color.WHITE, 18); contentDescription = "Kertas tanda tangan. Goreskan jari untuk menulis." }

    fun clear() { if (lines.isEmpty()) return; lines.clear(); invalidate(); onChange?.invoke(true) }
    fun undo() { if (lines.isEmpty()) return; lines.removeAt(lines.size - 1); invalidate(); onChange?.invoke(lines.isEmpty()) }

    override fun onDraw(c: Canvas) {
        val y = height * 0.74f
        c.drawRect(dp(20).toFloat(), y, width - dp(20).toFloat(), y + max(1f, dp(1).toFloat()), rule)
        if (lines.isEmpty()) c.drawText("Tanda tangan di sini", width / 2f, height * 0.46f, note)
        for (l in lines) { paint.color = l.color; c.drawPath(l.path, paint) }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        parent?.requestDisallowInterceptTouchEvent(true)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { cur = Line(arrayListOf(e.x, e.y), Path().apply { moveTo(e.x, e.y); lineTo(e.x + 0.1f, e.y) }, color).also { lines.add(it) }; if (lines.size == 1) onChange?.invoke(false) }
            MotionEvent.ACTION_MOVE -> cur?.let { l -> for (h in 0 until e.historySize) add(l, e.getHistoricalX(h), e.getHistoricalY(h)); add(l, e.x, e.y) }
            MotionEvent.ACTION_UP -> { cur = null; performClick() }
            MotionEvent.ACTION_CANCEL -> { cur?.let { lines.remove(it) }; cur = null; onChange?.invoke(lines.isEmpty()) }
        }
        invalidate(); return true
    }
    override fun performClick(): Boolean { super.performClick(); return true }

    private fun add(l: Line, x: Float, y: Float) {
        val n = l.pts.size; val px = l.pts[n - 2]; val py = l.pts[n - 1]
        if (Math.hypot((x - px).toDouble(), (y - py).toDouble()) < 1.5) return
        l.pts.add(x); l.pts.add(y); l.path.reset(); FormView.smooth(l.path, l.pts.toFloatArray())
    }

    /** Goresan yang sudah dipotong pas ke tepinya; null = belum ada. */
    fun ink(): FormInk? {
        if (lines.isEmpty()) return null
        val q = thick * 0.8f
        val x0 = lines.minOf { l -> l.pts.filterIndexed { i, _ -> i % 2 == 0 }.min() } - q; val y0 = lines.minOf { l -> l.pts.filterIndexed { i, _ -> i % 2 == 1 }.min() } - q
        val x1 = lines.maxOf { l -> l.pts.filterIndexed { i, _ -> i % 2 == 0 }.max() } + q; val y1 = lines.maxOf { l -> l.pts.filterIndexed { i, _ -> i % 2 == 1 }.max() } + q
        return FormInk(max(1f, x1 - x0), max(1f, y1 - y0), lines.map { l -> FormInk.Stroke(FloatArray(l.pts.size) { i -> l.pts[i] - if (i % 2 == 0) x0 else y0 }, thick, l.color) })
    }
}

/** Potongan antarmuka pengisian formulir: tanda tangan, daftar pilihan, data diri. */
object FormUi {
    private val INKS = intArrayOf(0xFF111827.toInt(), 0xFF0B1F6B.toInt(), 0xFF1D4ED8.toInt())
    private val INK_NAMES = arrayOf("hitam", "biru tua", "biru")

    /** Foto tanda tangan → [FormInk]: tepi kosong dipotong, ukuran dibatasi supaya berkasnya tetap kecil. */
    fun ink(src: Bitmap): FormInk? {
        val soft = if (src.config == Bitmap.Config.ARGB_8888) src else src.copy(Bitmap.Config.ARGB_8888, false) ?: return null
        val w = soft.width; val h = soft.height; val row = IntArray(w)
        var l = w; var t = h; var r = -1; var b = -1
        for (y in 0 until h) { soft.getPixels(row, 0, w, 0, y, w, 1); for (x in 0 until w) if (row[x] ushr 24 > 24) { if (x < l) l = x; if (x > r) r = x; if (y < t) t = y; if (y > b) b = y } }
        if (r < l || b < t) return null
        val cut = Bitmap.createBitmap(soft, l, t, r - l + 1, b - t + 1); val k = min(1f, 900f / max(cut.width, cut.height))
        val fit = if (k < 1f) Bitmap.createScaledBitmap(cut, max(1, (cut.width * k).toInt()), max(1, (cut.height * k).toInt()), true) else cut
        val pw = fit.width; val ph = fit.height; val px = IntArray(pw * ph); fit.getPixels(px, 0, pw, 0, 0, pw, ph)
        val rgb = ByteArray(pw * ph * 3); val a = ByteArray(pw * ph)
        for (i in px.indices) { val c = px[i]; a[i] = (c ushr 24).toByte(); rgb[3 * i] = (c shr 16).toByte(); rgb[3 * i + 1] = (c shr 8).toByte(); rgb[3 * i + 2] = c.toByte() }
        return FormInk(pw.toFloat(), ph.toFloat(), rgb = rgb, alpha = a, pw = pw, ph = ph)
    }

    private fun last(ctx: Context) = File(ctx.filesDir, "ttd/terakhir.png")   // sama dengan alat Tanda tangan PDF
    fun lastInk(ctx: Context): FormInk? = try { last(ctx).takeIf { it.isFile }?.let { BitmapFactory.decodeFile(it.path) }?.let { ink(it) } } catch (_: Throwable) { null }
    private fun remember(ctx: Context, g: FormInk) {
        Perf.io.execute {
            try {
                val b = if (g.rgb != null) FormView.picture(g) else {
                    val k = min(3f, 1000f / max(g.w, g.h)); val b = Bitmap.createBitmap(max(1, (g.w * k).toInt()), max(1, (g.h * k).toInt()), Bitmap.Config.ARGB_8888); val c = Canvas(b); c.scale(k, k)
                    val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
                    for (s in g.strokes) { p.color = s.color; p.strokeWidth = s.width; c.drawPath(Path().also { FormView.smooth(it, s.pts) }, p) }
                    b
                }
                val f = last(ctx); f.parentFile?.mkdirs(); val tmp = File(f.parentFile, f.name + ".part")
                tmp.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }; Durable.commit(tmp, f)
            } catch (_: Throwable) {}
        }
    }

    /** Lembar tanda tangan: gores baru, dari foto, atau dari pustaka. [remembered] = false untuk dokumen terkunci. */
    fun sign(act: AppCompatActivity, title: String, pickPhoto: ((Uri) -> Unit) -> Unit, keep: Boolean, done: (FormInk) -> Unit) = act.sheet { body, dismiss ->
        act.sheetHeader(body, R.drawable.ic_sign, C.ACCENT, C.BLUE_BG, title, "Gores dengan jari, ambil dari foto, atau pakai yang tersimpan", dismiss)
        val box = act.vbox().apply { setPadding(dp(20), dp(14), dp(20), dp(8)) }
        val pad = InkPad(act)
        // latar abu tipis: kertas putihnya terbaca jelas tanpa garis tepi
        box.add(FrameLayout(act).apply { background = act.shape(C.SURFACE2, 24); setPadding(dp(6), dp(6), dp(6), dp(6)); addView(pad, FrameLayout.LayoutParams(MATCH, act.dp(196))) })
        val row = act.hbox()
        val dots = ArrayList<FrameLayout>()
        fun paint() = dots.forEachIndexed { i, v ->
            v.removeAllViews(); val on = pad.color == INKS[i]; v.isSelected = on; v.contentDescription = "Tinta ${INK_NAMES[i]}" + if (on) ", dipilih" else ""
            if (on) v.addView(act.icon(R.drawable.ic_check, Color.WHITE, 16), FrameLayout.LayoutParams(act.dp(16), act.dp(16), Gravity.CENTER))
        }
        INKS.forEachIndexed { i, c -> val v = FrameLayout(act).apply { background = act.shape(c, 100); tappable("Tinta ${INK_NAMES[i]}") { pad.color = c; paint(); dots[i].boing(0.7f) } }; dots.add(v); row.add(v, w = act.dp(36), h = act.dp(36), side = 5) }
        paint()
        val undo = act.iconBtn(R.drawable.ic_undo, "Hapus goresan terakhir") { pad.undo() }; val wipe = act.iconBtn(R.drawable.ic_trash, "Ulangi dari awal") { pad.clear() }
        row.addView(View(act), LinearLayout.LayoutParams(0, 1, 1f)); row.add(undo, w = act.dp(48), h = act.dp(48)); row.add(wipe, w = act.dp(48), h = act.dp(48))
        box.add(row, top = 10)
        body.add(box)

        // tersimpan: yang terakhir dipakai, lalu isi pustaka
        val stock = act.hbox(); val strip = HorizontalScrollView(act).apply { isHorizontalScrollBarEnabled = false; clipToPadding = false; setPadding(dp(20), 0, dp(20), 0); addView(stock); visibility = View.GONE }
        body.add(strip, top = 6)
        fun use(g: FormInk) { dismiss(); if (keep) remember(act, g); done(g) }
        Perf.io.execute {
            val l = (listOf(last(act)) + SignatureManager.listFiles(act)).filter { it.isFile }.take(12).mapNotNull { f -> try { BitmapFactory.decodeFile(f.path)?.let { b -> ink(b)?.let { b to it } } } catch (_: Throwable) { null } }
            act.runOnUiThread {
                if (l.isEmpty() || act.isDestroyed) return@runOnUiThread
                l.forEachIndexed { i, (b, g) ->
                    stock.add(ImageView(act).apply { setImageBitmap(b); scaleType = ImageView.ScaleType.FIT_CENTER; background = act.shape(Color.WHITE, 14); setPadding(dp(10), dp(8), dp(10), dp(8)); tappable(if (i == 0) "Pakai tanda tangan terakhir" else "Pakai tanda tangan tersimpan ${i + 1}") { use(g) }; springPress(0.94f) }, w = act.dp(112), h = act.dp(60), side = 4)
                }
                strip.visibility = View.VISIBLE; stock.cascadeIn(dyDp = 10, fade = true)
            }
        }
        val bar = act.hbox().apply { setPadding(dp(20), dp(12), dp(20), dp(16)) }
        bar.add(act.btn("Dari foto", false, C.ACCENT, R.drawable.ic_image) { dismiss(); pickPhoto { u -> act.work("Membuang latar kertas…", { val raw = Pdf.decode(act, u, 1400); try { ink(Pdf.extractTransparentSignature(raw)) } finally { raw.recycle() } }) { r -> r.onSuccess { g -> if (g == null) act.toast("Tanda tangan di foto itu tidak terlihat. Coba foto yang lebih terang.") else { if (keep) remember(act, g); done(g) } }.onFailure { act.fail(it) } } } }, w = WRAP)
        val ok = act.btn("Pakai", true, C.ACCENT, R.drawable.ic_check) { pad.ink()?.let { use(it) } ?: run { pad.shake(6); act.toast("Gores dulu tanda tangannya") } }
        bar.add(ok, w = 0, weight = 1f, side = 6)
        body.add(bar)
        fun dim(e: Boolean) { val a = if (e) 0.35f else 1f; for (v in listOf<View>(undo, wipe)) if (Motion.on()) v.animate().alpha(a).setDuration(Motion.FAST).start() else v.alpha = a; if (!e) ok.boing(0.96f) }
        undo.alpha = 0.35f; wipe.alpha = 0.35f; pad.onChange = { dim(it) }
    }

    /** Semua pilihan sebuah isian, dengan pencarian bila panjang. [done] menerima nilai barunya. */
    fun choose(act: AppCompatActivity, x: PdfForm.Field, now: String, done: (String) -> Unit) = act.sheet { body, dismiss ->
        val picks = x.picks(now).toMutableList()
        act.sheetHeader(body, R.drawable.ic_checklist, C.ACCENT, C.BLUE_BG, x.label.ifEmpty { "Pilih salah satu" }, if (x.many) "Boleh lebih dari satu" else "${x.opts.size} pilihan", dismiss)
        val list = act.vbox().apply { setPadding(dp(12), dp(8), dp(12), dp(4)) }
        val marks = HashMap<String, View>()
        fun fill(q: String) {
            list.removeAllViews(); marks.clear()
            val l = x.opts.filter { q.isBlank() || it.label.contains(q.trim(), true) }
            for (o in l.take(300)) {
                val row = act.hbox().apply { setPadding(dp(14), dp(4), dp(10), dp(4)) }
                val on = o.value in picks
                row.background = act.shape(if (on) C.PRIMARY_C else Color.TRANSPARENT, 14); row.setTag(R.id.fill_color, if (on) C.PRIMARY_C else Color.TRANSPARENT)
                row.add(act.tv(o.label.ifBlank { "(kosong)" }, 15f, C.TEXT, on), w = 0, weight = 1f)
                val v = act.icon(R.drawable.ic_check, C.ON_PRIMARY_C, 20).apply { alpha = if (on) 1f else 0f }; marks[o.value] = v; row.add(v, w = act.dp(20), h = act.dp(20), side = 6)
                row.tappable(o.label + if (on) ", dipilih" else "") {
                    if (x.many) {
                        val add = o.value !in picks; if (add) picks.add(o.value) else picks.remove(o.value)
                        v.alpha = if (add) 1f else 0f; v.boing(0.5f); row.background = act.shape(if (add) C.PRIMARY_C else Color.TRANSPARENT, 14); row.contentDescription = o.label + if (add) ", dipilih" else ""
                    } else { v.alpha = 1f; v.boing(0.5f); haptic(row); row.postDelayed({ dismiss(); done(o.value) }, if (Motion.on()) 110L else 0L) }
                }
                list.add(row, h = WRAP, top = 1)
            }
            if (l.isEmpty()) list.add(act.tv("Tidak ada pilihan bernama \"${q.trim()}\"", 14f, C.MUTED).apply { gravity = Gravity.CENTER; setPadding(0, dp(24), 0, dp(24)) })
        }
        if (x.opts.size > 10) body.add(act.field("Cari pilihan").apply { doOnText { fill(it) } }, top = 10, side = 20)
        fill(""); body.add(list)
        val bar = act.hbox().apply { setPadding(dp(20), dp(8), dp(20), dp(16)) }
        if (now.isNotEmpty() && !x.required) bar.add(act.btn("Kosongkan", false) { dismiss(); done("") }, w = WRAP)
        if (x.many) bar.add(act.btn("Pakai pilihan", true, C.ACCENT, R.drawable.ic_check) { dismiss(); done(x.opts.filter { it.value in picks }.joinToString("\n") { it.value }) }, w = 0, weight = 1f, side = 6)
        if (bar.childCount > 0) body.add(bar) else body.add(View(act), h = act.dp(12))
    }

    fun EditText.doOnText(f: (String) -> Unit) = addTextChangedListener(object : android.text.TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        override fun afterTextChanged(s: android.text.Editable?) = f(s?.toString().orEmpty())
    })

    fun input(h: PdfForm.Hint): Int = when (h) {
        PdfForm.Hint.EMAIL -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
        PdfForm.Hint.PHONE -> InputType.TYPE_CLASS_PHONE
        PdfForm.Hint.NUMBER -> InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL or InputType.TYPE_NUMBER_FLAG_SIGNED
        PdfForm.Hint.DATE -> InputType.TYPE_CLASS_DATETIME or InputType.TYPE_DATETIME_VARIATION_DATE
        PdfForm.Hint.TIME -> InputType.TYPE_CLASS_DATETIME or InputType.TYPE_DATETIME_VARIATION_TIME
        PdfForm.Hint.NAME -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
        PdfForm.Hint.LONG -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        PdfForm.Hint.PLAIN -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
    }

    /** Lembar data diri: diisi sekali, dipakai di semua formulir. */
    fun profile(act: AppCompatActivity, data: Map<String, String>, done: (Map<String, String>) -> Unit) = act.sheet { body, dismiss ->
        act.sheetHeader(body, R.drawable.ic_user, C.ACCENT, C.BLUE_BG, "Data Diri", "Dipakai untuk mengisi formulir dengan sekali ketuk", dismiss)
        val box = act.vbox().apply { setPadding(dp(20), dp(12), dp(20), dp(4)) }
        box.add(act.iconPill(R.drawable.ic_shield, "Terenkripsi dan hanya ada di HP ini", C.SUCCESS_T, C.SUCCESS_C), w = WRAP)
        val fields = LinkedHashMap<String, EditText>()
        for (k in FormProfile.KEYS) {
            if (k.id == "ttl") continue
            box.add(act.tv(k.title, 13f, C.MUTED), top = 12)
            val f = act.field(when (k.id) { "lahir" -> "hh/bb/tttt"; "kelamin" -> "Laki-laki atau Perempuan"; "telepon" -> "0812…"; "alamat" -> "Jalan, nomor rumah, RT/RW"; else -> "" }).apply { inputType = input(k.hint); setText(data[k.id].orEmpty()); isSingleLine = true; contentDescription = k.title }
            fields[k.id] = f; box.add(f, top = 4)
        }
        body.add(box)
        val bar = act.hbox().apply { setPadding(dp(20), dp(12), dp(20), dp(16)) }
        if (data.isNotEmpty()) bar.add(act.btn("Hapus semua", false, C.RED) { act.confirm("Hapus data diri?", "Semua data diri di HP ini dihapus. Formulir yang sudah diisi tidak berubah.", "Hapus") { dismiss(); done(emptyMap()) } }, w = WRAP)
        bar.add(act.btn("Simpan", true, C.ACCENT, R.drawable.ic_check) {
            val out = fields.mapValues { it.value.text.toString().trim() }.filterValues { it.isNotEmpty() }.toMutableMap()
            val d = out["lahir"]?.let { FormScript.moment(it, "dd/mm/yyyy") }
            if (out["lahir"] != null && d == null) { fields["lahir"]?.shake(6); act.toast("Tanggal lahir belum tepat. Contoh: 26/12/1998"); return@btn }
            if (d != null) out["lahir"] = FormScript.print(d, "dd/mm/yyyy", true)
            dismiss(); done(out)
        }, w = 0, weight = 1f, side = 6)
        body.add(bar)
    }
}
