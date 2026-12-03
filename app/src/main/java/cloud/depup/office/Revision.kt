package cloud.depup.office

/**
 * Revisi dokumen (Modul 06 State Management): satu sumber kebenaran untuk "ada perubahan yang belum tersimpan".
 * - [edit] menaikkan [current] tiap perubahan isi.
 * - [committed] dipanggil setelah simpan SUKSES dengan revisi yang ditulis (diambil saat simpan dimulai).
 *   Tulisan revisi lama yang selesai belakangan tidak pernah menurunkan [saved].
 * - [dirty] diturunkan (current ≠ saved), tidak pernah disimpan sebagai salinan kedua.
 */
class Revision {
    var current = 0L; private set
    var saved = 0L; private set
    val dirty get() = current != saved
    fun edit() { current++ }
    fun committed(rev: Long) { if (rev in (saved + 1)..current) saved = rev }
}
