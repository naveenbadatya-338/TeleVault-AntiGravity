package com.televault.app.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface MediaDao {
    @Query("SELECT * FROM media_items ORDER BY capturedAt DESC, messageId DESC")
    fun observeAll(): Flow<List<MediaItemEntity>>

    @Query("SELECT * FROM media_items WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): MediaItemEntity?

    @Query("SELECT * FROM media_items WHERE fileId = :fileId LIMIT 1")
    suspend fun getByFileId(fileId: Int): MediaItemEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(items: List<MediaItemEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(item: MediaItemEntity)

    @Query("UPDATE media_items SET localThumbPath = :path WHERE id = :id")
    suspend fun updateThumbPath(id: String, path: String?)

    @Query("UPDATE media_items SET localFilePath = :path WHERE id = :id")
    suspend fun updateLocalFilePath(id: String, path: String?)

    @Query("UPDATE media_items SET localThumbPath = NULL")
    suspend fun clearAllThumbPaths()

    @Query("DELETE FROM media_items WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM media_items WHERE chatId = :chatId")
    suspend fun deleteByChatId(chatId: Long)

    @Query("SELECT COUNT(*) FROM media_items")
    fun observeCount(): Flow<Int>

    @Query("SELECT COALESCE(SUM(fileSize), 0) FROM media_items")
    fun observeTotalSize(): Flow<Long>
}

@Dao
interface DriveFolderDao {
    @Query("SELECT * FROM drive_folders ORDER BY title COLLATE NOCASE ASC")
    fun observeAll(): Flow<List<DriveFolderEntity>>

    @Query("SELECT * FROM drive_folders WHERE chatId = :chatId LIMIT 1")
    suspend fun getById(chatId: Long): DriveFolderEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(folder: DriveFolderEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(folders: List<DriveFolderEntity>)

    @Query("UPDATE drive_folders SET itemCount = :count, totalSizeBytes = :totalSize WHERE chatId = :chatId")
    suspend fun updateStats(chatId: Long, count: Int, totalSize: Long)

    @Query("DELETE FROM drive_folders WHERE chatId = :chatId")
    suspend fun deleteById(chatId: Long)

    @Query("SELECT COUNT(*) FROM drive_folders")
    fun observeCount(): Flow<Int>
}

@Dao
interface DriveFileDao {
    @Query("SELECT * FROM drive_files WHERE chatId = :chatId ORDER BY uploadedAt DESC, messageId DESC")
    fun observeByFolder(chatId: Long): Flow<List<DriveFileEntity>>

    @Query("SELECT * FROM drive_files WHERE chatId = :chatId")
    suspend fun getByFolder(chatId: Long): List<DriveFileEntity>

    @Query("SELECT * FROM drive_files WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): DriveFileEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(file: DriveFileEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(files: List<DriveFileEntity>)

    @Query("UPDATE drive_files SET localThumbPath = :path WHERE id = :id")
    suspend fun updateThumbPath(id: String, path: String?)

    @Query("UPDATE drive_files SET localFilePath = :path WHERE id = :id")
    suspend fun updateLocalFilePath(id: String, path: String?)

    @Query("UPDATE drive_files SET localThumbPath = NULL")
    suspend fun clearAllThumbPaths()

    @Query("DELETE FROM drive_files WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM drive_files WHERE chatId = :chatId")
    suspend fun deleteByFolder(chatId: Long)

    @Query("SELECT COUNT(*) FROM drive_files")
    fun observeCount(): Flow<Int>

    @Query("SELECT COALESCE(SUM(fileSize), 0) FROM drive_files")
    fun observeTotalSize(): Flow<Long>
}
