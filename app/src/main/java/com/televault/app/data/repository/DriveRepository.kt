package com.televault.app.data.repository

import android.util.Log
import com.televault.app.data.local.DriveFileDao
import com.televault.app.data.local.DriveFileEntity
import com.televault.app.data.local.DriveFolderDao
import com.televault.app.data.local.DriveFolderEntity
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
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Manages Drive folders (each mapped to a private Telegram channel created/tagged
 * by TeleVault) and the files stored inside them.
 */
class DriveRepository(
    private val folderDao: DriveFolderDao,
    private val fileDao: DriveFileDao,
    private val tdLibManager: TdLibManager
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val folders: Flow<List<DriveFolderEntity>> = folderDao.observeAll()
    val folderCount: Flow<Int> = folderDao.observeCount()
    val fileCount: Flow<Int> = fileDao.observeCount()
    val totalSizeBytes: Flow<Long> = fileDao.observeTotalSize()

    private val _isSyncing = MutableStateFlow(false)
    val isSyncing: StateFlow<Boolean> = _isSyncing.asStateFlow()

    private val pendingFileIdToDriveId = ConcurrentHashMap<Int, String>()
    private val pendingThumbIdToDriveId = ConcurrentHashMap<Int, String>()

    init {
        scope.launch {
            tdLibManager.fileUpdates.collect { file ->
                if (file.local.isDownloadingCompleted && file.local.path.isNotBlank()) {
                    pendingFileIdToDriveId.remove(file.id)?.let { driveId ->
                        fileDao.updateLocalFilePath(driveId, file.local.path)
                    }
                    pendingThumbIdToDriveId.remove(file.id)?.let { driveId ->
                        fileDao.updateThumbPath(driveId, file.local.path)
                    }
                }
            }
        }
        scope.launch {
            tdLibManager.deletedMessages.collect { (chatId, ids) ->
                ids.forEach { msgId -> fileDao.deleteById("$chatId:$msgId") }
                recalculateFolderStats(chatId)
            }
        }
    }

    fun observeFiles(chatId: Long): Flow<List<DriveFileEntity>> = fileDao.observeByFolder(chatId)

    suspend fun syncFolders(): Result<Unit> = runCatching {
        if (_isSyncing.value) return@runCatching
        _isSyncing.value = true
        try {
            val discovered = tdLibManager.discoverManagedChannels()
                .filter { it.isDriveFolder }

            val entities = discovered.map { channel ->
                val existing = folderDao.getById(channel.chatId)
                DriveFolderEntity(
                    chatId = channel.chatId,
                    title = channel.title,
                    description = channel.description,
                    itemCount = existing?.itemCount ?: 0,
                    totalSizeBytes = existing?.totalSizeBytes ?: 0L,
                    createdAt = existing?.createdAt ?: System.currentTimeMillis()
                )
            }
            if (entities.isNotEmpty()) {
                folderDao.upsertAll(entities)
            }
        } finally {
            _isSyncing.value = false
        }
    }.onFailure { err ->
        Log.w(TAG, "syncFolders failed: ${err.message}")
    }

    suspend fun createFolder(name: String): Result<DriveFolderEntity> = runCatching {
        val clean = name.trim()
        require(clean.isNotEmpty()) { "Folder name cannot be empty." }
        val result = tdLibManager.createDriveFolderChannel(clean)
        val entity = DriveFolderEntity(
            chatId = result.chatId,
            title = result.title,
            description = result.description,
            itemCount = 0,
            totalSizeBytes = 0L,
            createdAt = System.currentTimeMillis()
        )
        folderDao.upsert(entity)
        entity
    }

    suspend fun syncFolderFiles(chatId: Long): Result<Unit> = runCatching {
        val messages = tdLibManager.fetchAllChatMessages(chatId, maxMessages = 500)
        val entities = mutableListOf<DriveFileEntity>()
        for (msg in messages) {
            val fileEntity = messageToDriveFileEntity(chatId, msg) ?: continue
            val existing = fileDao.getById(fileEntity.id)
            val merged = if (existing != null) {
                fileEntity.copy(
                    localThumbPath = existing.localThumbPath?.takeIf { File(it).exists() } ?: fileEntity.localThumbPath,
                    localFilePath = existing.localFilePath?.takeIf { File(it).exists() } ?: fileEntity.localFilePath
                )
            } else {
                fileEntity
            }
            entities.add(merged)

            if (merged.localThumbPath == null && merged.thumbnailFileId > 0) {
                pendingThumbIdToDriveId[merged.thumbnailFileId] = merged.id
                tdLibManager.startDownload(merged.thumbnailFileId, priority = 8)
            }
        }
        if (entities.isNotEmpty()) {
            fileDao.upsertAll(entities)
        }
        recalculateFolderStats(chatId)
    }.onFailure { err ->
        Log.w(TAG, "syncFolderFiles failed for $chatId: ${err.message}")
    }

    suspend fun requestDownload(file: DriveFileEntity): Result<TdApi.File> {
        pendingFileIdToDriveId[file.fileId] = file.id
        return tdLibManager.startDownload(file.fileId, priority = 32)
    }

    suspend fun deleteFile(file: DriveFileEntity): Result<Unit> = runCatching {
        tdLibManager.deleteMessages(file.chatId, longArrayOf(file.messageId)).getOrThrow()
        fileDao.deleteById(file.id)
        recalculateFolderStats(file.chatId)
    }

    suspend fun recalculateFolderStats(chatId: Long) {
        val files = fileDao.getByFolder(chatId)
        folderDao.updateStats(chatId, files.size, files.sumOf { it.fileSize })
    }

    fun messageToDriveFileEntity(chatId: Long, msg: TdApi.Message): DriveFileEntity? {
        val id = "$chatId:${msg.id}"
        return when (val content = msg.content) {
            is TdApi.MessageDocument -> {
                val doc = content.document
                val mime = doc.mimeType.orEmpty().ifBlank { "application/octet-stream" }
                val fileName = doc.fileName.orEmpty().ifBlank { "document_${msg.id}" }
                val thumb = doc.thumbnail
                DriveFileEntity(
                    id = id,
                    chatId = chatId,
                    messageId = msg.id,
                    fileId = doc.document.id,
                    remoteUniqueId = doc.document.remote.uniqueId.orEmpty(),
                    fileName = fileName,
                    mimeType = mime,
                    fileSize = doc.document.size.takeIf { it > 0 } ?: doc.document.expectedSize,
                    uploadedAt = msg.date.toLong(),
                    isMedia = mime.startsWith("image/") || mime.startsWith("video/"),
                    thumbnailFileId = thumb?.file?.id ?: 0,
                    localThumbPath = thumb?.file?.local?.path?.takeIf {
                        thumb.file.local.isDownloadingCompleted && it.isNotBlank()
                    },
                    localFilePath = doc.document.local.path.takeIf {
                        doc.document.local.isDownloadingCompleted && it.isNotBlank()
                    }
                )
            }
            is TdApi.MessagePhoto -> {
                val best = content.photo.sizes.maxByOrNull { it.width * it.height } ?: return null
                val thumb = content.photo.sizes.minByOrNull { it.width * it.height } ?: best
                DriveFileEntity(
                    id = id,
                    chatId = chatId,
                    messageId = msg.id,
                    fileId = best.photo.id,
                    remoteUniqueId = best.photo.remote.uniqueId.orEmpty(),
                    fileName = "IMG_${msg.id}.jpg",
                    mimeType = "image/jpeg",
                    fileSize = best.photo.size.takeIf { it > 0 } ?: best.photo.expectedSize,
                    uploadedAt = msg.date.toLong(),
                    isMedia = true,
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
                DriveFileEntity(
                    id = id,
                    chatId = chatId,
                    messageId = msg.id,
                    fileId = video.video.id,
                    remoteUniqueId = video.video.remote.uniqueId.orEmpty(),
                    fileName = video.fileName.orEmpty().ifBlank { "VID_${msg.id}.mp4" },
                    mimeType = video.mimeType.orEmpty().ifBlank { "video/mp4" },
                    fileSize = video.video.size.takeIf { it > 0 } ?: video.video.expectedSize,
                    uploadedAt = msg.date.toLong(),
                    isMedia = true,
                    thumbnailFileId = thumb?.file?.id ?: 0,
                    localThumbPath = thumb?.file?.local?.path?.takeIf {
                        thumb.file.local.isDownloadingCompleted && it.isNotBlank()
                    },
                    localFilePath = video.video.local.path.takeIf {
                        video.video.local.isDownloadingCompleted && it.isNotBlank()
                    }
                )
            }
            is TdApi.MessageAudio -> {
                val audio = content.audio
                DriveFileEntity(
                    id = id,
                    chatId = chatId,
                    messageId = msg.id,
                    fileId = audio.audio.id,
                    remoteUniqueId = audio.audio.remote.uniqueId.orEmpty(),
                    fileName = audio.fileName.orEmpty().ifBlank { "AUDIO_${msg.id}.mp3" },
                    mimeType = audio.mimeType.orEmpty().ifBlank { "audio/mpeg" },
                    fileSize = audio.audio.size.takeIf { it > 0 } ?: audio.audio.expectedSize,
                    uploadedAt = msg.date.toLong(),
                    isMedia = false,
                    localFilePath = audio.audio.local.path.takeIf {
                        audio.audio.local.isDownloadingCompleted && it.isNotBlank()
                    }
                )
            }
            else -> null
        }
    }

    companion object {
        private const val TAG = "DriveRepository"
    }
}
