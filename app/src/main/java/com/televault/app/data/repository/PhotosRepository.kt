package com.televault.app.data.repository

import android.util.Log
import com.televault.app.data.local.MediaDao
import com.televault.app.data.local.MediaItemEntity
import com.televault.app.data.prefs.AppPreferences
import com.televault.app.data.tdlib.TdLibManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.drinkless.tdlib.TdApi

/**
 * Syncs and exposes media uploaded to the dedicated private "TeleVault Photos" channel.
 */
class PhotosRepository(
    private val mediaDao: MediaDao,
    private val preferences: AppPreferences,
    private val tdLibManager: TdLibManager
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val mediaItems: Flow<List<MediaItemEntity>> = mediaDao.observeAll()
    val mediaCount: Flow<Int> = mediaDao.observeCount()
    val totalSizeBytes: Flow<Long> = mediaDao.observeTotalSize()

    private val _isSyncing = MutableStateFlow(false)
    val isSyncing: StateFlow<Boolean> = _isSyncing.asStateFlow()

    init {
        scope.launch {
            tdLibManager.fileUpdates.collect { file ->
                if (file.local.isDownloadingCompleted && file.local.path.isNotBlank()) {
                    val existing = mediaDao.getByFileId(file.id)
                    if (existing != null) {
                        mediaDao.updateLocalFilePath(existing.id, file.local.path)
                    } else {
                        // Thumbnail downloaded
                        pendingThumbFileToMediaId.remove(file.id)?.let { mediaId ->
                            mediaDao.updateThumbPath(mediaId, file.local.path)
                        }
                    }
                }
            }
        }
        scope.launch {
            tdLibManager.deletedMessages.collect { (chatId, ids) ->
                val vaultId = preferences.photosChannelId.value
                if (chatId == vaultId) {
                    ids.forEach { msgId -> mediaDao.deleteById("$chatId:$msgId") }
                }
            }
        }
    }

    private val pendingThumbFileToMediaId = java.util.concurrent.ConcurrentHashMap<Int, String>()

    suspend fun ensureVaultChannel(): Long {
        val id = tdLibManager.ensurePhotosVaultChannel(preferences.photosChannelId.value)
        if (id != 0L) {
            preferences.setPhotosChannelId(id)
        }
        return id
    }

    suspend fun syncPhotos(): Result<Unit> = runCatching {
        if (_isSyncing.value) return@runCatching
        _isSyncing.value = true
        try {
            val chatId = ensureVaultChannel()
            val messages = tdLibManager.fetchAllChatMessages(chatId, maxMessages = 500)
            val entities = mutableListOf<MediaItemEntity>()

            for (msg in messages) {
                val entity = messageToMediaEntity(chatId, msg) ?: continue
                val existing = mediaDao.getById(entity.id)
                val merged = if (existing != null) {
                    entity.copy(
                        capturedAt = if (existing.capturedAt > 0L) existing.capturedAt else entity.capturedAt,
                        localThumbPath = existing.localThumbPath?.takeIf { java.io.File(it).exists() } ?: entity.localThumbPath,
                        localFilePath = existing.localFilePath?.takeIf { java.io.File(it).exists() } ?: entity.localFilePath
                    )
                } else {
                    entity
                }
                entities.add(merged)

                // Kick off thumbnail download if not locally cached
                if (merged.localThumbPath == null && merged.thumbnailFileId > 0) {
                    pendingThumbFileToMediaId[merged.thumbnailFileId] = merged.id
                    tdLibManager.startDownload(merged.thumbnailFileId, priority = 8)
                }
            }

            if (entities.isNotEmpty()) {
                mediaDao.upsertAll(entities)
            }
        } finally {
            _isSyncing.value = false
        }
    }.onFailure { err ->
        Log.w(TAG, "syncPhotos failed: ${err.message}")
    }

    suspend fun deleteMediaItem(item: MediaItemEntity): Result<Unit> = runCatching {
        tdLibManager.deleteMessages(item.chatId, longArrayOf(item.messageId)).getOrThrow()
        mediaDao.deleteById(item.id)
    }

    suspend fun requestFullDownload(item: MediaItemEntity): Result<TdApi.File> {
        return tdLibManager.startDownload(item.fileId, priority = 32)
    }

    fun messageToMediaEntity(chatId: Long, msg: TdApi.Message): MediaItemEntity? {
        val id = "$chatId:${msg.id}"
        return when (val content = msg.content) {
            is TdApi.MessageDocument -> {
                val doc = content.document
                val mime = doc.mimeType.orEmpty().lowercase()
                val fileName = doc.fileName.orEmpty().ifBlank { "file_${msg.id}" }
                val isImage = mime.startsWith("image/") || fileName.hasExtension(IMAGE_EXTS)
                val isVideo = mime.startsWith("video/") || fileName.hasExtension(VIDEO_EXTS)
                if (!isImage && !isVideo) return null

                val thumb = doc.thumbnail
                val thumbLocal = thumb?.file?.local?.path?.takeIf {
                    thumb.file.local.isDownloadingCompleted && it.isNotBlank()
                }
                val docLocal = doc.document.local.path.takeIf {
                    doc.document.local.isDownloadingCompleted && it.isNotBlank()
                }
                val captionMeta = parseCapturedAtFromCaption(content.caption?.text)
                MediaItemEntity(
                    id = id,
                    chatId = chatId,
                    messageId = msg.id,
                    fileId = doc.document.id,
                    remoteUniqueId = doc.document.remote.uniqueId.orEmpty(),
                    fileName = fileName,
                    mimeType = mime.ifBlank { if (isVideo) "video/*" else "image/*" },
                    mediaType = if (isVideo) "VIDEO" else "IMAGE",
                    fileSize = doc.document.size.takeIf { it > 0 } ?: doc.document.expectedSize,
                    uploadedAt = msg.date.toLong(),
                    capturedAt = captionMeta ?: (msg.date.toLong() * 1000L),
                    isOriginalDocument = true,
                    thumbnailFileId = thumb?.file?.id ?: 0,
                    localThumbPath = thumbLocal,
                    localFilePath = docLocal
                )
            }
            is TdApi.MessagePhoto -> {
                val sizes = content.photo.sizes
                val best = sizes.maxByOrNull { it.width * it.height } ?: return null
                val thumb = sizes.minByOrNull { it.width * it.height } ?: best
                MediaItemEntity(
                    id = id,
                    chatId = chatId,
                    messageId = msg.id,
                    fileId = best.photo.id,
                    remoteUniqueId = best.photo.remote.uniqueId.orEmpty(),
                    fileName = "IMG_${msg.id}.jpg",
                    mimeType = "image/jpeg",
                    mediaType = "IMAGE",
                    fileSize = best.photo.size.takeIf { it > 0 } ?: best.photo.expectedSize,
                    width = best.width,
                    height = best.height,
                    uploadedAt = msg.date.toLong(),
                    capturedAt = msg.date.toLong() * 1000L,
                    isOriginalDocument = false,
                    thumbnailFileId = thumb.photo.id,
                    localThumbPath = thumb.photo.local.path.takeIf {
                        thumb.photo.local.isDownloadingCompleted && it.isNotBlank()
                    },
                    localFilePath = best.photo.local.path.takeIf {
                        best.photo.local.isDownloadingCompleted && it.isNotBlank()
                    }
                )
            }
            is TdApi.MessageVideo -> {
                val video = content.video
                val thumb = video.thumbnail
                MediaItemEntity(
                    id = id,
                    chatId = chatId,
                    messageId = msg.id,
                    fileId = video.video.id,
                    remoteUniqueId = video.video.remote.uniqueId.orEmpty(),
                    fileName = video.fileName.orEmpty().ifBlank { "VID_${msg.id}.mp4" },
                    mimeType = video.mimeType.orEmpty().ifBlank { "video/mp4" },
                    mediaType = "VIDEO",
                    fileSize = video.video.size.takeIf { it > 0 } ?: video.video.expectedSize,
                    width = video.width,
                    height = video.height,
                    durationSec = video.duration,
                    uploadedAt = msg.date.toLong(),
                    capturedAt = msg.date.toLong() * 1000L,
                    isOriginalDocument = false,
                    thumbnailFileId = thumb?.file?.id ?: 0,
                    localThumbPath = thumb?.file?.local?.path?.takeIf {
                        thumb.file.local.isDownloadingCompleted && it.isNotBlank()
                    },
                    localFilePath = video.video.local.path.takeIf {
                        video.video.local.isDownloadingCompleted && it.isNotBlank()
                    }
                )
            }
            else -> null
        }
    }

    private fun parseCapturedAtFromCaption(caption: String?): Long? {
        if (caption.isNullOrBlank()) return null
        val match = CAPTURED_REGEX.find(caption) ?: return null
        return match.groupValues.getOrNull(1)?.toLongOrNull()
    }

    private fun String.hasExtension(exts: Set<String>): Boolean {
        val ext = substringAfterLast('.', "").lowercase()
        return ext in exts
    }

    companion object {
        private const val TAG = "PhotosRepository"
        private val CAPTURED_REGEX = Regex("captured:(\\d+)")
        private val IMAGE_EXTS = setOf("jpg", "jpeg", "png", "webp", "heic", "heif", "gif", "bmp", "dng", "raw")
        private val VIDEO_EXTS = setOf("mp4", "mkv", "mov", "webm", "avi", "3gp", "m4v")
    }
}
