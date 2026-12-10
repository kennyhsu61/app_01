package com.game777.member

import com.game777.member.i18n.*
import androidx.compose.runtime.Composable
import androidx.lifecycle.repeatOnLifecycle
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.game777.member.ui.*
import kotlinx.coroutines.launch

// 會員 APP 的頁面導覽

object Routes {
    const val LOGIN = "login"
    const val REGISTER = "register"
    const val BIO_SETUP = "bio_setup?first={first}"
    const val GAMES = "games"
    const val PIN_SETUP = "pin_setup"
    const val DEPOSIT = "deposit"
    const val DEPOSIT_HISTORY = "deposit_history"
    const val ORDERS = "orders"
    const val LOTTERY = "lottery"
    const val RACE = "race"
    const val KENO = "keno"
    const val KENO_HISTORY = "keno_history"
    const val KENO_BETS = "keno_bets"
    const val RACE_HISTORY = "race_history"
    const val RACE_BETS = "race_bets"
    const val LOTTERY_DRAWS = "lottery_draws"
    const val GAME = "game/{code}"
    fun bioSetup(first: Boolean) = "bio_setup?first=$first"
    fun game(code: String) = "game/$code"
}

@Composable
fun AppNav() {
    val nav = rememberNavController()
    val repo = appRepo()
    val scope = rememberCoroutineScope()
    val app = androidx.compose.ui.platform.LocalContext.current.applicationContext as App

    fun toLogin() = nav.navigate(Routes.LOGIN) { popUpTo(nav.graph.id) { inclusive = true } }
    fun toGames() = nav.navigate(Routes.GAMES) { popUpTo(nav.graph.id) { inclusive = true } }
    fun go(route: String) = nav.navigate(route) { launchSingleTop = true }
    val logout: () -> Unit = { scope.launch { repo.logout(); toLogin() } }
    val navigate: (MainSection) -> Unit = { s ->
        when (s) {
            MainSection.Games -> toGames()
            MainSection.Fingerprint -> go(Routes.bioSetup(false))
            MainSection.Pin -> go(Routes.PIN_SETUP)
            MainSection.Deposit -> go(Routes.DEPOSIT)
            MainSection.DepositHistory -> go(Routes.DEPOSIT_HISTORY)
            MainSection.Orders -> go(Routes.ORDERS)
            MainSection.Lottery -> go(Routes.LOTTERY)
            MainSection.Race -> go(Routes.RACE)
            MainSection.Keno -> go(Routes.KENO)
            MainSection.KenoHistory -> go(Routes.KENO_HISTORY)
            MainSection.KenoBets -> go(Routes.KENO_BETS)
            MainSection.RaceHistory -> go(Routes.RACE_HISTORY)
            MainSection.RaceBets -> go(Routes.RACE_BETS)
            MainSection.LotteryDraws -> go(Routes.LOTTERY_DRAWS)
            else -> {} // 管理功能：會員 APP 不提供
        }
    }

    LaunchedEffect(Unit) { app.sessionExpired.collect { toLogin() } }

    // 啟動 APP／從背景回到 APP 時：先查 TiGame 餘額，有整數點數（>= 1）就轉回主帳戶（只轉整數）。
    // 正在玩遊戲時不轉，避免把遊戲中的點數轉走；登入後進入遊戲清單時也會檢查一次。
    val lifecycleOwner = androidx.compose.ui.platform.LocalLifecycleOwner.current
    androidx.compose.runtime.DisposableEffect(lifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_START) {
                val route = nav.currentDestination?.route
                if (route != null && route != Routes.GAME && route != Routes.LOGIN && route != Routes.REGISTER) {
                    repo.recallAfterGame()
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // 在前景時自動更新：待審核的儲值每 10 秒檢查一次（審核通過立即更新點數並通知），主帳戶點數每 30 秒更新
    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
            var tick = 0
            while (true) {
                val route = nav.currentDestination?.route
                if (route != null && route != Routes.LOGIN && route != Routes.REGISTER) {
                    repo.pollDeposits()
                    if (tick % 3 == 2 && route != Routes.GAME) repo.refreshBalance()
                }
                tick++
                kotlinx.coroutines.delay(10_000)
            }
        }
    }

    // 儲值審核結果通知
    var reviewed by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<com.game777.member.data.model.Deposit?>(null) }
    LaunchedEffect(Unit) { repo.depositEvents.collect { reviewed = it } }
    val balance by repo.balance.collectAsState()
    reviewed?.let { d ->
        val approved = d.status == com.game777.member.data.model.DepositStatus.APPROVED
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { reviewed = null },
            title = { androidx.compose.material3.Text(if (approved) tr("儲值已入帳") else tr("儲值申請未通過")) },
            text = {
                val msg = if (approved) {
                    trf("儲值 {0} 點已審核通過，已加入主帳戶。", formatMoney(d.amount)) +
                        (balance.value?.let { trf("\n目前主帳戶點數：{0}", formatMoney(it)) } ?: "")
                } else {
                    trf("儲值 {0} 點的申請已被拒絕。", formatMoney(d.amount)) +
                        (d.note?.takeIf { it.isNotBlank() }?.let { trf("\n原因：{0}", it) } ?: "")
                }
                androidx.compose.material3.Text(msg)
            },
            confirmButton = { androidx.compose.material3.TextButton(onClick = { reviewed = null }) { androidx.compose.material3.Text(tr("確定")) } }
        )
    }

    NavHost(nav, startDestination = Routes.LOGIN) {
        composable(Routes.LOGIN) {
            LoginScreen(onLoggedIn = ::toGames, onRegister = { nav.navigate(Routes.REGISTER) })
        }
        composable(Routes.REGISTER) {
            RegisterScreen(
                onBack = { nav.popBackStack() },
                onRegistered = {
                    nav.navigate(Routes.bioSetup(true)) { popUpTo(nav.graph.id) { inclusive = true } }
                }
            )
        }
        composable(
            Routes.BIO_SETUP,
            arguments = listOf(navArgument("first") { type = NavType.BoolType; defaultValue = false })
        ) { entry ->
            val first = entry.arguments?.getBoolean("first") ?: false
            BiometricSetupScreen(first = first, onDone = ::toGames, onNavigate = navigate, onLogout = logout)
        }
        composable(Routes.PIN_SETUP) {
            PinSetupScreen(onDone = ::toGames, onNavigate = navigate, onLogout = logout)
        }
        composable(Routes.DEPOSIT) {
            DepositScreen(onHistory = { go(Routes.DEPOSIT_HISTORY) }, onNavigate = navigate, onLogout = logout)
        }
        composable(Routes.DEPOSIT_HISTORY) { DepositHistoryScreen(onNavigate = navigate, onLogout = logout) }
        composable(Routes.KENO) {
            KenoScreen(onHistory = { go(Routes.KENO_HISTORY) }, onBets = { go(Routes.KENO_BETS) }, onNavigate = navigate, onLogout = logout)
        }
        composable(Routes.KENO_HISTORY) { KenoHistoryScreen(onNavigate = navigate, onLogout = logout) }
        composable(Routes.KENO_BETS) { KenoBetsScreen(onNavigate = navigate, onLogout = logout) }
        composable(Routes.RACE) {
            RaceScreen(onHistory = { go(Routes.RACE_HISTORY) }, onBets = { go(Routes.RACE_BETS) }, onNavigate = navigate, onLogout = logout)
        }
        composable(Routes.RACE_HISTORY) { RaceHistoryScreen(onNavigate = navigate, onLogout = logout) }
        composable(Routes.RACE_BETS) { RaceBetsScreen(onNavigate = navigate, onLogout = logout) }
        composable(Routes.LOTTERY) {
            LotteryScreen(onDraws = { go(Routes.LOTTERY_DRAWS) }, onNavigate = navigate, onLogout = logout)
        }
        composable(Routes.LOTTERY_DRAWS) { LotteryDrawsScreen(onNavigate = navigate, onLogout = logout) }
        composable(Routes.ORDERS) { OrdersScreen(onNavigate = navigate, onLogout = logout) }
        composable(Routes.GAMES) {
            GameListScreen(onPlay = { nav.navigate(Routes.game(it.code)) }, onNavigate = navigate, onLogout = logout)
        }
        composable(Routes.GAME, arguments = listOf(navArgument("code") { type = NavType.StringType })) { entry ->
            val code = entry.arguments?.getString("code").orEmpty()
            GameScreen(code = code, onBack = { nav.popBackStack() }, onLogout = logout)
        }
    }
}
