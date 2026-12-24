package cloud.depup.office

import android.app.Activity
import android.graphics.Color
import android.graphics.Canvas
import android.graphics.Paint
import android.hardware.display.DisplayManager
import android.os.Build
import android.view.Display
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Mode aman untuk dokumen TERKUNCI (PDF berpassword, Word "hanya bisa diedit dengan password", Dokumen Terlindungi):
 *  - FLAG_SECURE: tangkapan layar ditolak, rekaman layar & casting hanya merekam hitam, gambar riwayat aplikasi gelap;
 *  - Android 13+: snapshot riwayat aplikasi dimatikan;
 *  - layar ditutup hitam saat: aplikasi ke latar (riwayat aplikasi), layar terpisah / jendela mengambang,
 *    layar sedang direkam (deteksi Android 15+), atau ada layar kedua (casting / mirroring ke TV/proyektor);
 *  - [netWatch] (Dokumen Terlindungi): layar ditutup bila penyadap lalu lintas muncul saat dokumen terbuka
 *    (HTTP Canary & sejenisnya, proxy lokal — [NetGuard]; proxy/CA instansi tidak); diperiksa ulang tiap kembali ke aplikasi.
 * Pasang dengan [enable]; teruskan onPause/onResume/onMultiWindowModeChanged; lepas di onDestroy.
 */
class SecureGuard(private val a: Activity) {
    var on = false; private set
    private var paused = false
    private var recording = false
    /** Aktifkan untuk Dokumen Terlindungi sebelum [enable]. */
    var netWatch = false
    private var netIssue: String? = null
    private var cover: View? = null
    private var msg: TextView? = null
    private var recCb: java.util.function.Consumer<Int>? = null
    private val dm by lazy { a.getSystemService(DisplayManager::class.java) }
    /** Hasil terakhir [extraDisplay]; dihitung ulang hanya saat layar LAIN berubah dan saat kembali ke aplikasi. */
    private var extra = false
    // Layar utama berganti refresh rate (60↔90↔120 Hz) tiap kali disentuh/diam di HP berlayar adaptif, dan setiap
    // pergantian memicu onDisplayChanged. Dulu tiap kejadian = panggilan binder getDisplays() di thread utama, tepat
    // saat gulir dimulai. Yang relevan untuk casting/mirroring hanya layar lain.
    private val dl = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(id: Int) { if (id != Display.DEFAULT_DISPLAY) displaysChanged() }
        override fun onDisplayRemoved(id: Int) { if (id != Display.DEFAULT_DISPLAY) displaysChanged() }
        override fun onDisplayChanged(id: Int) { if (id != Display.DEFAULT_DISPLAY) displaysChanged() }
    }

    private fun displaysChanged() { extra = extraDisplay(); update() }

    fun enable() {
        if (on) return
        on = true
        a.window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        AiShield.protect(a)   // Assist/AI layar, Content Capture, aksesibilitas non-alat-bantu
        if (Build.VERSION.SDK_INT >= 33) try { a.setRecentsScreenshotEnabled(false) } catch (_: Throwable) {}
        if (Build.VERSION.SDK_INT >= 35) try {
            val cb = java.util.function.Consumer<Int> { st ->
                recording = st == WindowManager.SCREEN_RECORDING_STATE_VISIBLE
                a.runOnUiThread { update() }
            }
            recording = a.windowManager.addScreenRecordingCallback(a.mainExecutor, cb) == WindowManager.SCREEN_RECORDING_STATE_VISIBLE
            recCb = cb
        } catch (_: Throwable) {}
        try { dm?.registerDisplayListener(dl, null) } catch (_: Throwable) {}
        extra = extraDisplay()
        update()
        checkNet()
    }

    /** NetGuard membaca KeyStore CA & daftar paket: dijalankan di luar thread utama. */
    private fun checkNet() {
        if (!netWatch) return
        Thread {
            // prioritas latar: tidak berebut CPU dengan frame pertama dokumen di HP 4 inti
            try { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND) } catch (_: Throwable) {}
            val f = try { NetGuard.findings(a) } catch (_: Throwable) { emptyList() }
            val why = f.firstOrNull()?.let { "Dokumen terlindungi ditutup: " + (NetGuard.describe(it) ?: it) + "." }
            a.runOnUiThread { if (on) { netIssue = why; update() } }
        }.apply { isDaemon = true; name = "depup-netguard" }.start()
    }

    fun disable() {
        if (!on) return
        on = false
        if (Build.VERSION.SDK_INT >= 35) recCb?.let { try { a.windowManager.removeScreenRecordingCallback(it) } catch (_: Throwable) {} }
        recCb = null
        try { dm?.unregisterDisplayListener(dl) } catch (_: Throwable) {}
    }

    fun onPause() { paused = true; update() }
    fun onResume() { paused = false; if (on) extra = extraDisplay(); update(); checkNet() }
    fun onMultiWindow() = update()

    /** Ada layar lain yang menampilkan isi (casting / mirroring / layar presentasi). */
    private fun extraDisplay(): Boolean = try {
        // hanya layar kategori presentasi (casting/proyektor) — layar sampul HP lipat tidak ikut terhitung
        dm?.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION)?.any { it.displayId != Display.DEFAULT_DISPLAY && it.state == Display.STATE_ON } == true
    } catch (_: Throwable) { false }

    private fun update() {
        if (!on) { cover?.visibility = View.GONE; return }
        val reason = when {
            netIssue != null -> netIssue
            recording -> "Layar sedang direkam. Dokumen terkunci tidak ditampilkan selama perekaman layar."
            a.isInMultiWindowMode -> "Dokumen terkunci tidak ditampilkan di layar terpisah atau jendela mengambang."
            extra -> "Dokumen terkunci tidak ditampilkan saat layar dibagikan ke perangkat lain (casting/mirroring)."
            paused -> ""
            else -> null
        }
        if (reason == null) { cover?.visibility = View.GONE; return }
        val c = cover ?: build().also { cover = it }
        msg?.text = reason
        msg?.visibility = if (reason.isEmpty()) View.GONE else View.VISIBLE
        c.visibility = View.VISIBLE
        c.bringToFront()
    }

    private fun build(): View {
        val box = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            setPadding(a.dp(32), a.dp(32), a.dp(32), a.dp(32))
        }
        box.addView(a.icon(R.drawable.ic_lock, Color.WHITE, 40), LinearLayout.LayoutParams(a.dp(40), a.dp(40)))
        msg = TextView(a).apply { setTextColor(0xFFDDDDDD.toInt()); textSize = 14f; gravity = Gravity.CENTER }
        box.addView(msg, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = a.dp(14) })
        val f = FrameLayout(a).apply {
            setBackgroundColor(Color.BLACK)
            isClickable = true; isFocusable = true      // sentuhan tidak tembus ke dokumen
            addView(box, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            elevation = 1000f
        }
        (a.window.decorView as ViewGroup).addView(f, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        return f
    }
}

