package com.example.audio

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.BitmapFactory
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.PlaybackParams
import android.media.session.MediaSession
import android.media.session.PlaybackState as AndroidPlaybackState
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.R
import com.example.model.PlaybackState
import com.example.model.VoiceStyle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File

private const val TAG = "AudioPlaybackService"
private const val CHANNEL_ID = "kathavoice_playback_channel"
private const val NOTIFICATION_ID = 4102

const val ACTION_PLAY = "com.example.audio.ACTION_PLAY"
const val ACTION_TOGGLE = "com.example.audio.ACTION_TOGGLE"
const val ACTION_REWIND = "com.example.audio.ACTION_REWIND"
const val ACTION_FORWARD = "com.example.audio.ACTION_FORWARD"
const val ACTION_STOP = "com.example.audio.ACTION_STOP"
const val ACTION_SEEK = "com.example.audio.ACTION_SEEK"
const val ACTION_SPEED = "com.example.audio.ACTION_SPEED"

const val EXTRA_GEN_ID = "extra_gen_id"
const val EXTRA_TITLE = "extra_title"
const val EXTRA_SUBTITLE = "extra_subtitle"
const val EXTRA_FILE_PATH = "extra_file_path"
const val EXTRA_STYLE = "extra_style"
const val EXTRA_SEEK_MS = "extra_seek_ms"
const val EXTRA_SPEED = "extra_speed"

object PlaybackController {
    private val _state = MutableStateFlow(PlaybackState())
    val state: StateFlow<PlaybackState> = _state.asStateFlow()

    internal fun updateState(transform: (PlaybackState) -> PlaybackState) {
        _state.update(transform)
    }

    internal fun reset() {
        _state.value = PlaybackState()
    }

    fun playFile(
        context: Context,
        generationId: String,
        title: String,
        subtitle: String,
        file: File,
        style: VoiceStyle
    ) {
        if (!file.exists()) {
            _state.update {
                it.copy(errorMessage = "Audio file missing on device. Tap Edit Script to regenerate.")
            }
            return
        }
        val intent = Intent(context, AudioPlaybackService::class.java).apply {
            action = ACTION_PLAY
            putExtra(EXTRA_GEN_ID, generationId)
            putExtra(EXTRA_TITLE, title)
            putExtra(EXTRA_SUBTITLE, subtitle)
            putExtra(EXTRA_FILE_PATH, file.absolutePath)
            putExtra(EXTRA_STYLE, style.name)
        }
        runCatching {
            ContextCompat.startForegroundService(context, intent)
        }.onFailure { e ->
            Log.e(TAG, "Failed to start playback service", e)
            _state.update { it.copy(errorMessage = e.localizedMessage ?: "Playback failed to start") }
        }
    }

    fun togglePlayPause(context: Context) {
        sendAction(context, ACTION_TOGGLE)
    }

    fun rewind10s(context: Context) {
        sendAction(context, ACTION_REWIND)
    }

    fun forward10s(context: Context) {
        sendAction(context, ACTION_FORWARD)
    }

    fun seekTo(context: Context, positionMs: Long) {
        val intent = Intent(context, AudioPlaybackService::class.java).apply {
            action = ACTION_SEEK
            putExtra(EXTRA_SEEK_MS, positionMs.coerceAtLeast(0L))
        }
        runCatching { context.startService(intent) }
    }

    fun setSpeed(context: Context, speed: Float) {
        val clamped = speed.coerceIn(0.75f, 1.75f)
        _state.update { it.copy(speed = clamped) }
        val intent = Intent(context, AudioPlaybackService::class.java).apply {
            action = ACTION_SPEED
            putExtra(EXTRA_SPEED, clamped)
        }
        runCatching { context.startService(intent) }
    }

    fun stop(context: Context) {
        sendAction(context, ACTION_STOP)
    }

    fun clearError() {
        _state.update { it.copy(errorMessage = null) }
    }

    private fun sendAction(context: Context, action: String) {
        val intent = Intent(context, AudioPlaybackService::class.java).apply {
            this.action = action
        }
        runCatching { context.startService(intent) }
    }
}

