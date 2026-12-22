package com.televault.app.data.media

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.core.content.FileProvider
import androidx.exifinterface.media.ExifInterface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

data class StagedFileMetadata(
    val stagedFile: File,
    val fileName: String,
    val mimeType: String,
    val fileSize: Long,
    val width: Int,
    val height: Int,
    val durationSec: Int,
    val capturedAtMillis: Long,
    val thumbFile: File?,
    val thumbWidth: Int,
    val thumbHeight: Int
)

class FileTransferHelper(private val context: Context) {

    val thumbnailsDir: File
        get() = File(context.cacheDir, "thumbnails").apply { if (!exists()) mkdirs() }

    val stagingDir: File
        get() = File(context.cacheDir, "upload_staging").apply { if (!exists()) mkdirs() }

    val sharedDir: File
        get() = File(context.cacheDir, "shared").apply { if (!exists()) mkdirs() }

    suspend fun stageUriForUpload(uri: Uri): StagedFileMetadata = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        var fileName = "upload_${System.currentTimeMillis()}"
        var fileSize = 0L

        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (nameIdx >= 0 && !cursor.isNull(nameIdx)) {
                    fileName = cursor.getString(nameIdx)
                }
                if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
                    fileSize = cursor.getLong(sizeIdx)
                }
            }
        }

        val mimeType = resolver.getType(uri)
            ?.takeIf { it.isNotBlank() }
            ?: guessMimeType(fileName)

        // Preserve original filename extension so TDLib/Telegram keeps exact metadata
        val safeName = fileName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        val destFile = File(stagingDir, "${UUID.randomUUID().toString().take(8)}_$safeName")

        resolver.openInputStream(uri)?.use { input ->
            FileOutputStream(destFile).use { output ->
                input.copyTo(output, bufferSize = 64 * 1024)
            }
        } ?: throw IllegalStateException("Could not open selected file.")

        val actualSize = destFile.length().takeIf { it > 0L } ?: fileSize
        val isImage = mimeType.startsWith("image/")
        val isVideo = mimeType.startsWith("video/")

        var width = 0
        var height = 0
        var durationSec = 0
        var capturedAtMillis = System.currentTimeMillis()
        var thumbFile: File? = null
        var thumbW = 0
        var thumbH = 0

        if (isImage) {
            runCatching {
                val exif = ExifInterface(destFile.absolutePath)
                capturedAtMillis = parseExifTimestamp(exif) ?: capturedAtMillis
                val orientation = exif.getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL
                )
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(destFile.absolutePath, bounds)
                width = bounds.outWidth
                height = bounds.outHeight
                if (orientation == ExifInterface.ORIENTATION_ROTATE_90 || orientation == ExifInterface.ORIENTATION_ROTATE_270) {
                    val tmp = width; width = height; height = tmp
                }
                val thumbResult = generateImageThumbnail(destFile, orientation)
                if (thumbResult != null) {
                    thumbFile = thumbResult.first
                    thumbW = thumbResult.second
                    thumbH = thumbResult.third
                }
            }
        } else if (isVideo) {
            val retriever = MediaMetadataRetriever()
            runCatching {
                retriever.setDataSource(destFile.absolutePath)
                width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
                height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
                val durMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                durationSec = (durMs / 1000L).toInt()
                val rawDate = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DATE)
                capturedAtMillis = parseVideoDate(rawDate) ?: capturedAtMillis

                val frame = retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                if (frame != null) {
                    val scaled = scaleDownBitmap(frame, 320)
                    val out = File(thumbnailsDir, "thumb_${UUID.randomUUID()}.jpg")
                    FileOutputStream(out).use { fos ->
                        scaled.compress(Bitmap.CompressFormat.JPEG, 80, fos)
                    }
                    thumbFile = out
                    thumbW = scaled.width
                    thumbH = scaled.height
                    if (scaled !== frame) scaled.recycle()
                    frame.recycle()
                }
            }
            runCatching { retriever.release() }
        }

        StagedFileMetadata(
            stagedFile = destFile,
            fileName = fileName,
            mimeType = mimeType,
            fileSize = actualSize,
            width = width,
            height = height,
            durationSec = durationSec,
            capturedAtMillis = capturedAtMillis,
            thumbFile = thumbFile,
            thumbWidth = thumbW,
            thumbHeight = thumbH
        )
    }

    private fun generateImageThumbnail(source: File, orientation: Int): Triple<File, Int, Int>? {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(source.absolutePath, opts)
        val maxDim = maxOf(opts.outWidth, opts.outHeight)
        if (maxDim <= 0) return null

        var sample = 1
        while (maxDim / sample > 640) sample *= 2

        val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sample }
        val decoded = BitmapFactory.decodeFile(source.absolutePath, decodeOpts) ?: return null
        val rotated = rotateBitmapIfNeeded(decoded, orientation)
        val scaled = scaleDownBitmap(rotated, 320)

        val out = File(thumbnailsDir, "thumb_${UUID.randomUUID()}.jpg")
        FileOutputStream(out).use { fos ->
            scaled.compress(Bitmap.CompressFormat.JPEG, 80, fos)
        }
        val result = Triple(out, scaled.width, scaled.height)
        if (scaled !== rotated) scaled.recycle()
        if (rotated !== decoded) rotated.recycle()
        decoded.recycle()
        return result
    }

    private fun scaleDownBitmap(bitmap: Bitmap, maxSide: Int): Bitmap {
        val w = bitmap.width
        val h = bitmap.height
        val largest = maxOf(w, h)
        if (largest <= maxSide) return bitmap
        val ratio = maxSide.toFloat() / largest.toFloat()
        return Bitmap.createScaledBitmap(bitmap, (w * ratio).toInt().coerceAtLeast(1), (h * ratio).toInt().coerceAtLeast(1), true)
    }

    private fun rotateBitmapIfNeeded(bitmap: Bitmap, orientation: Int): Bitmap {
        val degrees = when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90f
            ExifInterface.ORIENTATION_ROTATE_180 -> 180f
            ExifInterface.ORIENTATION_ROTATE_270 -> 270f
            else -> return bitmap
        }
        val matrix = Matrix().apply { postRotate(degrees) }
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
    }

    private fun parseExifTimestamp(exif: ExifInterface): Long? {
        val raw = exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL)
            ?: exif.getAttribute(ExifInterface.TAG_DATETIME)
            ?: return null
        return runCatching {
            SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US).parse(raw)?.time
        }.getOrNull()
    }

    private fun parseVideoDate(raw: String?): Long? {
        if (raw.isNullOrBlank()) return null
        val patterns = listOf("yyyyMMdd'T'HHmmss.SSS'Z'", "yyyyMMdd'T'HHmmss'Z'", "yyyy-MM-dd HH:mm:ss")
        for (p in patterns) {
            val parsed = runCatching { SimpleDateFormat(p, Locale.US).parse(raw)?.time }.getOrNull()
            if (parsed != null) return parsed
        }
        return null
    }

    suspend fun saveToDownloads(localPath: String, fileName: String, mimeType: String): Result<String> =
        withContext(Dispatchers.IO) {
            runCatching {
                val source = File(localPath)
                require(source.exists()) { "Downloaded file is not available locally yet." }

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val values = ContentValues().apply {
                        put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                        put(MediaStore.Downloads.MIME_TYPE, mimeType)
                        put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/TeleVault")
                        put(MediaStore.Downloads.IS_PENDING, 1)
                    }
                    val resolver = context.contentResolver
                    val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                        ?: throw IllegalStateException("Failed to create Downloads entry.")
                    resolver.openOutputStream(uri)?.use { out ->
                        source.inputStream().use { input -> input.copyTo(out) }
                    }
                    values.clear()
                    values.put(MediaStore.Downloads.IS_PENDING, 0)
                    resolver.update(uri, values, null, null)
                    "Downloads/TeleVault/$fileName"
                } else {
                    @Suppress("DEPRECATION")
                    val dir = File(
                        Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                        "TeleVault"
                    ).apply { mkdirs() }
                    val target = File(dir, fileName)
                    source.copyTo(target, overwrite = true)
                    target.absolutePath
                }
            }
        }

    fun shareFile(localPath: String, fileName: String, mimeType: String): Result<Unit> = runCatching {
        val source = File(localPath)
        require(source.exists()) { "File is not downloaded locally yet." }

        val shareCopy = File(sharedDir, fileName.replace(Regex("[^a-zA-Z0-9._-]"), "_"))
        source.copyTo(shareCopy, overwrite = true)

        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            shareCopy
        )
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = mimeType.ifBlank { "*/*" }
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val chooser = Intent.createChooser(intent, "Share $fileName").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(chooser)
    }

    fun getThumbnailCacheSizeBytes(): Long = folderSize(thumbnailsDir)

    fun clearThumbnailCache() {
        deleteContents(thumbnailsDir)
    }

    fun clearUploadStagingDir() {
        deleteContents(stagingDir)
    }

    fun clearSharedCacheDir() {
        deleteContents(sharedDir)
    }

    private fun folderSize(dir: File): Long {
        if (!dir.exists()) return 0L
        return dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }

    private fun deleteContents(dir: File) {
        if (!dir.exists()) return
        dir.listFiles()?.forEach { child ->
            if (child.isDirectory) child.deleteRecursively() else child.delete()
        }
    }

    private fun guessMimeType(fileName: String): String {
        return when (fileName.substringAfterLast('.', "").lowercase()) {
            "jpg", "jpeg" -> "image/jpeg"
            "png" -> "image/png"
            "webp" -> "image/webp"
            "heic", "heif" -> "image/heic"
            "gif" -> "image/gif"
            "mp4", "m4v" -> "video/mp4"
            "mkv" -> "video/x-matroska"
            "mov" -> "video/quicktime"
            "pdf" -> "application/pdf"
            "zip" -> "application/zip"
            "txt" -> "text/plain"
            "mp3" -> "audio/mpeg"
            else -> "application/octet-stream"
        }
    }
}

