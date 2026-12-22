package com.televault.app.ui.photos

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.televault.app.data.local.MediaItemEntity
import com.televault.app.data.media.FileTransferHelper
import com.televault.app.data.media.formatDateHeader
import com.televault.app.data.repository.PhotosRepository
import com.televault.app.data.tdlib.TdLibManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class PhotoDateGroup(
    val dayKey: String,
    val title: String,
    val items: List<MediaItemEntity>
)

class PhotosViewModel(
    private val photosRepository: PhotosRepository,
    private val tdLibManager: TdLibManager,
    private val fileTransferHelper: FileTransferHelper
) : ViewModel() {

    val allMedia: StateFlow<List<MediaItemEntity>> = photosRepository.mediaItems
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val dateGroups: StateFlow<List<PhotoDateGroup>> = allMedia
        .map { items ->
            val fmt = SimpleDateFormat("yyyyMMdd", Locale.US)
            items
                .groupBy { fmt.format(Date(it.capturedAt)) }
                .map { (key, groupItems) ->
                    PhotoDateGroup(
                        dayKey = key,
                        title = formatDateHeader(groupItems.first().capturedAt),
                        items = groupItems
                    )
                }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val isSyncing: StateFlow<Boolean> = photosRepository.isSyncing

    private val _downloadProgress = MutableStateFlow<Map<Int, Float>>(emptyMap())
    val downloadProgress: StateFlow<Map<Int, Float>> = _downloadProgress.asStateFlow()

    private val _snackbarMessage = MutableStateFlow<String?>(null)
    val snackbarMessage: StateFlow<String?> = _snackbarMessage.asStateFlow()

    init {
        viewModelScope.launch {
            tdLibManager.fileUpdates.collect { file ->
                val total = file.size.takeIf { it > 0L } ?: file.expectedSize
                if (file.local.isDownloadingActive && total > 0L) {
                    val ratio = (file.local.downloadedSize.toFloat() / total.toFloat()).coerceIn(0f, 1f)
                    _downloadProgress.update { it + (file.id to ratio) }
                } else if (file.local.isDownloadingCompleted) {
                    _downloadProgress.update { it - file.id }
                }
            }
        }
        refresh()
    }

    fun refresh() {
        viewModelScope.launch {
            photosRepository.syncPhotos()
        }
    }

    fun ensureMediaDownloaded(item: MediaItemEntity) {
        if (!item.localFilePath.isNullOrBlank() && java.io.File(item.localFilePath).exists()) return
        viewModelScope.launch {
            photosRepository.requestFullDownload(item)
        }
    }

    fun downloadToDevice(item: MediaItemEntity) {
        val local = item.localFilePath
        if (local.isNullOrBlank() || !java.io.File(local).exists()) {
            ensureMediaDownloaded(item)
            _snackbarMessage.value = "Downloading original file first. Tap Save again once ready."
            return
        }
        viewModelScope.launch {
            fileTransferHelper.saveToDownloads(local, item.fileName, item.mimeType)
                .onSuccess { dest -> _snackbarMessage.value = "Saved to $dest" }
                .onFailure { _snackbarMessage.value = it.message ?: "Save failed" }
        }
    }

    fun shareMedia(item: MediaItemEntity) {
        val local = item.localFilePath
        if (local.isNullOrBlank() || !java.io.File(local).exists()) {
            ensureMediaDownloaded(item)
            _snackbarMessage.value = "Downloading original file before sharing…"
            return
        }
        fileTransferHelper.shareFile(local, item.fileName, item.mimeType)
            .onFailure { _snackbarMessage.value = it.message ?: "Share failed" }
    }

    fun deleteMedia(item: MediaItemEntity) {
        viewModelScope.launch {
            photosRepository.deleteMediaItem(item)
                .onSuccess { _snackbarMessage.value = "Deleted from Telegram vault" }
                .onFailure { _snackbarMessage.value = it.message ?: "Delete failed" }
        }
    }

    fun clearSnackbar() {
        _snackbarMessage.value = null
    }
}