class AudioPlaybackService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var mediaPlayer: MediaPlayer? = null
    private var mediaSession: MediaSession? = null
    private var audioManager: AudioManager? = null
    private var focusRequest: AudioFocusRequest? = null
    private var progressJob: Job? = null
    private var hasForegroundStarted = false
    private var currentSpeed = 1.0f

    private val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS -> pausePlayback()
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> pausePlayback()
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                mediaPlayer?.setVolume(0.35f, 0.35f)
            }
            AudioManager.AUDIOFOCUS_GAIN -> {
                mediaPlayer?.setVolume(1.0f, 1.0f)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        createNotificationChannel()
        mediaSession = MediaSession(this, "KathaVoiceSession").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() = resumePlayback()
                override fun onPause() = pausePlayback()
                override fun onStop() = stopAndShutdown()
                override fun onSeekTo(pos: Long) = seekTo(pos)
                override fun onFastForward() = seekRelative(10_000L)
                override fun onRewind() = seekRelative(-10_000L)
            })
            isActive = true
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_PLAY -> {
                val genId = intent.getStringExtra(EXTRA_GEN_ID).orEmpty()
                val title = intent.getStringExtra(EXTRA_TITLE).orEmpty().ifBlank { "KathaVoice" }
                val subtitle = intent.getStringExtra(EXTRA_SUBTITLE).orEmpty()
                val filePath = intent.getStringExtra(EXTRA_FILE_PATH).orEmpty()
                val style = VoiceStyle.fromRaw(intent.getStringExtra(EXTRA_STYLE))
                startPlayback(genId, title, subtitle, filePath, style)
            }
            ACTION_TOGGLE -> {
                if (mediaPlayer?.isPlaying == true) pausePlayback() else resumePlayback()
            }
            ACTION_REWIND -> seekRelative(-10_000L)
            ACTION_FORWARD -> seekRelative(10_000L)
            ACTION_SEEK -> {
                val pos = intent.getLongExtra(EXTRA_SEEK_MS, 0L)
                seekTo(pos)
            }
            ACTION_SPEED -> {
                val speed = intent.getFloatExtra(EXTRA_SPEED, 1.0f).coerceIn(0.75f, 1.75f)
                applySpeed(speed)
            }
            ACTION_STOP -> stopAndShutdown()
        }
        return START_NOT_STICKY
    }

    private fun startPlayback(
        genId: String,
        title: String,
        subtitle: String,
        filePath: String,
        style: VoiceStyle
    ) {
        val file = File(filePath)
        if (!file.exists()) {
            PlaybackController.updateState {
                it.copy(errorMessage = "Audio file not found on this device.")
            }
            stopSelf()
            return
        }

        // Start foreground immediately to satisfy Android 12+ foreground service requirements
        PlaybackController.updateState {
            PlaybackState(
                activeGenerationId = genId,
                title = title,
                subtitle = subtitle,
                filePath = filePath,
                isPlaying = false,
                positionMs = 0L,
                durationMs = it.durationMs,
                speed = currentSpeed,
                style = style,
                waveform = WavUtils.defaultWaveform(48)
            )
        }
        promoteToForeground(buildNotification(title, subtitle, isPlaying = false))

        requestAudioFocus()
        releasePlayer()

        try {
            val mp = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                setDataSource(file.absolutePath)
                setOnPreparedListener { player ->
                    val dur = player.duration.toLong().coerceAtLeast(0L)
                    applySpeedInternal(player, currentSpeed)
                    player.start()
                    PlaybackController.updateState {
                        it.copy(isPlaying = true, durationMs = dur, positionMs = 0L, errorMessage = null)
                    }
                    updateMediaSessionState(isPlaying = true, positionMs = 0L)
                    promoteToForeground(buildNotification(title, subtitle, isPlaying = true))
                    startProgressLoop()
                }
                setOnCompletionListener {
                    stopProgressLoop()
                    val endPos = PlaybackController.state.value.durationMs
                    PlaybackController.updateState {
                        it.copy(isPlaying = false, positionMs = endPos)
                    }
                    updateMediaSessionState(isPlaying = false, positionMs = endPos)
                    updateNotification(buildNotification(title, subtitle, isPlaying = false))
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                        stopForeground(STOP_FOREGROUND_DETACH)
                    } else {
                        @Suppress("DEPRECATION")
                        stopForeground(false)
                    }
                    hasForegroundStarted = false
                }
                setOnErrorListener { _, what, extra ->
                    Log.e(TAG, "MediaPlayer error what=$what extra=$extra")
                    PlaybackController.updateState {
                        it.copy(isPlaying = false, errorMessage = "Unable to play this audio file.")
                    }
                    stopAndShutdown()
                    true
                }
                prepareAsync()
            }
            mediaPlayer = mp

            // Compute actual waveform off the main thread
            serviceScope.launch(Dispatchers.IO) {
                val peaks = WavUtils.extractWaveform(file, 48)
                PlaybackController.updateState {
                    if (it.filePath == filePath) it.copy(waveform = peaks) else it
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to initialize MediaPlayer", e)
            PlaybackController.updateState {
                it.copy(isPlaying = false, errorMessage = e.localizedMessage ?: "Playback failed.")
            }
            stopAndShutdown()
        }
    }

    private fun pausePlayback() {
        val mp = mediaPlayer ?: return
        if (mp.isPlaying) {
            runCatching { mp.pause() }
            val pos = runCatching { mp.currentPosition.toLong() }.getOrDefault(0L)
            PlaybackController.updateState { it.copy(isPlaying = false, positionMs = pos) }
            updateMediaSessionState(isPlaying = false, positionMs = pos)
            val st = PlaybackController.state.value
            updateNotification(buildNotification(st.title, st.subtitle, isPlaying = false))
            stopProgressLoop()
        }
    }

    private fun resumePlayback() {
        val mp = mediaPlayer ?: return
        requestAudioFocus()
        runCatching {
            val dur = mp.duration.toLong()
            if (dur > 0 && mp.currentPosition >= dur - 200) {
                mp.seekTo(0)
            }
            mp.start()
            val pos = mp.currentPosition.toLong()
            PlaybackController.updateState { it.copy(isPlaying = true, positionMs = pos) }
            updateMediaSessionState(isPlaying = true, positionMs = pos)
            val st = PlaybackController.state.value
            promoteToForeground(buildNotification(st.title, st.subtitle, isPlaying = true))
            startProgressLoop()
        }
    }

    private fun seekTo(posMs: Long) {
        val mp = mediaPlayer ?: return
        val dur = PlaybackController.state.value.durationMs
        val target = posMs.coerceIn(0L, dur.coerceAtLeast(0L))
        runCatching {
            mp.seekTo(target.toInt())
            PlaybackController.updateState { it.copy(positionMs = target) }
            updateMediaSessionState(mp.isPlaying, target)
        }
    }

    private fun seekRelative(deltaMs: Long) {
        val cur = runCatching { mediaPlayer?.currentPosition?.toLong() }.getOrNull()
            ?: PlaybackController.state.value.positionMs
        seekTo(cur + deltaMs)
    }

    private fun applySpeed(speed: Float) {
        currentSpeed = speed
        mediaPlayer?.let { applySpeedInternal(it, speed) }
        PlaybackController.updateState { it.copy(speed = speed) }
    }

    private fun applySpeedInternal(mp: MediaPlayer, speed: Float) {
        runCatching {
            val wasPlaying = mp.isPlaying
            val params = PlaybackParams().setSpeed(speed)
            mp.playbackParams = params
            if (!wasPlaying) mp.pause()
        }.onFailure { e ->
            Log.w(TAG, "Playback speed not supported on device", e)
        }
    }

    private fun startProgressLoop() {
        stopProgressLoop()
        progressJob = serviceScope.launch {
            while (isActive) {
                val mp = mediaPlayer
                if (mp != null && mp.isPlaying) {
                    val pos = runCatching { mp.currentPosition.toLong() }.getOrDefault(0L)
                    PlaybackController.updateState { it.copy(positionMs = pos) }
                }
                delay(180L)
            }
        }
    }

    private fun stopProgressLoop() {
        progressJob?.cancel()
        progressJob = null
    }

    private fun stopAndShutdown() {
        stopProgressLoop()
        abandonAudioFocus()
        releasePlayer()
        PlaybackController.reset()
        hasForegroundStarted = false
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun releasePlayer() {
        runCatching { mediaPlayer?.stop() }
        runCatching { mediaPlayer?.release() }
        mediaPlayer = null
    }

    private fun requestAudioFocus() {
        val mgr = audioManager ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val req = focusRequest ?: AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setOnAudioFocusChangeListener(focusListener)
                .build()
                .also { focusRequest = it }
            mgr.requestAudioFocus(req)
        } else {
            @Suppress("DEPRECATION")
            mgr.requestAudioFocus(focusListener, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN)
        }
    }

    private fun abandonAudioFocus() {
        val mgr = audioManager ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            focusRequest?.let { mgr.abandonAudioFocusRequest(it) }
        } else {
            @Suppress("DEPRECATION")
            mgr.abandonAudioFocus(focusListener)
        }
    }

    private fun updateMediaSessionState(isPlaying: Boolean, positionMs: Long) {
        val stateCode = if (isPlaying) {
            AndroidPlaybackState.STATE_PLAYING
        } else {
            AndroidPlaybackState.STATE_PAUSED
        }
        val state = AndroidPlaybackState.Builder()
            .setActions(
                AndroidPlaybackState.ACTION_PLAY or
                    AndroidPlaybackState.ACTION_PAUSE or
                    AndroidPlaybackState.ACTION_PLAY_PAUSE or
                    AndroidPlaybackState.ACTION_SEEK_TO or
                    AndroidPlaybackState.ACTION_STOP or
                    AndroidPlaybackState.ACTION_REWIND or
                    AndroidPlaybackState.ACTION_FAST_FORWARD
            )
            .setState(stateCode, positionMs, currentSpeed)
            .build()
        mediaSession?.setPlaybackState(state)
    }

    private fun promoteToForeground(notification: Notification) {
        if (!hasForegroundStarted) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            hasForegroundStarted = true
        } else {
            updateNotification(notification)
        }
    }

    private fun updateNotification(notification: Notification) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIFICATION_ID, notification)
    }

    private fun buildNotification(title: String, subtitle: String, isPlaying: Boolean): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val rewindPi = servicePendingIntent(1, ACTION_REWIND)
        val togglePi = servicePendingIntent(2, ACTION_TOGGLE)
        val forwardPi = servicePendingIntent(3, ACTION_FORWARD)
        val stopPi = servicePendingIntent(4, ACTION_STOP)

        val largeIcon = runCatching {
            BitmapFactory.decodeResource(resources, R.drawable.ic_katha_logo_1798822830430)
        }.getOrNull()

        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }

        val mediaStyle = Notification.MediaStyle()
            .setMediaSession(mediaSession?.sessionToken)
            .setShowActionsInCompactView(0, 1, 2)

        return builder
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setLargeIcon(largeIcon)
            .setContentTitle(title.ifBlank { getString(R.string.app_name) })
            .setContentText(subtitle.ifBlank { getString(R.string.player_bg_active) })
            .setContentIntent(openIntent)
            .setOngoing(isPlaying)
            .setOnlyAlertOnce(true)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .addAction(
                Notification.Action.Builder(
                    android.graphics.drawable.Icon.createWithResource(this, android.R.drawable.ic_media_rew),
                    getString(R.string.cd_rewind_10),
                    rewindPi
                ).build()
            )
            .addAction(
                Notification.Action.Builder(
                    android.graphics.drawable.Icon.createWithResource(
                        this,
                        if (isPlaying) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play
                    ),
                    if (isPlaying) getString(R.string.cd_pause) else getString(R.string.cd_play),
                    togglePi
                ).build()
            )
            .addAction(
                Notification.Action.Builder(
                    android.graphics.drawable.Icon.createWithResource(this, android.R.drawable.ic_media_ff),
                    getString(R.string.cd_forward_10),
                    forwardPi
                ).build()
            )
            .addAction(
                Notification.Action.Builder(
                    android.graphics.drawable.Icon.createWithResource(this, android.R.drawable.ic_menu_close_clear_cancel),
                    getString(R.string.cd_stop),
                    stopPi
                ).build()
            )
            .setStyle(mediaStyle)
            .build()
    }

    private fun servicePendingIntent(requestCode: Int, action: String): PendingIntent {
        val intent = Intent(this, AudioPlaybackService::class.java).apply {
            this.action = action
        }
        return PendingIntent.getService(
            this,
            requestCode,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.player_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.player_channel_desc)
                setShowBadge(false)
            }
            nm.createNotificationChannel(channel)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        stopProgressLoop()
        abandonAudioFocus()
        releasePlayer()
        mediaSession?.release()
        mediaSession = null
        serviceScope.cancel()
        super.onDestroy()
    }
}
