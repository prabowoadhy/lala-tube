package com.lalatube.offline

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.lalatube.offline.util.PlayerRemoteKeys

class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels()
    private var receiverRegistered = false

    private val mediaReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val action = intent?.action ?: return
            if (action in MEDIA_ACTIONS) {
                Handler(Looper.getMainLooper()).postDelayed({
                    viewModel.rescan()
                }, 1_500L)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // Tampilkan navigation bar permanen seperti YouTube di head unit.
        // Status bar tetap edge-to-edge (konten di bawahnya), navigation bar visible.
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            // Jangan sembunyikan navigation bar; biarkan sistem menampilkannya.
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_DEFAULT
        }
        setContent {
            LalaTubeApp(viewModel)
        }
    }

    override fun onStart() {
        super.onStart()
        if (!receiverRegistered) {
            val filter = IntentFilter().apply {
                MEDIA_ACTIONS.forEach(::addAction)
                addDataScheme("file")
            }
            ContextCompat.registerReceiver(
                this,
                mediaReceiver,
                filter,
                ContextCompat.RECEIVER_EXPORTED,
            )
            receiverRegistered = true
        }
    }

    override fun onStop() {
        if (receiverRegistered) {
            runCatching { unregisterReceiver(mediaReceiver) }
            receiverRegistered = false
        }
        super.onStop()
    }

    /**
     * Tombol media di remote (mis. "next" |>> dan "prev" |<<) biasanya tidak
     * melewati Compose, jadi ditangkap di sini dan diteruskan ke pemutar yang
     * sedang terbuka. repeatCount dibatasi supaya menahan tombol tidak
     * melompati banyak video.
     */
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (event.repeatCount == 0 && PlayerRemoteKeys.handle(keyCode)) return true
        return super.onKeyDown(keyCode, event)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        // Tidak perlu sembunyikan system bars lagi.
    }

    companion object {
        private val MEDIA_ACTIONS = listOf(
            Intent.ACTION_MEDIA_MOUNTED,
            Intent.ACTION_MEDIA_UNMOUNTED,
            Intent.ACTION_MEDIA_EJECT,
            Intent.ACTION_MEDIA_REMOVED,
            Intent.ACTION_MEDIA_BAD_REMOVAL,
        )
    }
}