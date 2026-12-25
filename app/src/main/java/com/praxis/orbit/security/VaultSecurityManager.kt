package com.praxis.orbit.security

import android.app.KeyguardManager
import android.content.Context
import android.os.Build
import android.view.WindowManager
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import com.praxis.orbit.data.TaskDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Local privacy, BiometricPrompt authentication, screen-capture protection,
 * and complete local vault wipe manager for Orbit.
 */
object VaultSecurityManager {

    const val DEFAULT_RELOCK_TIMEOUT_MS = 60_000L

    fun isDeviceSecured(context: Context): Boolean {
        val km = context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager ?: return false
        return km.isDeviceSecure
    }

    fun canUseBiometricOrDeviceCredential(context: Context): Boolean {
        val manager = BiometricManager.from(context)
        val authenticators = BiometricManager.Authenticators.BIOMETRIC_STRONG or
            BiometricManager.Authenticators.BIOMETRIC_WEAK or
            BiometricManager.Authenticators.DEVICE_CREDENTIAL
        return manager.canAuthenticate(authenticators) == BiometricManager.BIOMETRIC_SUCCESS ||
            isDeviceSecured(context)
    }

    fun shouldRelockAfterBackground(
        backgroundedAtEpochMs: Long?,
        nowEpochMs: Long,
        timeoutMs: Long = DEFAULT_RELOCK_TIMEOUT_MS
    ): Boolean {
        val bgTime = backgroundedAtEpochMs ?: return false
        return (nowEpochMs - bgTime) >= timeoutMs
    }

    fun setScreenCaptureProtected(activity: FragmentActivity, protected: Boolean) {
        if (protected) {
            activity.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        } else {
            activity.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }

    fun authenticateWithBiometrics(
        activity: FragmentActivity,
        title: String = "Unlock Orbit Vault",
        subtitle: String = "Verify your identity to access your private assistant",
        onSuccess: () -> Unit,
        onError: (String) -> Unit
    ) {
        val executor = ContextCompat.getMainExecutor(activity)
        val prompt = BiometricPrompt(
            activity,
            executor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    super.onAuthenticationSucceeded(result)
                    onSuccess()
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    super.onAuthenticationError(errorCode, errString)
                    onError(errString.toString())
                }

                override fun onAuthenticationFailed() {
                    super.onAuthenticationFailed()
                    onError("Authentication not recognized. Try again.")
                }
            }
        )

        val builder = BiometricPrompt.PromptInfo.Builder()
            .setTitle(title)
            .setSubtitle(subtitle)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            builder.setAllowedAuthenticators(
                BiometricManager.Authenticators.BIOMETRIC_STRONG or
                    BiometricManager.Authenticators.BIOMETRIC_WEAK or
                    BiometricManager.Authenticators.DEVICE_CREDENTIAL
            )
        } else {
            @Suppress("DEPRECATION")
            builder.setDeviceCredentialAllowed(true)
        }

        prompt.authenticate(builder.build())
    }

    suspend fun wipeAllLocalData(context: Context) = withContext(Dispatchers.IO) {
        val safeContext = context.applicationContext
        val db = TaskDatabase.getInstance(safeContext)
        db.clearAllTables()
        TaskDatabase.closeAndResetInstance()

        val dbFile = safeContext.getDatabasePath(TaskDatabase.DATABASE_NAME)
        File(dbFile.parentFile, "${TaskDatabase.DATABASE_NAME}-wal").delete()
        File(dbFile.parentFile, "${TaskDatabase.DATABASE_NAME}-shm").delete()
        File(dbFile.parentFile, "${TaskDatabase.DATABASE_NAME}-journal").delete()
        dbFile.delete()

        File(safeContext.filesDir, "vault_media").deleteRecursively()
        File(safeContext.filesDir, "orbit_notes").deleteRecursively()
        File(safeContext.filesDir, "logs").deleteRecursively()
        File(safeContext.filesDir, "benchmarks").deleteRecursively()
        File(safeContext.filesDir, "orbit_eval.log").delete()
        File(safeContext.filesDir, "orbit_eval.prev.log").delete()
        File(safeContext.filesDir, "orbit_personal_ledger.json").delete()
        runCatching { androidx.work.WorkManager.getInstance(safeContext).cancelAllWork() }
        VaultKeyManager.destroyKeyMaterial(safeContext)
    }
}
