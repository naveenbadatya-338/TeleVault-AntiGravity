package com.televault.app.data.tdlib

import android.content.Context
import android.util.Log
import io.github.tdlibandroid.ktx.TdClient
import io.github.tdlibandroid.ktx.TdException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.drinkless.tdlib.TdApi
import java.io.File

/**
 * Owns the single active [TdClient] instance (from io.github.tdlib-android:ktx),
 * manages authorization state transitions, exposes reactive file/message updates,
 * and performs clean logout + local file wiping.
 */
class TdLibManager(
    private val context: Context
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var client: TdClient? = null
    private var collectorJob: Job? = null
    private var errorCollectorJob: Job? = null

    private var lastPhoneNumber: String = ""

    private val _authStep = MutableStateFlow<AuthStep>(AuthStep.CheckingStorage)
    val authStep: StateFlow<AuthStep> = _authStep.asStateFlow()

    private val _currentUser = MutableStateFlow<TelegramUser?>(null)
    val currentUser: StateFlow<TelegramUser?> = _currentUser.asStateFlow()

    private val _fileUpdates = MutableSharedFlow<TdApi.File>(
        extraBufferCapacity = Channel.UNLIMITED
    )
    val fileUpdates: SharedFlow<TdApi.File> = _fileUpdates.asSharedFlow()

    private val _sendSucceeded = MutableSharedFlow<Pair<Long, TdApi.Message>>(
        extraBufferCapacity = Channel.UNLIMITED
    )
    val sendSucceeded: SharedFlow<Pair<Long, TdApi.Message>> = _sendSucceeded.asSharedFlow()

    private val _sendFailed = MutableSharedFlow<Pair<Long, TdApi.Error>>(
        extraBufferCapacity = Channel.UNLIMITED
    )
    val sendFailed: SharedFlow<Pair<Long, TdApi.Error>> = _sendFailed.asSharedFlow()

    private val _newMessages = MutableSharedFlow<TdApi.Message>(
        extraBufferCapacity = Channel.UNLIMITED
    )
    val newMessages: SharedFlow<TdApi.Message> = _newMessages.asSharedFlow()

    private val _deletedMessages = MutableSharedFlow<Pair<Long, LongArray>>(
        extraBufferCapacity = Channel.UNLIMITED
    )
    val deletedMessages: SharedFlow<Pair<Long, LongArray>> = _deletedMessages.asSharedFlow()

    private val _rawAuthUpdates = MutableSharedFlow<TdApi.AuthorizationState>(
        extraBufferCapacity = Channel.UNLIMITED
    )

    val tdLibDir: File
        get() = File(context.filesDir, "tdlib")

    fun setAuthStep(step: AuthStep) {
        _authStep.value = step
    }

    /**
     * Initializes [TdClient] with the provided API keys. If already running,
     * closes the previous instance first so credentials cleanly take effect.
     */
    @Synchronized
    fun startClient(apiId: Int, apiHash: String) {
        closeClientOnly()
        _authStep.value = AuthStep.Initializing

        if (!tdLibDir.exists()) {
            tdLibDir.mkdirs()
        }

        val tdClient = TdClient(
            filesDir = tdLibDir.absolutePath,
            verbosityLevel = 1,
            apiId = apiId,
            apiHash = apiHash.trim(),
            dispatcher = Dispatchers.IO
        )
        client = tdClient

        // Subscribe BEFORE init() so we never miss the initial AuthorizationState update
        collectorJob = scope.launch {
            tdClient.updates.collect { update ->
                handleUpdate(update)
            }
        }
        errorCollectorJob = scope.launch {
            tdClient.errors.collect { throwable ->
                Log.e(TAG, "TDLib init error", throwable)
                _authStep.value = AuthStep.Error(
                    message = throwable.message ?: "Failed to initialize TDLib with these API keys.",
                    recoverableToApiKeys = true
                )
            }
        }

        tdClient.init()
    }

    private fun handleUpdate(update: TdApi.Update) {
        when (update) {
            is TdApi.UpdateAuthorizationState -> {
                val state = update.authorizationState
                _rawAuthUpdates.tryEmit(state)
                onAuthorizationStateChanged(state)
            }
            is TdApi.UpdateFile -> {
                _fileUpdates.tryEmit(update.file)
                // If current user's profile photo just finished downloading, refresh user model
                val current = _currentUser.value
                if (current != null &&
                    update.file.local.isDownloadingCompleted &&
                    update.file.local.path.isNotBlank()
                ) {
                    val photoPath = update.file.local.path
                    if (pendingProfilePhotoFileId == update.file.id) {
                        pendingProfilePhotoFileId = 0
                        _currentUser.value = current.copy(profilePhotoPath = photoPath)
                    }
                }
            }
            is TdApi.UpdateMessageSendSucceeded -> {
                _sendSucceeded.tryEmit(update.oldMessageId to update.message)
            }
            is TdApi.UpdateMessageSendFailed -> {
                _sendFailed.tryEmit(update.oldMessageId to update.error)
            }
            is TdApi.UpdateNewMessage -> {
                _newMessages.tryEmit(update.message)
            }
            is TdApi.UpdateDeleteMessages -> {
                if (update.isPermanent) {
                    _deletedMessages.tryEmit(update.chatId to update.messageIds)
                }
            }
        }
    }

    @Volatile
    private var pendingProfilePhotoFileId: Int = 0

    private fun onAuthorizationStateChanged(state: TdApi.AuthorizationState) {
        when (state) {
            is TdApi.AuthorizationStateWaitTdlibParameters -> {
                _authStep.value = AuthStep.Initializing
            }
            is TdApi.AuthorizationStateWaitPhoneNumber -> {
                _authStep.value = AuthStep.PhoneNumber()
            }
            is TdApi.AuthorizationStateWaitCode -> {
                val codeInfo = state.codeInfo
                val deliveryHint = when (val type = codeInfo?.type) {
                    is TdApi.AuthenticationCodeTypeTelegramMessage ->
                        "Sent to your Telegram app (${type.length}-digit code)"
                    is TdApi.AuthenticationCodeTypeSms ->
                        "Sent via SMS (${type.length}-digit code)"
                    is TdApi.AuthenticationCodeTypeFragment ->
                        "Sent via Fragment (${type.length}-digit code)"
                    is TdApi.AuthenticationCodeTypeMissedCall ->
                        "From missed call (${type.length} digits)"
                    else -> "Enter the verification code Telegram sent you"
                }
                val length = when (val type = codeInfo?.type) {
                    is TdApi.AuthenticationCodeTypeTelegramMessage -> type.length
                    is TdApi.AuthenticationCodeTypeSms -> type.length
                    is TdApi.AuthenticationCodeTypeFragment -> type.length
                    else -> 5
                }
                _authStep.value = AuthStep.VerificationCode(
                    phoneNumber = codeInfo?.phoneNumber ?: lastPhoneNumber,
                    deliveryHint = deliveryHint,
                    codeLength = length
                )
            }
            is TdApi.AuthorizationStateWaitPassword -> {
                _authStep.value = AuthStep.Password(
                    passwordHint = state.passwordHint?.takeIf { it.isNotBlank() }
                )
            }
            is TdApi.AuthorizationStateWaitRegistration -> {
                _authStep.value = AuthStep.Error(
                    message = "This phone number is not registered on Telegram yet. Please create an account in the official Telegram app first."
                )
            }
            is TdApi.AuthorizationStateReady -> {
                _authStep.value = AuthStep.Ready
                scope.launch { refreshCurrentUser() }
            }
            is TdApi.AuthorizationStateLoggingOut,
            is TdApi.AuthorizationStateClosing -> {
                _authStep.value = AuthStep.SigningOut
            }
            is TdApi.AuthorizationStateClosed -> {
                _currentUser.value = null
            }
            else -> Unit
        }
    }

    suspend fun <T : TdApi.Object> send(function: TdApi.Function<T>): T {
        val active = client ?: throw IllegalStateException("TDLib client is not initialized.")
        return active.send(function)
    }

    suspend fun submitPhoneNumber(phone: String): Result<Unit> = runCatching {
        val normalized = phone.trim().replace(" ", "").replace("-", "")
        lastPhoneNumber = normalized
        send(
            TdApi.SetAuthenticationPhoneNumber().apply {
                this.phoneNumber = normalized
                this.settings = null
            }
        )
        Unit
    }.onFailure { err ->
        _authStep.value = AuthStep.PhoneNumber(error = err.toReadableMessage())
    }

    suspend fun submitVerificationCode(code: String): Result<Unit> = runCatching {
        send(TdApi.CheckAuthenticationCode(code.trim()))
        Unit
    }.onFailure { err ->
        val current = _authStep.value
        if (current is AuthStep.VerificationCode) {
            _authStep.value = current.copy(error = err.toReadableMessage())
        }
    }

    suspend fun submitPassword(password: String): Result<Unit> = runCatching {
        send(TdApi.CheckAuthenticationPassword(password))
        Unit
    }.onFailure { err ->
        val current = _authStep.value
        if (current is AuthStep.Password) {
            _authStep.value = current.copy(error = err.toReadableMessage())
        }
    }

    suspend fun resendCode(): Result<Unit> = runCatching {
        send(
            TdApi.ResendAuthenticationCode().apply {
                this.reason = null
            }
        )
        Unit
    }

    suspend fun refreshCurrentUser(): TelegramUser? {
        return try {
            val user = send(TdApi.GetMe())
            var photoPath: String? = null
            val smallPhoto = user.profilePhoto?.small
            if (smallPhoto != null) {
                if (smallPhoto.local.isDownloadingCompleted && smallPhoto.local.path.isNotBlank()) {
                    photoPath = smallPhoto.local.path
                } else {
                    pendingProfilePhotoFileId = smallPhoto.id
                    runCatching {
                        send(TdApi.DownloadFile(smallPhoto.id, 16, 0L, 0L, false))
                    }
                }
            }
            val model = TelegramUser(
                id = user.id,
                firstName = user.firstName,
                lastName = user.lastName,
                username = user.usernames?.activeUsernames?.firstOrNull(),
                phoneNumber = user.phoneNumber?.takeIf { it.isNotBlank() }?.let { if (it.startsWith("+")) it else "+$it" },
                profilePhotoPath = photoPath
            )
            _currentUser.value = model
            model
        } catch (e: Exception) {
            Log.w(TAG, "Failed to load current user: ${e.message}")
            null
        }
    }

    /**
     * Loads up to [maxChats] chats from the user's main list and identifies
     * private channels managed by TeleVault (via description markers).
     */
    suspend fun discoverManagedChannels(maxChats: Int = 200): List<DiscoveredChannel> {
        // Ensure TDLib loads chats into local cache
        repeat(4) {
            try {
                send(TdApi.LoadChats(TdApi.ChatListMain(), 50))
            } catch (_: TdException) {
                // 404 means all chats are already loaded
                return@repeat
            } catch (_: Exception) {
                return@repeat
            }
        }

        val chats = try {
            send(TdApi.GetChats(TdApi.ChatListMain(), maxChats))
        } catch (e: Exception) {
            Log.w(TAG, "GetChats failed: ${e.message}")
            return emptyList()
        }

        val result = mutableListOf<DiscoveredChannel>()
        for (chatId in chats.chatIds) {
            val chat = runCatching { send(TdApi.GetChat(chatId)) }.getOrNull() ?: continue
            val chatType = chat.type as? TdApi.ChatTypeSupergroup ?: continue
            if (!chatType.isChannel) continue

            val fullInfo = runCatching {
                send(TdApi.GetSupergroupFullInfo(chatType.supergroupId))
            }.getOrNull()
            val desc = fullInfo?.description.orEmpty()

            val isPhotos = desc.contains(PHOTOS_CHANNEL_MARKER) || chat.title == PHOTOS_CHANNEL_TITLE
            val isFolder = desc.contains(DRIVE_FOLDER_MARKER)
            if (isPhotos || isFolder) {
                result.add(
                    DiscoveredChannel(
                        chatId = chat.id,
                        title = chat.title,
                        description = desc,
                        isPhotosVault = isPhotos,
                        isDriveFolder = isFolder
                    )
                )
            }
        }
        return result
    }

    suspend fun createPrivateChannel(title: String, description: String): TdApi.Chat {
        return send(
            TdApi.CreateNewSupergroupChat().apply {
                this.title = title.trim()
                this.isForum = false
                this.isChannel = true
                this.description = description
                this.location = null
                this.messageAutoDeleteTime = 0
                this.forImport = false
            }
        )
    }

    suspend fun ensurePhotosVaultChannel(savedChannelId: Long): Long {
        if (savedChannelId != 0L) {
            val existing = runCatching { send(TdApi.GetChat(savedChannelId)) }.getOrNull()
            if (existing != null) return existing.id
        }
        val discovered = discoverManagedChannels().firstOrNull { it.isPhotosVault }
        if (discovered != null) return discovered.chatId

        val created = createPrivateChannel(
            title = PHOTOS_CHANNEL_TITLE,
            description = "$PHOTOS_CHANNEL_MARKER Private cloud gallery backup managed by TeleVault."
        )
        return created.id
    }

    suspend fun createDriveFolderChannel(folderName: String): DriveChannelResult {
        val description = "$DRIVE_FOLDER_MARKER Private cloud folder managed by TeleVault."
        val chat = createPrivateChannel(title = folderName.trim(), description = description)
        return DriveChannelResult(chatId = chat.id, title = chat.title, description = description)
    }

    suspend fun fetchAllChatMessages(chatId: Long, maxMessages: Int = 500): List<TdApi.Message> {
        val collected = mutableListOf<TdApi.Message>()
        var fromMessageId = 0L

        while (collected.size < maxMessages) {
            val batch = try {
                send(TdApi.GetChatHistory(chatId, fromMessageId, 0, 100, false))
            } catch (e: Exception) {
                Log.w(TAG, "GetChatHistory failed for $chatId: ${e.message}")
                break
            }
            val messages = batch.messages
            if (messages.isEmpty()) break

            collected.addAll(messages)
            val lastId = messages.last().id
            if (lastId == fromMessageId || messages.size < 100) break
            fromMessageId = lastId
        }
        return collected
    }

    suspend fun deleteMessages(chatId: Long, messageIds: LongArray): Result<Unit> = runCatching {
        send(TdApi.DeleteMessages(chatId, messageIds, true))
        Unit
    }

    suspend fun startDownload(fileId: Int, priority: Int = 32): Result<TdApi.File> = runCatching {
        send(TdApi.DownloadFile(fileId, priority, 0L, 0L, false))
    }

    suspend fun cancelUploadOrDownload(fileId: Int) {
        runCatching { send(TdApi.CancelDownloadFile(fileId, false)) }
        runCatching { send(TdApi.CancelPreliminaryUploadFile(fileId)) }
    }

    /**
     * Performs TDLib logOut, waits briefly for closed state, closes native client,
     * and deletes the local TDLib database/files directory.
     */
    suspend fun logOutAndWipeLocalFiles() {
        _authStep.value = AuthStep.SigningOut
        val active = client
        if (active != null) {
            try {
                withTimeoutOrNull(8_000L) {
                    active.send(TdApi.LogOut())
                    _rawAuthUpdates.first { it is TdApi.AuthorizationStateClosed }
                }
            } catch (e: Exception) {
                Log.w(TAG, "logOut completed with warning: ${e.message}")
            }
        }
        closeClientOnly()
        _currentUser.value = null
        lastPhoneNumber = ""
        pendingProfilePhotoFileId = 0
        deleteRecursively(tdLibDir)
        _authStep.value = AuthStep.NeedsApiKeys
    }

    @Synchronized
    fun closeClientOnly() {
        collectorJob?.cancel()
        collectorJob = null
        errorCollectorJob?.cancel()
        errorCollectorJob = null
        try {
            client?.close()
        } catch (_: Exception) {
        }
        client = null
    }

    private fun deleteRecursively(file: File) {
        if (!file.exists()) return
        if (file.isDirectory) {
            file.listFiles()?.forEach { deleteRecursively(it) }
        }
        file.delete()
    }

    private fun Throwable.toReadableMessage(): String {
        return when (this) {
            is TdException -> when {
                isFloodWait -> "Too many attempts. Please wait ${floodWaitSeconds}s and try again."
                message.contains("PHONE_NUMBER_INVALID", ignoreCase = true) -> "Invalid phone number. Include country code (e.g. +1...)."
                message.contains("PHONE_CODE_INVALID", ignoreCase = true) -> "Incorrect verification code."
                message.contains("PHONE_CODE_EXPIRED", ignoreCase = true) -> "Code expired. Tap resend to get a new one."
                message.contains("PASSWORD_HASH_INVALID", ignoreCase = true) -> "Incorrect 2FA password."
                else -> message
            }
            else -> message ?: "Unexpected error occurred."
        }
    }

    data class DriveChannelResult(
        val chatId: Long,
        val title: String,
        val description: String
    )

    companion object {
        private const val TAG = "TdLibManager"
        const val PHOTOS_CHANNEL_TITLE = "TeleVault Photos"
        const val PHOTOS_CHANNEL_MARKER = "[TeleVault:Photos]"
        const val DRIVE_FOLDER_MARKER = "[TeleVault:Folder]"
    }
}
