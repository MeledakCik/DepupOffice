package cloud.depup.office

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Anti-penyadapan Dokumen Terlindungi — longgar untuk sekolah/kantor, hanya blokir penyadap yang aktif. */
class NetGuardTest {

    @Test
    fun cleanEnvironmentHasNoFindings() {
        assertEquals(emptyList<String>(), NetGuard.evaluate(listOf(null, "", "  "), emptyList(), false))
    }

    @Test
    fun schoolOrOfficeSetupIsAllowed() {
        // proxy kantor/sekolah + VPN kantor, tanpa aplikasi penyadap
        assertEquals(emptyList<String>(), NetGuard.evaluate(listOf("proxy.sekolah.sch.id", "10.0.0.1"), emptyList(), true))
        // aplikasi penyadap terpasang tapi tidak berjalan (tanpa VPN)
        assertEquals(emptyList<String>(), NetGuard.evaluate(emptyList(), listOf("com.emanuelef.remote_capture"), false))
    }

    @Test
    fun activeInterceptionIsBlocked() {
        assertEquals(listOf(NetGuard.CAPTURE_ACTIVE), NetGuard.evaluate(emptyList(), listOf("com.guoshi.httpcanary"), true))
        assertEquals(listOf(NetGuard.LOCAL_PROXY), NetGuard.evaluate(listOf("127.0.0.1"), emptyList(), false))
        assertEquals(listOf(NetGuard.LOCAL_PROXY), NetGuard.evaluate(listOf("localhost"), emptyList(), false))
        assertEquals(listOf(NetGuard.LOCAL_PROXY), NetGuard.evaluate(listOf("[::1]"), emptyList(), false))
    }

    @Test
    fun everyFindingHasHumanDescription() {
        for (c in listOf(NetGuard.CAPTURE_ACTIVE, NetGuard.LOCAL_PROXY)) assertTrue(c, !NetGuard.describe(c).isNullOrBlank())
    }

    /** Tanpa <queries>, Android 11+ menyembunyikan paket: deteksi aplikasi penyadap akan selalu "aman". */
    @Test
    fun manifestDeclaresQueriesForAllCapturePackages() {
        val manifest = listOf("src/main/AndroidManifest.xml", "app/src/main/AndroidManifest.xml").map(::File).first { it.exists() }.readText()
        for (p in NetGuard.CAPTURE_PACKAGES) assertTrue("queries tidak memuat $p", manifest.contains("<package android:name=\"$p\" />"))
    }
}
