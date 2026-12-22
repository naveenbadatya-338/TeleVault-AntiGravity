package com.televault.app.data.media

import android.net.Uri
import android.util.Log
import com.televault.app.data.local.DriveFileDao
import com.televault.app.data.local.DriveFileEntity
import com.televault.app.data.local.MediaDao
import com.televault.app.data.local.MediaItemEntity
import com.televault.app.data.prefs.AppPreferences
import com.televault.app.data.repository.DriveRepository
import com.televault.app.data.repository.PhotosRepository
import com.televault.app.data.tdlib.TdLibManager
import com.televault.app.data.tdlib.UploadStatus
import com.televault.app.data.tdlib.UploadTask
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.drinkless.tdlib.TdApi
import java.io.File
import java.util.UUID

/**
 * Coordinates queued uploads of photos, videos, and documents to Telegram private
 * channels, exposing live progress for the floating Upload Queue bar.
 */
class UploadManager(
    private val tdLibManager: TdLibManager,
    private val fileTransferHelper: FileTransferHelper,
    private val preferences: AppPreferences,
    private val photosRepository: PhotosRepository,
    private val driveRepository: DriveRepository,
    private val mediaDao: MediaDao,
    private val driveFileDao: DriveFileDao
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _queue = MutableStateFlow<List<UploadTask>>(emptyList())
    val queue: StateFlow<List<UploadTask>> = _queue.asStateFlow()

    init {
        scope.launch {
            tdLibManager.fileUpdates.collect { file ->
                onFileUpdated(file)
            }
        }
        scope.launch {
            tdLibManager.sendSucceeded.collect { (oldMsgId, message) ->
                onMessageSendSucceeded(oldMsgId, message)
            }
        }
        scope.launch {
            tdLibManager.sendFailed.collect { (oldMsgId, error) ->
                onMessageSendFailed(oldMsgId, error)
            }
        }
    }

    /**
     * Enqueues one or more picked URIs to the Photos vault channel.
     */
    fun enqueueToPhotos(uris: List<Uri>) {
        if (uris.isEmpty()) return
        val asOriginal = preferences.uploadAsOriginalDocument.value
        scope.launch {
            val chatId = runCatching { photosRepository.ensureVaultChannel() }.getOrElse { err ->
                Log.e(TAG, "Unable to resolve Photos vault channel", err)
                0L
            }
            val newTasks = uris.map { uri ->
                UploadTask(
                    id = UUID.randomUUID().toString(),
                    targetChatId = chatId,
                    targetLabel = TdLibManager.PHOTOS_CHANNEL_TITLE,
                    fileName = "Preparing…",
                    mimeType = "application/octet-stream",
                    fileSize = 0L,
                    status = if (chatId == 0L) UploadStatus.FAILED else UploadStatus.QUEUED,
                    asOriginalDocument = asOriginal,
                    isPhotoVault = true,
                    sourceUri = uri.toString(),
                    errorMessage = if (chatId == 0L) "Failed to access Photos channel." else null
                )
            }
            _queue.update { it + newTasks }
            if (chatId != 0L) {
                newTasks.forEach { task -> launch { processTask(task.id) } }
            }
        }
    }

    /**
     * Enqueues one or more picked URIs to a specific Drive folder channel.
     */
    fun enqueueToDriveFolder(chatId: Long, folderTitle: String, uris: List<Uri>) {
        if (uris.isEmpty()) return
        val asOriginal = preferences.uploadAsOriginalDocument.value
        val newTasks = uris.map { uri ->
            UploadTask(
                id = UUID.randomUUID().toString(),
                targetChatId = chatId,
                targetLabel = folderTitle,
                fileName = "Preparing…",
                mimeType = "application/octet-stream",
                fileSize = 0L,
                status = UploadStatus.QUEUED,
                asOriginalDocument = asOriginal,
                isPhotoVault = false,
                sourceUri = uri.toString()
            )
        }
        _queue.update { it + newTasks }
        newTasks.forEach { task -> scope.launch { processTask(task.id) } }
    }

    private suspend fun processTask(taskId: String) {
        val current = _queue.value.firstOrNull { it.id == taskId } ?: return
        if (current.status == UploadStatus.CANCELLED) return

        updateTask(taskId) { it.copy(status = UploadStatus.PREPARING, errorMessage = null) }

        val staged = try {
            fileTransferHelper.stageUriForUpload(Uri.parse(current.sourceUri))
        } catch (e: Exception) {
            updateTask(taskId) {
                it.copy(
                    status = UploadStatus.FAILED,
                    fileName = it.fileName.takeIf { n -> n != "Preparing…" } ?: "Upload failed",
                    errorMessage = e.message ?: "Could not read selected file."
                )
            }
            return
        }

        // Check if cancelled while staging
        if (_queue.value.firstOrNull { it.id == taskId }?.status == UploadStatus.CANCELLED) {
            staged.stagedFile.delete()
            return
        }

        updateTask(taskId) {
            it.copy(
                fileName = staged.fileName,
                mimeType = staged.mimeType,
                fileSize = staged.fileSize,
                stagedPath = staged.stagedFile.absolutePath,
                localThumbPath = staged.thumbFile?.absolutePath,
                thumbWidth = staged.thumbWidth,
                thumbHeight = staged.thumbHeight,
                mediaWidth = staged.width,
                mediaHeight = staged.height,
                durationSec = staged.durationSec,
                capturedAtMillis = staged.capturedAtMillis,
                status = UploadStatus.UPLOADING
            )
        }

        try {
            val isImage = staged.mimeType.startsWith("image/")
            val isVideo = staged.mimeType.startsWith("video/")
            val useDocument = current.asOriginalDocument || (!isImage && !isVideo)

            val thumbnail = staged.thumbFile?.takeIf { it.exists() }?.let { file ->
                TdApi.InputThumbnail().apply {
                    this.thumbnail = TdApi.InputFileLocal(file.absolutePath)
                    this.width = staged.thumbWidth
                    this.height = staged.thumbHeight
                }
            }

            // Encode EXIF capture timestamp into caption for lossless cross-device timeline sorting
            val captionText = "captured:${staged.capturedAtMillis}"
            val caption = TdApi.FormattedText(captionText, emptyArray())

            val inputContent: TdApi.InputMessageContent = when {
                useDocument -> TdApi.InputMessageDocument().apply {
                    this.document = TdApi.InputDocument().apply {
                        this.document = TdApi.InputFileLocal(staged.stagedFile.absolutePath)
                        this.thumbnail = thumbnail
                        this.disableContentTypeDetection = true
                    }
                    this.caption = caption
                }
                isImage -> TdApi.InputMessagePhoto().apply {
                    this.photo = TdApi.InputPhoto().apply {
                        this.photo = TdApi.InputFileLocal(staged.stagedFile.absolutePath)
                        this.thumbnail = thumbnail
                        this.width = staged.width
                        this.height = staged.height
                    }
                    this.caption = caption
                }
                else -> TdApi.InputMessageVideo().apply {
                    this.video = TdApi.InputVideo().apply {
                        this.video = TdApi.InputFileLocal(staged.stagedFile.absolutePath)
                        this.thumbnail = thumbnail
                        this.duration = staged.durationSec
                        this.width = staged.width
                        this.height = staged.height
                        this.supportsStreaming = true
                    }
                    this.caption = caption
                }
            }

            val message = tdLibManager.send(
                TdApi.SendMessage().apply {
                    this.chatId = current.targetChatId
                    this.inputMessageContent = inputContent
                }
            )

            val tdFileId = extractFileId(message.content)
            updateTask(taskId) {
                it.copy(tempMessageId = message.id, tdFileId = tdFileId)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Upload failed for ${staged.fileName}", e)
            updateTask(taskId) {
                it.copy(
                    status = UploadStatus.FAILED,
                    errorMessage = e.message ?: "Failed to start upload."
                )
            }
        }
    }

    private fun onFileUpdated(file: TdApi.File) {
        val matching = _queue.value.firstOrNull {
            it.tdFileId == file.id && it.status == UploadStatus.UPLOADING
        } ?: return

        val uploaded = file.remote.uploadedSize.coerceAtLeast(0L)
        val total = file.size.takeIf { it > 0L } ?: file.expectedSize.takeIf { it > 0L } ?: matching.fileSize
        updateTask(matching.id) {
            it.copy(
                fileSize = total.coerceAtLeast(it.fileSize),
                uploadedBytes = uploaded.coerceAtMost(total.coerceAtLeast(uploaded))
            )
        }
    }

    private suspend fun onMessageSendSucceeded(oldMessageId: Long, message: TdApi.Message) {
        val task = _queue.value.firstOrNull { it.tempMessageId == oldMessageId } ?: return

        updateTask(task.id) {
            it.copy(
                uploadedBytes = it.fileSize,
                status = UploadStatus.COMPLETED,
                errorMessage = null
            )
        }

        // Persist the finalized message (with real server messageId) into Room
        if (task.isPhotoVault) {
            val entity = photosRepository.messageToMediaEntity(message.chatId, message)
                ?.copy(
                    capturedAt = task.capturedAtMillis,
                    localThumbPath = task.localThumbPath?.takeIf { File(it).exists() },
                    width = task.mediaWidth,
                    height = task.mediaHeight,
                    durationSec = task.durationSec,
                    isOriginalDocument = task.asOriginalDocument
                )
            if (entity != null) {
                mediaDao.upsert(entity)
            }
        } else {
            val entity = driveRepository.messageToDriveFileEntity(message.chatId, message)
                ?.copy(
                    localThumbPath = task.localThumbPath?.takeIf { File(it).exists() }
                )
            if (entity != null) {
                driveFileDao.upsert(entity)
                driveRepository.recalculateFolderStats(message.chatId)
            }
        }

        // Clean up temporary staged copy (keep thumbnail in cacheDir/thumbnails for instant rendering!)
        task.stagedPath?.let { path -> runCatching { File(path).delete() } }
    }

    private fun onMessageSendFailed(oldMessageId: Long, error: TdApi.Error) {
        val task = _queue.value.firstOrNull { it.tempMessageId == oldMessageId } ?: return
        updateTask(task.id) {
            it.copy(
                status = UploadStatus.FAILED,
                errorMessage = error.message ?: "Telegram rejected the upload."
            )
        }
    }

    fun retryTask(taskId: String) {
        val task = _queue.value.firstOrNull { it.id == taskId } ?: return
        if (task.status != UploadStatus.FAILED) return
        scope.launch { processTask(task.id) }
    }

    fun cancelTask(taskId: String) {
        val task = _queue.value.firstOrNull { it.id == taskId } ?: return
        scope.launch {
            if (task.tdFileId > 0) {
                tdLibManager.cancelUploadOrDownload(task.tdFileId)
            }
            if (task.tempMessageId > 0 && task.targetChatId != 0L) {
                tdLibManager.deleteMessages(task.targetChatId, longArrayOf(task.tempMessageId))
            }
            task.stagedPath?.let { runCatching { File(it).delete() } }
            updateTask(taskId) { it.copy(status = UploadStatus.CANCELLED) }
            _queue.update { list -> list.filterNot { it.id == taskId } }
        }
    }

    fun clearFinished() {
        _queue.update { list ->
            list.filter {
                it.status == UploadStatus.QUEUED ||
                    it.status == UploadStatus.PREPARING ||
                    it.status == UploadStatus.UPLOADING ||
                    it.status == UploadStatus.FAILED
            }
        }
    }

    fun cancelAllAndClear() {
        val tasks = _queue.value
        tasks.forEach { task ->
            task.stagedPath?.let { runCatching { File(it).delete() } }
        }
        _queue.value = emptyList()
    }

    private fun updateTask(id: String, transform: (UploadTask) -> UploadTask) {
        _queue.update { list ->
            list.map { if (it.id == id) transform(it) else it }
        }
    }

    private fun extractFileId(content: TdApi.MessageContent): Int = when (content) {
        is TdApi.MessageDocument -> content.document.document.id
        is TdApi.MessagePhoto -> content.photo.sizes.maxByOrNull { it.width * it.height }?.photo?.id ?: 0
        is TdApi.MessageVideo -> content.video.video.id
        else -> 0
    }

    companion object {
        private const val TAG = "UploadManager"
    }
}
