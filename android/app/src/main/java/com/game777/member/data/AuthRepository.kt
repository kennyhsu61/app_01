package com.game777.member.data

import com.game777.member.i18n.*
import android.content.Context
import android.security.keystore.KeyPermanentlyInvalidatedException
import androidx.fragment.app.FragmentActivity
import com.game777.member.data.model.*
import com.game777.member.security.BiometricException
import com.game777.member.security.BiometricKeys
import com.game777.member.security.PowSolver
import java.math.BigDecimal
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

/** 餘額狀態：側邊選單與遊戲清單共用 */
data class BalanceState(
    val value: BigDecimal? = null,
    val loading: Boolean = false,
    val error: String? = null,
    val updatedAt: Long = 0L
)

class AuthRepository(
    private val appContext: Context,
    private val api: ApiClient,
    private val tokens: TokenStore,
    private val device: DeviceStore
) {
    private val deviceId get() = device.deviceId

    /** 遊戲清單快取（遊戲頁用 code 取網址） */
    @Volatile var games: List<Game> = emptyList(); private set

    val currentAccount: String? get() = tokens.account

    // ---------- 帳號密碼 ----------

    suspend fun login(account: String, password: String, onStage: (String) -> Unit = {}): UserInfo =
        credentialsFlow("login", account, password, onStage) { api.require { login(it) } }

    suspend fun register(account: String, password: String, onStage: (String) -> Unit = {}): UserInfo =
        credentialsFlow("register", account, password, onStage) { api.require { register(it) } }

    private suspend fun credentialsFlow(
        purpose: String,
        account: String,
        password: String,
        onStage: (String) -> Unit,
        send: suspend (CredentialsReq) -> TokenPair
    ): UserInfo {
        val acct = account.trim().lowercase()
        // PoW 挑戰若過期就重取一次
        repeat(2) { attempt ->
            onStage(tr("安全驗證中…"))
            val ch = api.require { powChallenge(PowChallengeReq(purpose, acct)) }
            val solution = PowSolver.solve(ch.nonce, ch.difficulty)
            onStage(if (purpose == "login") tr("登入中…") else tr("建立帳號中…"))
            try {
                val pair = send(CredentialsReq(acct, password, deviceId, ch.challengeId, solution))
                tokens.save(pair)
                return pair.user
            } catch (e: ApiException) {
                if (e.code != ErrorCode.POW_INVALID || attempt == 1) throw e
            }
        }
        throw ApiException(50000, tr("未知錯誤"))
    }

    // ---------- 指紋登入 ----------

    fun localCredentials(): List<LocalCredential> = device.localCredentials()

    var rememberedAccount: String?
        get() = device.rememberedAccount
        set(v) { device.rememberedAccount = v?.trim()?.lowercase() }

    /** 不需使用者選擇：優先用輸入帳號對應的指紋，否則用最近一次使用的 */
    fun preferredCredential(account: String?): LocalCredential? {
        val all = device.localCredentials()
        val acct = account?.trim()?.lowercase().orEmpty()
        return all.lastOrNull { acct.isNotEmpty() && it.account == acct } ?: all.lastOrNull()
    }

    fun removeLocal(c: LocalCredential) {
        BiometricKeys.delete(c.keyAlias)
        device.removeLocal(c.credentialId)
    }

    suspend fun biometricLogin(activity: FragmentActivity, local: LocalCredential): UserInfo {
        val ch = try {
            api.require { bioLoginChallenge(BioLoginChallengeReq(local.credentialId, deviceId)) }
        } catch (e: ApiException) {
            if (e.code == ErrorCode.CREDENTIAL_INVALID) removeLocal(local)
            throw e
        }
        val sig = try {
            BiometricKeys.signature(local.keyAlias)
        } catch (e: KeyPermanentlyInvalidatedException) {
            removeLocal(local)
            throw ApiException(ErrorCode.CREDENTIAL_INVALID, tr("手機的指紋資料已變更，基於安全請用密碼登入後重新設定指紋"))
        } catch (e: BiometricException) {
            removeLocal(local)
            throw ApiException(ErrorCode.CREDENTIAL_INVALID, tr("本機指紋金鑰已遺失，請用密碼登入後重新設定"))
        }
        val unlocked = BiometricKeys.authenticate(activity, tr("指紋登入"), local.account, sig)
        unlocked.update("login|${ch.challengeId}|${ch.nonce}|$deviceId".toByteArray())
        val signature = BiometricKeys.b64(unlocked.sign())
        val pair = api.require { bioLogin(BioLoginReq(local.credentialId, ch.challengeId, signature, deviceId)) }
        tokens.save(pair)
        device.addLocal(local) // 移到清單最後 = 標記為最近使用
        return pair.user
    }

    // ---------- 指紋憑證管理 ----------

    suspend fun credentials(): CredentialList = api.require { credentials() }

    suspend fun addCredential(activity: FragmentActivity, name: String): Credential {
        val account = tokens.account ?: throw ApiException(40100, tr("請先登入"))
        val ch = api.require { credentialChallenge(CredentialChallengeReq(deviceId)) }
        val alias = "bio_" + UUID.randomUUID().toString().replace("-", "")
        try {
            val pub = BiometricKeys.generate(appContext, alias)
            val sig = BiometricKeys.signature(alias)
            val unlocked = BiometricKeys.authenticate(activity, tr("建立指紋登入"), tr("請使用已登錄在手機的指紋"), sig, maxFailures = 3)
            unlocked.update("register|${ch.challengeId}|${ch.nonce}|$deviceId".toByteArray())
            val cred = api.require {
                createCredential(
                    CreateCredentialReq(name, BiometricKeys.b64(pub.encoded), ch.challengeId,
                        BiometricKeys.b64(unlocked.sign()), deviceId)
                )
            }
            device.addLocal(LocalCredential(cred.credentialId, alias, account, cred.name))
            return cred
        } catch (e: Throwable) {
            BiometricKeys.delete(alias)
            throw e
        }
    }

    suspend fun renameCredential(credentialId: String, name: String) {
        api.call { renameCredential(credentialId, RenameCredentialReq(name)) }
        device.renameLocal(credentialId, name)
    }

    suspend fun deleteCredential(credentialId: String) {
        api.call { deleteCredential(credentialId) }
        device.localCredentials().firstOrNull { it.credentialId == credentialId }?.let { removeLocal(it) }
    }

    fun isThisDevice(c: Credential) = c.deviceId == deviceId &&
        device.localCredentials().any { it.credentialId == c.credentialId }

    // ---------- PIN 快速登入 ----------

    /** 不需選擇：優先用輸入帳號的 PIN，否則用最近一次使用的 */
    fun preferredPin(account: String?): LocalPin? {
        val all = device.localPins()
        val acct = account?.trim()?.lowercase().orEmpty()
        return all.lastOrNull { acct.isNotEmpty() && it.account == acct } ?: all.lastOrNull()
    }

    /** 目前登入帳號在本機的 PIN */
    fun currentPin(): LocalPin? = tokens.account?.let { a -> device.localPins().lastOrNull { it.account == a } }

    private fun removeLocalPin(p: LocalPin) {
        BiometricKeys.delete(p.keyAlias)
        device.removePin(p.credentialId)
    }

    suspend fun pinStatus(): PinStatus {
        val st = api.require { pinStatus(deviceId) }
        // 伺服器已停用（例如錯太多次）→ 同步清掉本機
        currentPin()?.let { if (!st.enabled || st.credentialId != it.credentialId) removeLocalPin(it) }
        return st
    }

    suspend fun setPin(pin: String) {
        val account = tokens.account ?: throw ApiException(40100, tr("請先登入"))
        val ch = api.require { pinChallenge(CredentialChallengeReq(deviceId)) }
        val alias = "pin_" + UUID.randomUUID().toString().replace("-", "")
        try {
            val pub = BiometricKeys.generate(appContext, alias, requireBiometric = false)
            val sig = BiometricKeys.signature(alias)
            sig.update("pin_register|${ch.challengeId}|${ch.nonce}|$deviceId".toByteArray())
            val r = api.require {
                setPin(SetPinReq(BiometricKeys.b64(pub.encoded), ch.challengeId, BiometricKeys.b64(sig.sign()), pin, deviceId))
            }
            currentPin()?.let { removeLocalPin(it) } // 舊的裝置金鑰已被伺服器取代
            device.putPin(LocalPin(r.credentialId, alias, account))
        } catch (e: Throwable) {
            BiometricKeys.delete(alias)
            throw e
        }
    }

    suspend fun disablePin() {
        val p = currentPin() ?: return
        api.call { deletePin(p.credentialId) }
        removeLocalPin(p)
    }

    suspend fun pinLogin(local: LocalPin, pin: String): UserInfo {
        try {
            val ch = api.require { pinLoginChallenge(BioLoginChallengeReq(local.credentialId, deviceId)) }
            val sig = try {
                BiometricKeys.signature(local.keyAlias)
            } catch (e: Exception) {
                throw ApiException(ErrorCode.CREDENTIAL_INVALID, tr("本機 PIN 金鑰已遺失，請用密碼登入後重新設定"))
            }
            sig.update("pin_login|${ch.challengeId}|${ch.nonce}|$deviceId".toByteArray())
            val pair = api.require {
                pinLogin(PinLoginReq(local.credentialId, ch.challengeId, BiometricKeys.b64(sig.sign()), pin, deviceId))
            }
            tokens.save(pair)
            device.putPin(local) // 標記為最近使用
            return pair.user
        } catch (e: ApiException) {
            if (e.code == ErrorCode.CREDENTIAL_INVALID) removeLocalPin(local)
            throw e
        }
    }

    // ---------- 遊戲 / 登出 ----------

    /** 遊戲清單選擇的遊戲公司（null = 全部），記在手機裡 */
    var selectedCompany: String?
        get() = device.selectedCompany
        set(v) { device.selectedCompany = v }

    suspend fun loadGames(): List<Game> = api.require { games() }.items.also { games = it }

    /** 取得進入遊戲的網址（已上線遊戲由後端向遊戲平台取得，含一次性 token，每次進入都重新取得） */
    suspend fun launchGame(code: String): GameLaunch = api.require { launchGame(code) }

    // ---------- 遊戲餘額 ----------

    private val _balance = MutableStateFlow(BalanceState())
    val balance: StateFlow<BalanceState> = _balance

    /** 向後端查詢遊戲平台餘額；查詢中重複呼叫會忽略 */
    suspend fun refreshBalance() {
        if (_balance.value.loading) return
        _balance.update { it.copy(loading = true, error = null) }
        try {
            val r = api.require { balance() }
            _balance.value = BalanceState(value = r.balance, updatedAt = System.currentTimeMillis())
        } catch (e: CancellationException) {
            _balance.update { it.copy(loading = false) }
            throw e
        } catch (e: Throwable) {
            _balance.update { it.copy(loading = false, error = (e as? ApiException)?.message ?: tr("餘額查詢失敗")) }
        }
    }

    // ---------- 上下分 ----------

    private var depositOptionsCache: List<Int>? = null

    suspend fun depositOptions(): List<Int> =
        depositOptionsCache ?: api.require { walletOptions() }.depositOptions.also { depositOptionsCache = it }

    // ---------- TiGame 轉點 / 儲值 / 管理 ----------

    /** 不隨畫面結束的工作（例如離開遊戲後把點數轉回主帳戶） */
    val appScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Main)

    /** 把 TiGame 遊戲內點數全部轉回主帳戶，並更新畫面上的點數 */
    suspend fun recallTigame(): RecallResp? {
        if (tokens.accessToken == null) return null
        val r = runCatching { api.require { recall() } }.getOrNull()
        if (r != null) _balance.value = BalanceState(value = r.balance, updatedAt = System.currentTimeMillis())
        return r
    }

    /** 離開遊戲後在背景把點數轉回（畫面已關閉也會完成） */
    fun recallAfterGame() {
        appScope.launch { recallTigame(); refreshBalance() }
    }

    suspend fun tigameBalance(): BigDecimal = api.require { tigameBalance() }.balance

    suspend fun createDeposit(amount: Int): Deposit =
        api.require { createDeposit(DepositReq(amount.toString())) }.also { trackPending(it.id) }

    // ---------- 儲值審核結果自動通知 ----------

    /** 待審核的儲值單號（審核後自動更新主帳戶點數並通知） */
    private val knownPending = mutableSetOf<Long>()
    private var pendingLoaded = false

    /** 儲值申請被審核（通過或拒絕）時發出 */
    val depositEvents = kotlinx.coroutines.flow.MutableSharedFlow<Deposit>(extraBufferCapacity = 8)

    @Synchronized private fun trackPending(id: Long) { knownPending.add(id); pendingLoaded = true }

    /**
     * 檢查待審核的儲值是否已被審核：通過 → 更新主帳戶點數並發出通知；拒絕 → 發出通知。
     * 沒有待審核的申請時不查詢伺服器。
     */
    suspend fun pollDeposits() {
        if (tokens.accessToken == null) {
            synchronized(this) { knownPending.clear(); pendingLoaded = false }
            return
        }
        if (synchronized(this) { pendingLoaded && knownPending.isEmpty() }) return
        val r = runCatching { api.require { myDeposits(null, null, 1, 20) } }.getOrNull() ?: return
        val reviewed = mutableListOf<Deposit>()
        synchronized(this) {
            if (pendingLoaded) reviewed += r.items.filter { it.id in knownPending && it.status != DepositStatus.PENDING }
            knownPending.clear()
            knownPending.addAll(r.items.filter { it.status == DepositStatus.PENDING }.map { it.id })
            pendingLoaded = true
        }
        if (reviewed.any { it.status == DepositStatus.APPROVED }) refreshBalance()
        reviewed.filter { it.status != DepositStatus.CANCELLED }.forEach { depositEvents.tryEmit(it) }
    }

    suspend fun myDeposits(status: Int?, date: String?, page: Int, size: Int = 20): DepositPage =
        api.require { myDeposits(status, date, page, size) }

    suspend fun cancelDeposit(id: Long) {
        api.call { cancelDeposit(id) }
        synchronized(this) { knownPending.remove(id) }
    }

    suspend fun adminMe(): AdminMe = api.require { adminMe() }

    suspend fun adminDeposits(status: Int?, account: String?, date: String?, page: Int, size: Int = 20): DepositPage =
        api.require { adminDeposits(status, account, date, page, size) }

    suspend fun adminBets(game: String, account: String?, date: String?, round: String?, status: Int?, page: Int, size: Int = 20): AdminBetPage =
        api.require { adminBets(game, account, date, round, status, page, size) }

    suspend fun adminReport(unit: String, from: String?, to: String?): AdminReport = api.require { adminReport(unit, from, to) }

    suspend fun adminUsers(account: String?, from: String?, to: String?, page: Int, size: Int = 20): AdminUserPage =
        api.require { adminUsers(account, from, to, page, size) }

    suspend fun adminUserStats(unit: String, from: String?, to: String?): AdminUserStats = api.require { adminUserStats(unit, from, to) }

    suspend fun approveDeposit(id: Long) { api.call { approveDeposit(id) } }

    suspend fun adminCredit(account: String, amount: String, reason: String, requestId: String): AdminCreditResult =
        api.require { adminCredit(AdminCreditReq(account, amount, reason, requestId)) }

    suspend fun rejectDeposit(id: Long, reason: String) { api.call { rejectDeposit(id, RejectReq(reason)) } }

    suspend fun walletOrders(type: Int, status: Int, from: String?, to: String?, page: Int, size: Int = 20): WalletOrderPage =
        api.require { walletOrders(type, status, from, to, page, size) }

    // ---------- 每日彩票 ----------

    suspend fun lotteryInfo(): LotteryInfo = api.require { lotteryInfo() }

    suspend fun lotteryDraws(period: String?, page: Int, size: Int = 20): LotteryDrawPage =
        api.require { lotteryDraws(period, page, size) }

    suspend fun lotteryBets(period: String?, page: Int, size: Int = 20): LotteryBetPage =
        api.require { lotteryBets(period, page, size) }

    /** 投注：後端會先從遊戲中下分扣除投注金額 */
    /** 單號可一次選多個號碼（每個號碼一注，總額一次扣除）；回傳成立的注單 */
    suspend fun placeBet(type: String, numbers: List<Int>?, side: String?, amount: Int): List<LotteryBet> =
        moneyCall({ placeBet(PlaceBetReq(type, numbers, side, amount.toString())) }) { it.balance }
            .let { it.bets ?: listOf(it.bet) }

    /** 取消投注（停止投注前）：後端會把投注金額上分退回 */
    suspend fun cancelBet(id: Long): CancelBetResp = moneyCall({ cancelBet(id) }) { it.balance }

    // ---------- 競速賽車 ----------

    suspend fun raceInfo(): RaceInfo = api.require { raceInfo() }

    suspend fun raceRounds(date: String?, roundId: String?, page: Int, size: Int = 20): RaceRoundPage =
        api.require { raceRounds(date, roundId, page, size) }

    suspend fun raceBets(date: String?, roundId: String?, type: String?, status: String?, page: Int, size: Int = 20): RaceBetPage =
        api.require { raceBets(date, roundId, type, status, page, size) }

    /** 賽車投注：獨贏可多選（每台一注）；連贏 cars = [第1名, 第2名] */
    suspend fun placeRaceBet(type: String, cars: List<Int>, amount: Int): List<RaceBet> =
        moneyCall({ placeRaceBet(PlaceRaceBetReq(type, cars, amount.toString())) }) { it.balance }.bets

    // ---------- Keno ----------

    suspend fun kenoInfo(): KenoInfo = api.require { kenoInfo() }

    suspend fun kenoRounds(date: String?, roundId: String?, page: Int, size: Int = 20): KenoRoundPage =
        api.require { kenoRounds(date, roundId, page, size) }

    suspend fun kenoBets(date: String?, roundId: String?, type: String?, status: String?, page: Int, size: Int = 20): KenoBetPage =
        api.require { kenoBets(date, roundId, type, status, page, size) }

    /** Keno 投注：pick（1~10 個號碼一注）、super（可多選，每個號碼一注）、big_small / odd_even / up_down（side） */
    suspend fun placeKenoBet(type: String, numbers: List<Int>?, side: String?, amount: Int): List<KenoBet> =
        moneyCall({ placeKenoBet(PlaceKenoBetReq(type, numbers, side, amount.toString())) }) { it.balance }.bets

    /** 會動到遊戲分數的 API：成功後更新餘額；失敗或結果不明也重新查一次餘額 */
    private suspend fun <T> moneyCall(
        block: suspend ApiService.() -> retrofit2.Response<ApiResponse<T>>,
        balanceOf: (T) -> BigDecimal?
    ): T {
        try {
            val r = api.require(block)
            val b = balanceOf(r)
            if (b != null) _balance.value = BalanceState(value = b, updatedAt = System.currentTimeMillis()) else refreshBalance()
            return r
        } catch (e: ApiException) {
            if (e.code >= 50000 || e.code == ErrorCode.NETWORK) refreshBalance()
            throw e
        }
    }

    suspend fun logout() {
        runCatching { api.call { logout() } }
        tokens.clear()
        _balance.value = BalanceState()
        depositOptionsCache = null
        synchronized(this) { knownPending.clear(); pendingLoaded = false }
    }
}
