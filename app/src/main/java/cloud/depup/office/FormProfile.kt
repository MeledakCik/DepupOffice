package cloud.depup.office

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * "Data diri": nama, NIK, alamat, dan sejenisnya yang selalu ditanyakan formulir, supaya cukup diketik sekali. Bagian ini
 * hanya mencocokkan label isian dengan datanya (murni, tanpa Android); penyimpanannya di [FormVault].
 */
object FormProfile {
    class Key(val id: String, val title: String, internal val rx: Regex, val hint: PdfForm.Hint = PdfForm.Hint.PLAIN)

    private fun k(id: String, title: String, rx: String, hint: PdfForm.Hint = PdfForm.Hint.PLAIN) = Key(id, title, Regex("(?<![a-z])(?:$rx)(?![a-z])"), hint)

    val KEYS = listOf(
        k("nama", "Nama lengkap", "nama lengkap|nama terang|nama pemohon|nama peserta|nama siswa|nama mahasiswa|nama karyawan|nama pegawai|nama|full ?name|name", PdfForm.Hint.NAME),
        k("nik", "NIK / No. KTP", "nik|no\\.? ?ktp|nomor ktp|nomor induk kependudukan|no\\.? identitas", PdfForm.Hint.NUMBER),
        k("ttl", "Tempat, tanggal lahir", "tempat ?(?:,|/|&|dan|-)? ?(?:tanggal|tgl)\\.? ?lahir|ttl"),
        k("tempat", "Tempat lahir", "tempat lahir|kota lahir|place of birth|birth ?place"),
        k("lahir", "Tanggal lahir", "tanggal lahir|tgl\\.? ?lahir|date of birth|birth ?date|dob", PdfForm.Hint.DATE),
        k("kelamin", "Jenis kelamin", "jenis kelamin|kelamin|gender|sex"),
        k("alamat", "Alamat", "alamat lengkap|alamat rumah|alamat domisili|alamat sesuai ktp|alamat|home address|street address|address"),
        k("rtrw", "RT/RW", "rt ?/ ?rw"),
        k("desa", "Kelurahan/Desa", "kelurahan|desa|kel\\.? ?/ ?desa"),
        k("camat", "Kecamatan", "kecamatan|kec\\."),
        k("kota", "Kabupaten/Kota", "kabupaten|kota|kab\\.? ?/ ?kota|city"),
        k("prov", "Provinsi", "provinsi|propinsi|province|state"),
        k("pos", "Kode pos", "kode ?pos|postal code|postcode|zip(?: code)?", PdfForm.Hint.NUMBER),
        k("telepon", "No. HP / WhatsApp", "no\\.? ?hp|no\\.? ?wa|no\\.? ?hp ?/ ?wa|no\\.? ?telp?\\.?|nomor telepon|nomor hp|nomor handphone|nomor whatsapp|telepon|telp\\.?|handphone|whatsapp|hp|phone(?: number)?|mobile", PdfForm.Hint.PHONE),
        k("email", "Email", "e-?mail(?: address)?|surel|alamat email", PdfForm.Hint.EMAIL),
        k("agama", "Agama", "agama|religion"),
        k("kerja", "Pekerjaan", "pekerjaan|occupation|profesi"),
        k("warga", "Kewarganegaraan", "kewarganegaraan|warga negara|nationality|citizenship")
    )
    private val BY = KEYS.associateBy { it.id }
    fun key(id: String) = BY[id]

    /** Data milik orang lain di formulir yang sama tidak boleh terisi data diri. */
    private val OTHER = Regex("(?<![a-z])(ayah|ibu|bapak|wali|orang ?tua|suami|istri|isteri|pasangan|anak|saudara|keluarga|darurat|emergency|father|mother|spouse|guardian|parent|sekolah|school|perusahaan|company|instansi|kantor|office|bank|rekening|saksi|witness|pihak kedua|atasan|dosen|guru|referensi|reference|panggilan|nickname|barang|produk|product|kegiatan|acara|event|proyek|project|toko|usaha|business|user ?name|file ?name|ibu kandung|penerima|recipient)(?![a-z])")

    /** Data diri yang ditanyakan isian ini, atau null. */
    fun match(x: PdfForm.Field): Key? {
        if (x.kind != PdfForm.Kind.TEXT && x.kind != PdfForm.Kind.COMBO || x.secret) return null
        return match(x.label) ?: match(PdfForm.nice(x.name))
    }

    fun match(label: String): Key? {
        val s = label.lowercase().replace(Regex("\\(.*?\\)|\\*"), " ").replace(Regex("\\s+"), " ").trim(' ', ':', '.')
        if (s.isEmpty() || s.length > 48 || OTHER.containsMatchIn(s) || Regex("\\d$").containsMatchIn(s)) return null
        // "alamat email" itu email, "tempat, tanggal lahir" bukan tanggal: yang cocok paling panjang yang menang
        return KEYS.mapNotNull { key -> key.rx.findAll(s).maxOfOrNull { it.value.length }?.let { key to it } }.maxByOrNull { (key, n) -> n * 10 - KEYS.indexOf(key) * 0.1 }
            ?.takeIf { (_, n) -> n * 2 >= s.length || s.startsWith("no") }?.first
    }

