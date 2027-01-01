package com.example

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.RecordVoiceOver
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.credentials.CredentialManager
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.example.audio.AudioExporter
import com.example.audio.PlaybackController
import com.example.audio.WavUtils
import com.example.auth.AuthScreen
import com.example.auth.onGoogleSignInClicked
import com.example.auth.signOutUser
import com.example.data.AiVoiceService
import com.example.data.GenerationRepository
import com.example.data.UserPreferences
import com.example.firebase.configureAppCheck
import com.example.model.VoiceGeneration
import com.example.ui.components.ExportBottomSheet
import com.example.ui.components.MiniPlayerBar
import com.example.ui.components.NowPlayingSheet
import com.example.ui.components.RemixBgmSheet
import com.example.ui.history.HistoryViewModel
import com.example.ui.screens.HistoryScreen
import com.example.ui.screens.StudioScreen
import com.example.ui.screens.VoicesScreen
import com.example.ui.studio.StudioViewModel
import com.example.ui.theme.KathaVoiceTheme
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.auth
import kotlinx.coroutines.launch
import java.io.File

private enum class AppTab(
    val route: String,
    val labelRes: Int,
    val activeIcon: ImageVector,
    val inactiveIcon: ImageVector
) {
    STUDIO("studio", R.string.nav_studio, Icons.Rounded.GraphicEq, Icons.Outlined.GraphicEq),
    VOICES("voices", R.string.nav_voices, Icons.Rounded.RecordVoiceOver, Icons.Outlined.RecordVoiceOver),
    HISTORY("history", R.string.nav_history, Icons.Rounded.History, Icons.Outlined.History)
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // STEP 1: Configure App Check with launch intent before UI, ViewModels, or Firebase calls
        configureAppCheck(this, intent)

        enableEdgeToEdge()

        setContent {
            KathaVoiceTheme {
                Surface(
                    color = MaterialTheme.colorScheme.background,
                    modifier = Modifier.fillMaxSize()
                ) {
                    KathaVoiceRoot()
                }
            }
        }
    }
}

@Composable
private fun KathaVoiceRoot() {
    val context = LocalContext.current
    val appContext = context.applicationContext
    val scope = rememberCoroutineScope()
    val preferences = remember(appContext) { UserPreferences(appContext) }
    val persistedGuestMode by preferences.guestModeFlow.collectAsStateWithLifecycle(initialValue = false)

    var currentUser by remember { mutableStateOf(Firebase.auth.currentUser) }
    DisposableEffect(Unit) {
        val listener = FirebaseAuth.AuthStateListener { auth ->
            currentUser = auth.currentUser
        }
        Firebase.auth.addAuthStateListener(listener)
        onDispose { Firebase.auth.removeAuthStateListener(listener) }
    }

    if (currentUser == null && !persistedGuestMode) {
        AuthScreen(
            onAuthSuccess = {
                currentUser = Firebase.auth.currentUser
                scope.launch { preferences.saveGuestMode(false) }
            },
            onContinueAsGuest = {
                scope.launch { preferences.saveGuestMode(true) }
            }
        )
    } else {
        val inGuestMode = currentUser == null
        val uid = currentUser?.uid ?: "guest_local"
        val email = currentUser?.email
        key(uid) {
            AuthenticatedAppShell(
                currentUserId = uid,
                userEmail = email,
                isGuestMode = inGuestMode,
                onExitGuestMode = {
                    scope.launch { preferences.saveGuestMode(false) }
                },
                onGoogleUpgradeSuccess = {
                    currentUser = Firebase.auth.currentUser
                    scope.launch { preferences.saveGuestMode(false) }
                }
            )
        }
    }
}

