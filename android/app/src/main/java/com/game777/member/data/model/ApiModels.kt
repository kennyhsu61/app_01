package com.game777.member.data.model

import com.google.gson.annotations.SerializedName

/** 後端統一回應格式 {"code":0,"message":"ok","data":{...}} */
data class ApiResponse<T>(
    val code: Int,
    val message: String,
    val data: T?
)

data class PowChallengeReq(val purpose: String, val account: String)

data class PowChallenge(
    @SerializedName("challenge_id") val challengeId: String,
    val nonce: String,
    val difficulty: Int,
    @SerializedName("expires_in") val expiresIn: Int
)

data class CredentialsReq(
    val account: String,
    val password: String,
    @SerializedName("device_id") val deviceId: String,
    @SerializedName("pow_id") val powId: String,
    @SerializedName("pow_solution") val powSolution: String
)

data class UserInfo(val id: Long, val account: String)

data class TokenPair(
    @SerializedName("access_token") val accessToken: String,
    @SerializedName("access_expires_in") val accessExpiresIn: Int,
    @SerializedName("refresh_token") val refreshToken: String,
    @SerializedName("refresh_expires_in") val refreshExpiresIn: Int,
    val user: UserInfo
)

data class RefreshReq(
    @SerializedName("refresh_token") val refreshToken: String,
    @SerializedName("device_id") val deviceId: String
)

data class BioLoginChallengeReq(
    @SerializedName("credential_id") val credentialId: String,
    @SerializedName("device_id") val deviceId: String
)

data class CredentialChallengeReq(@SerializedName("device_id") val deviceId: String)

data class BioChallenge(
    @SerializedName("challenge_id") val challengeId: String,
    val nonce: String,
    val purpose: String
)

data class BioLoginReq(
    @SerializedName("credential_id") val credentialId: String,
    @SerializedName("challenge_id") val challengeId: String,
    val signature: String,
    @SerializedName("device_id") val deviceId: String
)

data class CreateCredentialReq(
    val name: String,
    @SerializedName("public_key") val publicKey: String,
    @SerializedName("challenge_id") val challengeId: String,
    val signature: String,
    @SerializedName("device_id") val deviceId: String
)

data class Credential(
    @SerializedName("credential_id") val credentialId: String,
    val name: String,
    @SerializedName("device_id") val deviceId: String,
    @SerializedName("created_at") val createdAt: String?,
    @SerializedName("last_used_at") val lastUsedAt: String?
)

data class RenameCredentialReq(val name: String)

data class CredentialList(val max: Int, val items: List<Credential>)

data class Game(
    /** 遊戲公司代碼（目前皆為 tigame） */
    val company: String?,
    val code: String,
    @SerializedName("game_id") val gameId: Long,
    /** 1=百人遊戲 3=捕魚機遊戲 4=老虎機 Slot */
    @SerializedName("game_type") val gameType: Int,
    val name: String,
    /** 遊戲推廣圖（正方形） */
    @SerializedName("icon_url") val iconUrl: String?,
    /** 0=未上線 1=已上線（進入網址皆由後端 /launch 取得） */
    val online: Int,
    /** 畫面方向 0=自動 1=直向 2=橫向 */
    val orientation: Int
)

/** transferred：TiGame 遊戲進入時從主帳戶轉入的點數 */
data class GameLaunch(val url: String, val online: Int, val orientation: Int, val transferred: java.math.BigDecimal?)

/** 會員在遊戲平台的餘額（用 BigDecimal 避免浮點誤差） */
data class BalanceResp(val balance: java.math.BigDecimal)

// ---------- 上下分 ----------

data class WalletOptions(@SerializedName("deposit_options") val depositOptions: List<Int>)

/** 金額一律用字串傳送（最多兩位小數），避免浮點誤差 */
data class TransferReq(val amount: String)

