package com.example.data

import android.content.Context
import androidx.annotation.Keep
import com.example.voice.VoiceTaskRecord
import com.google.firebase.Firebase
import com.google.firebase.Timestamp
import com.google.firebase.auth.auth
import com.google.firebase.firestore.DocumentId
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.IgnoreExtraProperties
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.ServerTimestamp
import com.google.firebase.firestore.snapshots
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.tasks.await
import java.security.MessageDigest

@Keep
@IgnoreExtraProperties
data class CloudUserProfile(
    @DocumentId val id: String = "",
    val userId: String = "",
    val displayName: String = "",
    val email: String = "",
    val referralCode: String = "",
    val planStatus: String = "free",
    val redeemedCode: String = "",
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class CloudCommandRecord(
    @DocumentId val id: String = "",
    val command: String = "",
    val summary: String = "",
    val fullAnswer: String = "",
    val succeeded: Boolean = false,
    val usedAi: Boolean = false,
    val durationMs: Long = 0L,
    @ServerTimestamp val createdAt: Timestamp? = null
)

class SaydCloudRepository(private val db: FirebaseFirestore) {

    constructor(context: Context) : this(
        run {
            val appContext = context.applicationContext
            val resId = appContext.resources.getIdentifier(
                "firestore_database_id",
                "string",
                appContext.packageName
            )
            val dbId = if (resId != 0) appContext.getString(resId).trim() else ""
            if (dbId.isNotEmpty()) FirebaseFirestore.getInstance(dbId) else FirebaseFirestore.getInstance()
        }
    )

    private val auth = Firebase.auth

    companion object {
        const val REQUIRED_REFERRALS_FOR_FREE_PRO = 7
        const val MONTHLY_PRICE_EGP = 400
        const val WHATSAPP_DISPLAY = "٠١٠٠١٢٩٨٢٨٤"
        const val WHATSAPP_DIGITS = "201001298284"

        fun generateReferralCode(uid: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(uid.toByteArray())
            val alphabet = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
            val suffix = (0 until 5).joinToString("") { idx ->
                val v = digest[idx].toInt() and 0xFF
                alphabet[v % alphabet.length].toString()
            }
            return "SYD$suffix"
        }
    }

    private fun requireUserId(): String =
        auth.currentUser?.uid
            ?: throw IllegalStateException("لازم تسجل دخول بحساب جوجل الأول.")

    suspend fun ensureUserProfile(): Result<CloudUserProfile> {
        var path = "users"
        return try {
            val user = auth.currentUser
                ?: return Result.failure(IllegalStateException("المستخدم غير مسجل."))
            val uid = user.uid
            val userDoc = db.collection("users").document(uid)
            path = userDoc.path
            val snap = userDoc.get().await()
            if (snap.exists()) {
                val existing = snap.toObject(
                    CloudUserProfile::class.java,
                    DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                )
                if (existing != null) {
                    // Ensure lookup doc for their referralCode exists (idempotent)
                    ensureReferralCodeDoc(existing.referralCode, uid)
                    return Result.success(existing)
                }
            }

            val code = generateReferralCode(uid)
            val displayName = (user.displayName?.trim().orEmpty().ifBlank { "مستخدم صَيد" }).take(80)
            val email = user.email?.trim().orEmpty().take(120)
            val payload = mutableMapOf<String, Any>(
                "userId" to uid,
                "displayName" to displayName,
                "referralCode" to code,
                "planStatus" to "free",
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            if (email.isNotBlank()) payload["email"] = email
            userDoc.set(payload).await()
            ensureReferralCodeDoc(code, uid)

            Result.success(
                CloudUserProfile(
                    id = uid,
                    userId = uid,
                    displayName = displayName,
                    email = email,
                    referralCode = code,
                    planStatus = "free"
                )
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, path)
            Result.failure(e)
        }
    }

    private suspend fun ensureReferralCodeDoc(code: String, uid: String) {
        if (code.length !in 6..12) return
        val ref = db.collection("referralCodes").document(code)
        val snap = runCatching { ref.get().await() }.getOrNull()
        if (snap != null && snap.exists()) return
        runCatching {
            ref.set(
                mapOf(
                    "ownerId" to uid,
                    "createdAt" to FieldValue.serverTimestamp()
                )
            ).await()
        }
    }

    fun observeUserProfile(): Flow<CloudUserProfile?> = flow {
        val uid = auth.currentUser?.uid
        if (uid.isNullOrBlank()) {
            emit(null)
            return@flow
        }
        val path = "users/$uid"
        emitAll(
            db.collection("users").document(uid)
                .snapshots()
                .map { snap ->
                    snap.toObject(
                        CloudUserProfile::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                    )
                }
                .catch { error ->
                    val fsErr = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (fsErr == null && error is CancellationException) throw error
                    if (auth.currentUser?.uid == uid) {
                        handleFirestoreError(fsErr ?: error, OperationType.GET, path)
                    }
                    throw error
                }
        )
    }

    fun observeVerifiedReferralCount(): Flow<Int> = flow {
        val uid = auth.currentUser?.uid
        if (uid.isNullOrBlank()) {
            emit(0)
            return@flow
        }
        val path = "referralRedemptions"
        emitAll(
            db.collection(path)
                .whereEqualTo("ownerId", uid)
                .snapshots()
                .map { snap -> snap.size() }
                .catch { error ->
                    val fsErr = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (fsErr == null && error is CancellationException) throw error
                    if (auth.currentUser?.uid == uid) {
                        handleFirestoreError(fsErr ?: error, OperationType.LIST, path)
                    }
                    throw error
                }
        )
    }

    /**
     * Redeems a friend's referral code ONCE per unique Google account.
     * Rules strictly block self-referrals, fake codes, and duplicate confirmations.
     */
    suspend fun redeemFriendCode(rawCode: String): Result<String> {
        val code = rawCode.trim().uppercase().filter { it.isLetterOrDigit() }
        if (code.length !in 6..12) {
            return Result.failure(IllegalArgumentException("كود الدعوة غير صحيح. تأكد من الحروف والأرقام."))
        }
        var path = "referralCodes/$code"
        return try {
            val uid = requireUserId()
            val codeSnap = db.collection("referralCodes").document(code).get().await()
            if (!codeSnap.exists()) {
                return Result.failure(IllegalArgumentException("الكود ده مش موجود. تأكد إنك كاتبه صح."))
            }
            val ownerId = codeSnap.getString("ownerId").orEmpty()
            if (ownerId.isBlank()) {
                return Result.failure(IllegalStateException("تعذّر التحقق من صاحب الكود."))
            }
            if (ownerId == uid) {
                return Result.failure(IllegalArgumentException("مينفعش تستخدم كودك الشخصي! ابعته لحد من أصحابك."))
            }

            val redemptionRef = db.collection("referralRedemptions").document(uid)
            path = redemptionRef.path
            val already = redemptionRef.get().await()
            if (already.exists()) {
                return Result.failure(IllegalStateException("انت أكّدت كود دعوة قبل كده بالفعل."))
            }

            redemptionRef.set(
                mapOf(
                    "redeemerUid" to uid,
                    "ownerId" to ownerId,
                    "code" to code,
                    "createdAt" to FieldValue.serverTimestamp()
                )
            ).await()

            runCatching {
                db.collection("users").document(uid).update(
                    mapOf(
                        "redeemedCode" to code,
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                ).await()
            }

            Result.success("تم تأكيد الدعوة بنجاح! اتحسبت لصاحبك فوراً.")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, path)
            Result.failure(e)
        }
    }

    suspend fun syncCommandRecord(record: VoiceTaskRecord): Result<Unit> {
        val uid = auth.currentUser?.uid ?: return Result.success(Unit)
        val safeId = record.id.filter { it.isLetterOrDigit() || it == '_' || it == '-' }.take(64)
            .ifBlank { return Result.success(Unit) }
        val docRef = db.collection("users").document(uid).collection("commands").document(safeId)
        return try {
            val payload = mutableMapOf<String, Any>(
                "command" to record.command.take(500),
                "summary" to record.summary.take(500),
                "succeeded" to record.succeeded,
                "usedAi" to record.usedAi,
                "durationMs" to record.durationMs.coerceIn(0L, 600_000L),
                "createdAt" to FieldValue.serverTimestamp()
            )
            if (record.fullAnswer.isNotBlank()) {
                payload["fullAnswer"] = record.fullAnswer.take(4000)
            }
            docRef.set(payload).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, docRef.path)
            Result.failure(e)
        }
    }

    fun observeCloudCommands(limit: Long = 30L): Flow<List<CloudCommandRecord>> = flow {
        val uid = auth.currentUser?.uid
        if (uid.isNullOrBlank()) {
            emit(emptyList())
            return@flow
        }
        val path = "users/$uid/commands"
        emitAll(
            db.collection("users").document(uid).collection("commands")
                .orderBy("createdAt", Query.Direction.DESCENDING)
                .limit(limit)
                .snapshots()
                .map { snap ->
                    snap.toObjects(
                        CloudCommandRecord::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                    )
                }
                .catch { error ->
                    val fsErr = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (fsErr == null && error is CancellationException) throw error
                    if (auth.currentUser?.uid == uid) {
                        handleFirestoreError(fsErr ?: error, OperationType.LIST, path)
                    }
                    throw error
                }
        )
    }
}
