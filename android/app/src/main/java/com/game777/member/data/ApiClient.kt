package com.game777.member.data

import com.game777.member.i18n.*
import com.game777.member.data.model.ApiResponse
import com.game777.member.data.model.RefreshReq
import com.game777.member.data.model.TokenPair
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import okhttp3.Authenticator
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.Route
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import java.io.IOException
import java.util.concurrent.TimeUnit

/** API 錯誤：code 對應後端錯誤碼；-1 表示網路錯誤 */
class ApiException(val code: Int, override val message: String, val retryAfter: Int = 0) : Exception(message)

object ErrorCode {
    const val NETWORK = -1
    const val POW_INVALID = 40010
    const val CHALLENGE_INVALID = 40011
    const val BIOMETRIC_LIMIT = 40020
    const val ACCOUNT_LOCKED = 40301
    const val CREDENTIAL_LOCKED = 40302
    const val CREDENTIAL_INVALID = 40401
    const val INVALID_PIN = 40003
    const val PIN_WRONG = 40106
    const val INVALID_AMOUNT = 40030
    const val INSUFFICIENT_BALANCE = 40031
    const val TRANSFER_BUSY = 40901
    const val TRANSFER_REJECTED = 50201
    const val TRANSFER_UNKNOWN = 50202
    const val LOTTERY_CLOSED = 40040
    const val LOTTERY_INVALID_BET = 40041
    const val LOTTERY_NOT_CANCELABLE = 40042
    const val RACE_CLOSED = 40050
    const val RACE_INVALID_BET = 40051
    const val KENO_CLOSED = 40060
    const val KENO_INVALID_BET = 40061
    const val MAIN_INSUFFICIENT = 40032
    const val FORBIDDEN = 40310
    const val DEPOSIT_LIMIT = 40902
    const val SESSION_REVOKED = 40103
}

class ApiClient(
    baseUrl: String,
    private val tokenStore: TokenStore,
    private val deviceId: () -> String,
    private val onSessionExpired: () -> Unit
) {
    private val gson = Gson()
    private val refreshLock = Any()
    private val json = "application/json; charset=utf-8".toMediaType()
    private val refreshUrl = baseUrl.trimEnd('/') + "/api/v1/auth/refresh"

    private val baseHttp = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .build()

    /** 自動加上 Access Token（登入類 API 除外） */
    private val authInterceptor = Interceptor { chain ->
        val req = chain.request()
        val path = req.url.encodedPath
        val needsAuth = !path.contains("/api/v1/auth/") || path.endsWith("/auth/logout")
        val token = tokenStore.accessToken
        if (needsAuth && token != null) {
            chain.proceed(req.newBuilder().header("Authorization", "Bearer $token").build())
        } else chain.proceed(req)
    }

    /** 收到 401 時用 Refresh Token 換新（同步、單一執行緒，避免輪換衝突） */
    private val tokenAuthenticator = object : Authenticator {
        override fun authenticate(route: Route?, response: Response): Request? {
            val sent = response.request.header("Authorization") ?: return null
            if (response.priorResponse != null) return null
            synchronized(refreshLock) {
                val current = tokenStore.accessToken
                if (current != null && sent != "Bearer $current") {
                    return response.request.newBuilder().header("Authorization", "Bearer $current").build()
                }
                val rt = tokenStore.refreshToken ?: return null
                val pair = refreshBlocking(rt)
                if (pair == null) {
                    tokenStore.clear()
                    onSessionExpired()
                    return null
                }
                tokenStore.save(pair)
                return response.request.newBuilder().header("Authorization", "Bearer ${pair.accessToken}").build()
            }
        }
    }

    private fun refreshBlocking(refreshToken: String): TokenPair? = try {
        val body = gson.toJson(RefreshReq(refreshToken, deviceId())).toRequestBody(json)
        baseHttp.newCall(Request.Builder().url(refreshUrl).post(body).build()).execute().use { resp ->
            if (!resp.isSuccessful) return null
            val type = object : TypeToken<ApiResponse<TokenPair>>() {}.type
            gson.fromJson<ApiResponse<TokenPair>>(resp.body?.charStream(), type)?.data
        }
    } catch (e: IOException) {
        null
    }

    val service: ApiService = Retrofit.Builder()
        .baseUrl(baseUrl)
        .client(
            baseHttp.newBuilder()
                .addInterceptor(authInterceptor)
                .authenticator(tokenAuthenticator)
                .build()
        )
        .addConverterFactory(GsonConverterFactory.create(gson))
        .build()
        .create(ApiService::class.java)

    /** 執行 API 並取出 data；失敗則丟出 ApiException */
    suspend fun <T> call(block: suspend ApiService.() -> retrofit2.Response<ApiResponse<T>>): T? {
        val resp = try {
            service.block()
        } catch (e: IOException) {
            throw ApiException(ErrorCode.NETWORK, tr("無法連線到伺服器，請檢查網路"))
        }
        val body = resp.body()
        if (resp.isSuccessful && body != null && body.code == 0) return body.data
        val err = body ?: resp.errorBody()?.charStream()?.let {
            runCatching {
                gson.fromJson<ApiResponse<Map<String, Any>>>(it, object : TypeToken<ApiResponse<Map<String, Any>>>() {}.type)
            }.getOrNull()
        }
        val retry = ((err?.data as? Map<*, *>)?.get("retry_after") as? Number)?.toInt() ?: 0
        val code = err?.code ?: resp.code()
        // 登入已失效（例如管理員登入超過時效、在別處被登出）：清除登入狀態並回到登入頁
        if (code == ErrorCode.SESSION_REVOKED && tokenStore.accessToken != null) {
            tokenStore.clear()
            onSessionExpired()
        }
        throw ApiException(code, err?.message?.let { trServer(it) } ?: trf("伺服器錯誤 ({0})", resp.code()), retry)
    }

    suspend fun <T> require(block: suspend ApiService.() -> retrofit2.Response<ApiResponse<T>>): T =
        call(block) ?: throw ApiException(50000, tr("伺服器回應格式錯誤"))
}