data class TransferResp(
    @SerializedName("order_id") val orderId: String,
    val type: Int,
    val amount: java.math.BigDecimal,
    val status: Int,
    val balance: java.math.BigDecimal?
)

object OrderType { const val DEPOSIT = 2; const val WITHDRAW = 3 }
object OrderStatus { const val PENDING = 0; const val SUCCESS = 1; const val FAILED = 2; const val UNKNOWN = 3 }

data class WalletOrder(
    @SerializedName("order_id") val orderId: String,
    val type: Int,
    /** manual / lottery_bet / lottery_cancel / lottery_win / lottery_tie */
    val source: String?,
    val amount: java.math.BigDecimal,
    val status: Int,
    @SerializedName("balance_after") val balanceAfter: java.math.BigDecimal?,
    @SerializedName("created_at") val createdAt: String
)

data class WalletOrderPage(
    val items: List<WalletOrder>,
    val total: Int,
    val page: Int,
    val size: Int,
    @SerializedName("sum_deposit") val sumDeposit: java.math.BigDecimal,
    @SerializedName("sum_withdraw") val sumWithdraw: java.math.BigDecimal
)

data class GameList(val items: List<Game>)

/** 存在本機的指紋憑證（私鑰在 Android Keystore，這裡只有別名） */
data class LocalCredential(
    val credentialId: String,
    val keyAlias: String,
    val account: String,
    val name: String
)

// ---------- PIN 快速登入 ----------

data class PinStatus(
    val enabled: Boolean,
    @SerializedName("credential_id") val credentialId: String?,
    @SerializedName("fail_limit") val failLimit: Int
)

data class SetPinReq(
    @SerializedName("public_key") val publicKey: String,
    @SerializedName("challenge_id") val challengeId: String,
    val signature: String,
    val pin: String,
    @SerializedName("device_id") val deviceId: String
)

data class SetPinResp(
    @SerializedName("credential_id") val credentialId: String,
    @SerializedName("fail_limit") val failLimit: Int
)

data class PinLoginReq(
    @SerializedName("credential_id") val credentialId: String,
    @SerializedName("challenge_id") val challengeId: String,
    val signature: String,
    val pin: String,
    @SerializedName("device_id") val deviceId: String
)

/** 存在本機的 PIN 憑證（裝置金鑰在 Android Keystore，這裡只有別名；PIN 本身不存手機） */
data class LocalPin(
    val credentialId: String,
    val keyAlias: String,
    val account: String
)

// ---------- 每日彩票 ----------

/** 賠率（可有小數，例如 2.5） */
data class LotteryOdds(
    val pick1: java.math.BigDecimal, val pick2: java.math.BigDecimal, val pick3: java.math.BigDecimal,
    /** 單、雙 */
    @SerializedName("odd_even") val oddEven: java.math.BigDecimal,
    /** 單雙的「和」（3:3） */
    @SerializedName("odd_even_tie") val oddEvenTie: java.math.BigDecimal,
    /** 大、小 */
    @SerializedName("big_small") val bigSmall: java.math.BigDecimal,
    /** 大小的「和」（3:3） */
    @SerializedName("big_small_tie") val bigSmallTie: java.math.BigDecimal
)

data class LotteryDraw(
    val period: String,
    @SerializedName("draw_at") val drawAt: String,
    val numbers: List<Int>,
    @SerializedName("odd_count") val oddCount: Int,
    @SerializedName("even_count") val evenCount: Int,
    @SerializedName("big_count") val bigCount: Int,
    @SerializedName("small_count") val smallCount: Int,
    /** odd / even / tie */
    @SerializedName("odd_even") val oddEven: String,
    /** big / small / tie */
    @SerializedName("big_small") val bigSmall: String,
    /** 開獎時服務未開啟、事後補開 */
    val late: Boolean,
    @SerializedName("drawn_at") val drawnAt: String
)

