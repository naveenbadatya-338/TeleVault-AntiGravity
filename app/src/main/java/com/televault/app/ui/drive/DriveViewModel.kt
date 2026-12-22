package com.televault.app.ui.drive

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.televault.app.data.local.DriveFileEntity
import com.televault.app.data.local.DriveFolderEntity
import com.televault.app.data.media.FileTransferHelper
import com.televault.app.data.repository.DriveRepository
import com.televault.app.data.tdlib.TdLibManager
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File

class DriveViewModel(
    private val driveRepository: DriveRepository,
    private val tdLibManager: TdLibManager,
    private val fileTransferHelper: FileTransferHelper
) : ViewModel() {

    val folders: StateFlow<List<DriveFolderEntity>> = driveRepository.folders
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val isSyncing: StateFlow<Boolean> = driveRepository.isSyncing

    private val _selectedFolder = MutableStateFlow<DriveFolderEntity?>(null)
    val selectedFolder: StateFlow<DriveFolderEntity?> = _selectedFolder.asStateFlow()

    private val _downloadProgress = MutableStateFlow<Map<Int, Float>>(emptyMap())
    val downloadProgress: StateFlow<Map<Int, Float>> = _downloadProgress.asStateFlow()

    private val _isCreatingFolder = MutableStateFlow(false)
    val isCreatingFolder: StateFlow<Boolean> = _isCreatingFolder.asStateFlow()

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
        refreshFolders()
    }

    fun observeFiles(chatId: Long): Flow<List<DriveFileEntity>> = driveRepository.observeFiles(chatId)

    fun refreshFolders() {
        viewModelScope.launch {
            driveRepository.syncFolders()
        }
    }

    fun openFolder(folder: DriveFolderEntity) {
        _selectedFolder.value = folder
        viewModelScope.launch {
            driveRepository.syncFolderFiles(folder.chatId)
        }
    }

    fun refreshCurrentFolder() {
        val folder = _selectedFolder.value ?: return
        viewModelScope.launch {
            driveRepository.syncFolderFiles(folder.chatId)
        }
    }

    fun closeFolder() {
        _selectedFolder.value = null
    }

    fun createFolder(name: String) {
        if (name.isBlank()) {
            _snackbarMessage.value = "Folder name cannot be empty."
            return
        }
        _isCreatingFolder.value = true
        viewModelScope.launch {
            driveRepository.createFolder(name)
                .onSuccess { folder ->
                    _snackbarMessage.value = "Created folder \"${folder.title}\""
                }
                .onFailure { err ->
                    _snackbarMessage.value = err.message ?: "Failed to create folder."
                }
            _isCreatingFolder.value = false
        }
    }

    fun downloadFile(file: DriveFileEntity) {
        val local = file.localFilePath
        if (!local.isNullOrBlank() && File(local).exists()) {
            viewModelScope.launch {
                fileTransferHelper.saveToDownloads(local, file.fileName, file.mimeType)
                    .onSuccess { dest -> _snackbarMessage.value = "Saved to $dest" }
                    .onFailure { _snackbarMessage.value = it.message ?: "Save failed" }
            }
        } else {
            viewModelScope.launch {
                driveRepository.requestDownload(file)
                    .onSuccess { _snackbarMessage.value = "Downloading ${file.fileName}…" }
                    .onFailure { _snackbarMessage.value = it.message ?: "Download failed" }
            }
        }
    }

    fun shareFile(file: DriveFileEntity) {
        val local = file.localFilePath
        if (!local.isNullOrBlank() && File(local).exists()) {
            fileTransferHelper.shareFile(local, file.fileName, file.mimeType)
                .onFailure { _snackbarMessage.value = it.message ?: "Share failed" }
        } else {
            viewModelScope.launch {
                driveRepository.requestDownload(file)
                _snackbarMessage.value = "Downloading ${file.fileName} first — tap Share once complete."
            }
        }
    }

    fun deleteFile(file: DriveFileEntity) {
        viewModelScope.launch {
            driveRepository.deleteFile(file)
                .onSuccess { _snackbarMessage.value = "Deleted ${file.fileName}" }
                .onFailure { _snackbarMessage.value = it.message ?: "Delete failed" }
        }
    }

    fun clearSnackbar() {
        _snackbarMessage.value = null
    }
}
