package com.televault.app.data.repository

import coil3.SingletonImageLoader
import android.content.Context
import com.televault.app.data.local.TeleVaultDatabase
import com.televault.app.data.media.FileTransferHelper
import com.televault.app.data.media.UploadManager
import com.televault.app.data.prefs.AppPreferences
import com.televault.app.data.security.SecureCredentialStore
import com.televault.app.data.tdlib.AuthStep
import com.televault.app.data.tdlib.TdLibManager
import com.televault.app.data.tdlib.TelegramUser
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Coordinates persistent API key storage, TDLib initialization, sign-in steps,
 * and complete sign-out/wipe behavior.
 */
class AuthRepository(
    private val context: Context,
    private val credentialStore: SecureCredentialStore,
    private val preferences: AppPreferences,
    private val database: TeleVaultDatabase,
    private val tdLibManager: TdLibManager,
    private val uploadManager: UploadManager,
    private val fileTransferHelper: FileTransferHelper
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val authStep: StateFlow<AuthStep> = tdLibManager.authStep
    val currentUser: StateFlow<TelegramUser?> = tdLibManager.currentUser

    private var pendingApiId: Int = 0
    private var pendingApiHash: String = ""

    init {
        scope.launch {
            tdLibManager.authStep.collect { step ->
                if (step is AuthStep.Ready) {
                    // Persist api_id, api_hash, and active session across restarts
                    val existing = credentialStore.readCredentials()
                    val id = if (pendingApiId > 0) pendingApiId else existing?.apiId ?: 0
                    val hash = if (pendingApiHash.isNotBlank()) pendingApiHash else existing?.apiHash.orEmpty()
                    if (id > 0 && hash.isNotBlank()) {
                        credentialStore.saveApiCredentials(id, hash, sessionActive = true)
                    }
                }
            }
        }
    }

    /**
     * Called on app launch. If encrypted API credentials + active session exist,
     * auto-initializes TDLib and skips directly to the main app.
     */
    fun bootstrapOnLaunch(): Boolean {
        val saved = credentialStore.readCredentials()
        return if (saved != null && saved.hasValidApiKeys && saved.isSessionActive) {
            pendingApiId = saved.apiId
            pendingApiHash = saved.apiHash
            tdLibManager.startClient(saved.apiId, saved.apiHash)
            true
        } else {
            tdLibManager.setAuthStep(AuthStep.NeedsApiKeys)
            false
        }
    }

    fun submitApiKeys(apiIdText: String, apiHashText: String): Result<Unit> {
        val apiId = apiIdText.trim().toIntOrNull()
            ?: return Result.failure(IllegalArgumentException("API ID must be a valid positive number."))
        if (apiId <= 0) {
            return Result.failure(IllegalArgumentException("API ID must be greater than 0."))
        }
        val apiHash = apiHashText.trim()
        if (apiHash.length < 16) {
            return Result.failure(IllegalArgumentException("API Hash appears too short. Paste the full hash from my.telegram.org."))
        }

        pendingApiId = apiId
        pendingApiHash = apiHash
        // Store encrypted immediately so the session can persist smoothly; sessionActive flips true upon Ready
        credentialStore.saveApiCredentials(apiId, apiHash, sessionActive = false)
        tdLibManager.startClient(apiId, apiHash)
        return Result.success(Unit)
    }

    fun editApiKeys() {
        tdLibManager.closeClientOnly()
        credentialStore.clearAll()
        pendingApiId = 0
        pendingApiHash = ""
        tdLibManager.setAuthStep(AuthStep.NeedsApiKeys)
    }

    suspend fun submitPhoneNumber(phone: String): Result<Unit> {
        return tdLibManager.submitPhoneNumber(phone)
    }

    suspend fun submitVerificationCode(code: String): Result<Unit> {
        return tdLibManager.submitVerificationCode(code)
    }

    suspend fun submitPassword(password: String): Result<Unit> {
        return tdLibManager.submitPassword(password)
    }

    suspend fun resendCode(): Result<Unit> {
        return tdLibManager.resendCode()
    }

    suspend fun refreshUser(): TelegramUser? {
        return tdLibManager.refreshCurrentUser()
    }

    /**
     * Full Sign Out:
     * 1. Cancels active uploads.
     * 2. Calls TDLib logOut and closes client.
     * 3. Wipes encrypted api_id, api_hash, and session state.
     * 4. Clears Room database, TDLib files, thumbnail cache, staging dir, and Coil caches.
     */
    suspend fun signOutAndClearEverything() = withContext(Dispatchers.IO) {
        uploadManager.cancelAllAndClear()
        tdLibManager.logOutAndWipeLocalFiles()
        credentialStore.clearAll()
        preferences.clearAll()
        pendingApiId = 0
        pendingApiHash = ""

        database.clearAllTables()
        fileTransferHelper.clearThumbnailCache()
        fileTransferHelper.clearUploadStagingDir()
        fileTransferHelper.clearSharedCacheDir()

        runCatching {
            val imageLoader = SingletonImageLoader.get(context)
            imageLoader.memoryCache?.clear()
            imageLoader.diskCache?.clear()
        }
    }
}
