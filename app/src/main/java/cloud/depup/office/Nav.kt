package cloud.depup.office

import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.os.SystemClock

/**
 * Penjaga back stack (Modul 05 Navigation Architecture): tujuan yang SAMA — layar yang sama untuk berkas / data yang
 * sama — tidak boleh terbuka dua kali karena ketukan berulang, tautan / berkas eksternal yang dikirim dua kali, atau
 * dua pintu masuk yang terpicu bersamaan. Identitas tujuan = intent (komponen + data + extra), tanpa flag.
 *
 * Bila duplikat muncul selagi tujuan aslinya masih hidup di atas tumpukan dan baru saja dibuka (< 2 dtk), duplikat
 * langsung ditutup sebelum tampil (idempoten) — tujuan asli, draf & posisinya tidak tersentuh. Layar yang dibuat ulang
 * sistem (rotasi / pemulihan setelah proses dimatikan, savedInstanceState ≠ null) tidak pernah dianggap duplikat.
 */
object Nav : Application.ActivityLifecycleCallbacks {
    private const val WINDOW_MS = 2000L
    private class Entry(val key: String, val at: Long, val act: java.lang.ref.WeakReference<Activity>)
    private val live = ArrayList<Entry>()

    fun init(app: Application) = app.registerActivityLifecycleCallbacks(this)

    private fun keyOf(a: Activity): String? {
        if (a is MainActivity) return null   // beranda punya alurnya sendiri (onNewIntent)
        val i = a.intent ?: return null
        return try { android.content.Intent(i).apply { flags = 0 }.toUri(0) } catch (_: Throwable) { null }
    }

    override fun onActivityCreated(a: Activity, saved: Bundle?) {
        live.removeAll { e -> e.act.get().let { it == null || it.isDestroyed } }
        if (saved != null) return
        val k = keyOf(a) ?: return
        val now = SystemClock.uptimeMillis()
        val dup = live.any { e -> e.key == k && now - e.at < WINDOW_MS && e.act.get()?.isFinishing == false }
        if (dup) {
            a.finish()
            a.overridePendingTransition(0, 0)
            return
        }
        live.add(Entry(k, now, java.lang.ref.WeakReference(a)))
    }

    override fun onActivityDestroyed(a: Activity) { live.removeAll { e -> e.act.get().let { it == null || it === a } } }
    override fun onActivityStarted(a: Activity) {}
    override fun onActivityResumed(a: Activity) {}
    override fun onActivityPaused(a: Activity) {}
    override fun onActivityStopped(a: Activity) {}
    override fun onActivitySaveInstanceState(a: Activity, b: Bundle) {}
}
