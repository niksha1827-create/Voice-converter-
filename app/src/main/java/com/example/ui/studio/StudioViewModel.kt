package com.example.ui.studio

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.audio.AmbientMusicEngine
import com.example.audio.PlaybackController
import com.example.audio.WavUtils
import com.example.data.AiVoiceService
import com.example.data.GenerationRepository
import com.example.data.UserPreferences
import com.example.model.GenerationStatus
import com.example.model.MAX_SCRIPT_CHARS
import com.example.model.StoryStarter
import com.example.model.VoiceCatalog
import com.example.model.VoiceGeneration
import com.example.model.VoicePersona
import com.example.model.VoiceStyle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

private const val TAG = "StudioViewModel"

data class StudioUiState(
    val title: String = "",
    val scriptText: String = "",
    val selectedVoiceId: String = VoiceCatalog.voices.first().id,
    val selectedBgmId: String = "fantasy_realm",
    val bgmVolume: Float = 0.28f,
    val selectedLanguageCode: String = "auto",
    val autoDucking: Boolean = true,
    val styleNote: String = "",
    val generationStatus: GenerationStatus = GenerationStatus.Idle,
    val aiScriptBusy: Boolean = false,
    val aiScriptError: String? = null,
    val previewingBgmId: String? = null,
    val lastMessage: String? = null
) {
    val selectedVoice: VoicePersona
        get() = VoiceCatalog.voiceById(selectedVoiceId)

    val charCount: Int
        get() = scriptText.length

    val remainingChars: Int
        get() = (MAX_SCRIPT_CHARS - scriptText.length).coerceAtLeast(0)

    val estimatedDurationLabel: String
        get() {
            // Rough natural narration pace: ~13 chars/sec
            val secs = (scriptText.trim().length / 13L).coerceAtLeast(0L)
            return if (secs == 0L) "0:00" else WavUtils.formatDuration(secs * 1000L)
        }
}

