package com.game777.member

import com.game777.member.i18n.*
import android.view.WindowManager
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.game777.member.data.ApiException
import com.game777.member.data.ErrorCode
import com.game777.member.data.model.Deposit
import com.game777.member.ui.*
import kotlinx.coroutines.launch
import java.text.DecimalFormat

// ======================================================================
// 管理 APP：審核儲值申請、查詢儲值紀錄、開獎紀錄、注單與平台輸贏、玩家資料與新增統計。
// 只有管理員帳號可使用（登入後向伺服器確認角色；每個管理 API 伺服器也會再檢查）。
// 只能用帳號密碼或指紋登入（不提供註冊與 PIN）；全程禁止截圖與錄影。
// ======================================================================

private object AdminRoutes {
    const val LOGIN = "login"
    const val PENDING = "pending"
    const val HISTORY = "history"
    const val BIO_SETUP = "bio_setup"
    const val REPORT = "report"
    const val BETS = "bets"
    const val RACE_HISTORY = "race_history"
    const val KENO_HISTORY = "keno_history"
    const val LOTTERY_DRAWS = "lottery_draws"
    const val USERS = "users"
    const val USER_STATS = "user_stats"
}

private val ADMIN_SECTIONS = listOf(
    MainSection.AdminPending, MainSection.AdminDeposits,
    MainSection.AdminReport, MainSection.AdminBets,
    MainSection.RaceHistory, MainSection.KenoHistory, MainSection.LotteryDraws,
    MainSection.AdminUsers, MainSection.AdminUserStats,
    MainSection.Fingerprint
)
private val adminWhole = DecimalFormat("#,##0")

@Composable
fun AppNav() {
    val nav = rememberNavController()
    val repo = appRepo()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val app = context.applicationContext as App
    var notice by remember { mutableStateOf<String?>(null) }

    // 禁止截圖、錄影與最近使用畫面的預覽
    DisposableEffect(Unit) {
        val w = context.findActivity().window
        w.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        onDispose { }
    }

    fun toLogin() = nav.navigate(AdminRoutes.LOGIN) { popUpTo(nav.graph.id) { inclusive = true } }
    fun toPending() = nav.navigate(AdminRoutes.PENDING) { popUpTo(nav.graph.id) { inclusive = true } }
    val logout: () -> Unit = { scope.launch { repo.logout(); toLogin() } }
    val navigate: (MainSection) -> Unit = { s ->
        when (s) {
            MainSection.AdminPending -> toPending()
            MainSection.AdminDeposits -> nav.navigate(AdminRoutes.HISTORY) { launchSingleTop = true }
            MainSection.Fingerprint -> nav.navigate(AdminRoutes.BIO_SETUP) { launchSingleTop = true }
            MainSection.AdminReport -> nav.navigate(AdminRoutes.REPORT) { launchSingleTop = true }
            MainSection.AdminBets -> nav.navigate(AdminRoutes.BETS) { launchSingleTop = true }
            MainSection.RaceHistory -> nav.navigate(AdminRoutes.RACE_HISTORY) { launchSingleTop = true }
            MainSection.KenoHistory -> nav.navigate(AdminRoutes.KENO_HISTORY) { launchSingleTop = true }
            MainSection.LotteryDraws -> nav.navigate(AdminRoutes.LOTTERY_DRAWS) { launchSingleTop = true }
            MainSection.AdminUsers -> nav.navigate(AdminRoutes.USERS) { launchSingleTop = true }
            MainSection.AdminUserStats -> nav.navigate(AdminRoutes.USER_STATS) { launchSingleTop = true }
            else -> {}
        }
    }

    // 登入成功後確認是管理員，否則登出
    val verifyAdmin: () -> Unit = {
        scope.launch {
            try {
                repo.adminMe()
                notice = null
                toPending()
            } catch (e: Throwable) {
                notice = if (e is ApiException && e.code == ErrorCode.FORBIDDEN) tr("此帳號沒有管理權限") else (friendlyError(e) ?: tr("無法確認管理權限"))
                repo.logout()
                toLogin()
            }
        }
    }

    LaunchedEffect(Unit) { app.sessionExpired.collect { toLogin() } }

    CompositionLocalProvider(LocalMainSections provides ADMIN_SECTIONS, LocalShowBalance provides false) {
        NavHost(nav, startDestination = AdminRoutes.LOGIN) {
            composable(AdminRoutes.LOGIN) {
                LoginScreen(
                    onLoggedIn = verifyAdmin, onRegister = {},
                    allowRegister = false, allowPin = false, title = tr("管理後台"), notice = notice
                )
            }
            composable(AdminRoutes.PENDING) { AdminDepositScreen(MainSection.AdminPending, pendingOnly = true, navigate, logout) }
            composable(AdminRoutes.HISTORY) { AdminDepositScreen(MainSection.AdminDeposits, pendingOnly = false, navigate, logout) }
            composable(AdminRoutes.REPORT) { AdminReportScreen(navigate, logout) }
            composable(AdminRoutes.BETS) { AdminBetsScreen(navigate, logout) }
            composable(AdminRoutes.RACE_HISTORY) { RaceHistoryScreen(onNavigate = navigate, onLogout = logout) }
            composable(AdminRoutes.KENO_HISTORY) { KenoHistoryScreen(onNavigate = navigate, onLogout = logout) }
            composable(AdminRoutes.LOTTERY_DRAWS) { LotteryDrawsScreen(onNavigate = navigate, onLogout = logout) }
            composable(AdminRoutes.USERS) { AdminUsersScreen(navigate, logout) }
            composable(AdminRoutes.USER_STATS) { AdminUserStatsScreen(navigate, logout) }
            composable(AdminRoutes.BIO_SETUP) {
                BiometricSetupScreen(first = false, onDone = ::toPending, onNavigate = navigate, onLogout = logout)
            }
        }
    }
}

