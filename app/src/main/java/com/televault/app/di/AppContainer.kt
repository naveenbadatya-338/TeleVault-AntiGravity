package com.televault.app.di

import android.content.Context
import com.televault.app.data.local.TeleVaultDatabase
import com.televault.app.data.media.FileTransferHelper
import com.televault.app.data.media.UploadManager
import com.televault.app.data.prefs.AppPreferences
import com.televault.app.data.repository.AuthRepository
import com.televault.app.data.repository.DriveRepository
import com.televault.app.data.repository.PhotosRepository
import com.televault.app.data.security.SecureCredentialStore
import com.televault.app.data.tdlib.TdLibManager

/**
 * Lightweight manual DI container owning all app-scoped singletons.
 */
class AppContainer(context: Context) {
    private val appContext = context.applicationContext

    val credentialStore = SecureCredentialStore(appContext)
    val preferences = AppPreferences(appContext)
    val database = TeleVaultDatabase.create(appContext)
    val fileTransferHelper = FileTransferHelper(appContext)
    val tdLibManager = TdLibManager(appContext)

    val photosRepository = PhotosRepository(
        mediaDao = database.mediaDao(),
        preferences = preferences,
        tdLibManager = tdLibManager
    )

    val driveRepository = DriveRepository(
        folderDao = database.driveFolderDao(),
        fileDao = database.driveFileDao(),
        tdLibManager = tdLibManager
    )

    val uploadManager = UploadManager(
        tdLibManager = tdLibManager,
        fileTransferHelper = fileTransferHelper,
        preferences = preferences,
        photosRepository = photosRepository,
        driveRepository = driveRepository,
        mediaDao = database.mediaDao(),
        driveFileDao = database.driveFileDao()
    )

    val authRepository = AuthRepository(
        context = appContext,
        credentialStore = credentialStore,
        preferences = preferences,
        database = database,
        tdLibManager = tdLibManager,
        uploadManager = uploadManager,
        fileTransferHelper = fileTransferHelper
    )
}
