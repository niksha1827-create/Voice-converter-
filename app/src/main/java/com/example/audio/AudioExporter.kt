package com.example.audio

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

object AudioExporter {
    /**
     * Copies a generated WAV file to a user-chosen SAF document URI.
     */
    suspend fun copyToUri(context: Context, source: File, destination: Uri): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                require(source.exists()) { "Audio file not found on device." }
                context.contentResolver.openOutputStream(destination)?.use { out ->
                    source.inputStream().use { input ->
                        input.copyTo(out)
                    }
                } ?: error("Could not open destination file.")
                Unit
            }
        }

    /**
     * Saves the generated WAV file into public Music/KathaVoice via zero-permission MediaStore (API 29+).
     */
    suspend fun saveToMusicLibrary(
        context: Context,
        source: File,
        displayName: String
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            require(source.exists()) { "Audio file not found on device." }
            val safeName = if (displayName.endsWith(".wav", ignoreCase = true)) {
                displayName
            } else {
                "$displayName.wav"
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Audio.Media.DISPLAY_NAME, safeName)
                    put(MediaStore.Audio.Media.MIME_TYPE, "audio/wav")
                    put(MediaStore.Audio.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MUSIC}/KathaVoice")
                    put(MediaStore.Audio.Media.IS_PENDING, 1)
                }
                val resolver = context.contentResolver
                val collection = MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                val uri = resolver.insert(collection, values)
                    ?: error("Unable to create audio entry in Music library.")
                try {
                    resolver.openOutputStream(uri)?.use { out ->
                        source.inputStream().use { input -> input.copyTo(out) }
                    } ?: error("Unable to write audio data.")
                    values.clear()
                    values.put(MediaStore.Audio.Media.IS_PENDING, 0)
                    resolver.update(uri, values, null, null)
                } catch (e: Exception) {
                    resolver.delete(uri, null, null)
                    throw e
                }
                "Music/KathaVoice/$safeName"
            } else {
                val dir = File(
                    context.getExternalFilesDir(Environment.DIRECTORY_MUSIC),
                    "KathaVoice"
                ).apply { mkdirs() }
                val target = File(dir, safeName)
                source.copyTo(target, overwrite = true)
                target.absolutePath
            }
        }
    }

    /**
     * Shares a WAV file using FileProvider and standard Android share sheet.
     */
    fun shareWavFile(context: Context, source: File, title: String): Result<Unit> = runCatching {
        require(source.exists()) { "Audio file not found on device." }
        val exportCache = File(context.cacheDir, "exports").apply { mkdirs() }
        val shareName = "${WavUtils.sanitizeFileBaseName(title)}.wav"
        val shareFile = File(exportCache, shareName)
        source.copyTo(shareFile, overwrite = true)

        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            shareFile
        )
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "audio/wav"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_TITLE, title)
            putExtra(Intent.EXTRA_SUBJECT, title)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(shareIntent, "Share narration audio").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(chooser)
    }
}
