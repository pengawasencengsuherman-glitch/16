package com.example.firebase

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.util.Log
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccountCircle
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.GetCredentialResponse
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.exceptions.NoCredentialException
import com.example.R
import com.example.ui.theme.BullionGold
import com.example.ui.theme.VoidObsidian
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.android.libraries.identity.googleid.GoogleIdTokenParsingException
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.GoogleAuthProvider
import com.google.firebase.auth.auth
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext

private const val TAG = "AuthManager"

tailrec fun Context?.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

data class AuthAccountInfo(
    val uid: String,
    val displayName: String,
    val email: String
)

fun FirebaseUser.toAccountInfo(): AuthAccountInfo = AuthAccountInfo(
    uid = uid,
    displayName = displayName?.takeIf { it.isNotBlank() }
        ?: email?.substringBefore("@")
        ?: "Operator Zuhri",
    email = email.orEmpty()
)

class AuthManager(private val appContext: Context) {

    private val credentialManager: CredentialManager by lazy {
        CredentialManager.create(appContext)
    }

    private fun webClientIdOrNull(): String? {
        val resId = appContext.resources.getIdentifier("default_web_client_id", "string", appContext.packageName)
        if (resId == 0) return null
        return appContext.getString(resId).takeIf { it.isNotBlank() }
    }

    suspend fun attemptAutoSignIn(activity: Activity): Result<AuthAccountInfo?> {
        return try {
            if (Firebase.auth.currentUser != null) {
                return Result.success(Firebase.auth.currentUser?.toAccountInfo())
            }
            val webClientId = webClientIdOrNull()
                ?: return Result.success(null)
            val googleIdOption = GetGoogleIdOption.Builder()
                .setServerClientId(webClientId)
                .setFilterByAuthorizedAccounts(true)
                .setAutoSelectEnabled(true)
                .build()
            val request = GetCredentialRequest.Builder()
                .addCredentialOption(googleIdOption)
                .build()
            val response = credentialManager.getCredential(activity, request)
            val account = exchangeCredentialForFirebaseUser(response)
            Result.success(account)
        } catch (e: CancellationException) {
            throw e
        } catch (_: NoCredentialException) {
            Result.success(null)
        } catch (e: GetCredentialCancellationException) {
            Log.w(TAG, "Auto sign-in cancelled by user", e)
            Result.success(null)
        } catch (t: Throwable) {
            Log.w(TAG, "Silent auto sign-in unavailable", t)
            Result.success(null)
        }
    }

    suspend fun signInWithGoogle(activity: Activity): Result<AuthAccountInfo> {
        val webClientId = webClientIdOrNull()
            ?: return Result.failure(
                IllegalStateException("Konfigurasi Google Sign-In (default_web_client_id) belum tersedia.")
            )
        return try {
            val signInOption = GetSignInWithGoogleOption.Builder(webClientId).build()
            val request = GetCredentialRequest.Builder()
                .addCredentialOption(signInOption)
                .build()
            val response = credentialManager.getCredential(activity, request)
            val account = exchangeCredentialForFirebaseUser(response)
            Result.success(account)
        } catch (e: CancellationException) {
            throw e
        } catch (e: GetCredentialCancellationException) {
            Log.w(TAG, "Interactive Google sign-in cancelled", e)
            Result.failure(Exception("Masuk dengan Google dibatalkan."))
        } catch (e: NoCredentialException) {
            Log.w(TAG, "No Google account available on device", e)
            Result.failure(Exception("Tidak ada akun Google aktif di perangkat ini."))
        } catch (e: GetCredentialException) {
            Log.e(TAG, "Credential Manager error during Google sign-in", e)
            Result.failure(Exception("Gagal autentikasi Google: ${e.message ?: e::class.java.simpleName}"))
        } catch (e: GoogleIdTokenParsingException) {
            Log.e(TAG, "Invalid Google ID token received", e)
            Result.failure(Exception("Token Google tidak valid. Silakan coba lagi."))
        } catch (e: Exception) {
            Log.e(TAG, "Unexpected sign-in error", e)
            Result.failure(Exception("Gagal masuk: ${e.message ?: e::class.java.simpleName}"))
        }
    }

    private suspend fun exchangeCredentialForFirebaseUser(response: GetCredentialResponse): AuthAccountInfo {
        val credential = response.credential
        if (credential !is CustomCredential ||
            credential.type != GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL
        ) {
            throw IllegalStateException("Jenis kredensial bukan Google ID Token.")
        }
        val googleIdToken = GoogleIdTokenCredential.createFrom(credential.data).idToken
        val firebaseCred = GoogleAuthProvider.getCredential(googleIdToken, null)
        val authResult = Firebase.auth.signInWithCredential(firebaseCred).await()
        val user = authResult.user
            ?: throw IllegalStateException("Firebase Auth tidak mengembalikan pengguna.")
        return user.toAccountInfo()
    }

    suspend fun signOut(): Result<Unit> = withContext(NonCancellable) {
        try {
            runCatching {
                credentialManager.clearCredentialState(ClearCredentialStateRequest())
            }.onFailure { e ->
                Log.w(TAG, "clearCredentialState failed during sign-out", e)
            }
            Firebase.auth.signOut()
            Result.success(Unit)
        } catch (e: Exception) {
            Log.e(TAG, "Sign-out failed", e)
            Result.failure(e)
        }
    }
}

@Composable
fun GoogleSignInButton(
    isLoading: Boolean,
    label: String = "Masuk dengan Google",
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Button(
        onClick = onClick,
        enabled = !isLoading,
        colors = ButtonDefaults.buttonColors(
            containerColor = BullionGold,
            contentColor = VoidObsidian
        ),
        border = BorderStroke(1.dp, BullionGold.copy(alpha = 0.8f)),
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .testTag("google_sign_in_button")
    ) {
        if (isLoading) {
            CircularProgressIndicator(
                modifier = Modifier.size(18.dp),
                color = VoidObsidian,
                strokeWidth = 2.dp
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = "Menghubungkan...",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold
            )
        } else {
            Icon(
                imageVector = Icons.Rounded.AccountCircle,
                contentDescription = null,
                modifier = Modifier.size(20.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold
            )
        }
    }
}
