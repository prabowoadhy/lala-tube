package com.lalatube.offline.data

/**
 * Satu folder sumber video yang dipantau LalaTube.
 *
 * - [path] dipakai untuk folder yang dibaca langsung lewat akses file
 *   (browser folder bawaan aplikasi).
 * - [treeUri] dipakai untuk folder SAF/DocumentsUI.
 *
 * Salah satu saja yang terisi.
 */
data class ScanRoot(
    val path: String? = null,
    val treeUri: String? = null,
    val name: String = "Folder video",
) {
    /** Kunci unik untuk mencegah folder yang sama ditambahkan dua kali. */
    val key: String get() = path ?: treeUri.orEmpty()
}
