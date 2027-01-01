package com.game777.member.data

import com.game777.member.data.model.*
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.DELETE
import retrofit2.http.GET
import retrofit2.http.PATCH
import retrofit2.http.POST
import retrofit2.http.PUT
import retrofit2.http.Path
import retrofit2.http.Query

interface ApiService {
    @POST("api/v1/auth/pow-challenge")
    suspend fun powChallenge(@Body req: PowChallengeReq): Response<ApiResponse<PowChallenge>>

    @POST("api/v1/auth/register")
    suspend fun register(@Body req: CredentialsReq): Response<ApiResponse<TokenPair>>

    @POST("api/v1/auth/login")
    suspend fun login(@Body req: CredentialsReq): Response<ApiResponse<TokenPair>>

    @POST("api/v1/auth/biometric/challenge")
    suspend fun bioLoginChallenge(@Body req: BioLoginChallengeReq): Response<ApiResponse<BioChallenge>>

    @POST("api/v1/auth/biometric/login")
    suspend fun bioLogin(@Body req: BioLoginReq): Response<ApiResponse<TokenPair>>

    @POST("api/v1/auth/logout")
    suspend fun logout(): Response<ApiResponse<Any>>

    @GET("api/v1/biometric/credentials")
    suspend fun credentials(): Response<ApiResponse<CredentialList>>

    @POST("api/v1/biometric/credentials/challenge")
    suspend fun credentialChallenge(@Body req: CredentialChallengeReq): Response<ApiResponse<BioChallenge>>

    @POST("api/v1/biometric/credentials")
    suspend fun createCredential(@Body req: CreateCredentialReq): Response<ApiResponse<Credential>>

    @PATCH("api/v1/biometric/credentials/{id}")
    suspend fun renameCredential(@Path("id") id: String, @Body req: RenameCredentialReq): Response<ApiResponse<Any>>

    @DELETE("api/v1/biometric/credentials/{id}")
    suspend fun deleteCredential(@Path("id") id: String): Response<ApiResponse<Any>>

    @POST("api/v1/auth/pin/challenge")
    suspend fun pinLoginChallenge(@Body req: BioLoginChallengeReq): Response<ApiResponse<BioChallenge>>

    @POST("api/v1/auth/pin/login")
    suspend fun pinLogin(@Body req: PinLoginReq): Response<ApiResponse<TokenPair>>

    @GET("api/v1/pin")
    suspend fun pinStatus(@Query("device_id") deviceId: String): Response<ApiResponse<PinStatus>>

    @POST("api/v1/pin/challenge")
    suspend fun pinChallenge(@Body req: CredentialChallengeReq): Response<ApiResponse<BioChallenge>>

    @PUT("api/v1/pin")
    suspend fun setPin(@Body req: SetPinReq): Response<ApiResponse<SetPinResp>>

    @DELETE("api/v1/pin/{id}")
    suspend fun deletePin(@Path("id") id: String): Response<ApiResponse<Any>>

    @GET("api/v1/games")
    suspend fun games(): Response<ApiResponse<GameList>>

    @GET("api/v1/wallet/balance")
    suspend fun balance(): Response<ApiResponse<BalanceResp>>

    @GET("api/v1/wallet/options")
    suspend fun walletOptions(): Response<ApiResponse<WalletOptions>>

    /** TiGame 內點數全部轉回主帳戶 */
    @POST("api/v1/wallet/recall")
    suspend fun recall(): Response<ApiResponse<RecallResp>>

    /** TiGame 遊戲內點數 */
    @GET("api/v1/wallet/tigame")
    suspend fun tigameBalance(): Response<ApiResponse<BalanceResp>>

    @POST("api/v1/deposits")
    suspend fun createDeposit(@Body req: DepositReq): Response<ApiResponse<Deposit>>

    @GET("api/v1/deposits")
    suspend fun myDeposits(
        @Query("status") status: Int?, @Query("date") date: String?, @Query("page") page: Int, @Query("size") size: Int
    ): Response<ApiResponse<DepositPage>>

    @POST("api/v1/deposits/{id}/cancel")
    suspend fun cancelDeposit(@Path("id") id: Long): Response<ApiResponse<Any>>

    // ---- 管理 APP ----
    @GET("api/v1/admin/me")
    suspend fun adminMe(): Response<ApiResponse<AdminMe>>

    @GET("api/v1/admin/deposits")
    suspend fun adminDeposits(
        @Query("status") status: Int?, @Query("account") account: String?, @Query("date") date: String?,
        @Query("page") page: Int, @Query("size") size: Int
    ): Response<ApiResponse<DepositPage>>