/**
 * Tanda air berulang & berganti waktu di halaman PDF terlindungi. Isinya: ID dokumen, ID salinan aplikasi (acak,
 * dibuat sekali per pemasangan, hanya di HP ini), model HP, dan waktu — supaya foto layar bisa ditelusuri ke salinan
 * aplikasi & waktu pembukaannya.
 *
 * Warna abu tengah semi-transparan: terlihat sama samarnya di halaman PUTIH maupun latar gelap. (Dulu putih 27 %:
 * di halaman putih tidak terlihat sama sekali — juga tidak muncul di foto layar.)
 */
internal class ProtectedWatermarkView(context: Activity, docId: String) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x48808080
        textSize = context.dp(12).toFloat()
        typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
    }
    private val shortId = docId.take(8)
    private val device = Build.MODEL.orEmpty().take(24)
    private val install = installTag(context)
    private val clock = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.ROOT)
    private val ascent = -paint.fontMetrics.ascent
    private val descent = paint.fontMetrics.descent
    private val stepY = dp(92).toFloat()

    // Teks & jaraknya dihitung sekali per menit (dulu tiap onDraw: format tanggal + ukur teks).
    private var minute = -1L
    private var label = ""
    private var labelW = 0f
    private var stepX = 1f

    private val refresh = object : Runnable {
        override fun run() {
            if (!isAttachedToWindow) return
            if (nowMinute() != minute) invalidate()
            postDelayed(this, 60_000L - System.currentTimeMillis() % 60_000L + 50L)   // tepat setelah menit berganti
        }
    }

    init { isClickable = false; importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

    private fun nowMinute() = System.currentTimeMillis() / 60_000L

    private fun prepare() {
        val m = nowMinute()
        if (m == minute) return
        minute = m
        label = "DOC $shortId  •  APP $install  •  $device  •  ${clock.format(Date(m * 60_000L))}"
        labelW = paint.measureText(label)
        stepX = (labelW + dp(90)).coerceAtLeast(dp(240).toFloat())
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width; val h = height
        if (w <= 0 || h <= 0) return
        prepare()
        val cx = w / 2f; val cy = h / 2f
        // Hanya ubin yang menyentuh layar. Di ruang teks yang diputar, layar menjadi kotak setengah-lebar
        // (W·cos + H·sin)/2 × (W·sin + H·cos)/2 di sekitar pusat. Dulu digambar 9× luas layar (±84 baris teks
        // per frame di layar 1080×2400, kini ±33) — tanda air ikut digambar ulang di setiap frame saat halaman digulir.
        val hx = (w * COS + h * SIN) / 2f
        val hy = (w * SIN + h * COS) / 2f
        val x0 = gridFloor(cx - hx - labelW, stepX)
        val y0 = gridFloor(cy - hy - descent, stepY)
        val x1 = cx + hx
        val y1 = cy + hy + ascent
        val save = canvas.save()
        canvas.rotate(-ANGLE, cx, cy)
        var y = y0
        while (y <= y1) {
            var x = x0
            while (x <= x1) {
                canvas.drawText(label, x, y, paint)
                x += stepX
            }
            y += stepY
        }
        canvas.restoreToCount(save)
    }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); post(refresh) }
    override fun onDetachedFromWindow() { removeCallbacks(refresh); super.onDetachedFromWindow() }

    private companion object {
        const val ANGLE = 22f
        val COS = Math.cos(Math.toRadians(ANGLE.toDouble())).toFloat()
        val SIN = Math.sin(Math.toRadians(ANGLE.toDouble())).toFloat()
        /** Titik kisi terdekat di bawah [v]: pola tetap di tempat walau ukuran layar berubah. */
        fun gridFloor(v: Float, step: Float) = Math.floor((v / step).toDouble()).toFloat() * step
    }
}

/**
 * ID salinan aplikasi untuk tanda air: 8 karakter acak, dibuat sekali per pemasangan dan disimpan lokal. Bukan data
 * pribadi dan tidak dikirim ke mana pun — hanya tampil di tanda air supaya foto layar bisa dicocokkan dengan HP pembuka.
 */
internal fun installTag(ctx: android.content.Context): String {
    val p = ctx.getSharedPreferences("secure", android.content.Context.MODE_PRIVATE)
    p.getString("install_tag", null)?.let { return it }
    val abc = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"   // tanpa huruf/angka yang mirip (I/1, O/0)
    val rnd = java.security.SecureRandom()
    val tag = String(CharArray(8) { abc[rnd.nextInt(abc.length)] })
    p.edit().putString("install_tag", tag).apply()
    return tag
}
