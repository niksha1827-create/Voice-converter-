package com.example.data

import android.util.Log
import com.example.model.LanguageOption
import com.example.model.VoicePersona
import com.example.audio.DecodedPcm
import com.example.audio.WavUtils
import com.google.firebase.Firebase
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.InlineDataPart
import com.google.firebase.ai.type.PublicPreviewAPI
import com.google.firebase.ai.type.QuotaExceededException
import com.google.firebase.ai.type.RequestTimeoutException
import com.google.firebase.ai.type.ResponseModality
import com.google.firebase.ai.type.ServerException
import com.google.firebase.ai.type.SpeechConfig
import com.google.firebase.ai.type.ThinkingLevel
import com.google.firebase.ai.type.Voice
import com.google.firebase.ai.type.generationConfig
import com.google.firebase.ai.type.thinkingConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

private const val TAG = "AiVoiceService"
private const val TTS_MODEL_NAME = "gemini-3.1-flash-tts-preview"
private const val PRIMARY_TEXT_MODEL = "gemini-4-hydrogen"
private const val FALLBACK_TEXT_MODEL = "gemini-3.5-flash-lite"
private const val CHUNK_MAX_CHARS = 780
private const val PRIMARY_TIMEOUT_MS = 25_000L
private const val FALLBACK_TIMEOUT_MS = 35_000L
private const val TTS_CHUNK_TIMEOUT_MS = 55_000L

private val TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:429|503|504)\\b")
private val NON_TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:400|401|403)\\b")
private val TRANSIENT_SERVER_ERROR_PHRASES = listOf(
    "unavailable",
    "overloaded",
    "high demand",
    "resource exhausted",
    "resource_exhausted",
    "quota",
    "rate limit",
    "too many requests",
    "deadline exceeded",
)

class AiVoiceService {

    private val primaryTextModel by lazy {
        Firebase.ai.generativeModel(
            modelName = PRIMARY_TEXT_MODEL,
            generationConfig = generationConfig {
                thinkingConfig = thinkingConfig {
                    thinkingLevel = ThinkingLevel.LOW
                }
            }
        )
    }

    private val fallbackTextModel by lazy {
        Firebase.ai.generativeModel(
            modelName = FALLBACK_TEXT_MODEL,
            generationConfig = generationConfig {
                thinkingConfig = thinkingConfig {
                    thinkingLevel = ThinkingLevel.MINIMAL
                }
            }
        )
    }

    @OptIn(PublicPreviewAPI::class)
    private fun createTtsModel(voiceName: String): GenerativeModel {
        return Firebase.ai.generativeModel(
            modelName = TTS_MODEL_NAME,
            generationConfig = generationConfig {
                responseModalities = listOf(ResponseModality.AUDIO)
                speechConfig = SpeechConfig(
                    voice = Voice(voiceName = voiceName)
                )
            }
        )
    }

