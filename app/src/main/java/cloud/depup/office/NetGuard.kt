package cloud.depup.office

import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.os.Build
import java.net.NetworkInterface

/**
 * Anti-penyadapan lalu lintas untuk Dokumen Terlindungi (HTTP Canary, Packet Capture, PCAPdroid, Reqable, ProxyPin,
 * HTTP Toolkit, dan sejenisnya).
 *
 * Dokumen Terlindungi TIDAK pernah dikirim lewat jaringan (dekripsi sepenuhnya offline), jadi tidak ada API yang bisa
 * di-replay/diinjeksi dari Burp Suite atau Postman. Yang dicegah di sini adalah penyadap yang SEDANG AKTIF di perangkat.
 *
 * Sengaja TIDAK ketat, agar HP sekolah/kantor tetap bisa membuka dokumen:
 *  - proxy kantor/sekolah (alamat jaringan biasa) — DIIZINKAN;
 *  - sertifikat CA yang dipasang MDM/instansi — DIIZINKAN (tidak diperiksa);
 *  - VPN biasa (VPN kantor, VPN privasi) — DIIZINKAN;
 *  - aplikasi penyadap yang hanya terpasang tapi tidak berjalan — DIIZINKAN.
 * Yang diblokir hanya tanda yang jelas berasal dari alat penyadap:
 *  - aplikasi penangkap paket terpasang DAN terowongan VPN sedang aktif (cara kerja HTTP Canary/PCAPdroid/Reqable);
 *  - proxy sistem yang mengarah ke perangkat itu sendiri (127.0.0.1/localhost: ProxyPin, Reqable, mitmproxy di Termux).
 * Pemeriksaan yang gagal TIDAK memblokir (fail-open) supaya HP dengan kebijakan instansi tidak terkunci tanpa sebab.
 */
object NetGuard {
    /** Aplikasi penangkap/pengubah lalu lintas yang umum di Android. */
    val CAPTURE_PACKAGES = listOf(
        "com.guoshi.httpcanary",                 // HTTP Canary
        "com.guoshi.httpcanary.premium",
        "app.greyshirts.sslcapture",             // Packet Capture
        "com.minhui.networkcapture",             // NetCapture
        "com.minhui.networkcapture.pro",
        "com.emanuelef.remote_capture",          // PCAPdroid
        "com.reqable.android",                   // Reqable
        "com.network.proxy",                     // ProxyPin
        "tech.httptoolkit.android.v1",           // HTTP Toolkit
        "jp.co.taosoftware.android.packetcapture", // tPacketCapture
        "com.egorovandreyrm.pcapremote",         // PCAP Remote
        "org.proxydroid"                         // ProxyDroid
    )

    /** Kode temuan (lihat [describe]). */
    const val CAPTURE_ACTIVE = "net-capture-active"
    const val LOCAL_PROXY = "net-local-proxy"

    /** Logika murni (diuji unit): temuan dari fakta lingkungan yang sudah dikumpulkan. */
    fun evaluate(proxyHosts: List<String?>, installedCapture: List<String>, vpnActive: Boolean): List<String> {
        val f = ArrayList<String>(2)
        if (installedCapture.isNotEmpty() && vpnActive) f += CAPTURE_ACTIVE
        if (proxyHosts.any { isLoopback(it) }) f += LOCAL_PROXY
        return f
    }

    /** Proxy ke perangkat sendiri = penyadap lokal. Proxy ke alamat jaringan (proxy kantor/sekolah) bukan temuan. */
    internal fun isLoopback(host: String?): Boolean {
        val h = host?.trim()?.lowercase()?.removePrefix("[")?.removeSuffix("]").orEmpty()
        if (h.isEmpty()) return false
        return h == "localhost" || h.endsWith(".localhost") || h.startsWith("127.") || h == "::1" || h == "0.0.0.0"
    }

    /** Pemeriksaan segar; error pemeriksaan tidak memblokir. Jalankan di luar thread utama. */
    fun findings(ctx: Context): List<String> {
        val c = ctx.applicationContext
        val hosts = try { proxyHosts(c) } catch (_: Throwable) { emptyList() }
        val apps = try { installedCapture(c) } catch (_: Throwable) { emptyList() }
        val vpn = apps.isNotEmpty() && (try { vpnActive() } catch (_: Throwable) { false })
        return evaluate(hosts, apps, vpn)
    }

    private fun proxyHosts(c: Context): List<String?> {
        val list = ArrayList<String?>()
        list += System.getProperty("http.proxyHost")
        list += System.getProperty("https.proxyHost")
        list += System.getProperty("socksProxyHost")
        c.getSystemService(ConnectivityManager::class.java)?.defaultProxy?.let { list += it.host }
        return list
    }

    /** Terowongan VPN aktif (tun/ppp/ipsec) — tanpa izin tambahan. */
    private fun vpnActive(): Boolean {
        val all = NetworkInterface.getNetworkInterfaces() ?: return false
        return all.toList().any { ni ->
            val n = ni.name.orEmpty().lowercase()
            ni.isUp && (n.startsWith("tun") || n.startsWith("ppp") || n.startsWith("ipsec") || n.startsWith("tap"))
        }
    }

    private fun installedCapture(c: Context): List<String> {
        val pm = c.packageManager
        return CAPTURE_PACKAGES.filter { name ->
            try {
                if (Build.VERSION.SDK_INT >= 33) pm.getPackageInfo(name, PackageManager.PackageInfoFlags.of(0))
                else @Suppress("DEPRECATION") pm.getPackageInfo(name, 0)
                true
            } catch (_: PackageManager.NameNotFoundException) { false }
        }
    }

    fun describe(code: String): String? = when (code) {
        CAPTURE_ACTIVE -> "aplikasi penyadap lalu lintas sedang aktif (mis. HTTP Canary/PCAPdroid) — hentikan penangkapannya lalu coba lagi"
        LOCAL_PROXY -> "proxy penyadap di perangkat ini aktif (127.0.0.1/localhost) — matikan proxy-nya lalu coba lagi"
        else -> null
    }
}