data class LotteryInfo(
    val period: String,
    @SerializedName("draw_at") val drawAt: String,
    @SerializedName("close_at") val closeAt: String,
    @SerializedName("server_time") val serverTime: String,
    val open: Boolean,
    @SerializedName("min_bet") val minBet: Int,
    /** 號碼數量（1~balls） */
    val balls: Int,
    /** true：賠率含本金（中獎派彩 = 金額 x 賠率）；false：中獎派彩 = 金額 x (賠率 + 1) */
    @SerializedName("payout_includes_stake") val payoutIncludesStake: Boolean,
    @SerializedName("max_bet") val maxBet: Int,
    val odds: LotteryOdds,
    @SerializedName("last_draw") val lastDraw: LotteryDraw?
)

data class LotteryBet(
    val id: Long,
    val period: String,
    /** pick1 / pick2 / pick3 / odd_even / big_small */
    val type: String,
    /** 選號 "05,12" 或 odd / even / big / small */
    val selection: String,
    val amount: java.math.BigDecimal,
    val odds: java.math.BigDecimal,
    val status: Int,
    val payout: java.math.BigDecimal,
    @SerializedName("payout_status") val payoutStatus: Int,
    @SerializedName("created_at") val createdAt: String,
    val cancelable: Boolean,
    @SerializedName("draw_numbers") val drawNumbers: List<Int>?
)

data class PlaceBetReq(val type: String, val numbers: List<Int>?, val side: String?, val amount: String)
/** 單號多選時 bets 會有多張注單 */
data class PlaceBetResp(val bets: List<LotteryBet>?, val bet: LotteryBet, val balance: java.math.BigDecimal?)
data class CancelBetResp(val id: Long, val status: Int, val balance: java.math.BigDecimal?)
data class LotteryBetPage(val items: List<LotteryBet>, val total: Int, val page: Int, val size: Int)
data class LotteryDrawPage(val items: List<LotteryDraw>, val total: Int, val page: Int, val size: Int)

// ---------- 競速賽車 ----------

data class RaceOdds(val win: java.math.BigDecimal, val exacta: java.math.BigDecimal)
data class RaceTrack(val name: String, @SerializedName("length_m") val lengthM: Int)

data class RaceRound(
    @SerializedName("round_id") val roundId: String,
    @SerializedName("start_at") val startAt: String,
    @SerializedName("close_at") val closeAt: String,
    @SerializedName("race_at") val raceAt: String,
    @SerializedName("finish_at") val finishAt: String,
    /** 1=城市 2=沙漠 3=夜間 */
    val track: Int,
    /** 動畫用亂數種子（不影響名次） */
    val seed: Long,
    val status: Int,
    /** 名次順序的車號（起跑後才有） */
    val result: List<Int>,
    /** 依名次的完賽時間（毫秒） */
    @SerializedName("finish_ms") val finishMs: List<Long>,
    /** 服務中斷後補開 */
    val late: Boolean
)

data class RaceInfo(
    @SerializedName("server_time") val serverTime: String,
    @SerializedName("cycle_sec") val cycleSec: Int,
    @SerializedName("bet_sec") val betSec: Int,
    @SerializedName("prep_sec") val prepSec: Int,
    @SerializedName("race_sec") val raceSec: Int,
    @SerializedName("min_bet") val minBet: Int,
    @SerializedName("max_bet") val maxBet: Int,
    val odds: RaceOdds,
    val tracks: Map<String, RaceTrack>,
    val current: RaceRound?,
    val last: RaceRound?,
    @SerializedName("next_start_at") val nextStartAt: String
)

data class RaceBet(
    val id: Long,
    @SerializedName("round_id") val roundId: String,
    /** win=獨贏 exacta=連贏 */
    val type: String,
    /** win：車號；exacta：第1名-第2名 */
    val selection: String,
    val amount: java.math.BigDecimal,
    val odds: java.math.BigDecimal,
    val status: Int,
    val payout: java.math.BigDecimal,
    @SerializedName("payout_status") val payoutStatus: Int,
    @SerializedName("created_at") val createdAt: String,
    val result: List<Int>?
)