    /** Nilai data [id] untuk isian [x] dalam bentuk yang diminta isian itu. */
    fun value(form: PdfForm, x: PdfForm.Field, data: Map<String, String>): String? {
        val k = match(x) ?: return null
        val raw = when (k.id) {
            "ttl" -> listOfNotNull(data["tempat"]?.takeIf { it.isNotBlank() }, data["lahir"]?.takeIf { it.isNotBlank() }?.let { d -> FormScript.moment(d, "dd/mm/yyyy")?.let { FormScript.print(it, "d mmmm yyyy", form.local) } ?: d }).joinToString(", ")
            else -> data[k.id].orEmpty()
        }
        if (raw.isBlank()) return null
        if (k.id == "lahir") return FormScript.moment(raw, "dd/mm/yyyy")?.let { FormGuess.date(form, x, it)[x] } ?: raw
        if (x.kind == PdfForm.Kind.COMBO) return x.opts.firstOrNull { it.label.equals(raw, true) || it.value.equals(raw, true) }?.value ?: raw.takeIf { x.editable }
        val v = if (x.comb || x.hint == PdfForm.Hint.NUMBER) raw.filter { it.isLetterOrDigit() } else raw
        return if (x.maxLen > 0 && v.length > x.maxLen) null else FormScript.accept(v, x.format, x.range, form.local).let { if (it.error != null) null else it.raw }
    }

    /** Semua isian kosong yang datanya sudah ada, termasuk centang "Laki-laki"/"Perempuan". */
    fun fill(st: FormState, data: Map<String, String>): Map<PdfForm.Field, String> {
        if (data.isEmpty()) return emptyMap()
        val out = LinkedHashMap<PdfForm.Field, String>()
        for (x in st.todo()) if (st.empty(x)) {
            value(st.form, x, data)?.let { out[x] = it }
            val g = data["kelamin"].orEmpty()
            if (g.isNotBlank() && x.kind == PdfForm.Kind.CHECK && same(x.label, g)) out[x] = x.spots[0].on
            if (g.isNotBlank() && x.kind == PdfForm.Kind.RADIO) x.spots.firstOrNull { same(it.option, g) || same(it.on, g) }?.let { out[x] = it.on }
        }
        return out
    }

    private fun same(a: String, b: String): Boolean {
        fun n(s: String) = when (s.lowercase().trim().replace(Regex("[^a-z]"), "")) { "lakilaki", "pria", "male", "lelaki", "l" -> "L"; "perempuan", "wanita", "female", "p" -> "P"; else -> "" }
        return n(a).isNotEmpty() && n(a) == n(b)
    }

    /** Data diri yang bisa dipelajari dari formulir yang baru diisi; hanya yang belum ada di [data]. */
    fun learn(st: FormState, data: Map<String, String>): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        for (x in st.todo()) {
            if (st.empty(x)) continue
            val k = match(x) ?: continue
            if (k.id == "ttl" || k.id in out || !data[k.id].isNullOrBlank()) continue
            val v = st.shown(x).text.trim()
            out[k.id] = if (k.id == "lahir") FormScript.moment(v, (x.format as? FormScript.Format.Date)?.pattern ?: "dd/mm/yyyy")?.let { FormScript.print(it, "dd/mm/yyyy", true) } ?: continue else if (v.length < 2) continue else v
        }
        return out
    }
}

/** Penyimpanan data diri: terenkripsi AES-GCM dengan kunci Android Keystore, hanya di HP ini, tidak ikut dicadangkan. */
object FormVault {
    private const val ALIAS = "depup.form.profile.v1"
    private const val PREFS = "depup_form_profile"

    private fun key(): SecretKey = synchronized(this) {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return@synchronized it }
        val g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        g.init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build())
        g.generateKey()
    }

    /** Lambat (Keystore): panggil dari thread latar. Kosong bila belum ada atau tidak bisa dibuka. */
    fun load(ctx: Context): Map<String, String> = try {
        val raw = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("data", null)
        if (raw == null) emptyMap() else {
            val b = Base64.decode(raw, Base64.NO_WRAP)
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, b, 0, 12))
            val j = org.json.JSONObject(String(c.doFinal(b, 12, b.size - 12), Charsets.UTF_8))
            FormProfile.KEYS.mapNotNull { k -> j.optString(k.id).takeIf { it.isNotBlank() }?.let { k.id to it } }.toMap()
        }
    } catch (_: Throwable) { emptyMap() }

    /** false = tidak tersimpan (mis. Keystore HP bermasalah). */
    fun save(ctx: Context, data: Map<String, String>): Boolean = try {
        val clean = data.filterValues { it.isNotBlank() }
        val e = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
        if (clean.isEmpty()) e.remove("data") else {
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.ENCRYPT_MODE, key())
            e.putString("data", Base64.encodeToString(c.iv + c.doFinal(org.json.JSONObject(clean).toString().toByteArray(Charsets.UTF_8)), Base64.NO_WRAP))
        }
        e.commit()
    } catch (_: Throwable) { false }
}
