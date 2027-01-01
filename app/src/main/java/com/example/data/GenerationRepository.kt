package com.example.data

import android.content.Context
import com.example.R
import com.example.firebase.OperationType
import com.example.firebase.handleFirestoreError
import com.example.model.MAX_SCRIPT_CHARS
import com.example.model.VoiceGeneration
import com.example.model.VoiceStyle
import com.google.firebase.Firebase
import com.google.firebase.auth.auth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.snapshots
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.tasks.await
import java.io.File

class GenerationRepository(
    private val db: FirebaseFirestore,
    private val audioDir: File
) {
    constructor(context: Context) : this(
        db = FirebaseFirestore.getInstance(
            context.applicationContext.getString(R.string.firestore_database_id)
        ),
        audioDir = File(context.applicationContext.filesDir, "kathavoice_audio").apply { mkdirs() }
    )

    private val auth = Firebase.auth

    private fun requireUserId(): String {
        return auth.currentUser?.uid
            ?: throw IllegalStateException("Please sign in with Google to access your narration library.")
    }

    fun resolveAudioFile(fileName: String): File = File(audioDir, fileName)

    fun audioDirectory(): File = audioDir.apply { mkdirs() }

    fun observeGenerations(): Flow<List<VoiceGeneration>> = flow {
        val uid = requireUserId()
        val path = "users/$uid/generations"
        emitAll(
            db.collection("users")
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
        var docPath = "users/${auth.currentUser?.uid ?: "unauthenticated"}/generations"
        return try {
            val uid = requireUserId()
            val docId = generation.id.ifBlank {
                db.collection("users").document(uid).collection("generations").document().id
            }
            val safeTitle = generation.title.trim().ifBlank { "Untitled Narration" }.take(120)
            val safeScript = generation.scriptText.trim().take(MAX_SCRIPT_CHARS)
            require(safeScript.isNotEmpty()) { "Script text cannot be empty." }
            val safeStyle = VoiceStyle.fromRaw(generation.voiceStyle).name
            val safeVolume = generation.bgmVolume.coerceIn(0.0, 1.0)
            val safeDuration = generation.durationMs.coerceIn(0L, 3_600_000L)

            val docRef = db.collection("users")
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
        var docPath = "users/${auth.currentUser?.uid ?: "unauthenticated"}/generations/$generationId"
        return try {
            val uid = requireUserId()
            require(generationId.isNotBlank()) { "Generation ID cannot be blank." }
            val docRef = db.collection("users")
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
        var docPath = "users/${auth.currentUser?.uid ?: "unauthenticated"}/generations/$generationId"
        return try {
            val uid = requireUserId()
            val cleanTitle = newTitle.trim().take(120)
            require(generationId.isNotBlank() && cleanTitle.isNotEmpty()) { "Title cannot be empty." }
            val docRef = db.collection("users")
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
        var docPath = "users/${auth.currentUser?.uid ?: "unauthenticated"}/generations/$generationId"
        return try {
            val uid = requireUserId()
            require(generationId.isNotBlank()) { "Generation ID cannot be blank." }
            val docRef = db.collection("users")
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
        var docPath = "users/${auth.currentUser?.uid ?: "unauthenticated"}/generations/${generation.id}"
        return try {
            val uid = requireUserId()
            require(generation.id.isNotBlank()) { "Generation ID cannot be blank." }
            val docRef = db.collection("users")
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
