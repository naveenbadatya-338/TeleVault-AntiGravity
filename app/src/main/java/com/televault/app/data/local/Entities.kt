package com.televault.app.data.local

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "media_items")
data class MediaItemEntity(
    @PrimaryKey val id: String, // "$chatId:$messageId"
    val chatId: Long,
    val messageId: Long,
    val fileId: Int,
    val remoteUniqueId: String,
    val fileName: String,
    val mimeType: String,
    val mediaType: String, // "IMAGE" | "VIDEO"
    val fileSize: Long,
    val width: Int = 0,
    val height: Int = 0,
    val durationSec: Int = 0,
    val uploadedAt: Long, // epoch seconds (Telegram message date)
    val capturedAt: Long, // epoch millis (EXIF date or uploadedAt * 1000)
    val isOriginalDocument: Boolean = true,
    val thumbnailFileId: Int = 0,
    val localThumbPath: String? = null,
    val localFilePath: String? = null
)

@Entity(tableName = "drive_folders")
data class DriveFolderEntity(
    @PrimaryKey val chatId: Long,
    val title: String,
    val description: String,
    val itemCount: Int = 0,
    val totalSizeBytes: Long = 0L,
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "drive_files")
data class DriveFileEntity(
    @PrimaryKey val id: String, // "$chatId:$messageId"
    val chatId: Long,
    val messageId: Long,
    val fileId: Int,
    val remoteUniqueId: String,
    val fileName: String,
    val mimeType: String,
    val fileSize: Long,
    val uploadedAt: Long, // epoch seconds
    val isMedia: Boolean = false,
    val thumbnailFileId: Int = 0,
    val localThumbPath: String? = null,
    val localFilePath: String? = null
)
