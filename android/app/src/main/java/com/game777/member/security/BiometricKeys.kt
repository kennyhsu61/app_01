package com.game777.member.security

import com.game777.member.i18n.*
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.security.keystore.StrongBoxUnavailableException
import android.util.Base64
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_STRONG
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import kotlinx.coroutines.suspendCancellableCoroutine
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.PublicKey
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class BiometricException(val errorCode: Int, message: String) : Exception(message)

/**
 * Android Keystore EC P-256 金鑰：
 *  - 私鑰在安全硬體（TEE / StrongBox）內，無法匯出
 *  - 每次簽章都必須通過「強度指紋驗證」
 *  - 手機新增/刪除指紋時金鑰自動失效（防止他人加入自己的指紋後冒用）
 */
object BiometricKeys {
    private const val KEYSTORE = "AndroidKeyStore"

    /**
     * @param requireBiometric false = PIN 用的裝置金鑰（不需指紋即可簽章，也不會因手機新增指紋而失效）
     */
    fun generate(context: Context, alias: String, requireBiometric: Boolean = true): PublicKey {
        val strongBox = Build.VERSION.SDK_INT >= 28 &&
            context.packageManager.hasSystemFeature(PackageManager.FEATURE_STRONGBOX_KEYSTORE)
        return try {
            generateInternal(alias, strongBox, requireBiometric)
        } catch (e: Exception) {
            if (strongBox && (e is StrongBoxUnavailableException || e.cause is StrongBoxUnavailableException)) {
                generateInternal(alias, false, requireBiometric)
            } else throw e
        }
    }

    private fun generateInternal(alias: String, strongBox: Boolean, requireBiometric: Boolean): PublicKey {
        val b = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN)
            .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
            .setDigests(KeyProperties.DIGEST_SHA256)
        if (requireBiometric) {
            b.setUserAuthenticationRequired(true).setInvalidatedByBiometricEnrollment(true)
            if (Build.VERSION.SDK_INT >= 30) {
                b.setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG)
            }
        }
        if (Build.VERSION.SDK_INT >= 28 && strongBox) b.setIsStrongBoxBacked(true)
        val kpg = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, KEYSTORE)
        kpg.initialize(b.build())
        return kpg.generateKeyPair().public
    }

    /** 取得已初始化的 Signature；金鑰失效時丟 KeyPermanentlyInvalidatedException */
    fun signature(alias: String): Signature {
        val ks = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        val key = ks.getKey(alias, null) as? PrivateKey
            ?: throw BiometricException(-100, tr("找不到本機指紋金鑰"))
        return Signature.getInstance("SHA256withECDSA").apply { initSign(key) }
    }

    fun delete(alias: String) {
        runCatching { KeyStore.getInstance(KEYSTORE).apply { load(null) }.deleteEntry(alias) }
    }

    fun b64(bytes: ByteArray): String = Base64.encodeToString(bytes, Base64.NO_WRAP)

    /** 回傳 null 表示可用，否則為無法使用的原因 */
    fun unavailableReason(context: Context): String? =
        when (BiometricManager.from(context).canAuthenticate(BIOMETRIC_STRONG)) {
            BiometricManager.BIOMETRIC_SUCCESS -> null
            BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE -> tr("此裝置不支援指紋辨識")
            BiometricManager.BIOMETRIC_ERROR_HW_UNAVAILABLE -> tr("指紋辨識暫時無法使用")
            BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED -> tr("手機尚未登錄指紋，請先到系統設定新增指紋")
            BiometricManager.BIOMETRIC_ERROR_SECURITY_UPDATE_REQUIRED -> tr("需要系統安全性更新才能使用指紋")
            else -> tr("此裝置無法使用強度足夠的指紋辨識")
        }

    /** 跳出系統指紋驗證視窗，成功後回傳已解鎖的 Signature */
    const val ERROR_TOO_MANY_FAILS = -200

    /**
     * @param maxFailures 不為 null 時，指紋不符達此次數就主動關閉視窗並丟出 ERROR_TOO_MANY_FAILS
     *                    （在系統鎖定前先停下來，避免整支手機的指紋辨識被鎖）
     */
    suspend fun authenticate(
        activity: FragmentActivity,
        title: String,
        subtitle: String,
        signature: Signature,
        maxFailures: Int? = null
    ): Signature = suspendCancellableCoroutine { cont ->
        var failures = 0
        lateinit var prompt: BiometricPrompt
        prompt = BiometricPrompt(activity, ContextCompat.getMainExecutor(activity),
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationFailed() {
                    failures++
                    if (maxFailures != null && failures >= maxFailures && cont.isActive) {
                        cont.resumeWithException(BiometricException(ERROR_TOO_MANY_FAILS, trf("指紋驗證失敗 {0} 次", failures)))
                        prompt.cancelAuthentication()
                    }
                }

                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    val s = result.cryptoObject?.signature
                    if (!cont.isActive) return
                    if (s != null) cont.resume(s)
                    else cont.resumeWithException(BiometricException(-101, tr("指紋驗證未回傳金鑰")))
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    if (cont.isActive) cont.resumeWithException(BiometricException(errorCode, errString.toString()))
                }
            })
        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle(title)
            .setSubtitle(subtitle)
            .setNegativeButtonText(tr("取消"))
            .setAllowedAuthenticators(BIOMETRIC_STRONG)
            .setConfirmationRequired(false)
            .build()
        prompt.authenticate(info, BiometricPrompt.CryptoObject(signature))
        cont.invokeOnCancellation { prompt.cancelAuthentication() }
    }

    /** 開啟手機系統的「新增指紋」頁面（APP 無法自行錄製指紋） */
    fun openSystemEnroll(context: Context) {
        val intent = when {
            Build.VERSION.SDK_INT >= 30 -> Intent(Settings.ACTION_BIOMETRIC_ENROLL)
                .putExtra(Settings.EXTRA_BIOMETRIC_AUTHENTICATORS_ALLOWED, BIOMETRIC_STRONG)
            Build.VERSION.SDK_INT >= 28 -> @Suppress("DEPRECATION") Intent(Settings.ACTION_FINGERPRINT_ENROLL)
            else -> Intent(Settings.ACTION_SECURITY_SETTINGS)
        }.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(intent) }.onFailure {
            context.startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    /** 新增指紋時是否該顯示「正確新增方式」說明 */
    fun needsEnrollGuide(e: Throwable) = e is BiometricException && (
        e.errorCode == ERROR_TOO_MANY_FAILS ||
            e.errorCode == BiometricPrompt.ERROR_LOCKOUT ||
            e.errorCode == BiometricPrompt.ERROR_LOCKOUT_PERMANENT)

    fun isUserCancel(e: BiometricException) = e.errorCode == BiometricPrompt.ERROR_NEGATIVE_BUTTON ||
        e.errorCode == BiometricPrompt.ERROR_USER_CANCELED || e.errorCode == BiometricPrompt.ERROR_CANCELED
}
