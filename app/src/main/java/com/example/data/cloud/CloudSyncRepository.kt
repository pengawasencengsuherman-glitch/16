package com.example.data.cloud

import android.content.Context
import com.example.R
import com.example.core.EngineConfig
import com.example.core.TradingSignal
import com.example.firebase.OperationType
import com.example.firebase.handleFirestoreError
import com.google.firebase.Firebase
import com.google.firebase.auth.auth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Query
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.tasks.await

sealed interface CloudSyncState {
    data object Idle : CloudSyncState
    data class Syncing(val message: String) : CloudSyncState
    data class Success(val message: String, val lastSyncMs: Long) : CloudSyncState
    data class Error(val message: String) : CloudSyncState
}

data class CloudPullResult(
    val signals: List<TradingSignal>,
    val settings: CloudEngineSettingsDoc?,
    val insightsCount: Int
)

class CloudSyncRepository(context: Context) {

    private val databaseId: String = context.getString(R.string.firestore_database_id)
    private val firestore: FirebaseFirestore by lazy {
        FirebaseFirestore.getInstance(databaseId)
    }

    private fun requireUserId(): String =
        Firebase.auth.currentUser?.uid?.takeIf { it.isNotBlank() }
            ?: throw IllegalStateException("Silakan masuk dengan Google terlebih dahulu.")

    private fun unwrapFirestoreException(error: Throwable): FirebaseFirestoreException? =
        generateSequence(error) { it.cause }
            .filterIsInstance<FirebaseFirestoreException>()
            .firstOrNull()

    fun observeSavedInsights(uid: String): Flow<List<CloudAiInsightDoc>> = callbackFlow {
        val path = "users/$uid/ai_insights"
        val registration = firestore.collection(path)
            .orderBy("createdAt", Query.Direction.DESCENDING)
            .limit(20)
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    val ffe = unwrapFirestoreException(error)
                    handleFirestoreError(ffe ?: error, OperationType.LIST, path)
                    close(ffe ?: error)
                    return@addSnapshotListener
                }
                val docs = snapshot?.documents?.mapNotNull { doc ->
                    doc.toObject(CloudAiInsightDoc::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                }.orEmpty()
                trySend(docs)
            }
        awaitClose { registration.remove() }
    }

    suspend fun upsertUserProfile(displayName: String, lastSyncMs: Long = System.currentTimeMillis()): Result<Unit> {
        val uid = try { requireUserId() } catch (e: Exception) { return Result.failure(e) }
        val path = "users/$uid"
        return try {
            val docRef = firestore.document(path)
            val existing = docRef.get().await()
            val safeName = displayName.trim().ifBlank { "Operator Zuhri" }.take(120)
            if (!existing.exists()) {
                docRef.set(
                    mapOf(
                        "userId" to uid,
                        "displayName" to safeName,
                        "lastSyncMs" to lastSyncMs.coerceAtLeast(0L),
                        "createdAt" to FieldValue.serverTimestamp(),
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                ).await()
            } else {
                docRef.update(
                    mapOf(
                        "displayName" to safeName,
                        "lastSyncMs" to lastSyncMs.coerceAtLeast(0L),
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                ).await()
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, path)
            Result.failure(e)
        }
    }

    suspend fun pushBackupToCloud(
        displayName: String,
        signals: List<TradingSignal>,
        config: EngineConfig
    ): Result<Int> {
        val uid = try { requireUserId() } catch (e: Exception) { return Result.failure(e) }
        return try {
            val nowMs = System.currentTimeMillis()
            upsertUserProfile(displayName, nowMs).getOrThrow()

            // Upsert non-sensitive engine settings
            val settingsPath = "users/$uid/settings/engine"
            val settingsRef = firestore.document(settingsPath)
            val existingSettings = settingsRef.get().await()
            if (!existingSettings.exists()) {
                settingsRef.set(CloudEngineSettingsDoc.createMap(uid, config)).await()
            } else {
                settingsRef.update(CloudEngineSettingsDoc.updateMap(config)).await()
            }

            // Upsert latest 250 signals in bounded batches (preserving immutable fields on update)
            val targets = signals.take(250)
            var synced = 0
            for (sig in targets) {
                val docId = sanitizeFirestoreDocId(sig.idempotencyKey)
                val sigPath = "users/$uid/signals/$docId"
                val ref = firestore.document(sigPath)
                val snap = ref.get().await()
                if (!snap.exists()) {
                    ref.set(CloudSignalDoc.createMap(uid, sig)).await()
                } else {
                    ref.update(CloudSignalDoc.updateOutcomeMap(sig)).await()
                }
                synced++
            }
            Result.success(synced)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, "users/$uid")
            Result.failure(e)
        }
    }

    suspend fun pullBackupFromCloud(): Result<CloudPullResult> {
        val uid = try { requireUserId() } catch (e: Exception) { return Result.failure(e) }
        return try {
            val settingsSnap = firestore.document("users/$uid/settings/engine").get().await()
            val settings = if (settingsSnap.exists()) {
                settingsSnap.toObject(CloudEngineSettingsDoc::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
            } else null

            val signalsSnap = firestore.collection("users/$uid/signals")
                .orderBy("timestampMs", Query.Direction.DESCENDING)
                .limit(250)
                .get()
                .await()
            val signals = signalsSnap.documents.mapNotNull { doc ->
                doc.toObject(CloudSignalDoc::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)?.toDomain()
            }

            val insightsSnap = firestore.collection("users/$uid/ai_insights")
                .limit(50)
                .get()
                .await()

            Result.success(CloudPullResult(signals = signals, settings = settings, insightsCount = insightsSnap.size()))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.LIST, "users/$uid")
            Result.failure(e)
        }
    }

    suspend fun saveAiInsight(
        kind: String,
        title: String,
        body: String,
        groundingStamp: String,
        modelUsed: String
    ): Result<String> {
        val uid = try { requireUserId() } catch (e: Exception) { return Result.failure(e) }
        val docId = sanitizeFirestoreDocId("ai_${System.currentTimeMillis()}")
        val path = "users/$uid/ai_insights/$docId"
        return try {
            val validKind = kind.takeIf { it in setOf("JOURNAL_REVIEW", "MACRO_RISK", "COACH_QA") } ?: "JOURNAL_REVIEW"
            firestore.document(path).set(
                mapOf(
                    "userId" to uid,
                    "kind" to validKind,
                    "title" to title.trim().ifBlank { "Analisis Gemini" }.take(200),
                    "body" to body.trim().ifBlank { "-" }.take(16000),
                    "groundingStamp" to groundingStamp.take(400),
                    "modelUsed" to modelUsed.ifBlank { "gemini-4-hydrogen" }.take(80),
                    "createdAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            Result.success(docId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, path)
            Result.failure(e)
        }
    }

    suspend fun deleteAiInsight(insightId: String): Result<Unit> {
        val uid = try { requireUserId() } catch (e: Exception) { return Result.failure(e) }
        val safeId = sanitizeFirestoreDocId(insightId)
        val path = "users/$uid/ai_insights/$safeId"
        return try {
            firestore.document(path).delete().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, path)
            Result.failure(e)
        }
    }
}