fun formatBytes(bytes: Long): String {
    if (bytes <= 0L) return "0 B"
    val units = arrayOf("B", "KB", "MB", "GB", "TB")
    var value = bytes.toDouble()
    var unitIndex = 0
    while (value >= 1024.0 && unitIndex < units.lastIndex) {
        value /= 1024.0
        unitIndex++
    }
    return if (unitIndex == 0) "${bytes} B" else String.format(Locale.US, "%.1f %s", value, units[unitIndex])
}

fun formatDuration(seconds: Int): String {
    if (seconds <= 0) return "0:00"
    val mins = seconds / 60
    val secs = seconds % 60
    return if (mins >= 60) {
        val hrs = mins / 60
        String.format(Locale.US, "%d:%02d:%02d", hrs, mins % 60, secs)
    } else {
        String.format(Locale.US, "%d:%02d", mins, secs)
    }
}

fun formatDateHeader(epochMillis: Long): String {
    val date = Date(epochMillis)
    val now = Date()
    val dayFmt = SimpleDateFormat("yyyyMMdd", Locale.getDefault())
    val todayKey = dayFmt.format(now)
    val itemKey = dayFmt.format(date)
    if (itemKey == todayKey) return "Today"
    val yesterday = Date(now.time - 86_400_000L)
    if (itemKey == dayFmt.format(yesterday)) return "Yesterday"
    return SimpleDateFormat("EEE, MMM d, yyyy", Locale.getDefault()).format(date)
}
