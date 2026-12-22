package com.televault.app.ui.main

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.outlined.AccountCircle
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.televault.app.data.local.DriveFolderEntity
import com.televault.app.data.media.UploadManager
import com.televault.app.data.prefs.AppPreferences
import com.televault.app.data.tdlib.TdLibManager
import com.televault.app.ui.account.AccountScreen
import com.televault.app.ui.account.AccountViewModel
import com.televault.app.ui.components.UploadPickerSheet
import com.televault.app.ui.components.UploadQueueBar
import com.televault.app.ui.drive.DriveScreen
import com.televault.app.ui.drive.DriveViewModel
import com.televault.app.ui.photos.MediaViewerScreen
import com.televault.app.ui.photos.PhotosScreen
import com.televault.app.ui.photos.PhotosViewModel

private enum class MainTab(
    val label: String,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector
) {
    PHOTOS("Photos", Icons.Filled.PhotoLibrary, Icons.Outlined.PhotoLibrary),
    DRIVE("Drive", Icons.Filled.Folder, Icons.Outlined.Folder),
    ACCOUNT("Account", Icons.Filled.AccountCircle, Icons.Outlined.AccountCircle)
}

@Composable
fun MainScreen(
    photosViewModel: PhotosViewModel,
    driveViewModel: DriveViewModel,
    accountViewModel: AccountViewModel,
    uploadManager: UploadManager,
    preferences: AppPreferences,
    onSignedOut: () -> Unit
) {
    var selectedTabIndex by rememberSaveable { mutableIntStateOf(0) }
    var showUploadSheet by rememberSaveable { mutableStateOf(false) }
    var showCreateFolderDialog by rememberSaveable { mutableStateOf(false) }
    var viewerMediaId by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingUploadFolder by remember { mutableStateOf<DriveFolderEntity?>(null) }

    val uploadQueue by uploadManager.queue.collectAsStateWithLifecycle()
    val uploadAsOriginal by preferences.uploadAsOriginalDocument.collectAsStateWithLifecycle()
    val allPhotos by photosViewModel.allMedia.collectAsStateWithLifecycle()
    val selectedFolder by driveViewModel.selectedFolder.collectAsStateWithLifecycle()

    val snackbarHostState = remember { SnackbarHostState() }
    val photosSnack by photosViewModel.snackbarMessage.collectAsStateWithLifecycle()
    val driveSnack by driveViewModel.snackbarMessage.collectAsStateWithLifecycle()
    val accountSnack by accountViewModel.snackbarMessage.collectAsStateWithLifecycle()

    LaunchedEffect(photosSnack) {
        photosSnack?.let {
            snackbarHostState.showSnackbar(it)
            photosViewModel.clearSnackbar()
        }
    }
    LaunchedEffect(driveSnack) {
        driveSnack?.let {
            snackbarHostState.showSnackbar(it)
            driveViewModel.clearSnackbar()
        }
    }
    LaunchedEffect(accountSnack) {
        accountSnack?.let {
            snackbarHostState.showSnackbar(it)
            accountViewModel.clearSnackbar()
        }
    }

    // Multiple Photos / Videos picker
    val mediaPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(maxItems = 50)
    ) { uris ->
        if (uris.isNotEmpty()) {
            val targetFolder = pendingUploadFolder ?: if (selectedTabIndex == 1) selectedFolder else null
            if (targetFolder != null) {
                uploadManager.enqueueToDriveFolder(targetFolder.chatId, targetFolder.title, uris)
            } else {
                uploadManager.enqueueToPhotos(uris)
            }
        }
        pendingUploadFolder = null
    }

    // Multiple Documents / Any File picker
    val documentPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) {
            val targetFolder = pendingUploadFolder ?: if (selectedTabIndex == 1) selectedFolder else null
            if (targetFolder != null) {
                uploadManager.enqueueToDriveFolder(targetFolder.chatId, targetFolder.title, uris)
            } else {
                uploadManager.enqueueToPhotos(uris)
            }
        }
        pendingUploadFolder = null
    }

    // Full-screen Media Viewer overlay
    val openId = viewerMediaId
    if (openId != null) {
        MediaViewerScreen(
            items = allPhotos,
            initialItemId = openId,
            viewModel = photosViewModel,
            onClose = { viewerMediaId = null }
        )
        return
    }

    val currentTab = MainTab.entries[selectedTabIndex]

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        floatingActionButton = {
            if (currentTab != MainTab.ACCOUNT) {
                FloatingActionButton(
                    onClick = {
                        pendingUploadFolder = if (currentTab == MainTab.DRIVE) selectedFolder else null
                        showUploadSheet = true
                    },
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = "Upload")
                }
            }
        },
        bottomBar = {
            Column {
                UploadQueueBar(
                    tasks = uploadQueue,
                    onRetry = { uploadManager.retryTask(it) },
                    onCancel = { uploadManager.cancelTask(it) },
                    onClearFinished = { uploadManager.clearFinished() }
                )
                NavigationBar {
                    MainTab.entries.forEachIndexed { index, tab ->
                        val selected = selectedTabIndex == index
                        NavigationBarItem(
                            selected = selected,
                            onClick = { selectedTabIndex = index },
                            icon = {
                                Icon(
                                    imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                                    contentDescription = tab.label
                                )
                            },
                            label = { Text(tab.label) }
                        )
                    }
                }
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(bottom = innerPadding.calculateBottomPadding()),
            contentAlignment = Alignment.TopCenter
        ) {
            when (currentTab) {
                MainTab.PHOTOS -> PhotosScreen(
                    viewModel = photosViewModel,
                    onOpenViewer = { item -> viewerMediaId = item.id },
                    onRequestUpload = {
                        pendingUploadFolder = null
                        showUploadSheet = true
                    }
                )
                MainTab.DRIVE -> DriveScreen(
                    viewModel = driveViewModel,
                    showCreateFolderDialog = showCreateFolderDialog,
                    onDismissCreateFolder = { showCreateFolderDialog = false },
                    onOpenCreateFolder = { showCreateFolderDialog = true },
                    onRequestUploadToFolder = { folder ->
                        pendingUploadFolder = folder
                        showUploadSheet = true
                    }
                )
                MainTab.ACCOUNT -> AccountScreen(
                    viewModel = accountViewModel,
                    onSignedOut = onSignedOut
                )
            }
        }
    }

    if (showUploadSheet) {
        val targetFolder = pendingUploadFolder ?: if (currentTab == MainTab.DRIVE) selectedFolder else null
        val targetLabel = targetFolder?.title ?: TdLibManager.PHOTOS_CHANNEL_TITLE
        UploadPickerSheet(
            targetLabel = targetLabel,
            uploadAsOriginalDocument = uploadAsOriginal,
            showCreateFolder = currentTab == MainTab.DRIVE && targetFolder == null,
            onDismiss = { showUploadSheet = false },
            onPickPhotosAndVideos = {
                mediaPickerLauncher.launch(
                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)
                )
            },
            onPickDocuments = {
                documentPickerLauncher.launch(arrayOf("*/*"))
            },
            onCreateFolder = { showCreateFolderDialog = true }
        )
    }
}