@Composable
private fun AuthenticatedAppShell(
    currentUserId: String,
    userEmail: String?,
    isGuestMode: Boolean,
    onExitGuestMode: () -> Unit,
    onGoogleUpgradeSuccess: () -> Unit
) {
    val context = LocalContext.current
    val appContext = context.applicationContext
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val credentialManager = remember(context) { CredentialManager.create(context) }

    val repository = remember(currentUserId, isGuestMode) {
        GenerationRepository(appContext, isGuestMode = isGuestMode)
    }
    val aiVoiceService = remember(currentUserId) { AiVoiceService() }
    val preferences = remember(currentUserId) { UserPreferences(appContext) }

    val studioViewModel: StudioViewModel = viewModel(
        key = "studio_$currentUserId",
        factory = viewModelFactory {
            initializer { StudioViewModel(appContext, repository, aiVoiceService, preferences) }
        }
    )
    val historyViewModel: HistoryViewModel = viewModel(
        key = "history_$currentUserId",
        factory = viewModelFactory {
            initializer { HistoryViewModel(appContext, repository) }
        }
    )

    val studioState by studioViewModel.uiState.collectAsStateWithLifecycle()
    val generationsState by historyViewModel.generationsState.collectAsStateWithLifecycle()
    val historyControls by historyViewModel.controls.collectAsStateWithLifecycle()
    val playback by PlaybackController.state.collectAsStateWithLifecycle()

    var currentTab by remember { mutableStateOf(AppTab.STUDIO) }
    var showNowPlaying by remember { mutableStateOf(false) }
    var exportTarget by remember { mutableStateOf<VoiceGeneration?>(null) }
    var pendingSafSource by remember { mutableStateOf<File?>(null) }
    var remixTarget by remember { mutableStateOf<VoiceGeneration?>(null) }

    // Android 13+ notification permission state for media playback controls
    var hasNotifPermission by remember {
        mutableStateOf(
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.POST_NOTIFICATIONS
                ) == PackageManager.PERMISSION_GRANTED
            } else true
        )
    }
    var notifPromptDismissed by remember { mutableStateOf(false) }
    val notifLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasNotifPermission = granted
        notifPromptDismissed = true
    }

    // SAF CreateDocument launcher for exporting WAV files
    val createDocumentLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("audio/wav")
    ) { uri ->
        val src = pendingSafSource
        pendingSafSource = null
        if (uri != null && src != null) {
            scope.launch {
                AudioExporter.copyToUri(context, src, uri).fold(
                    onSuccess = {
                        snackbarHostState.showSnackbar("Audio exported successfully.")
                    },
                    onFailure = { e ->
                        snackbarHostState.showSnackbar("Export failed: ${e.localizedMessage}")
                    }
                )
            }
        }
    }

    // Back handler on secondary tabs returns to Studio
    BackHandler(enabled = currentTab != AppTab.STUDIO) {
        currentTab = AppTab.STUDIO
    }

    // Surface playback errors & history toast messages cleanly
    LaunchedEffect(playback.errorMessage) {
        playback.errorMessage?.let { msg ->
            snackbarHostState.showSnackbar(msg)
            PlaybackController.clearError()
        }
    }

    LaunchedEffect(historyControls.statusMessage) {
        historyControls.statusMessage?.let { msg ->
            snackbarHostState.showSnackbar(msg)
            historyViewModel.clearMessage()
        }
    }

    val performShare: (VoiceGeneration, Boolean) -> Unit = { gen, useMixed ->
        val fileName = if (useMixed) gen.mixedFileName else gen.voiceFileName
        val file = repository.resolveAudioFile(fileName)
        AudioExporter.shareWavFile(context, file, gen.title).onFailure { e ->
            scope.launch {
                snackbarHostState.showSnackbar(e.localizedMessage ?: "Share failed.")
            }
        }
    }

    val triggerGoogleSignInFromGuest: () -> Unit = {
        onGoogleSignInClicked(
            context = context,
            credentialManager = credentialManager,
            onAuthSuccess = onGoogleUpgradeSuccess,
            onAuthError = { msg ->
                scope.launch { snackbarHostState.showSnackbar(msg) }
            },
            scope = scope
        )
    }

    val hasMiniPlayer = playback.activeGenerationId != null
    val miniPlayerReserve = if (hasMiniPlayer) 86.dp else 8.dp

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useRail = maxWidth >= 600.dp

        Scaffold(
            snackbarHost = { SnackbarHost(snackbarHostState) },
            contentWindowInsets = WindowInsets.navigationBars,
            bottomBar = {
                if (!useRail) {
                    Column {
                        AnimatedVisibility(
                            visible = hasMiniPlayer,
                            enter = slideInVertically { it } + fadeIn(),
                            exit = slideOutVertically { it } + fadeOut()
                        ) {
                            MiniPlayerBar(
                                playback = playback,
                                onOpenSheet = { showNowPlaying = true },
                                onTogglePlay = { PlaybackController.togglePlayPause(appContext) },
                                onStop = { PlaybackController.stop(appContext) },
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                            )
                        }
                        NavigationBar(
                            containerColor = MaterialTheme.colorScheme.surfaceContainer,
                            tonalElevation = 4.dp
                        ) {
                            AppTab.entries.forEach { tab ->
                                val selected = currentTab == tab
                                NavigationBarItem(
                                    selected = selected,
                                    onClick = {
                                        if (tab != currentTab) studioViewModel.stopBgmPreview()
                                        currentTab = tab
                                    },
                                    icon = {
                                        Icon(
                                            imageVector = if (selected) tab.activeIcon else tab.inactiveIcon,
                                            contentDescription = stringResource(tab.labelRes)
                                        )
                                    },
                                    label = { Text(stringResource(tab.labelRes)) },
                                    colors = NavigationBarItemDefaults.colors(
                                        selectedIconColor = MaterialTheme.colorScheme.primary,
                                        selectedTextColor = MaterialTheme.colorScheme.primary,
                                        indicatorColor = MaterialTheme.colorScheme.primaryContainer
                                    ),
                                    modifier = Modifier.testTag("nav_${tab.route}")
                                )
                            }
                        }
                    }
                }
            }
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .padding(bottom = innerPadding.calculateBottomPadding())
            ) {
                if (useRail) {
                    NavigationRail(
                        containerColor = MaterialTheme.colorScheme.surfaceContainer,
                        modifier = Modifier
                            .fillMaxHeight()
                            .navigationBarsPadding()
                    ) {
                        AppTab.entries.forEach { tab ->
                            val selected = currentTab == tab
                            NavigationRailItem(
                                selected = selected,
                                onClick = {
                                    if (tab != currentTab) studioViewModel.stopBgmPreview()
                                    currentTab = tab
                                },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) tab.activeIcon else tab.inactiveIcon,
                                        contentDescription = stringResource(tab.labelRes)
                                    )
                                },
                                label = { Text(stringResource(tab.labelRes)) },
                                colors = NavigationRailItemDefaults.colors(
                                    selectedIconColor = MaterialTheme.colorScheme.primary,
                                    selectedTextColor = MaterialTheme.colorScheme.primary,
                                    indicatorColor = MaterialTheme.colorScheme.primaryContainer
                                ),
                                modifier = Modifier.testTag("rail_${tab.route}")
                            )
                        }
                    }
                }

                Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
                    when (currentTab) {
                        AppTab.STUDIO -> StudioScreen(
                            uiState = studioState,
                            userEmail = userEmail,
                            isGuestMode = isGuestMode,
                            showNotifPrompt = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                                !hasNotifPermission && !notifPromptDismissed,
                            onRequestNotifPermission = {
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                    notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                }
                            },
                            onSignInWithGoogle = triggerGoogleSignInFromGuest,
                            onSignOut = {
                                PlaybackController.stop(appContext)
                                studioViewModel.stopBgmPreview()
                                if (isGuestMode) {
                                    onExitGuestMode()
                                } else {
                                    signOutUser(credentialManager, scope)
                                }
                            },
                            onTitleChange = studioViewModel::updateTitle,
                            onScriptChange = studioViewModel::updateScript,
                            onClearScript = studioViewModel::clearScript,
                            onStyleNoteChange = studioViewModel::updateStyleNote,
                            onSelectVoice = { studioViewModel.selectVoice(it) },
                            onSelectBgm = studioViewModel::selectBgm,
                            onBgmVolumeChange = studioViewModel::updateBgmVolume,
                            onToggleAutoDucking = studioViewModel::toggleAutoDucking,
                            onSelectLanguage = studioViewModel::selectLanguage,
                            onApplyStarter = studioViewModel::applyStarter,
                            onToggleBgmPreview = studioViewModel::toggleBgmPreview,
                            onGenerateSpeech = studioViewModel::generateSpeech,
                            onGenerateAiScript = studioViewModel::generateAiScript,
                            onClearAiError = studioViewModel::clearAiScriptError,
                            onDismissStatus = studioViewModel::dismissStatus,
                            onExportGenerated = { exportTarget = it },
                            onOpenVoicesTab = { currentTab = AppTab.VOICES },
                            bottomInsetPadding = if (useRail) miniPlayerReserve else 12.dp
                        )

                        AppTab.VOICES -> VoicesScreen(
                            selectedVoiceId = studioState.selectedVoiceId,
                            previewingBgmId = studioState.previewingBgmId,
                            onSelectVoiceAndReturn = { voice ->
                                studioViewModel.selectVoice(voice, applyDefaultScore = true)
                                studioViewModel.stopBgmPreview()
                                currentTab = AppTab.STUDIO
                            },
                            onToggleBgmPreview = studioViewModel::toggleBgmPreview,
                            onSelectBgm = { trackId ->
                                studioViewModel.selectBgm(trackId)
                                scope.launch {
                                    snackbarHostState.showSnackbar("Background score updated in Studio.")
                                }
                            },
                            bottomInsetPadding = if (useRail) miniPlayerReserve else 12.dp
                        )

                        AppTab.HISTORY -> HistoryScreen(
                            generationsState = generationsState,
                            controls = historyControls,
                            playback = playback,
                            isGuestMode = isGuestMode,
                            onSignInWithGoogle = triggerGoogleSignInFromGuest,
                            onSearchChange = historyViewModel::updateSearch,
                            onSelectFilter = historyViewModel::selectFilter,
                            onPlay = historyViewModel::playGeneration,
                            onTogglePause = { PlaybackController.togglePlayPause(appContext) },
                            onToggleFavorite = historyViewModel::toggleFavorite,
                            onExport = { exportTarget = it },
                            onShare = { performShare(it, it.bgmTrackId != "none") },
                            onRemix = { remixTarget = it },
                            onLoadToStudio = { gen ->
                                studioViewModel.loadFromHistory(gen)
                                currentTab = AppTab.STUDIO
                            },
                            onRename = historyViewModel::rename,
                            onDelete = historyViewModel::delete,
                            onOpenStudio = { currentTab = AppTab.STUDIO },
                            bottomInsetPadding = if (useRail) miniPlayerReserve else 12.dp
                        )
                    }

                    // Docked mini player on wide rail layouts
                    if (useRail && hasMiniPlayer) {
                        MiniPlayerBar(
                            playback = playback,
                            onOpenSheet = { showNowPlaying = true },
                            onTogglePlay = { PlaybackController.togglePlayPause(appContext) },
                            onStop = { PlaybackController.stop(appContext) },
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .padding(horizontal = 24.dp, vertical = 14.dp)
                        )
                    }
                }
            }
        }
    }

    if (showNowPlaying && hasMiniPlayer) {
        NowPlayingSheet(
            playback = playback,
            onDismiss = { showNowPlaying = false },
            onTogglePlay = { PlaybackController.togglePlayPause(appContext) },
            onRewind10 = { PlaybackController.rewind10s(appContext) },
            onForward10 = { PlaybackController.forward10s(appContext) },
            onSeek = { PlaybackController.seekTo(appContext, it) },
            onSpeedChange = { PlaybackController.setSpeed(appContext, it) }
        )
    }

    exportTarget?.let { target ->
        ExportBottomSheet(
            generation = target,
            onDismiss = { exportTarget = null },
            onSaveToMusic = { useMixed ->
                exportTarget = null
                val src = repository.resolveAudioFile(
                    if (useMixed) target.mixedFileName else target.voiceFileName
                )
                val suffix = if (useMixed) "mix" else "voice"
                val fileName = "${WavUtils.sanitizeFileBaseName(target.title)}_${suffix}.wav"
                scope.launch {
                    AudioExporter.saveToMusicLibrary(context, src, fileName).fold(
                        onSuccess = { path ->
                            snackbarHostState.showSnackbar("Saved to $path")
                        },
                        onFailure = { e ->
                            snackbarHostState.showSnackbar("Export failed: ${e.localizedMessage}")
                        }
                    )
                }
            },
            onSaveWithPicker = { useMixed ->
                exportTarget = null
                val src = repository.resolveAudioFile(
                    if (useMixed) target.mixedFileName else target.voiceFileName
                )
                val suffix = if (useMixed) "mix" else "voice"
                pendingSafSource = src
                createDocumentLauncher.launch("${WavUtils.sanitizeFileBaseName(target.title)}_${suffix}.wav")
            },
            onShare = { useMixed ->
                exportTarget = null
                performShare(target, useMixed)
            }
        )
    }

    remixTarget?.let { target ->
        RemixBgmSheet(
            generation = target,
            isBusy = historyControls.remixBusy,
            onDismiss = { remixTarget = null },
            onApply = { bgmId, volume ->
                historyViewModel.remixBgm(target, bgmId, volume) {
                    remixTarget = null
                }
            }
        )
    }
}
