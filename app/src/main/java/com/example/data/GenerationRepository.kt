package com.example.data

import android.content.Context
import android.util.Log
import com.example.R
import com.example.firebase.OperationType
import com.example.firebase.handleFirestoreError
import com.example.model.MAX_SCRIPT_CHARS
import com.example.model.VoiceGeneration
import com.example.model.VoiceStyle
import com.google.firebase.Firebase
import com.google.firebase.Timestamp
import com.google.firebase.auth.auth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.snapshots
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Date
import java.util.UUID

private const val TAG = "GenerationRepository"
private const val GUEST_HISTORY_FILE = "guest_history.json"
private const val GUEST_USER_ID = "guest_local"

class GenerationRepository(
    private val db: FirebaseFirestore?,
    private val audioDir: File,
    val isGuestMode: Boolean = false
) {
    constructor(context: Context, isGuestMode: Boolean = false) : this(
        db = if (isGuestMode) {
            null
        } else {
            FirebaseFirestore.getInstance(
                context.applicationContext.getString(R.string.firestore_database_id)
            )
        },
        audioDir = File(context.applicationContext.filesDir, "kathavoice_audio").apply { mkdirs() },
        isGuestMode = isGuestMode
    )

    private val auth = Firebase.auth
    private val guestMutex = Mutex()
    private val guestHistoryFile = File(audioDir, GUEST_HISTORY_FILE)
    private val guestGenerations = MutableStateFlow<List<VoiceGeneration>>(emptyList())
    @Volatile
    private var guestLoaded = false

    private fun requireDb(): FirebaseFirestore =
        db ?: throw IllegalStateException("Cloud database unavailable in Guest Mode.")

    private fun requireUserId(): String {
        return auth.currentUser?.uid
            ?: throw IllegalStateException("Please sign in with Google to access your narration library.")
    }

    fun resolveAudioFile(fileName: String): File = File(audioDir, fileName)

    fun audioDirectory(): File = audioDir.apply { mkdirs() }

    private suspend fun ensureGuestLoaded() {
        if (guestLoaded) return
        guestMutex.withLock {
            if (!guestLoaded) {
                guestGenerations.value = withContext(Dispatchers.IO) { readGuestHistoryFromDisk() }
                guestLoaded = true
            }
        }
    }

    private fun readGuestHistoryFromDisk(): List<VoiceGeneration> {
        if (!guestHistoryFile.exists()) return emptyList()
        return runCatching {
            val raw = guestHistoryFile.readText()
            if (raw.isBlank()) return emptyList()
            val array = JSONArray(raw)
            buildList {
                for (i in 0 until array.length()) {
                    val obj = array.optJSONObject(i) ?: continue
                    val createdMs = obj.optLong("createdAtMs", System.currentTimeMillis())
                    val updatedMs = obj.optLong("updatedAtMs", createdMs)
                    add(
                        VoiceGeneration(
                            id = obj.optString("id"),
                            userId = GUEST_USER_ID,
                            title = obj.optString("title", "Untitled Narration"),
                            scriptText = obj.optString("scriptText"),
                            voiceId = obj.optString("voiceId"),
                            voiceName = obj.optString("voiceName"),
                            voiceStyle = obj.optString("voiceStyle", VoiceStyle.FANTASY.name),
                            languageCode = obj.optString("languageCode", "auto"),
                            bgmTrackId = obj.optString("bgmTrackId", "fantasy_realm"),
                            bgmVolume = obj.optDouble("bgmVolume", 0.28),
                            durationMs = obj.optLong("durationMs", 0L),
                            charCount = obj.optInt("charCount", 0),
                            mixedFileName = obj.optString("mixedFileName"),
                            voiceFileName = obj.optString("voiceFileName"),
                            favorite = obj.optBoolean("favorite", false),
                            createdAt = Timestamp(Date(createdMs)),
                            updatedAt = Timestamp(Date(updatedMs))
                        )
                    )
                }
            }.sortedByDescending { it.createdAt?.toDate()?.time ?: 0L }
        }.onFailure { e ->
            Log.e(TAG, "Failed to read guest history", e)
        }.getOrDefault(emptyList())
    }

    private fun writeGuestHistoryToDisk(items: List<VoiceGeneration>) {
        audioDir.mkdirs()
        val array = JSONArray()
        items.forEach { item ->
            val obj = JSONObject()
                .put("id", item.id)
                .put("title", item.title)
                .put("scriptText", item.scriptText)
                .put("voiceId", item.voiceId)
                .put("voiceName", item.voiceName)
                .put("voiceStyle", item.voiceStyle)
                .put("languageCode", item.languageCode)
                .put("bgmTrackId", item.bgmTrackId)
                .put("bgmVolume", item.bgmVolume)
                .put("durationMs", item.durationMs)
                .put("charCount", item.charCount)
                .put("mixedFileName", item.mixedFileName)
                .put("voiceFileName", item.voiceFileName)
                .put("favorite", item.favorite)
                .put("createdAtMs", item.createdAt?.toDate()?.time ?: System.currentTimeMillis())
                .put("updatedAtMs", item.updatedAt?.toDate()?.time ?: System.currentTimeMillis())
            array.put(obj)
        }
        val tmp = File(audioDir, "$GUEST_HISTORY_FILE.tmp")
        tmp.writeText(array.toString())
        if (!tmp.renameTo(guestHistoryFile)) {
            guestHistoryFile.writeText(array.toString())
            tmp.delete()
        }
    }

    private suspend fun mutateGuestHistory(
        transform: (List<VoiceGeneration>) -> List<VoiceGeneration>
    ): List<VoiceGeneration> {
        ensureGuestLoaded()
        return guestMutex.withLock {
            val updated = transform(guestGenerations.value)
                .sortedByDescending { it.createdAt?.toDate()?.time ?: 0L }
            withContext(Dispatchers.IO) { writeGuestHistoryToDisk(updated) }
            guestGenerations.value = updated
            updated
        }
    }

    fun observeGenerations(): Flow<List<VoiceGeneration>> = flow {
        if (isGuestMode) {
            ensureGuestLoaded()
            emitAll(guestGenerations)
            return@flow
        }
        val uid = requireUserId()
        val path = "users/$uid/generations"
        emitAll(
            requireDb().collection("users")
                .document(uid)
                .collection("generations")
                .orderBy("createdAt", Query.Direction.DESCENDING)
                .snapshots()
                .map { snapshot ->
                    snapshot.toObjects(
                        VoiceGeneration::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                    )
                }
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                    val exceptionToLog = firestoreError ?: (error as? Exception)
                    if (exceptionToLog != null && auth.currentUser?.uid == uid) {
                        handleFirestoreError(exceptionToLog, OperationType.LIST, path)
                    }
                    throw error
                }
        )
    }

    suspend fun saveGeneration(generation: VoiceGeneration): Result<VoiceGeneration> {
        val safeTitle = generation.title.trim().ifBlank { "Untitled Narration" }.take(120)
        val safeScript = generation.scriptText.trim().take(MAX_SCRIPT_CHARS)
        val safeStyle = VoiceStyle.fromRaw(generation.voiceStyle).name
        val safeVolume = generation.bgmVolume.coerceIn(0.0, 1.0)
        val safeDuration = generation.durationMs.coerceIn(0L, 3_600_000L)

        if (isGuestMode) {
            return try {
                require(safeScript.isNotEmpty()) { "Script text cannot be empty." }
                val now = Timestamp.now()
                val docId = generation.id.ifBlank {
                    "guest_${UUID.randomUUID().toString().replace("-", "").take(16)}"
                }
                val saved = generation.copy(
                    id = docId,
                    userId = GUEST_USER_ID,
                    title = safeTitle,
                    scriptText = safeScript,
                    voiceStyle = safeStyle,
                    bgmVolume = safeVolume,
                    durationMs = safeDuration,
                    charCount = safeScript.length.coerceIn(1, MAX_SCRIPT_CHARS),
                    createdAt = now,
                    updatedAt = now
                )
                mutateGuestHistory { current ->
                    listOf(saved) + current.filterNot { it.id == docId }
                }
                Result.success(saved)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Failed to save guest generation", e)
                Result.failure(e)
            }
        }

        var docPath = "users/${auth.currentUser?.uid ?: "unauthenticated"}/generations"
        return try {
            val uid = requireUserId()
            val firestore = requireDb()
            val docId = generation.id.ifBlank {
                firestore.collection("users").document(uid).collection("generations").document().id
            }
            require(safeScript.isNotEmpty()) { "Script text cannot be empty." }

            val docRef = firestore.collection("users")
                .document(uid)
                .collection("generations")
                .document(docId)
            docPath = docRef.path

            val payload = mapOf(
                "userId" to uid,
                "title" to safeTitle,
                "scriptText" to safeScript,
                "voiceId" to generation.voiceId.take(64),
                "voiceName" to generation.voiceName.take(64),
                "voiceStyle" to safeStyle,
                "languageCode" to generation.languageCode.take(24),
                "bgmTrackId" to generation.bgmTrackId.take(64),
                "bgmVolume" to safeVolume,
                "durationMs" to safeDuration,
                "charCount" to safeScript.length.coerceIn(1, MAX_SCRIPT_CHARS),
                "mixedFileName" to generation.mixedFileName.take(180),
                "voiceFileName" to generation.voiceFileName.take(180),
                "favorite" to generation.favorite,
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            docRef.set(payload).await()
            Result.success(
                generation.copy(
                    id = docId,
                    userId = uid,
                    title = safeTitle,
                    scriptText = safeScript,
                    voiceStyle = safeStyle,
                    bgmVolume = safeVolume,
                    durationMs = safeDuration,
                    charCount = safeScript.length
                )
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, docPath)
            Result.failure(e)
        }
    }

    suspend fun toggleFavorite(generationId: String, favorite: Boolean): Result<Unit> {
        if (isGuestMode) {
            return try {
                require(generationId.isNotBlank()) { "Generation ID cannot be blank." }
                val now = Timestamp.now()
                mutateGuestHistory { items ->
                    items.map {
                        if (it.id == generationId) it.copy(favorite = favorite, updatedAt = now) else it
                    }
                }
                Result.success(Unit)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Failed to update guest favorite", e)
                Result.failure(e)
            }
        }

        var docPath = "users/${auth.currentUser?.uid ?: "unauthenticated"}/generations/$generationId"
        return try {
            val uid = requireUserId()
            require(generationId.isNotBlank()) { "Generation ID cannot be blank." }
            val docRef = requireDb().collection("users")
                .document(uid)
                .collection("generations")
                .document(generationId)
            docPath = docRef.path
            docRef.update(
                mapOf(
                    "favorite" to favorite,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, docPath)
            Result.failure(e)
        }
    }

    suspend fun renameGeneration(generationId: String, newTitle: String): Result<Unit> {
        val cleanTitle = newTitle.trim().take(120)
        if (isGuestMode) {
            return try {
                require(generationId.isNotBlank() && cleanTitle.isNotEmpty()) { "Title cannot be empty." }
                val now = Timestamp.now()
                mutateGuestHistory { items ->
                    items.map {
                        if (it.id == generationId) it.copy(title = cleanTitle, updatedAt = now) else it
                    }
                }
                Result.success(Unit)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Failed to rename guest generation", e)
                Result.failure(e)
            }
        }

        var docPath = "users/${auth.currentUser?.uid ?: "unauthenticated"}/generations/$generationId"
        return try {
            val uid = requireUserId()
            require(generationId.isNotBlank() && cleanTitle.isNotEmpty()) { "Title cannot be empty." }
            val docRef = requireDb().collection("users")
                .document(uid)
                .collection("generations")
                .document(generationId)
            docPath = docRef.path
            docRef.update(
                mapOf(
                    "title" to cleanTitle,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, docPath)
            Result.failure(e)
        }
    }

    suspend fun updateMix(
        generationId: String,
        bgmTrackId: String,
        bgmVolume: Double,
        mixedFileName: String
    ): Result<Unit> {
        if (isGuestMode) {
            return try {
                require(generationId.isNotBlank()) { "Generation ID cannot be blank." }
                val now = Timestamp.now()
                mutateGuestHistory { items ->
                    items.map {
                        if (it.id == generationId) {
                            it.copy(
                                bgmTrackId = bgmTrackId.take(64),
                                bgmVolume = bgmVolume.coerceIn(0.0, 1.0),
                                mixedFileName = mixedFileName.take(180),
                                updatedAt = now
                            )
                        } else it
                    }
                }
                Result.success(Unit)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Failed to update guest mix", e)
                Result.failure(e)
            }
        }

        var docPath = "users/${auth.currentUser?.uid ?: "unauthenticated"}/generations/$generationId"
        return try {
            val uid = requireUserId()
            require(generationId.isNotBlank()) { "Generation ID cannot be blank." }
            val docRef = requireDb().collection("users")
                .document(uid)
                .collection("generations")
                .document(generationId)
            docPath = docRef.path
            docRef.update(
                mapOf(
                    "bgmTrackId" to bgmTrackId.take(64),
                    "bgmVolume" to bgmVolume.coerceIn(0.0, 1.0),
                    "mixedFileName" to mixedFileName.take(180),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, docPath)
            Result.failure(e)
        }
    }

    suspend fun deleteGeneration(generation: VoiceGeneration): Result<Unit> {
        if (isGuestMode) {
            return try {
                require(generation.id.isNotBlank()) { "Generation ID cannot be blank." }
                mutateGuestHistory { items -> items.filterNot { it.id == generation.id } }
                runCatching { resolveAudioFile(generation.mixedFileName).delete() }
                runCatching {
                    if (generation.voiceFileName != generation.mixedFileName) {
                        resolveAudioFile(generation.voiceFileName).delete()
                    }
                }
                Result.success(Unit)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Failed to delete guest generation", e)
                Result.failure(e)
            }
        }

        var docPath = "users/${auth.currentUser?.uid ?: "unauthenticated"}/generations/${generation.id}"
        return try {
            val uid = requireUserId()
            require(generation.id.isNotBlank()) { "Generation ID cannot be blank." }
            val docRef = requireDb().collection("users")
                .document(uid)
                .collection("generations")
                .document(generation.id)
            docPath = docRef.path
            docRef.delete().await()
            // Remove local audio files best-effort after cloud deletion succeeds
            runCatching { resolveAudioFile(generation.mixedFileName).delete() }
            runCatching {
                if (generation.voiceFileName != generation.mixedFileName) {
                    resolveAudioFile(generation.voiceFileName).delete()
                }
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, docPath)
            Result.failure(e)
        }
    }
}
