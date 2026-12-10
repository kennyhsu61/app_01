package com.game777.member.ui

import com.game777.member.i18n.*
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.biometric.BiometricPrompt
import androidx.fragment.app.FragmentActivity
import com.game777.member.App
import com.game777.member.R
import com.game777.member.data.ApiException
import com.game777.member.data.ErrorCode
import com.game777.member.security.BiometricException
import com.game777.member.security.BiometricKeys
import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.ui.unit.sp
import java.math.BigDecimal
import java.text.DecimalFormat

private val moneyFormat = DecimalFormat("#,##0.00")
fun formatMoney(v: BigDecimal): String = moneyFormat.format(v)

/** 餘額列：「餘額 1,234.00 [更新]」，查詢中顯示轉圈 */
@Composable
fun BalanceRow(modifier: Modifier = Modifier, large: Boolean = false) {
    val repo = appRepo()
    val st by repo.balance.collectAsState()
    val scope = rememberCoroutineScope()
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(tr("主帳戶點數"), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            val v = st.value
            Text(
                when {
                    v != null -> formatMoney(v)
                    st.loading -> tr("查詢中…")
                    else -> "--"
                },
                fontSize = if (large) 26.sp else 20.sp,
                fontWeight = FontWeight.Bold,
                color = if (v != null) Brand else MaterialTheme.colorScheme.onSurfaceVariant
            )
            st.error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
        }
        OutlinedButton(
            onClick = { scope.launch { repo.refreshBalance() } },
            enabled = !st.loading,
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 4.dp),
            modifier = Modifier.height(36.dp)
        ) {
            if (st.loading) {
                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(6.dp))
            }
            Text(tr("更新"))
        }
    }
}

@Composable
fun appRepo() = (LocalContext.current.applicationContext as App).repo

fun Context.findActivity(): FragmentActivity {
    var c = this
    while (c is ContextWrapper) {
        if (c is FragmentActivity) return c
        c = c.baseContext
    }
    error("FragmentActivity not found")
}

/** 語言切換（中 / EN），小尺寸，點一下立即切換並記住 */
@Composable
fun LanguageToggle(modifier: Modifier = Modifier) {
    val shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp)
    Row(
        modifier.clip(shape).border(1.dp, Brand.copy(alpha = 0.6f), shape)
    ) {
        AppLanguage.entries.forEach { l ->
            val on = l == Lang.current
            Text(
                l.label,
                Modifier.background(if (on) Brand else androidx.compose.ui.graphics.Color.Transparent)
                    .clickable { Lang.set(l) }
                    .padding(horizontal = 9.dp, vertical = 2.dp),
                color = if (on) androidx.compose.ui.graphics.Color.White else Brand,
                fontSize = 11.sp, fontWeight = FontWeight.Bold
            )
        }
    }
}

/** 把例外轉成使用者看得懂的訊息；使用者自行取消回傳 null */
fun friendlyError(e: Throwable): String? = when (e) {
    is BiometricException -> when {
        BiometricKeys.isUserCancel(e) -> null
        e.errorCode == BiometricPrompt.ERROR_LOCKOUT ->
            tr("指紋錯誤次數過多，手機系統已暫時鎖定指紋辨識，請約 30 秒後再試（也可改用帳號密碼登入）")
        e.errorCode == BiometricPrompt.ERROR_LOCKOUT_PERMANENT ->
            tr("指紋錯誤次數過多，手機系統已鎖定指紋辨識。請先關閉螢幕，再用手機的螢幕密碼／圖形解鎖一次即可恢復")
        e.errorCode == BiometricPrompt.ERROR_NO_BIOMETRICS -> tr("手機尚未登錄指紋，請先到手機設定新增指紋")
        else -> e.message
    }
    is ApiException -> when {
        (e.code == ErrorCode.ACCOUNT_LOCKED || e.code == 42900 || e.code == ErrorCode.CREDENTIAL_LOCKED) && e.retryAfter > 0 ->
            trf("{0}（約 {1} 分鐘後再試）", e.message, (e.retryAfter + 59) / 60)
        else -> e.message
    }
    is kotlinx.coroutines.CancellationException -> null
    else -> trf("發生錯誤：{0}", e.message ?: e.javaClass.simpleName)
}