/** 儲值申請清單（待審核 / 全部紀錄），待審核的列有「通過 / 拒絕」按鈕 */
@Composable
private fun AdminDepositScreen(section: MainSection, pendingOnly: Boolean, onNavigate: (MainSection) -> Unit, onLogout: () -> Unit) {
    val repo = appRepo()
    DepositListScreen(
        section = section, showAccountSearch = true, onNavigate = onNavigate, onLogout = onLogout,
        initialStatus = if (pendingOnly) 0 else null,
        autoRefreshMs = if (pendingOnly) 15_000L else 0L,
        rowActions = { d, refresh -> ReviewButtons(d, refresh) },
        load = { status, account, date, page -> repo.adminDeposits(status, account, date, page) }
    )
}

@Composable
private fun ReviewButtons(d: Deposit, onDone: () -> Unit) {
    val repo = appRepo()
    val scope = rememberCoroutineScope()
    var askApprove by remember { mutableStateOf(false) }
    var askReject by remember { mutableStateOf(false) }
    var reason by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    fun run(block: suspend () -> Unit) {
        busy = true
        error = null
        scope.launch {
            try { block(); onDone() } catch (e: Throwable) { error = friendlyError(e); onDone() } finally { busy = false }
        }
    }

    if (error != null) Text(error!!, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
    OutlinedButton(onClick = { reason = ""; askReject = true }, enabled = !busy) { Text(tr("拒絕"), color = Down) }
    Button(onClick = { askApprove = true }, enabled = !busy) { Text(tr("通過")) }

    if (askApprove) {
        AlertDialog(
            onDismissRequest = { askApprove = false },
            title = { Text(tr("確認通過儲值")) },
            text = { Text(trf("會員：{0}\n點數：{1}\n單號：#{2}\n\n通過後點數會立即加入會員主帳戶，無法撤銷。", d.account, adminWhole.format(d.amount), d.id)) },
            confirmButton = { TextButton(onClick = { askApprove = false; run { repo.approveDeposit(d.id) } }) { Text(tr("確認通過"), fontWeight = FontWeight.Bold) } },
            dismissButton = { TextButton(onClick = { askApprove = false }) { Text(tr("取消")) } }
        )
    }
    if (askReject) {
        AlertDialog(
            onDismissRequest = { askReject = false },
            title = { Text(tr("拒絕儲值申請")) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(trf("會員：{0}　點數：{1}", d.account, adminWhole.format(d.amount)))
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(tr("未收到款項"), tr("金額不符"), tr("重複申請"), tr("資料有誤")).forEach { r ->
                            AssistChip(onClick = { reason = r }, label = { Text(r) })
                        }
                    }
                    OutlinedTextField(
                        value = reason, onValueChange = { if (it.length <= 100) reason = it },
                        label = { Text(tr("拒絕原因（必填）")) }, modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                TextButton(enabled = reason.isNotBlank(), onClick = { askReject = false; run { repo.rejectDeposit(d.id, reason.trim()) } }) {
                    Text(tr("確認拒絕"), color = Down)
                }
            },
            dismissButton = { TextButton(onClick = { askReject = false }) { Text(tr("取消")) } }
        )
    }
}
