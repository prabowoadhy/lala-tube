package com.lalatube.offline.util

import android.view.KeyEvent

/**
 * Jembatan tombol media di remote/steering wheel head unit ke layar pemutar
 * yang sedang aktif.
 *
 * Tombol media tidak selalu sampai ke Compose karena baru diteruskan ke
 * Activity ketika tidak ada view yang memakainya. Karena itu tombol "next"
 * dan "prev" ditangkap di MainActivity.onKeyDown lalu diteruskan ke handler
 * yang didaftarkan PlayerScreen selama pemutar terbuka.
 */
object PlayerRemoteKeys {

    private var nextHandler: (() -> Unit)? = null
    private var previousHandler: (() -> Unit)? = null

    /**
     * Daftarkan aksi "video berikutnya". Mengembalikan fungsi untuk
     * membatalkan pendaftaran saat pemutar ditutup.
     */
    fun registerNext(handler: () -> Unit): () -> Unit {
        nextHandler = handler
        return {
            if (nextHandler === handler) nextHandler = null
        }
    }

    /**
     * Daftarkan aksi tombol "prev" (kembali ke awal video). Mengembalikan
     * fungsi untuk membatalkan pendaftaran saat pemutar ditutup.
     */
    fun registerPrevious(handler: () -> Unit): () -> Unit {
        previousHandler = handler
        return {
            if (previousHandler === handler) previousHandler = null
        }
    }

    /**
     * Tangani tombol media dari remote.
     *
     * @return true kalau tombol dikenali dan sudah ditangani pemutar.
     */
    fun handle(keyCode: Int): Boolean {
        val handler = when (keyCode) {
            // Tombol "next" pada remote (|>>) dan variasinya.
            KeyEvent.KEYCODE_MEDIA_NEXT,
            KeyEvent.KEYCODE_MEDIA_SKIP_FORWARD,
            -> nextHandler

            // Tombol "prev" pada remote (|<<): kembali ke detik 0 / awal video.
            KeyEvent.KEYCODE_MEDIA_PREVIOUS,
            KeyEvent.KEYCODE_MEDIA_SKIP_BACKWARD,
            -> previousHandler

            else -> null
        } ?: return false
        handler()
        return true
    }
}