    /**
     * Synthesizes up to 5,000 characters by intelligently splitting on sentence boundaries
     * and concatenating raw 24kHz PCM chunks with natural breath pauses.
     */
    suspend fun synthesizeLongScript(
        scriptText: String,
        voice: VoicePersona,
        language: LanguageOption,
        styleNote: String,
        onProgress: (phase: String, currentChunk: Int, totalChunks: Int, fraction: Float) -> Unit
    ): Result<DecodedPcm> = withContext(Dispatchers.IO) {
        try {
            val cleanText = scriptText.trim()
            require(cleanText.isNotEmpty()) { "Script cannot be empty." }
            val chunks = splitIntoNaturalChunks(cleanText, CHUNK_MAX_CHARS)
            val ttsModel = createTtsModel(voice.geminiVoiceName)
            val decodedChunks = mutableListOf<DecodedPcm>()

            chunks.forEachIndexed { index, chunk ->
                currentCoroutineContext().ensureActive()
                val chunkNum = index + 1
                val progressBase = index.toFloat() / chunks.size.toFloat()
                onProgress(
                    if (chunks.size > 1) "Voicing part $chunkNum of ${chunks.size}…"
                    else "Synthesizing ${voice.name}…",
                    chunkNum,
                    chunks.size,
                    (progressBase * 0.78f).coerceIn(0.05f, 0.78f)
                )

                val prompt = buildTtsPrompt(
                    chunk = chunk,
                    voice = voice,
                    language = language,
                    styleNote = styleNote,
                    isContinuation = index > 0
                )

                val audioBytes = withTimeout(TTS_CHUNK_TIMEOUT_MS) {
                    val response = ttsModel.generateContent(prompt)
                    val inlinePart = response.candidates
                        .firstOrNull()
                        ?.content
                        ?.parts
                        ?.filterIsInstance<InlineDataPart>()
                        ?.firstOrNull()
                    inlinePart?.inlineData
                        ?: error("Voice model returned no audio for part $chunkNum. Please try again.")
                }

                val decoded = WavUtils.decodeToMonoPcm(audioBytes, WavUtils.DEFAULT_SAMPLE_RATE)
                if (decoded.samples.isEmpty()) {
                    error("Synthesized audio chunk $chunkNum was empty.")
                }
                decodedChunks.add(decoded)
            }

            onProgress("Stitching natural pauses…", chunks.size, chunks.size, 0.84f)
            val merged = WavUtils.concatenateWithPause(
                chunks = decodedChunks,
                pauseMs = 280,
                targetSampleRate = WavUtils.DEFAULT_SAMPLE_RATE
            )
            Result.success(merged)
        } catch (e: TimeoutCancellationException) {
            Log.e(TAG, "TTS synthesis timed out", e)
            Result.failure(Exception("Voice generation timed out. Try a shorter script or retry."))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "TTS synthesis failed", e)
            Result.failure(e)
        }
    }

    /**
     * Generates a vivid story script tailored to the chosen voice mood via Gemini Hydrogen/Flash-Lite.
     */
    suspend fun generateStoryScript(
        idea: String,
        voice: VoicePersona,
        language: LanguageOption,
        enhanceExisting: Boolean,
        existingScript: String
    ): Result<String> {
        return try {
            val langInstruction = when (language.code) {
                "hi-IN" -> "Write in natural, expressive Hinglish (Roman Hindi) or Hindi matching the user's style, ready to be spoken aloud."
                "en-IN" -> "Write in expressive, natural Indian English."
                "en-US" -> "Write in vivid, cinematic English."
                else -> "Match the language of the user's prompt (if Hindi/Hinglish, write expressive Hinglish)."
            }

            val prompt = if (enhanceExisting && existingScript.isNotBlank()) {
                """
                You are an acclaimed audio drama script editor.
                Polish the following script for expressive text-to-speech narration in the "${voice.style.displayName}" (${voice.style.hindiLabel}) mood.
                $langInstruction
                Guidelines:
                - Preserve the core meaning and plot.
                - Add natural rhythm, ellipses (...) for suspenseful pauses, and vivid sensory pacing.
                - Do NOT include stage directions in brackets, sound effect notes, titles, or markdown formatting.
                - Return ONLY the spoken narration text (max 4500 characters).

                Script to polish:
                $existingScript
                """.trimIndent()
            } else {
                """
                You are a master audio storyteller writing for a natural AI narrator.
                Voice style: ${voice.name} — ${voice.style.displayName} (${voice.style.hindiLabel}): ${voice.toneDescription}
                $langInstruction
                Topic or idea: $idea

                Guidelines:
                - Write an atmospheric, emotionally gripping narration between 180 and 350 words (under 2500 characters).
                - Use natural spoken phrasing, commas, and subtle ellipses (...) where a storyteller breathes.
                - Do NOT add titles, bullet points, speaker labels, brackets, sound effect cues, or markdown.
                - Output ONLY the spoken narration text.
                """.trimIndent()
            }

            val text = runWithFallback { model ->
                val buffer = StringBuilder()
                model.generateContentStream(prompt).collect { chunk ->
                    val delta = chunk.text
                    if (!delta.isNullOrEmpty()) {
                        buffer.append(delta)
                    }
                }
                buffer.toString().trim()
            }

            if (text.isBlank()) {
                Result.failure(Exception("AI returned an empty script. Please try again."))
            } else {
                Result.success(text.take(4950))
            }
        } catch (e: TimeoutCancellationException) {
            Log.e(TAG, "Script generation timed out", e)
            Result.failure(Exception("Script generation timed out. Please try again."))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Script generation failed", e)
            Result.failure(e)
        }
    }

    private fun buildTtsPrompt(
        chunk: String,
        voice: VoicePersona,
        language: LanguageOption,
        styleNote: String,
        isContinuation: Boolean
    ): String {
        val extraStyle = styleNote.trim().takeIf { it.isNotEmpty() }?.let {
            "Additional direction: $it."
        }.orEmpty()
        val contNote = if (isContinuation) {
            "Continue seamlessly with the exact same vocal warmth, pitch, and storytelling energy."
        } else ""
        return buildString {
            append(voice.stylePrompt)
            append(' ')
            append(language.promptHint)
            if (extraStyle.isNotEmpty()) {
                append(' ')
                append(extraStyle)
            }
            if (contNote.isNotEmpty()) {
                append(' ')
                append(contNote)
            }
            append("\nRead ONLY the following text aloud naturally without adding any introduction or commentary:\n")
            append(chunk)
        }
    }

    internal fun splitIntoNaturalChunks(text: String, maxChars: Int): List<String> {
        if (text.length <= maxChars) return listOf(text)
        val result = mutableListOf<String>()
        val paragraphs = text.split(Regex("\\n+")).map { it.trim() }.filter { it.isNotEmpty() }
        val current = StringBuilder()

        fun flush() {
            val s = current.toString().trim()
            if (s.isNotEmpty()) result.add(s)
            current.clear()
        }

        for (para in paragraphs) {
            if (current.isNotEmpty() && current.length + para.length + 1 <= maxChars) {
                current.append('\n').append(para)
                continue
            }
            if (para.length <= maxChars) {
                flush()
                current.append(para)
                continue
            }
            // Split oversized paragraph by sentence terminators (including Hindi danda '।')
            val sentences = para.split(Regex("(?<=[.!?।;])\\s+"))
            for (sentence in sentences) {
                val s = sentence.trim()
                if (s.isEmpty()) continue
                if (current.isNotEmpty() && current.length + s.length + 1 > maxChars) {
                    flush()
                }
                if (s.length <= maxChars) {
                    if (current.isNotEmpty()) current.append(' ')
                    current.append(s)
                } else {
                    // Hard word-boundary split as final safety net
                    var start = 0
                    while (start < s.length) {
                        var end = (start + maxChars).coerceAtMost(s.length)
                        if (end < s.length) {
                            val space = s.lastIndexOf(' ', end)
                            if (space > start + maxChars / 2) end = space
                        }
                        val part = s.substring(start, end).trim()
                        if (part.isNotEmpty()) result.add(part)
                        start = end
                    }
                }
            }
        }
        flush()
        return result.ifEmpty { listOf(text.take(maxChars)) }
    }

    private fun isTransientAiFailure(e: Exception): Boolean {
        if (e is RequestTimeoutException || e is QuotaExceededException) return true
        if (e is ServerException) {
            val msg = e.message.orEmpty().lowercase()
            if ("app check" in msg || NON_TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(msg)) return false
            return TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(msg) ||
                TRANSIENT_SERVER_ERROR_PHRASES.any { it in msg }
        }
        return false
    }

    private suspend fun <T> runWithFallback(block: suspend (GenerativeModel) -> T): T {
        try {
            return withTimeout(PRIMARY_TIMEOUT_MS) { block(primaryTextModel) }
        } catch (e: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            Log.w(TAG, "Primary model timed out; falling back", e)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!isTransientAiFailure(e)) throw e
            Log.w(TAG, "Primary model hit transient error; falling back", e)
        }
        return withTimeout(FALLBACK_TIMEOUT_MS) { block(fallbackTextModel) }
    }
}
