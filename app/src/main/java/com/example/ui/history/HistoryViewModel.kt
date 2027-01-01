package com.example.ui.history

import android.content.Context
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.audio.AmbientMusicEngine
import com.example.audio.PlaybackController
import com.example.audio.WavUtils
import com.example.data.GenerationRepository
import com.example.model.UiState
import com.example.model.VoiceCatalog
import com.example.model.VoiceGeneration
import com.example.model.VoiceStyle
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

private const val TAG = "HistoryViewModel"

enum class HistoryFilter(val label: String) {
    ALL("All"),
    FAVORITES("Favorites"),
    FANTASY("Fantasy"),
    MYSTERIOUS("Mysterious"),
    WARM("Warm"),
    LOGICAL("Logical")
}

data class HistoryUiState(
    val searchQuery: String = "",
    val selectedFilter: HistoryFilter = HistoryFilter.ALL,
    val remixBusy: Boolean = false,
    val statusMessage: String? = null
)

class HistoryViewModel(
    private val appContext: Context,
    private val repository: GenerationRepository
) : ViewModel() {

    private val _controls = MutableStateFlow(HistoryUiState())
    val controls: StateFlow<HistoryUiState> = _controls.asStateFlow()

    val generationsState: StateFlow<UiState<List<VoiceGeneration>>> =
        repository.observeGenerations()
            .map<List<VoiceGeneration>, UiState<List<VoiceGeneration>>> { UiState.Success(it) }
            .catch { error ->
                val firestoreError = generateSequence(error) { it.cause }
                    .filterIsInstance<FirebaseFirestoreException>()
                    .firstOrNull()
                if (firestoreError == null && error is CancellationException) throw error
                val rootError = firestoreError ?: error
                Log.e(TAG, "Error observing generation history", rootError)
                emit(UiState.Error(rootError.message ?: "Failed to load history."))
            }
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(5000L),
                initialValue = UiState.Loading
            )

    fun updateSearch(query: String) {
        _controls.update { it.copy(searchQuery = query) }
    }

    fun selectFilter(filter: HistoryFilter) {
        _controls.update { it.copy(selectedFilter = filter) }
    }

    fun clearMessage() {
        _controls.update { it.copy(statusMessage = null) }
    }

    fun resolveFile(fileName: String): File = repository.resolveAudioFile(fileName)

    fun playGeneration(generation: VoiceGeneration) {
        val file = repository.resolveAudioFile(generation.mixedFileName)
        val bgmName = VoiceCatalog.bgmById(generation.bgmTrackId).name
        PlaybackController.playFile(
            context = appContext,
            generationId = generation.id,
            title = generation.title,
            subtitle = "${generation.voiceName} • $bgmName",
            file = file,
            style = generation.parsedStyle
        )
    }

    fun toggleFavorite(generation: VoiceGeneration) {
        viewModelScope.launch {
            repository.toggleFavorite(generation.id, !generation.favorite).onFailure { e ->
                _controls.update { it.copy(statusMessage = e.localizedMessage ?: "Failed to update favorite.") }
            }
        }
    }

    fun rename(generation: VoiceGeneration, newTitle: String) {
        viewModelScope.launch {
            repository.renameGeneration(generation.id, newTitle).onSuccess {
                _controls.update { it.copy(statusMessage = "Renamed to \"${newTitle.trim()}\"") }
            }.onFailure { e ->
                _controls.update { it.copy(statusMessage = e.localizedMessage ?: "Failed to rename.") }
            }
        }
    }

    fun remixBgm(
        generation: VoiceGeneration,
        newBgmId: String,
        newVolume: Float,
        onComplete: () -> Unit
    ) {
        viewModelScope.launch {
            _controls.update { it.copy(remixBusy = true, statusMessage = null) }
            val voiceFile = repository.resolveAudioFile(generation.voiceFileName)
            if (!voiceFile.exists()) {
                _controls.update {
                    it.copy(
                        remixBusy = false,
                        statusMessage = "Original voice file not on this device. Use Edit Script to regenerate."
                    )
                }
                return@launch
            }
            try {
                val newMixedName = "kv_remix_${UUID.randomUUID().toString().replace("-", "").take(12)}.wav"
                val newMixedFile = repository.resolveAudioFile(newMixedName)
                withContext(Dispatchers.IO) {
                    val rawVoiceBytes = voiceFile.readBytes()
                    val dryPcm = WavUtils.decodeToMonoPcm(rawVoiceBytes)
                    val remixed = AmbientMusicEngine.mixVoiceWithBgm(
                        voice = dryPcm,
                        trackId = newBgmId,
                        bgmVolume = newVolume,
                        autoDucking = true
                    )
                    WavUtils.writeWavFile(newMixedFile, remixed.samples, remixed.sampleRate, 1)
                }
                repository.updateMix(
                    generationId = generation.id,
                    bgmTrackId = newBgmId,
                    bgmVolume = newVolume.toDouble(),
                    mixedFileName = newMixedName
                ).onSuccess {
                    // Clean up previous mix file if different from voice file
                    runCatching {
                        if (generation.mixedFileName != generation.voiceFileName) {
                            repository.resolveAudioFile(generation.mixedFileName).delete()
                        }
                    }
                    _controls.update {
                        it.copy(
                            remixBusy = false,
                            statusMessage = "Updated mix with ${VoiceCatalog.bgmById(newBgmId).name}"
                        )
                    }
                    PlaybackController.playFile(
                        context = appContext,
                        generationId = generation.id,
                        title = generation.title,
                        subtitle = "${generation.voiceName} • ${VoiceCatalog.bgmById(newBgmId).name}",
                        file = newMixedFile,
                        style = VoiceStyle.fromRaw(generation.voiceStyle)
                    )
                    onComplete()
                }.onFailure { e ->
                    _controls.update {
                        it.copy(remixBusy = false, statusMessage = e.localizedMessage ?: "Failed to save mix.")
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Remix failed", e)
                _controls.update {
                    it.copy(remixBusy = false, statusMessage = e.localizedMessage ?: "Remix failed.")
                }
            }
        }
    }

    fun delete(generation: VoiceGeneration) {
        viewModelScope.launch {
            if (PlaybackController.state.value.activeGenerationId == generation.id) {
                PlaybackController.stop(appContext)
            }
            repository.deleteGeneration(generation).onSuccess {
                _controls.update { it.copy(statusMessage = "Deleted \"${generation.title}\"") }
            }.onFailure { e ->
                _controls.update { it.copy(statusMessage = e.localizedMessage ?: "Delete failed.") }
            }
        }
    }
}
