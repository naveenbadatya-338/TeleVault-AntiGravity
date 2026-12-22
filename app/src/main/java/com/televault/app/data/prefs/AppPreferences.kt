package com.televault.app.data.prefs

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Non-sensitive user preferences persisted locally.
 */
class AppPreferences(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _uploadAsOriginalDocument = MutableStateFlow(
        prefs.getBoolean(KEY_UPLOAD_AS_ORIGINAL_DOCUMENT, true)
    )
    val uploadAsOriginalDocument: StateFlow<Boolean> = _uploadAsOriginalDocument.asStateFlow()

    private val _photosChannelId = MutableStateFlow(
        prefs.getLong(KEY_PHOTOS_CHANNEL_ID, 0L)
    )
    val photosChannelId: StateFlow<Long> = _photosChannelId.asStateFlow()

    fun setUploadAsOriginalDocument(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_UPLOAD_AS_ORIGINAL_DOCUMENT, enabled).apply()
        _uploadAsOriginalDocument.value = enabled
    }

    fun setPhotosChannelId(chatId: Long) {
        prefs.edit().putLong(KEY_PHOTOS_CHANNEL_ID, chatId).apply()
        _photosChannelId.value = chatId
    }

    fun clearAll() {
        prefs.edit().clear().commit()
        _uploadAsOriginalDocument.value = true
        _photosChannelId.value = 0L
    }

    companion object {
        private const val PREFS_NAME = "televault_app_prefs"
        private const val KEY_UPLOAD_AS_ORIGINAL_DOCUMENT = "upload_as_original_document"
        private const val KEY_PHOTOS_CHANNEL_ID = "photos_channel_id"
    }
}