data class PlaceRaceBetReq(val type: String, val cars: List<Int>, val amount: String)
data class PlaceRaceBetResp(val bets: List<RaceBet>, val total: java.math.BigDecimal, val balance: java.math.BigDecimal?)
data class RaceRoundPage(val items: List<RaceRound>, val total: Int, val page: Int, val size: Int)
data class RaceBetPage(
    val items: List<RaceBet>, val total: Int, val page: Int, val size: Int,
    @SerializedName("sum_bet") val sumBet: java.math.BigDecimal,
    @SerializedName("sum_payout") val sumPayout: java.math.BigDecimal
)

// ---------- Keno ----------

data class KenoOdds(
    @SerializedName("big_small") val bigSmall: java.math.BigDecimal,
    @SerializedName("sum_tie") val sumTie: java.math.BigDecimal,
    @SerializedName("odd_even") val oddEven: java.math.BigDecimal,
    @SerializedName("odd_even_tie") val oddEvenTie: java.math.BigDecimal,
    @SerializedName("up_down") val upDown: java.math.BigDecimal,
    @SerializedName("up_down_tie") val upDownTie: java.math.BigDecimal,
    val `super`: java.math.BigDecimal
)

data class KenoStats(
    val sum: Int,
    /** big / small / tie */
    @SerializedName("big_small") val bigSmall: String,
    val odd: Int, val even: Int,
    /** odd / even / tie */
    @SerializedName("odd_even") val oddEven: String,
    val up: Int, val down: Int,
    /** up / down / tie */
    @SerializedName("up_down") val upDown: String,
    /** 超級號（第 20 顆） */
    val `super`: Int
)

data class KenoRound(
    @SerializedName("round_id") val roundId: String,
    @SerializedName("start_at") val startAt: String,
    @SerializedName("close_at") val closeAt: String,
    @SerializedName("done_at") val doneAt: String,
    val status: Int,
    /** 依開出順序的 20 個號碼（停止投注後才有） */
    val numbers: List<Int>,
    val stats: KenoStats?,
    val late: Boolean
)

data class KenoInfo(
    @SerializedName("server_time") val serverTime: String,
    @SerializedName("cycle_sec") val cycleSec: Int,
    @SerializedName("bet_sec") val betSec: Int,
    @SerializedName("draw_sec") val drawSec: Int,
    @SerializedName("min_bet") val minBet: Int,
    @SerializedName("max_bet") val maxBet: Int,
    /** 星數 → 中幾個 → 倍數 */
    val paytable: Map<String, Map<String, java.math.BigDecimal>>,
    val odds: KenoOdds,
    val current: KenoRound?,
    val last: KenoRound?,
    @SerializedName("next_start_at") val nextStartAt: String
)

data class KenoBet(
    val id: Long,
    @SerializedName("round_id") val roundId: String,
    /** pick / super / big_small / odd_even / up_down */
    val type: String,
    val selection: String,
    val amount: java.math.BigDecimal,
    val odds: java.math.BigDecimal,
    val paytable: String?,
    val hits: Int?,
    val status: Int,
    val payout: java.math.BigDecimal,
    @SerializedName("payout_status") val payoutStatus: Int,
    @SerializedName("created_at") val createdAt: String,
    val numbers: List<Int>?
)

data class PlaceKenoBetReq(val type: String, val numbers: List<Int>?, val side: String?, val amount: String)
data class PlaceKenoBetResp(val bets: List<KenoBet>, val total: java.math.BigDecimal, val balance: java.math.BigDecimal?)
data class KenoRoundPage(val items: List<KenoRound>, val total: Int, val page: Int, val size: Int)
data class KenoBetPage(
    val items: List<KenoBet>, val total: Int, val page: Int, val size: Int,
    @SerializedName("sum_bet") val sumBet: java.math.BigDecimal,
    @SerializedName("sum_payout") val sumPayout: java.math.BigDecimal
)