    @GET("api/v1/admin/bets")
    suspend fun adminBets(
        @Query("game") game: String, @Query("account") account: String?, @Query("date") date: String?,
        @Query("round") round: String?, @Query("status") status: Int?, @Query("page") page: Int, @Query("size") size: Int
    ): Response<ApiResponse<AdminBetPage>>

    @GET("api/v1/admin/report")
    suspend fun adminReport(@Query("unit") unit: String, @Query("from") from: String?, @Query("to") to: String?): Response<ApiResponse<AdminReport>>

    @GET("api/v1/admin/users")
    suspend fun adminUsers(
        @Query("account") account: String?, @Query("from") from: String?, @Query("to") to: String?,
        @Query("page") page: Int, @Query("size") size: Int
    ): Response<ApiResponse<AdminUserPage>>

    @GET("api/v1/admin/user-stats")
    suspend fun adminUserStats(@Query("unit") unit: String, @Query("from") from: String?, @Query("to") to: String?): Response<ApiResponse<AdminUserStats>>

    @POST("api/v1/admin/deposits/{id}/approve")
    suspend fun approveDeposit(@Path("id") id: Long): Response<ApiResponse<Any>>

    @POST("api/v1/admin/credit")
    suspend fun adminCredit(@Body req: AdminCreditReq): Response<ApiResponse<AdminCreditResult>>

    @POST("api/v1/admin/deposits/{id}/reject")
    suspend fun rejectDeposit(@Path("id") id: Long, @Body req: RejectReq): Response<ApiResponse<Any>>

    /** type 0=全部 2=上分 3=下分；status -1=全部；from/to = yyyy-MM-dd（台灣日期，含當天） */
    @GET("api/v1/wallet/orders")
    suspend fun walletOrders(
        @Query("type") type: Int,
        @Query("status") status: Int,
        @Query("from") from: String?,
        @Query("to") to: String?,
        @Query("page") page: Int,
        @Query("size") size: Int
    ): Response<ApiResponse<WalletOrderPage>>

    @GET("api/v1/lottery/info")
    suspend fun lotteryInfo(): Response<ApiResponse<LotteryInfo>>

    @GET("api/v1/lottery/draws")
    suspend fun lotteryDraws(@Query("period") period: String?, @Query("page") page: Int, @Query("size") size: Int): Response<ApiResponse<LotteryDrawPage>>

    @GET("api/v1/lottery/bets")
    suspend fun lotteryBets(@Query("period") period: String?, @Query("page") page: Int, @Query("size") size: Int): Response<ApiResponse<LotteryBetPage>>

    @POST("api/v1/lottery/bets")
    suspend fun placeBet(@Body req: PlaceBetReq): Response<ApiResponse<PlaceBetResp>>

    @POST("api/v1/lottery/bets/{id}/cancel")
    suspend fun cancelBet(@Path("id") id: Long): Response<ApiResponse<CancelBetResp>>

    @GET("api/v1/race/info")
    suspend fun raceInfo(): Response<ApiResponse<RaceInfo>>

    @GET("api/v1/race/rounds")
    suspend fun raceRounds(
        @Query("date") date: String?, @Query("round_id") roundId: String?,
        @Query("page") page: Int, @Query("size") size: Int
    ): Response<ApiResponse<RaceRoundPage>>

    @GET("api/v1/race/bets")
    suspend fun raceBets(
        @Query("date") date: String?, @Query("round_id") roundId: String?, @Query("type") type: String?,
        @Query("status") status: String?, @Query("page") page: Int, @Query("size") size: Int
    ): Response<ApiResponse<RaceBetPage>>

    @POST("api/v1/race/bets")
    suspend fun placeRaceBet(@Body req: PlaceRaceBetReq): Response<ApiResponse<PlaceRaceBetResp>>

    @GET("api/v1/keno/info")
    suspend fun kenoInfo(): Response<ApiResponse<KenoInfo>>

    @GET("api/v1/keno/rounds")
    suspend fun kenoRounds(
        @Query("date") date: String?, @Query("round_id") roundId: String?,
        @Query("page") page: Int, @Query("size") size: Int
    ): Response<ApiResponse<KenoRoundPage>>

    @GET("api/v1/keno/bets")
    suspend fun kenoBets(
        @Query("date") date: String?, @Query("round_id") roundId: String?, @Query("type") type: String?,
        @Query("status") status: String?, @Query("page") page: Int, @Query("size") size: Int
    ): Response<ApiResponse<KenoBetPage>>

    @POST("api/v1/keno/bets")
    suspend fun placeKenoBet(@Body req: PlaceKenoBetReq): Response<ApiResponse<PlaceKenoBetResp>>

    @POST("api/v1/games/{code}/launch")
    suspend fun launchGame(@Path("code") code: String): Response<ApiResponse<GameLaunch>>
}
