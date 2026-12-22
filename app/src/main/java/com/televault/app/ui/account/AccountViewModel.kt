package com.televault.app.ui.account

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import coil3.SingletonImageLoader
import com.televault.app.data.local.DriveFileDao
import com.televault.app.data.local.MediaDao
import com.televault.app.data.media.FileTransferHelper
import com.televault.app.data.prefs.AppPreferences
import com.televault.app.data.repository.AuthRepository
import com.televault.app.data.repository.DriveRepository
import com.televault.app.data.repository.PhotosRepository
import com.televault.app.data.tdlib.TelegramUser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class StorageStats(
    val photoCount: Int = 0,
    val folderCount: Int = 0,
    val driveFileCount: Int = 0,
    val totalCloudBytes: Long = 0L
)

class AccountViewModel(
    private val appContext: Context,
    private val authRepository: AuthRepository,
    private val preferences: AppPreferences,
    private val fileTransferHelper: FileTransferHelper,
    private val mediaDao: MediaDao,
    private val driveFileDao: DriveFileDao,
    photosRepository: PhotosRepository,
    driveRepository: DriveRepository
) : ViewModel() {

    val user: StateFlow<TelegramUser?> = authRepository.currentUser
    val uploadAsOriginalDocument: StateFlow<Boolean> = preferences.uploadAsOriginalDocument

    val storageStats: StateFlow<StorageStats> = combine(
        photosRepository.mediaCount,
        driveRepository.folderCount,
        driveRepository.fileCount,
        photosRepository.totalSizeBytes,
        driveRepository.totalSizeBytes
    ) { photos, folders, files, photoBytes, fileBytes ->
        StorageStats(
            photoCount = photos,
            folderCount = folders,
            driveFileCount = files,
            totalCloudBytes = photoBytes + fileBytes
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), StorageStats())

    private val _thumbnailCacheBytes = MutableStateFlow(0L)
    val thumbnailCacheBytes: StateFlow<Long> = _thumbnailCacheBytes.asStateFlow()

    private val _isSigningOut = MutableStateFlow(false)
    val isSigningOut: StateFlow<Boolean> = _isSigningOut.asStateFlow()

    private val _snackbarMessage = MutableStateFlow<String?>(null)
    val snackbarMessage: StateFlow<String?> = _snackbarMessage.asStateFlow()

    init {
        refreshCacheSize()
        viewModelScope.launch { authRepository.refreshUser() }
    }

    fun refreshCacheSize() {
        viewModelScope.launch(Dispatchers.IO) {
            _thumbnailCacheBytes.value = fileTransferHelper.getThumbnailCacheSizeBytes()
        }
    }

    fun toggleUploadAsOriginalDocument(enabled: Boolean) {
        preferences.setUploadAsOriginalDocument(enabled)
    }

    fun clearThumbnailCache() {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                fileTransferHelper.clearThumbnailCache()
                mediaDao.clearAllThumbPaths()
                driveFileDao.clearAllThumbPaths()
                runCatching {
                    val loader = SingletonImageLoader.get(appContext)
                    loader.memoryCache?.clear()
                    loader.diskCache?.clear()
                }
            }
            refreshCacheSize()
            _snackbarMessage.value = "Local thumbnail cache cleared."
        }
    }

    fun signOut(onSignedOut: () -> Unit) {
        if (_isSigningOut.value) return
        _isSigningOut.value = true
        viewModelScope.launch {
            authRepository.signOutAndClearEverything()
            _isSigningOut.value = false
            onSignedOut()
        }
    }

    fun clearSnackbar() {
        _snackbarMessage.value = null
    }
}