@Composable
fun ErrorText(msg: String?) {
    if (msg != null) {
        Text(msg, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
fun LoadingButton(text: String, loading: Boolean, loadingText: String, enabled: Boolean = true, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        enabled = enabled && !loading,
        modifier = Modifier.fillMaxWidth().height(52.dp)
    ) {
        if (loading) {
            CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
            Spacer(Modifier.width(10.dp))
            Text(loadingText)
        } else Text(text, fontWeight = FontWeight.Bold)
    }
}

enum class MainSection(private val zh: String) {
    Games("遊戲清單"), Race("競速賽車"), RaceHistory("賽車結果"), RaceBets("賽車投注紀錄"),
    Keno("Keno 彩票"), KenoHistory("Keno 開獎紀錄"), KenoBets("Keno 投注紀錄"),
    Lottery("每日彩票"), LotteryDraws("每日彩開獎紀錄"),
    Deposit("遊戲儲值"), DepositHistory("儲值紀錄"), Orders("TiGame 轉點紀錄"),
    Fingerprint("指紋登入設定"), Pin("PIN 登入設定"),
    // 管理 APP 專用
    AdminPending("待審核儲值"), AdminDeposits("儲值紀錄查詢"),
    AdminReport("平台輸贏結算"), AdminBets("注單查詢"),
    AdminUsers("玩家查詢"), AdminUserStats("新增玩家統計");

    /** 依目前語言顯示的名稱 */
    val title: String get() = tr(zh)

}

/** 會員 APP 側邊選單顯示的項目 */
val MEMBER_SECTIONS = MainSection.entries.filter { !it.name.startsWith("Admin") }

/** 側邊選單項目（管理 APP 會換成自己的清單） */
val LocalMainSections = staticCompositionLocalOf { MEMBER_SECTIONS }

/** 是否在側邊選單顯示主帳戶點數（管理 APP 不顯示） */
val LocalShowBalance = staticCompositionLocalOf { true }

/**
 * 登入後共用框架：左側抽屜可切換頁面與登出
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScaffold(
    title: String,
    current: MainSection?,
    onNavigate: (MainSection) -> Unit,
    onLogout: () -> Unit,
    onBack: (() -> Unit)? = null,
    content: @Composable (PaddingValues) -> Unit
) {
    val drawer = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    var confirmLogout by remember { mutableStateOf(false) }
    val repo = appRepo()
    val account = repo.currentAccount.orEmpty()
    val showBalance = LocalShowBalance.current
    val sections = LocalMainSections.current
    LaunchedEffect(drawer.currentValue) {
        if (showBalance && drawer.currentValue == DrawerValue.Open) repo.refreshBalance()
    }

    ModalNavigationDrawer(
        drawerState = drawer,
        gesturesEnabled = onBack == null, // 遊戲頁關閉手勢，避免和遊戲操作衝突
        drawerContent = {
            ModalDrawerSheet {
                Column(Modifier.padding(24.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(tr("已登入"), Modifier.weight(1f), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        LanguageToggle()
                    }
                    Spacer(Modifier.height(10.dp))
                    // 帳號名稱 + 登出（放在上方，選單項目再多也不會被擠出畫面）
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            account, style = MaterialTheme.typography.titleLarge, color = Brand, fontWeight = FontWeight.Bold,
                            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f)
                        )
                        OutlinedButton(
                            onClick = { scope.launch { drawer.close() }; confirmLogout = true },
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 4.dp),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.error),
                            modifier = Modifier.height(34.dp)
                        ) { Text(tr("登出"), color = MaterialTheme.colorScheme.error) }
                    }
                    if (showBalance) {
                        Spacer(Modifier.height(14.dp))
                        BalanceRow()
                    }
                }
                HorizontalDivider()
                Spacer(Modifier.height(8.dp))
                // 功能選單可捲動
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                sections.forEach { s ->
                    NavigationDrawerItem(
                        label = { Text(s.title) },
                        icon = {
                            when (s) {
                                MainSection.Fingerprint -> Icon(painterResource(R.drawable.ic_fingerprint), null)
                                MainSection.Pin -> Icon(painterResource(R.drawable.ic_pin), null)
                                MainSection.Deposit, MainSection.AdminPending -> Icon(painterResource(R.drawable.ic_wallet), null)
                                MainSection.DepositHistory, MainSection.AdminDeposits -> Icon(painterResource(R.drawable.ic_history), null)
                                MainSection.Orders -> Icon(painterResource(R.drawable.ic_draws), null)
                                MainSection.Lottery -> Icon(painterResource(R.drawable.ic_lottery), null)
                                MainSection.Race -> Icon(painterResource(R.drawable.ic_race), null)
                                MainSection.Keno -> Icon(painterResource(R.drawable.ic_keno), null)
                                MainSection.KenoHistory -> Icon(painterResource(R.drawable.ic_draws), null)
                                MainSection.KenoBets -> Icon(painterResource(R.drawable.ic_ticket), null)
                                MainSection.RaceHistory -> Icon(painterResource(R.drawable.ic_flag), null)
                                MainSection.RaceBets -> Icon(painterResource(R.drawable.ic_ticket), null)
                                MainSection.LotteryDraws -> Icon(painterResource(R.drawable.ic_draws), null)
                                MainSection.Games -> Icon(painterResource(R.drawable.ic_launcher_foreground), null, Modifier.size(28.dp))
                                MainSection.AdminReport -> Icon(painterResource(R.drawable.ic_report), null)
                                MainSection.AdminBets -> Icon(painterResource(R.drawable.ic_ticket), null)
                                MainSection.AdminUsers -> Icon(painterResource(R.drawable.ic_person), null)
                                MainSection.AdminUserStats -> Icon(painterResource(R.drawable.ic_person_add), null)
                            }
                        },
                        selected = s == current,
                        onClick = { scope.launch { drawer.close() }; onNavigate(s) },
                        modifier = Modifier.padding(horizontal = 12.dp)
                    )
                }
                Spacer(Modifier.height(12.dp))
                }
            }
        }
    ) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text(title, fontWeight = FontWeight.Bold) },
                    navigationIcon = {
                        if (onBack != null) TextButton(onClick = onBack) { Text(tr("〈 返回")) }
                        else TextButton(onClick = { scope.launch { drawer.open() } }) { Text("☰", style = MaterialTheme.typography.titleLarge) }
                    },
                    actions = {
                        if (onBack != null) TextButton(onClick = { confirmLogout = true }) { Text(tr("登出")) }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface)
                )
            },
            content = content
        )
    }

    if (confirmLogout) {
        AlertDialog(
            onDismissRequest = { confirmLogout = false },
            title = { Text(tr("登出")) },
            text = { Text(tr("確定要登出嗎？")) },
            confirmButton = { TextButton(onClick = { confirmLogout = false; onLogout() }) { Text(tr("登出")) } },
            dismissButton = { TextButton(onClick = { confirmLogout = false }) { Text(tr("取消")) } }
        )
    }
}

@Composable
fun CenterBox(content: @Composable BoxScope.() -> Unit) =
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center, content = content)
