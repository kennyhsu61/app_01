package com.game777.member

import android.app.Application
import com.game777.member.data.ApiClient
import com.game777.member.data.AuthRepository
import com.game777.member.data.DeviceStore
import com.game777.member.data.TokenStore
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow

class App : Application() {
    lateinit var repo: AuthRepository
        private set

    /** Refresh Token 也失效時發出，UI 收到後導回登入頁 */
    val sessionExpired = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    override fun onCreate() {
        super.onCreate()
        com.game777.member.i18n.Lang.init(this)
        val tokens = TokenStore(this)
        val device = DeviceStore(this)
        val api = ApiClient(BuildConfig.API_BASE_URL, tokens, { device.deviceId }) { sessionExpired.tryEmit(Unit) }
        repo = AuthRepository(this, api, tokens, device)
    }
}
