package com.televault.app.data.tdlib

sealed interface AuthStep {
    data object CheckingStorage : AuthStep
    data object NeedsApiKeys : AuthStep
    data object Initializing : AuthStep
    data class PhoneNumber(val error: String? = null) : AuthStep
    data class VerificationCode(
        val phoneNumber: String,
        val deliveryHint: String? = null,
        val codeLength: Int = 5,
        val error: String? = null
    ) : AuthStep
    data class Password(
        val passwordHint: String? = null,
        val error: String? = null
    ) : AuthStep
    data object Ready : AuthStep
    data object SigningOut : AuthStep
    data class Error(val message: String, val recoverableToApiKeys: Boolean = true) : AuthStep
}

data class TelegramUser(
    val id: Long,
    val firstName: String,
    val lastName: String,
    val username: String?,
    val phoneNumber: String?,
    val profilePhotoPath: String? = null
) {
    val displayName: String
        get() = listOf(firstName, lastName).filter { it.isNotBlank() }.joinToString(" ")
            .ifBlank { username?.let { "@$it" } ?: "Telegram User" }

    val initials: String
        get() {
            val f = firstName.firstOrNull()?.uppercaseChar()?.toString() ?: ""
            val l = lastName.firstOrNull()?.uppercaseChar()?.toString() ?: ""
            return (f + l).ifBlank { "TV" }
        }
}

enum class UploadStatus {
    QUEUED,
    PREPARING,
    UPLOADING,
    COMPLETED,
    FAILED,
    CANCELLED
}

data class UploadTask(
    val id: String,
    val targetChatId: Long,
    val targetLabel: String,
    val fileName: String,
    val mimeType: String,
    val fileSize: Long,
    val uploadedBytes: Long = 0L,
    val status: UploadStatus = UploadStatus.QUEUED,
    val asOriginalDocument: Boolean = true,
    val isPhotoVault: Boolean = true,
    val sourceUri: String,
    val stagedPath: String? = null,
    val localThumbPath: String? = null,
    val thumbWidth: Int = 0,
    val thumbHeight: Int = 0,
    val mediaWidth: Int = 0,
    val mediaHeight: Int = 0,
    val durationSec: Int = 0,
    val capturedAtMillis: Long = System.currentTimeMillis(),
    val tempMessageId: Long = 0L,
    val tdFileId: Int = 0,
    val errorMessage: String? = null
) {
    val progress: Float
        get() = when (status) {
            UploadStatus.COMPLETED -> 1f
            UploadStatus.UPLOADING -> if (fileSize > 0L) (uploadedBytes.toFloat() / fileSize.toFloat()).coerceIn(0f, 1f) else 0f
            else -> 0f
        }
}

data class DiscoveredChannel(
    val chatId: Long,
    val title: String,
    val description: String,
    val isPhotosVault: Boolean,
    val isDriveFolder: Boolean
)
