package com.game777.member

import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.fragment.app.FragmentActivity
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.game777.member.ui.*
import kotlinx.coroutines.launch

object Routes {
    const val LOGIN = "login"
    const val REGISTER = "register"
    const val BIO_SETUP = "bio_setup?first={first}"
    const val GAMES = "games"
    const val PIN_SETUP = "pin_setup"
    const val WALLET = "wallet"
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

// BiometricPrompt 需要 FragmentActivity
class MainActivity : FragmentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { GameTheme { AppNav() } }
    }
}

@Composable
fun AppNav() {
    val nav = rememberNavController()
    val repo = appRepo()
    val scope = rememberCoroutineScope()
    val app = androidx.compose.ui.platform.LocalContext.current.applicationContext as App

    fun toLogin() = nav.navigate(Routes.LOGIN) { popUpTo(nav.graph.id) { inclusive = true } }
    fun toGames() = nav.navigate(Routes.GAMES) { popUpTo(nav.graph.id) { inclusive = true } }
    val logout: () -> Unit = { scope.launch { repo.logout(); toLogin() } }
    val navigate: (MainSection) -> Unit = { s ->
        when (s) {
            MainSection.Games -> toGames()
            MainSection.Fingerprint -> nav.navigate(Routes.bioSetup(false)) { launchSingleTop = true }
            MainSection.Pin -> nav.navigate(Routes.PIN_SETUP) { launchSingleTop = true }
            MainSection.Wallet -> nav.navigate(Routes.WALLET) { launchSingleTop = true }
            MainSection.Orders -> nav.navigate(Routes.ORDERS) { launchSingleTop = true }
            MainSection.Lottery -> nav.navigate(Routes.LOTTERY) { launchSingleTop = true }
            MainSection.Race -> nav.navigate(Routes.RACE) { launchSingleTop = true }
            MainSection.Keno -> nav.navigate(Routes.KENO) { launchSingleTop = true }
            MainSection.KenoHistory -> nav.navigate(Routes.KENO_HISTORY) { launchSingleTop = true }
            MainSection.KenoBets -> nav.navigate(Routes.KENO_BETS) { launchSingleTop = true }
            MainSection.RaceHistory -> nav.navigate(Routes.RACE_HISTORY) { launchSingleTop = true }
            MainSection.RaceBets -> nav.navigate(Routes.RACE_BETS) { launchSingleTop = true }
            MainSection.LotteryDraws -> nav.navigate(Routes.LOTTERY_DRAWS) { launchSingleTop = true }
        }
    }

    LaunchedEffect(Unit) { app.sessionExpired.collect { toLogin() } }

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
        composable(Routes.WALLET) {
            WalletScreen(onOrders = { nav.navigate(Routes.ORDERS) { launchSingleTop = true } }, onNavigate = navigate, onLogout = logout)
        }
        composable(Routes.KENO) {
            KenoScreen(
                onHistory = { nav.navigate(Routes.KENO_HISTORY) { launchSingleTop = true } },
                onBets = { nav.navigate(Routes.KENO_BETS) { launchSingleTop = true } },
                onNavigate = navigate, onLogout = logout
            )
        }
        composable(Routes.KENO_HISTORY) { KenoHistoryScreen(onNavigate = navigate, onLogout = logout) }
        composable(Routes.KENO_BETS) { KenoBetsScreen(onNavigate = navigate, onLogout = logout) }
        composable(Routes.RACE) {
            RaceScreen(
                onHistory = { nav.navigate(Routes.RACE_HISTORY) { launchSingleTop = true } },
                onBets = { nav.navigate(Routes.RACE_BETS) { launchSingleTop = true } },
                onNavigate = navigate, onLogout = logout
            )
        }
        composable(Routes.RACE_HISTORY) { RaceHistoryScreen(onNavigate = navigate, onLogout = logout) }
        composable(Routes.RACE_BETS) { RaceBetsScreen(onNavigate = navigate, onLogout = logout) }
        composable(Routes.LOTTERY) {
            LotteryScreen(onDraws = { nav.navigate(Routes.LOTTERY_DRAWS) { launchSingleTop = true } }, onNavigate = navigate, onLogout = logout)
        }
        composable(Routes.LOTTERY_DRAWS) {
            LotteryDrawsScreen(onNavigate = navigate, onLogout = logout)
        }
        composable(Routes.ORDERS) {
            OrdersScreen(onNavigate = navigate, onLogout = logout)
        }
        composable(Routes.GAMES) {
            GameListScreen(onPlay = { nav.navigate(Routes.game(it.code)) }, onNavigate = navigate, onLogout = logout)
        }
        composable(Routes.GAME, arguments = listOf(navArgument("code") { type = NavType.StringType })) { entry ->
            val code = entry.arguments?.getString("code").orEmpty()
            GameScreen(code = code, onBack = { nav.popBackStack() }, onLogout = logout)
        }
    }
}
