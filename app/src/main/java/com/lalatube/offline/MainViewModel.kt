package com.lalatube.offline

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.lalatube.offline.data.FolderAccessException
import com.lalatube.offline.data.LibraryRepository
import com.lalatube.offline.data.ScanRoot
import com.lalatube.offline.data.StorageAccess
import com.lalatube.offline.data.ThemeMode
import com.lalatube.offline.data.Video
import com.lalatube.offline.data.prunedHistory
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.random.Random

data class UiState(
    val initialized: Boolean = false,
    val videos: List<Video> = emptyList(),
    /** Folder yang sedang dipantau. Bisa lebih dari satu (FD + internal). */
    val folders: List<ScanRoot> = emptyList(),
    val treeName: String? = null,
    val hasAccess: Boolean = false,
    val isScanning: Boolean = false,
    val scanDone: Int = 0,
    val scanTotal: Int = 0,
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val safeMode: Boolean = false,
    val crashReport: String? = null,
    val message: String? = null,
    val lastScanAt: Long = 0L,
    val storagePermissionGranted: Boolean = false,
    /**
     * Seed urutan acak daftar video. Diganti setiap aplikasi dibuka atau folder
     * dipindai ulang, jadi anak selalu melihat susunan video yang berbeda.
     */
    val shuffleSeed: Long = 0L,
)

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val repository = LibraryRepository(application)
    private val _uiState = MutableStateFlow(UiState())
    val uiState: StateFlow<UiState> = _uiState.asStateFlow()
    private var scanJob: Job? = null

    init {
        viewModelScope.launch {
            val loaded = repository.loadSavedVideos()
            // Riwayat dari versi lama bisa melebihi batas; rapikan sekali di sini.
            val saved = loaded.prunedHistory().sortedByNewest()
            if (saved != loaded) repository.saveVideos(saved)
            val roots = repository.roots
            val hasFolder = repository.hasFolder()
            val hasAccess = when {
                repository.mediaStoreMode -> true
                roots.isEmpty() -> false
                else -> roots.any { root ->
                    root.path != null ||
                        root.treeUri?.let { repository.hasPersistedPermission(Uri.parse(it)) } == true
                }
            }
            _uiState.update {
                it.copy(
                    initialized = true,
                    // Katalog lama hanya ditampilkan kalau masih ada folder terpilih.
                    // Favorit/riwayat tetap tersimpan dan kembali saat folder dipilih lagi.
                    videos = if (hasFolder) saved else emptyList(),
                    folders = roots,
                    treeName = if (hasFolder) currentSourceLabel(roots) else null,
                    hasAccess = hasAccess,
                    themeMode = repository.themeMode,
                    safeMode = repository.safeMode,
                    crashReport = readCrashReport(),
                    storagePermissionGranted = StorageAccess.canAccessStorage(
                        getApplication(),
                    ),
                    shuffleSeed = newShuffleSeed(),
                )
            }
            if (hasAccess) scan(showToastOnError = false)
        }
    }

    /** Dipanggil setelah dialog izin media selesai. */
    fun refreshStoragePermission() {
        val granted = StorageAccess.canAccessStorage(getApplication())
        _uiState.update { it.copy(storagePermissionGranted = granted) }
        if (granted && repository.hasFolder()) scan(showToastOnError = false)
    }

    fun onFolderPicked(uri: Uri?) {
        if (uri == null) return
        viewModelScope.launch {
            // Jangan batalkan pemilihan folder hanya karena izin permanen ditolak:
            // izin sementara tetap bisa dipakai untuk memindai pada sesi ini.
            val persisted = runCatching { repository.takePersistedPermission(uri) }
                .getOrDefault(false)
            val name = repository.displayNameFor(uri)
            repository.setMediaStoreMode(false)
            if (!repository.storeTree(uri, name)) {
                _uiState.update { it.copy(message = "Folder itu sudah ada di daftar.") }
                return@launch
            }
            val folders = repository.roots
            _uiState.update {
                it.copy(
                    folders = folders,
                    treeName = currentSourceLabel(folders),
                    hasAccess = true,
                    message = null,
                )
            }
            scan(
                showToastOnError = true,
                warning = if (persisted) {
                    null
                } else {
                    "Folder bisa dibaca sekarang, tapi head unit tidak memberi izin permanen. " +
                        "Pilih ulang folder setelah aplikasi ditutup."
                },
            )
        }
    }

    fun rescan() {
        if (!repository.hasFolder()) {
            _uiState.update { it.copy(message = "Pilih folder video terlebih dahulu.") }
            return
        }
        scan(showToastOnError = true)
    }

    /** Folder dipilih lewat browser bawaan aplikasi (tanpa DocumentsUI). */
    fun onFolderPathPicked(path: String, name: String) {
        viewModelScope.launch {
            repository.setMediaStoreMode(false)
            if (!repository.storeFolderPath(path, name)) {
                _uiState.update {
                    it.copy(
                        message = "Folder itu sudah ada di daftar.",
                        folders = repository.roots,
                    )
                }
                return@launch
            }
            val folders = repository.roots
            _uiState.update {
                it.copy(
                    folders = folders,
                    treeName = currentSourceLabel(folders),
                    hasAccess = true,
                    message = null,
                )
            }
            scan(showToastOnError = true)
        }
    }

    /** Lepas satu folder dari daftar pantau lalu pindai ulang sisanya. */
    fun removeFolder(folder: ScanRoot) {
        repository.removeRoot(folder)
        val folders = repository.roots
        if (!repository.hasFolder()) {
            scanJob?.cancel()
            _uiState.update {
                it.copy(
                    videos = emptyList(),
                    folders = emptyList(),
                    treeName = null,
                    hasAccess = false,
                    isScanning = false,
                    scanDone = 0,
                    scanTotal = 0,
                )
            }
            return
        }
        _uiState.update {
            it.copy(
                folders = folders,
                treeName = currentSourceLabel(folders),
            )
        }
        scan(showToastOnError = false)
    }

    /**
     * Mode cadangan: kumpulkan semua video yang dikenal MediaStore. Tidak butuh
     * akses folder, hanya izin baca media.
     */
    fun autoDetect() {
        viewModelScope.launch {
            repository.setMediaStoreMode(true)
            repository.forgetTreeKeepMode()
            _uiState.update {
                it.copy(
                    folders = emptyList(),
                    treeName = currentSourceLabel(emptyList()),
                    hasAccess = true,
                    message = null,
                )
            }
            scan(showToastOnError = true)
        }
    }

    private fun scan(showToastOnError: Boolean, warning: String? = null) {
        scanJob?.cancel()
        scanJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isScanning = true,
                    scanDone = 0,
                    scanTotal = 0,
                    message = null,
                    // Pindai ulang = urutan baru, supaya tidak membosankan.
                    shuffleSeed = newShuffleSeed(),
                )
            }
            try {
                val result = repository.scan(
                    onProgress = { done, total ->
                        _uiState.update { it.copy(scanDone = done, scanTotal = total) }
                    },
                    onPartial = { partial ->
                        // Daftar sudah tampil sebelum metadata/thumbnail selesai,
                        // jadi pemindaian panjang tidak terasa seperti macet.
                        val sorted = partial.sortedByNewest()
                        _uiState.update {
                            it.copy(
                                videos = sorted,
                                hasAccess = true,
                                scanDone = sorted.size,
                                scanTotal = sorted.size,
                            )
                        }
                    },
                )
                val sorted = result.videos.sortedByNewest()
                val folders = repository.roots
                _uiState.update {
                    it.copy(
                        videos = sorted,
                        folders = folders,
                        treeName = currentSourceLabel(folders) ?: result.treeName,
                        hasAccess = true,
                        isScanning = false,
                        scanDone = sorted.size,
                        scanTotal = sorted.size,
                        lastScanAt = System.currentTimeMillis(),
                        message = warning,
                    )
                }
            } catch (exception: CancellationException) {
                throw exception
            } catch (exception: Exception) {
                val accessLost = exception is FolderAccessException ||
                    exception is SecurityException
                _uiState.update {
                    it.copy(
                        isScanning = false,
                        hasAccess = if (accessLost) false else it.hasAccess,
                        message = when {
                            accessLost ->
                                "Akses folder hilang. Colokkan flashdisk lalu pilih foldernya lagi."
                            showToastOnError ->
                                "Gagal memindai: ${exception.localizedMessage ?: "kesalahan tidak diketahui"}"
                            else -> it.message
                        },
                    )
                }
            } catch (_: Throwable) {
                // OutOfMemoryError dan sejenisnya tidak boleh menutup aplikasi.
                _uiState.update {
                    it.copy(
                        isScanning = false,
                        message = "Pemindaian dihentikan karena memori penuh. " +
                            "Coba aktifkan Mode aman di Pengaturan, lalu pindai ulang.",
                    )
                }
            }
        }
    }

    fun updateProgress(uri: String, positionMs: Long, completed: Boolean) {
        val now = System.currentTimeMillis()
        val updated = _uiState.value.videos.map { video ->
            if (video.uri != uri) return@map video
            val duration = video.durationMs.coerceAtLeast(0L)
            val safePosition = if (completed || (duration > 0L && positionMs >= duration - 2_000L)) {
                0L
            } else {
                positionMs.coerceAtLeast(0L)
            }
            video.copy(
                positionMs = safePosition,
                completed = completed,
                lastPlayedAt = now,
            )
        }.prunedHistory()
        _uiState.update { it.copy(videos = updated) }
        viewModelScope.launch { repository.saveVideos(updated) }
    }

    fun toggleFavorite(uri: String) {
        val updated = _uiState.value.videos.map { video ->
            if (video.uri == uri) video.copy(favorite = !video.favorite) else video
        }
        _uiState.update { it.copy(videos = updated) }
        viewModelScope.launch { repository.saveVideos(updated) }
    }

    fun setThemeMode(mode: ThemeMode) {
        repository.setThemeMode(mode)
        _uiState.update { it.copy(themeMode = mode) }
    }

    fun setSafeMode(enabled: Boolean) {
        repository.setSafeMode(enabled)
        _uiState.update { it.copy(safeMode = enabled) }
    }

    fun clearCrashReport() {
        runCatching { crashLogFile().delete() }
        _uiState.update { it.copy(crashReport = null) }
    }

    fun forgetFolder() {
        scanJob?.cancel()
        repository.forgetTree()
        _uiState.update {
            it.copy(
                videos = emptyList(),
                folders = emptyList(),
                treeName = null,
                hasAccess = false,
                isScanning = false,
                scanDone = 0,
                scanTotal = 0,
            )
        }
    }

    fun consumeMessage() {
        _uiState.update { it.copy(message = null) }
    }

    fun postMessage(text: String) {
        _uiState.update { it.copy(message = text) }
    }

    private fun crashLogFile(): File = File(getApplication<Application>().filesDir, "last-crash.txt")

    /** Label ringkas sumber video untuk kartu Pengaturan. */
    private fun currentSourceLabel(roots: List<ScanRoot>): String? = when {
        repository.mediaStoreMode -> "Semua video di perangkat"
        roots.isEmpty() -> null
        roots.size == 1 -> roots.first().name
        else -> "${roots.size} folder"
    }

    /** Seed acak baru untuk mengubah susunan video di beranda dan rekomendasi. */
    private fun newShuffleSeed(): Long = Random.nextLong()

    private fun readCrashReport(): String? = runCatching {
        val file = crashLogFile()
        if (!file.exists()) return@runCatching null
        file.readText().takeIf { it.isNotBlank() }
    }.getOrNull()
}

private fun List<Video>.sortedByNewest(): List<Video> = sortedWith(
    compareByDescending<Video> { it.lastModified }
        .thenByDescending { it.addedAt }
        .thenBy { it.title.lowercase() },
)
