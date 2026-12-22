package com.televault.app.ui.onboarding

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.televault.app.data.repository.AuthRepository
import com.televault.app.data.tdlib.AuthStep
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class OnboardingViewModel(
    private val authRepository: AuthRepository
) : ViewModel() {

    val authStep: StateFlow<AuthStep> = authRepository.authStep

    private val _localError = MutableStateFlow<String?>(null)
    val localError: StateFlow<String?> = _localError.asStateFlow()

    private val _isSubmitting = MutableStateFlow(false)
    val isSubmitting: StateFlow<Boolean> = _isSubmitting.asStateFlow()

    private val _infoMessage = MutableStateFlow<String?>(null)
    val infoMessage: StateFlow<String?> = _infoMessage.asStateFlow()

    fun submitApiKeys(apiId: String, apiHash: String) {
        _localError.value = null
        val result = authRepository.submitApiKeys(apiId, apiHash)
        result.onFailure { err ->
            _localError.value = err.message ?: "Invalid API credentials."
        }
    }

    fun submitPhoneNumber(phone: String) {
        val clean = phone.trim()
        if (clean.isEmpty()) {
            _localError.value = "Please enter your phone number with country code."
            return
        }
        val formatted = if (clean.startsWith("+")) clean else "+$clean"
        _localError.value = null
        _isSubmitting.value = true
        viewModelScope.launch {
            authRepository.submitPhoneNumber(formatted)
            _isSubmitting.value = false
        }
    }

    fun submitVerificationCode(code: String) {
        if (code.trim().length < 4) {
            _localError.value = "Enter the complete verification code."
            return
        }
        _localError.value = null
        _isSubmitting.value = true
        viewModelScope.launch {
            authRepository.submitVerificationCode(code)
            _isSubmitting.value = false
        }
    }

    fun submitPassword(password: String) {
        if (password.isEmpty()) {
            _localError.value = "Please enter your 2FA cloud password."
            return
        }
        _localError.value = null
        _isSubmitting.value = true
        viewModelScope.launch {
            authRepository.submitPassword(password)
            _isSubmitting.value = false
        }
    }

    fun resendCode() {
        _infoMessage.value = null
        viewModelScope.launch {
            authRepository.resendCode()
                .onSuccess { _infoMessage.value = "A fresh verification code was requested." }
                .onFailure { _localError.value = it.message ?: "Could not resend code." }
        }
    }

    fun editApiKeys() {
        _localError.value = null
        _infoMessage.value = null
        authRepository.editApiKeys()
    }

    fun clearErrors() {
        _localError.value = null
        _infoMessage.value = null
    }
}