class StudioViewModel(
    private val appContext: Context,
    private val repository: GenerationRepository,
    private val aiVoiceService: AiVoiceService,
    private val preferences: UserPreferences
) : ViewModel() {

    private val _uiState = MutableStateFlow(StudioUiState())
    val uiState: StateFlow<StudioUiState> = _uiState.asStateFlow()

    private var previewPlayer: MediaPlayer? = null
    private var previewJob: Job? = null
    private var generationJob: Job? = null

    init {
        viewModelScope.launch {
            runCatching { preferences.studioPreferences.first() }.onSuccess { prefs ->
                _uiState.update {
                    it.copy(
                        selectedVoiceId = prefs.voiceId,
                        selectedBgmId = prefs.bgmTrackId,
                        bgmVolume = prefs.bgmVolume,
                        selectedLanguageCode = prefs.languageCode,
                        autoDucking = prefs.autoDucking
                    )
                }
            }
        }
    }

    fun updateTitle(value: String) {
        _uiState.update { it.copy(title = value.take(120)) }
    }

    fun updateScript(value: String) {
        _uiState.update {
            it.copy(
                scriptText = value.take(MAX_SCRIPT_CHARS),
                generationStatus = if (it.generationStatus is GenerationStatus.Error) {
                    GenerationStatus.Idle
                } else it.generationStatus
            )
        }
    }

    fun clearScript() {
        _uiState.update {
            it.copy(title = "", scriptText = "", styleNote = "", generationStatus = GenerationStatus.Idle)
        }
    }

    fun updateStyleNote(value: String) {
        _uiState.update { it.copy(styleNote = value.take(240)) }
    }

    fun selectVoice(voice: VoicePersona, applyDefaultScore: Boolean = true) {
        _uiState.update {
            it.copy(
                selectedVoiceId = voice.id,
                selectedBgmId = if (applyDefaultScore) voice.defaultBgmId else it.selectedBgmId,
                bgmVolume = if (applyDefaultScore) voice.defaultBgmVolume else it.bgmVolume
            )
        }
        viewModelScope.launch {
            preferences.saveVoice(voice.id)
            if (applyDefaultScore) {
                preferences.saveBgm(voice.defaultBgmId, voice.defaultBgmVolume)
            }
        }
    }

    fun selectBgm(trackId: String) {
        _uiState.update { it.copy(selectedBgmId = trackId) }
        viewModelScope.launch {
            preferences.saveBgm(trackId, _uiState.value.bgmVolume)
        }
    }

    fun updateBgmVolume(volume: Float) {
        val clamped = volume.coerceIn(0f, 1f)
        _uiState.update { it.copy(bgmVolume = clamped) }
        viewModelScope.launch {
            preferences.saveBgm(_uiState.value.selectedBgmId, clamped)
        }
    }

    fun selectLanguage(code: String) {
        _uiState.update { it.copy(selectedLanguageCode = code) }
        viewModelScope.launch { preferences.saveLanguage(code) }
    }

    fun toggleAutoDucking(enabled: Boolean) {
        _uiState.update { it.copy(autoDucking = enabled) }
        viewModelScope.launch { preferences.saveAutoDucking(enabled) }
    }

    fun applyStarter(starter: StoryStarter) {
        val voice = VoiceCatalog.voiceById(starter.voiceId)
        _uiState.update {
            it.copy(
                title = starter.title,
                scriptText = starter.text.take(MAX_SCRIPT_CHARS),
                selectedVoiceId = voice.id,
                selectedBgmId = starter.bgmId,
                bgmVolume = voice.defaultBgmVolume,
                generationStatus = GenerationStatus.Idle
            )
        }
    }

    fun loadFromHistory(generation: VoiceGeneration) {
        _uiState.update {
            it.copy(
                title = generation.title,
                scriptText = generation.scriptText.take(MAX_SCRIPT_CHARS),
                selectedVoiceId = generation.voiceId.ifBlank { VoiceCatalog.voices.first().id },
                selectedBgmId = generation.bgmTrackId.ifBlank { "fantasy_realm" },
                bgmVolume = generation.bgmVolume.toFloat().coerceIn(0f, 1f),
                selectedLanguageCode = generation.languageCode.ifBlank { "auto" },
                generationStatus = GenerationStatus.Idle
            )
        }
    }

    fun dismissStatus() {
        _uiState.update { it.copy(generationStatus = GenerationStatus.Idle, lastMessage = null) }
    }

    fun clearAiScriptError() {
        _uiState.update { it.copy(aiScriptError = null) }
    }

    fun toggleBgmPreview(trackId: String) {
        if (trackId == "none") {
            stopBgmPreview()
            return
        }
        if (_uiState.value.previewingBgmId == trackId) {
            stopBgmPreview()
            return
        }
        stopBgmPreview()
        previewJob = viewModelScope.launch {
            _uiState.update { it.copy(previewingBgmId = trackId) }
            val tempFile = withContext(Dispatchers.IO) {
                val sr = 22050
                val samples = 10 * sr
                val floatBuf = AmbientMusicEngine.synthesizeTrack(trackId, samples, sr)
                val shortBuf = ShortArray(floatBuf.size) { i ->
                    (floatBuf[i] * 22000f).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
                }
                val file = File(appContext.cacheDir, "bgm_preview_$trackId.wav")
                WavUtils.writeWavFile(file, shortBuf, sr, 1)
                file
            }
            try {
                previewPlayer = MediaPlayer().apply {
                    setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                            .build()
                    )
                    setDataSource(tempFile.absolutePath)
                    isLooping = true
                    setOnPreparedListener { it.start() }
                    setOnErrorListener { _, _, _ ->
                        stopBgmPreview()
                        true
                    }
                    prepareAsync()
                }
            } catch (e: Exception) {
                Log.e(TAG, "BGM preview failed", e)
                stopBgmPreview()
            }
        }
    }

    fun stopBgmPreview() {
        previewJob?.cancel()
        previewJob = null
        runCatching { previewPlayer?.stop() }
        runCatching { previewPlayer?.release() }
        previewPlayer = null
        _uiState.update { it.copy(previewingBgmId = null) }
    }

    fun generateAiScript(idea: String, enhanceExisting: Boolean, onSuccess: () -> Unit) {
        val current = _uiState.value
        if (!enhanceExisting && idea.isBlank()) {
            _uiState.update { it.copy(aiScriptError = "Please describe your story idea first.") }
            return
        }
        if (enhanceExisting && current.scriptText.isBlank()) {
            _uiState.update { it.copy(aiScriptError = "Write a script first to enhance it.") }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(aiScriptBusy = true, aiScriptError = null) }
            val language = VoiceCatalog.languages.firstOrNull { it.code == current.selectedLanguageCode }
                ?: VoiceCatalog.languages.first()
            val result = aiVoiceService.generateStoryScript(
                idea = idea,
                voice = current.selectedVoice,
                language = language,
                enhanceExisting = enhanceExisting,
                existingScript = current.scriptText
            )
            result.fold(
                onSuccess = { script ->
                    _uiState.update {
                        it.copy(
                            scriptText = script.take(MAX_SCRIPT_CHARS),
                            title = if (it.title.isBlank() && idea.isNotBlank()) idea.trim().take(48) else it.title,
                            aiScriptBusy = false
                        )
                    }
                    onSuccess()
                },
                onFailure = { e ->
                    _uiState.update {
                        it.copy(
                            aiScriptBusy = false,
                            aiScriptError = e.localizedMessage ?: "Failed to craft script."
                        )
                    }
                }
            )
        }
    }

    fun generateSpeech() {
        val snapshot = _uiState.value
        val cleanScript = snapshot.scriptText.trim()
        if (cleanScript.isEmpty()) {
            _uiState.update {
                it.copy(generationStatus = GenerationStatus.Error("Please write or pick a script first."))
            }
            return
        }
        if (cleanScript.length > MAX_SCRIPT_CHARS) {
            _uiState.update {
                it.copy(generationStatus = GenerationStatus.Error("Script cannot exceed 5,000 characters."))
            }
            return
        }

        stopBgmPreview()
        generationJob?.cancel()
        generationJob = viewModelScope.launch {
            val voice = snapshot.selectedVoice
            val language = VoiceCatalog.languages.firstOrNull { it.code == snapshot.selectedLanguageCode }
                ?: VoiceCatalog.languages.first()
            val resolvedTitle = snapshot.title.trim().ifBlank {
                cleanScript.split(Regex("[.!?।\\n]")).firstOrNull()?.trim()?.take(42)
                    ?.ifBlank { "${voice.style.displayName} Story" }
                    ?: "${voice.style.displayName} Story"
            }

            _uiState.update {
                it.copy(
                    generationStatus = GenerationStatus.Working(
                        phaseLabel = "Preparing ${voice.name}…",
                        fraction = 0.05f
                    )
                )
            }

            val ttsResult = aiVoiceService.synthesizeLongScript(
                scriptText = cleanScript,
                voice = voice,
                language = language,
                styleNote = snapshot.styleNote
            ) { phase, currentChunk, totalChunks, fraction ->
                _uiState.update {
                    it.copy(
                        generationStatus = GenerationStatus.Working(
                            phaseLabel = phase,
                            currentChunk = currentChunk,
                            totalChunks = totalChunks,
                            fraction = fraction
                        )
                    )
                }
            }

            ttsResult.fold(
                onFailure = { e ->
                    _uiState.update {
                        it.copy(
                            generationStatus = GenerationStatus.Error(
                                e.localizedMessage ?: "Voice generation failed. Please try again."
                            )
                        )
                    }
                },
                onSuccess = { dryPcm ->
                    try {
                        val filePrefix = "kv_${UUID.randomUUID().toString().replace("-", "").take(14)}"
                        val voiceFileName = "${filePrefix}_voice.wav"
                        val mixedFileName = "${filePrefix}_mix.wav"

                        _uiState.update {
                            it.copy(
                                generationStatus = GenerationStatus.Working(
                                    phaseLabel = if (snapshot.selectedBgmId != "none") {
                                        "Mixing ${VoiceCatalog.bgmById(snapshot.selectedBgmId).name}…"
                                    } else {
                                        "Mastering studio WAV…"
                                    },
                                    fraction = 0.90f
                                )
                            )
                        }

                        val finalDurationMs = withContext(Dispatchers.IO) {
                            val voiceFile = repository.resolveAudioFile(voiceFileName)
                            WavUtils.writeWavFile(voiceFile, dryPcm.samples, dryPcm.sampleRate, 1)

                            val mixedPcm = AmbientMusicEngine.mixVoiceWithBgm(
                                voice = dryPcm,
                                trackId = snapshot.selectedBgmId,
                                bgmVolume = snapshot.bgmVolume,
                                autoDucking = snapshot.autoDucking
                            )
                            val mixedFile = repository.resolveAudioFile(mixedFileName)
                            WavUtils.writeWavFile(mixedFile, mixedPcm.samples, mixedPcm.sampleRate, 1)
                            mixedPcm.durationMs
                        }

                        _uiState.update {
                            it.copy(
                                generationStatus = GenerationStatus.Working(
                                    phaseLabel = "Saving to library…",
                                    fraction = 0.96f
                                )
                            )
                        }

                        val record = VoiceGeneration(
                            title = resolvedTitle,
                            scriptText = cleanScript,
                            voiceId = voice.id,
                            voiceName = voice.name,
                            voiceStyle = voice.style.name,
                            languageCode = language.code,
                            bgmTrackId = snapshot.selectedBgmId,
                            bgmVolume = snapshot.bgmVolume.toDouble(),
                            durationMs = finalDurationMs,
                            charCount = cleanScript.length,
                            mixedFileName = mixedFileName,
                            voiceFileName = voiceFileName,
                            favorite = false
                        )

                        val saveResult = repository.saveGeneration(record)
                        val saved = saveResult.getOrElse { record }
                        if (saveResult.isFailure) {
                            Log.w(TAG, "Cloud history save failed; local file still playable", saveResult.exceptionOrNull())
                        }

                        _uiState.update {
                            it.copy(
                                generationStatus = GenerationStatus.Success(saved),
                                lastMessage = when {
                                    saveResult.isSuccess && repository.isGuestMode ->
                                        "Saved \"$resolvedTitle\" locally on this device."
                                    saveResult.isSuccess ->
                                        "Saved \"$resolvedTitle\" to your library."
                                    repository.isGuestMode ->
                                        "Generated, but local save failed: ${saveResult.exceptionOrNull()?.localizedMessage}"
                                    else ->
                                        "Generated locally, but cloud sync failed: ${saveResult.exceptionOrNull()?.localizedMessage}"
                                }
                            )
                        }

                        // Automatically start background-ready playback
                        val mixFile = repository.resolveAudioFile(saved.mixedFileName)
                        val bgmName = VoiceCatalog.bgmById(saved.bgmTrackId).name
                        PlaybackController.playFile(
                            context = appContext,
                            generationId = saved.id.ifBlank { filePrefix },
                            title = saved.title,
                            subtitle = "${saved.voiceName} • $bgmName",
                            file = mixFile,
                            style = VoiceStyle.fromRaw(saved.voiceStyle)
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.e(TAG, "Audio mixing or save failed", e)
                        _uiState.update {
                            it.copy(
                                generationStatus = GenerationStatus.Error(
                                    e.localizedMessage ?: "Failed to master audio file."
                                )
                            )
                        }
                    }
                }
            )
        }
    }

    override fun onCleared() {
        stopBgmPreview()
        generationJob?.cancel()
        super.onCleared()
    }
}
