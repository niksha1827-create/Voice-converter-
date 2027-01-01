package com.example.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.studioPrefsDataStore by preferencesDataStore(name = "kathavoice_prefs")

data class StudioPreferences(
    val voiceId: String = "fantasy_kathakar",
    val bgmTrackId: String = "fantasy_realm",
    val bgmVolume: Float = 0.28f,
    val languageCode: String = "auto",
    val autoDucking: Boolean = true,
    val guestMode: Boolean = false
)

class UserPreferences(private val context: Context) {
    private object Keys {
        val VOICE_ID = stringPreferencesKey("voice_id")
        val BGM_TRACK_ID = stringPreferencesKey("bgm_track_id")
        val BGM_VOLUME = floatPreferencesKey("bgm_volume")
        val LANGUAGE_CODE = stringPreferencesKey("language_code")
        val AUTO_DUCKING = booleanPreferencesKey("auto_ducking")
        val GUEST_MODE = booleanPreferencesKey("guest_mode")
    }

    val studioPreferences: Flow<StudioPreferences> =
        context.studioPrefsDataStore.data.map { prefs ->
            StudioPreferences(
                voiceId = prefs[Keys.VOICE_ID] ?: "fantasy_kathakar",
                bgmTrackId = prefs[Keys.BGM_TRACK_ID] ?: "fantasy_realm",
                bgmVolume = (prefs[Keys.BGM_VOLUME] ?: 0.28f).coerceIn(0f, 1f),
                languageCode = prefs[Keys.LANGUAGE_CODE] ?: "auto",
                autoDucking = prefs[Keys.AUTO_DUCKING] ?: true,
                guestMode = prefs[Keys.GUEST_MODE] ?: false
            )
        }

    val guestModeFlow: Flow<Boolean> =
        context.studioPrefsDataStore.data.map { prefs ->
            prefs[Keys.GUEST_MODE] ?: false
        }

    suspend fun saveVoice(voiceId: String) {
        context.studioPrefsDataStore.edit { it[Keys.VOICE_ID] = voiceId }
    }

    suspend fun saveBgm(trackId: String, volume: Float) {
        context.studioPrefsDataStore.edit {
            it[Keys.BGM_TRACK_ID] = trackId
            it[Keys.BGM_VOLUME] = volume.coerceIn(0f, 1f)
        }
    }

    suspend fun saveLanguage(code: String) {
        context.studioPrefsDataStore.edit { it[Keys.LANGUAGE_CODE] = code }
    }

    suspend fun saveAutoDucking(enabled: Boolean) {
        context.studioPrefsDataStore.edit { it[Keys.AUTO_DUCKING] = enabled }
    }

    suspend fun saveGuestMode(enabled: Boolean) {
        context.studioPrefsDataStore.edit { it[Keys.GUEST_MODE] = enabled }
    }
}
