package cloud.depup.office

import java.io.FileNotFoundException
import java.io.IOException

/**
 * Taksonomi kegagalan (Modul 12 Error Handling & Resilience). Satu tempat yang memetakan exception teknis menjadi
 * jenis kegagalan domain + pesan untuk pengguna: APA yang gagal, apakah perubahan AMAN, dan tindakan BERIKUTNYA.
 * Pesan tidak pernah memuat jalur berkas, nama kelas, atau jejak tumpukan (bisa berisi data pribadi).
 */
object Failure {
    enum class Kind {
        CANCELLED,      // dibatalkan pengguna / layar ditutup — bukan kegagalan, tidak ditampilkan
        PROTECTED,      // berkas berpassword
        PERMISSION,     // izin baca/tulis tidak ada atau dicabut
        STORAGE_FULL,   // ruang penyimpanan habis
        NOT_FOUND,      // berkas sudah dipindah / dihapus
        CORRUPT,        // format rusak / tidak didukung
        TOO_LARGE,      // melebihi batas aman perangkat
        OUT_OF_MEMORY,
        NETWORK,        // jaringan sementara — boleh dicoba ulang
        INTERNAL,       // bug / tak terduga
    }

    fun kind(t: Throwable): Kind {
        // urutan penting: subkelas IOException yang spesifik dulu
        var c: Throwable? = t
        while (c != null) {
            when (c) {
                is InterruptedException, is java.util.concurrent.CancellationException -> return Kind.CANCELLED
                is OutOfMemoryError -> return Kind.OUT_OF_MEMORY
                is Files.TooLargeException -> return Kind.TOO_LARGE
                is java.net.UnknownHostException, is java.net.SocketTimeoutException, is java.net.ConnectException,
                is java.net.SocketException, is javax.net.ssl.SSLException -> return Kind.NETWORK
                is java.util.zip.ZipException, is NumberFormatException -> return Kind.CORRUPT
            }
            if (c.javaClass.name == "org.xmlpull.v1.XmlPullParserException") return Kind.CORRUPT
            val msg = c.message.orEmpty()
            if (c is SecurityException) return if (msg.contains("password", true)) Kind.PROTECTED else Kind.PERMISSION
            if (msg.contains("ENOSPC") || msg.contains("No space left", true)) return Kind.STORAGE_FULL
            if (msg.contains("EACCES") || msg.contains("EPERM") || msg.contains("Permission denied", true)) return Kind.PERMISSION
            if (c is FileNotFoundException || msg.contains("ENOENT")) return Kind.NOT_FOUND
            c = c.cause.takeIf { it !== c }
        }
        return if (t is IOException) Kind.CORRUPT.takeIf { t.message?.contains("format", true) == true } ?: Kind.INTERNAL else Kind.INTERNAL
    }

    /** Kegagalan sementara yang AMAN dicoba ulang otomatis (Retry). Izin, ruang penuh & berkas rusak tidak. */
    fun transient(k: Kind) = k == Kind.NETWORK
    /** Pengguna boleh menawarkan "Coba lagi" manual (kondisi bisa berubah: ruang dikosongkan, izin diberikan). */
    fun retryable(k: Kind) = k in setOf(Kind.NETWORK, Kind.STORAGE_FULL, Kind.PERMISSION, Kind.OUT_OF_MEMORY, Kind.INTERNAL)

    fun title(k: Kind): String = when (k) {
        Kind.PROTECTED -> "Berkas dilindungi"
        Kind.PERMISSION -> "Tidak ada izin"
        Kind.STORAGE_FULL -> "Penyimpanan penuh"
        Kind.NOT_FOUND -> "Berkas tidak ditemukan"
        Kind.CORRUPT -> "Berkas tidak dapat dibaca"
        Kind.TOO_LARGE -> "Berkas terlalu besar"
        Kind.OUT_OF_MEMORY -> "Memori tidak cukup"
        Kind.NETWORK -> "Koneksi bermasalah"
        Kind.CANCELLED -> "Dibatalkan"
        Kind.INTERNAL -> "Terjadi kesalahan"
    }

    /**
     * Pesan yang sengaja ditulis aplikasi untuk pengguna (mis. "Gagal membaca file PDF") boleh ditampilkan; pesan
     * sistem (jalur berkas, errno, nama kelas) tidak.
     */
    fun userText(t: Throwable): String? {
        val m = t.message?.trim() ?: return null
        if (m.isEmpty() || m.length > 200) return null
        if (m.contains('/') || m.contains('\\') || m.contains("Exception") || m.contains("java.") ||
            Regex("""\bE[A-Z]{3,}\b""").containsMatchIn(m) || m.contains("failed:", true)) return null
        return m
    }

    /** Pesan aman: tanpa path / kelas / stack trace. [safe] = berkas asli dijamin tidak berubah oleh operasi ini. */
    fun message(k: Kind, safe: Boolean = true): String {
        val why = when (k) {
            Kind.PROTECTED -> "Berkas ini dikunci dengan password."
            Kind.PERMISSION -> "DepUp Office tidak lagi punya izin membuka atau menulis berkas ini. Buka ulang berkasnya dari aplikasi asalnya."
            Kind.STORAGE_FULL -> "Ruang penyimpanan HP habis. Kosongkan sedikit ruang, lalu coba lagi."
            Kind.NOT_FOUND -> "Berkas sudah dipindah, diganti nama, atau dihapus."
            Kind.CORRUPT -> "Format berkas rusak atau tidak didukung."
            Kind.TOO_LARGE -> "Ukurannya melebihi batas aman untuk HP ini."
            Kind.OUT_OF_MEMORY -> "Memori HP tidak cukup. Tutup aplikasi lain, lalu coba lagi."
            Kind.NETWORK -> "Periksa koneksi internet, lalu coba lagi."
            Kind.CANCELLED -> "Operasi dibatalkan."
            Kind.INTERNAL -> "Operasi tidak dapat diselesaikan."
        }
        return if (safe && k != Kind.CANCELLED) "$why\n\nBerkas asli tidak diubah." else why
    }
}
