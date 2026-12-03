package com.game777.member.data

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.game777.member.data.model.LocalCredential
import com.game777.member.data.model.LocalPin
import com.game777.member.data.model.TokenPair
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import java.util.UUID

/** Token 以 AES-256-GCM 加密存放（金鑰在 Android Keystore） */
class TokenStore(context: Context) {
    private val prefs: SharedPreferences = run {
        val key = MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
        EncryptedSharedPreferences.create(
            context, "secure_tokens", key,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    }

    @Volatile var accessToken: String? = prefs.getString("access", null); private set
    @Volatile var refreshToken: String? = prefs.getString("refresh", null); private set
    @Volatile var account: String? = prefs.getString("account", null); private set

    val lastAccount: String? get() = prefs.getString("last_account", null)

    @Synchronized
    fun save(p: TokenPair) {
        accessToken = p.accessToken
        refreshToken = p.refreshToken
        account = p.user.account
        prefs.edit()
            .putString("access", p.accessToken)
            .putString("refresh", p.refreshToken)
            .putString("account", p.user.account)
            .putString("last_account", p.user.account)
            .apply()
    }

    @Synchronized
    fun clear() {
        accessToken = null
        refreshToken = null
        account = null
        prefs.edit().remove("access").remove("refresh").remove("account").apply()
    }
}

/** 裝置 ID（隨機 UUID，非硬體識別碼）與本機指紋憑證清單 */
class DeviceStore(context: Context) {
    private val prefs = context.getSharedPreferences("device", Context.MODE_PRIVATE)
    private val gson = Gson()

    val deviceId: String = prefs.getString("device_id", null) ?: UUID.randomUUID().toString().also {
        prefs.edit().putString("device_id", it).apply()
    }

    /** 「記住我」的帳號（null 表示不記住） */
    var rememberedAccount: String?
        get() = prefs.getString("remember_account", null)
        set(v) = prefs.edit().apply { if (v == null) remove("remember_account") else putString("remember_account", v) }.apply()

    /** 遊戲清單選擇的遊戲公司（null = 全部公司） */
    var selectedCompany: String?
        get() = prefs.getString("selected_company", null)
        set(v) = prefs.edit().apply { if (v == null) remove("selected_company") else putString("selected_company", v) }.apply()

    /** 清單依「最近使用」排序，最後一筆為最近使用 */
    @Synchronized
    fun localCredentials(): List<LocalCredential> {
        val json = prefs.getString("local_creds", null) ?: return emptyList()
        return runCatching {
            gson.fromJson<List<LocalCredential>>(json, object : TypeToken<List<LocalCredential>>() {}.type)
        }.getOrNull().orEmpty()
    }

    @Synchronized
    fun addLocal(c: LocalCredential) = write(localCredentials().filter { it.credentialId != c.credentialId } + c)

    @Synchronized
    fun renameLocal(credentialId: String, name: String) =
        write(localCredentials().map { if (it.credentialId == credentialId) it.copy(name = name) else it })

    @Synchronized
    fun removeLocal(credentialId: String) = write(localCredentials().filter { it.credentialId != credentialId })

    private fun write(list: List<LocalCredential>) {
        prefs.edit().putString("local_creds", gson.toJson(list)).apply()
    }

    /** 本機 PIN 憑證（每個帳號一組），最後一筆為最近使用 */
    @Synchronized
    fun localPins(): List<LocalPin> {
        val json = prefs.getString("local_pins", null) ?: return emptyList()
        return runCatching {
            gson.fromJson<List<LocalPin>>(json, object : TypeToken<List<LocalPin>>() {}.type)
        }.getOrNull().orEmpty()
    }

    @Synchronized
    fun putPin(p: LocalPin) =
        writePins(localPins().filter { it.account != p.account && it.credentialId != p.credentialId } + p)

    @Synchronized
    fun removePin(credentialId: String) = writePins(localPins().filter { it.credentialId != credentialId })

    private fun writePins(list: List<LocalPin>) {
        prefs.edit().putString("local_pins", gson.toJson(list)).apply()
    }
}