// ---------- 主帳戶 / 儲值 / 管理 ----------

data class RecallResp(val recalled: java.math.BigDecimal, val balance: java.math.BigDecimal)

data class DepositReq(val amount: String)
data class RejectReq(val reason: String)

/** 管理員加點：request_id 每次開啟確認視窗產生一個，後端同一個 request_id 只加點一次 */
data class AdminCreditReq(
    val account: String,
    val amount: String,
    val reason: String,
    @SerializedName("request_id") val requestId: String
)

data class AdminCreditResult(val id: Long, val account: String, val amount: java.math.BigDecimal, val balance: java.math.BigDecimal)

object DepositStatus { const val PENDING = 0; const val APPROVED = 1; const val REJECTED = 2; const val CANCELLED = 3 }

data class Deposit(
    val id: Long,
    /** 管理端才有 */
    val account: String?,
    val amount: java.math.BigDecimal,
    val status: Int,
    /** 拒絕原因 */
    val note: String?,
    @SerializedName("reviewer_account") val reviewerAccount: String?,
    @SerializedName("reviewed_at") val reviewedAt: String?,
    @SerializedName("created_at") val createdAt: String,
    /** 管理端才有 */
    val ip: String?
)

data class DepositPage(
    val items: List<Deposit>, val total: Int, val page: Int, val size: Int,
    @SerializedName("sum_approved") val sumApproved: java.math.BigDecimal
)

data class AdminMe(
    val account: String,
    @SerializedName("pending_count") val pendingCount: Int,
    @SerializedName("pending_amount") val pendingAmount: java.math.BigDecimal
)

// ---------- 管理後台查詢 ----------

data class AdminBet(
    val id: Long,
    val account: String,
    /** 賽車 / Keno 為期號 yyyyMMddNNNN，每日彩為 yyyyMMdd */
    val round: String,
    val type: String,
    val selection: String,
    val amount: java.math.BigDecimal,
    val odds: java.math.BigDecimal,
    val hits: Int?,
    val status: Int,
    val payout: java.math.BigDecimal,
    @SerializedName("created_at") val createdAt: String,
    val ip: String?
)

/** bet=有效投注 settled=已開獎投注 payout=派彩 profit=平台輸贏（正數平台贏） */
data class AdminBetSummary(
    val bet: java.math.BigDecimal, val settled: java.math.BigDecimal,
    val payout: java.math.BigDecimal, val profit: java.math.BigDecimal
)

data class AdminBetPage(val items: List<AdminBet>, val total: Int, val page: Int, val size: Int, val summary: AdminBetSummary)

data class ReportCell(
    val count: Int, val players: Int,
    val bet: java.math.BigDecimal, val settled: java.math.BigDecimal,
    val payout: java.math.BigDecimal, val profit: java.math.BigDecimal
)

data class ReportRow(val period: String, val games: Map<String, ReportCell>?, val total: ReportCell, val deposit: java.math.BigDecimal)

data class AdminReport(
    val unit: String, val from: String, val to: String,
    val rows: List<ReportRow>, val total: ReportCell, val deposit: java.math.BigDecimal
)

data class AdminUser(
    val id: Long,
    val account: String,
    val status: Int,
    val role: Int,
    val balance: java.math.BigDecimal,
    @SerializedName("register_ip") val registerIp: String?,
    @SerializedName("last_login_at") val lastLoginAt: String?,
    @SerializedName("last_login_ip") val lastLoginIp: String?,
    @SerializedName("created_at") val createdAt: String
)

data class AdminUserPage(val items: List<AdminUser>, val total: Int, val page: Int, val size: Int)

data class UserStatRow(val period: String, val count: Int)

data class AdminUserStats(
    val unit: String, val from: String, val to: String, val rows: List<UserStatRow>,
    @SerializedName("in_range") val inRange: Int, @SerializedName("all_players") val allPlayers: Int
)
