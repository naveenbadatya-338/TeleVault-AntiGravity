package com.televault.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.televault.app.data.tdlib.AuthStep
import com.televault.app.ui.account.AccountViewModel
import com.televault.app.ui.drive.DriveViewModel
import com.televault.app.ui.main.MainScreen
import com.televault.app.ui.onboarding.OnboardingScreen
import com.televault.app.ui.onboarding.OnboardingViewModel
import com.televault.app.ui.photos.PhotosViewModel
import com.televault.app.ui.theme.TeleVaultTheme

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val container = (application as TeleVaultApp).container

        setContent {
            TeleVaultTheme {
                val authStep by container.authRepository.authStep.collectAsStateWithLifecycle()

                // Check encrypted Keystore storage on launch and auto-initialize TDLib if session exists
                LaunchedEffect(Unit) {
                    if (container.authRepository.authStep.value is AuthStep.CheckingStorage) {
                        container.authRepository.bootstrapOnLaunch()
                    }
                }

                when (authStep) {
                    is AuthStep.Ready -> {
                        val photosViewModel = remember {
                            PhotosViewModel(
                                photosRepository = container.photosRepository,
                                tdLibManager = container.tdLibManager,
                                fileTransferHelper = container.fileTransferHelper
                            )
                        }
                        val driveViewModel = remember {
                            DriveViewModel(
                                driveRepository = container.driveRepository,
                                tdLibManager = container.tdLibManager,
                                fileTransferHelper = container.fileTransferHelper
                            )
                        }
                        val accountViewModel = remember {
                            AccountViewModel(
                                appContext = applicationContext,
                                authRepository = container.authRepository,
                                preferences = container.preferences,
                                fileTransferHelper = container.fileTransferHelper,
                                mediaDao = container.database.mediaDao(),
                                driveFileDao = container.database.driveFileDao(),
                                photosRepository = container.photosRepository,
                                driveRepository = container.driveRepository
                            )
                        }
                        MainScreen(
                            photosViewModel = photosViewModel,
                            driveViewModel = driveViewModel,
                            accountViewModel = accountViewModel,
                            uploadManager = container.uploadManager,
                            preferences = container.preferences,
                            onSignedOut = {
                                // AuthStep automatically transitions to AuthStep.NeedsApiKeys
                            }
                        )
                    }
                    else -> {
                        val onboardingViewModel = remember {
                            OnboardingViewModel(container.authRepository)
                        }
                        OnboardingScreen(viewModel = onboardingViewModel)
                    }
                }
            }
        }
    }
}
