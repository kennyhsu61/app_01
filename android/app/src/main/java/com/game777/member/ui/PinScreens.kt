package com.game777.member.ui

import com.game777.member.i18n.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.game777.member.data.ApiException
import com.game777.member.data.ErrorCode
import kotlinx.coroutines.launch

const val PIN_LENGTH = 6

/** 與後端相同的弱 PIN 規則：全部相同、連續遞增／遞減（含 890123 這種循環） */
fun weakPin(pin: String): Boolean {
    var same = true
    var asc = true
    var desc = true
    for (i in 1 until pin.length) {
        val d = pin[i] - pin[i - 1]
        same = same && d == 0
        asc = asc && (d == 1 || d == -9)
        desc = desc && (d == -1 || d == 9)
    }
    return same || asc || desc
}

/**
 * 6 位數 PIN 輸入視窗（自製數字鍵盤，不使用系統鍵盤，避免輸入法記錄）。
 * 輸入滿 6 碼自動送出；[resetKey] 改變時清空輸入（例如 PIN 錯誤後）。
 */
@Composable
fun PinPadDialog(
    title: String,
    subtitle: String?,
    error: String?,
    busy: Boolean,
    resetKey: Int,
    onSubmit: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var pin by remember(resetKey) { mutableStateOf("") }

    fun press(d: Char) {
        if (busy || pin.length >= PIN_LENGTH) return
        pin += d
        if (pin.length == PIN_LENGTH) onSubmit(pin)
    }

    Dialog(onDismissRequest = { if (!busy) onDismiss() }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = Color.White,
            modifier = Modifier.padding(horizontal = 24.dp).fillMaxWidth().widthIn(max = 420.dp)
        ) {
            Column(
                Modifier.verticalScroll(rememberScrollState()).padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(title, fontSize = 22.sp, fontWeight = FontWeight.Bold, color = TextStrong)
                if (subtitle != null) {
                    Spacer(Modifier.height(6.dp))
                    Text(subtitle, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
                }
                Spacer(Modifier.height(24.dp))

                // 6 個圓點
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    repeat(PIN_LENGTH) { i ->
                        val filled = i < pin.length
                        Box(
                            Modifier.size(16.dp).clip(CircleShape)
                                .background(if (filled) Brand else Color.Transparent)
                                .border(2.dp, if (filled) Brand else DisabledBg, CircleShape)
                        )
                    }
                }
                Spacer(Modifier.height(16.dp))
                Box(Modifier.heightIn(min = 44.dp), contentAlignment = Alignment.Center) {
                    when {
                        busy -> CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp, color = Brand)
                        error != null -> Text(error, color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center)
                    }
                }
                Spacer(Modifier.height(8.dp))

                // 數字鍵盤
                val rows = listOf("123", "456", "789")
                rows.forEach { r ->
                    Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) { r.forEach { c -> PinKey(c.toString(), !busy) { press(c) } } }
                    Spacer(Modifier.height(12.dp))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(20.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(72.dp), contentAlignment = Alignment.Center) {
                        TextButton(onClick = onDismiss, enabled = !busy) { Text(tr("取消"), color = TextStrong) }
                    }
                    PinKey("0", !busy) { press('0') }
                    Box(Modifier.size(72.dp), contentAlignment = Alignment.Center) {
                        TextButton(onClick = { pin = pin.dropLast(1) }, enabled = !busy && pin.isNotEmpty()) {
                            Text("⌫", fontSize = 22.sp, color = TextStrong)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PinKey(label: String, enabled: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.size(72.dp).clip(CircleShape).background(FieldBg).clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Text(label, fontSize = 28.sp, color = TextStrong, fontWeight = FontWeight.Medium)
    }
}

/** 登入後的「PIN 登入設定」頁 */
@Composable
fun PinSetupScreen(onDone: () -> Unit, onNavigate: (MainSection) -> Unit, onLogout: () -> Unit) {
    val repo = appRepo()
    val scope = rememberCoroutineScope()

    var loading by remember { mutableStateOf(true) }
    var enabled by remember { mutableStateOf(false) }
    var failLimit by remember { mutableIntStateOf(5) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var info by remember { mutableStateOf<String?>(null) }
    var confirmDisable by remember { mutableStateOf(false) }

    // 設定流程：0 = 未開啟，1 = 輸入新 PIN，2 = 再輸入一次
    var step by remember { mutableIntStateOf(0) }
    var firstPin by remember { mutableStateOf("") }
    var padError by remember { mutableStateOf<String?>(null) }
    var resetKey by remember { mutableIntStateOf(0) }

    suspend fun reload() {
        try {
            val st = repo.pinStatus()
            enabled = st.enabled && repo.currentPin() != null
            failLimit = st.failLimit
        } catch (e: Throwable) {
            error = friendlyError(e)
        } finally {
            loading = false
        }
    }
    LaunchedEffect(Unit) { reload() }

    fun startSetup() {
        error = null
        info = null
        padError = null
        firstPin = ""
        step = 1
        resetKey++
    }

    fun onPin(pin: String) {
        when (step) {
            1 -> {
                if (weakPin(pin)) {
                    padError = tr("太容易被猜到（例如 000000、123456），請換一組")
                    resetKey++
                    return
                }
                firstPin = pin
                padError = null
                step = 2
                resetKey++
            }
            2 -> {
                if (pin != firstPin) {
                    padError = tr("兩次輸入不一致，請重新設定")
                    firstPin = ""
                    step = 1
                    resetKey++
                    return
                }
                busy = true
                scope.launch {
                    try {
                        repo.setPin(pin)
                        step = 0
                        info = if (enabled) tr("PIN 已變更") else tr("PIN 快速登入已開啟")
                        reload()
                    } catch (e: Throwable) {
                        padError = friendlyError(e)
                        firstPin = ""
                        step = 1
                        resetKey++
                    } finally {
                        busy = false
                    }
                }
            }
        }
    }

    MainScaffold(title = tr("PIN 登入設定"), current = MainSection.Pin, onNavigate = onNavigate, onLogout = onLogout) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp)) {
            Card(
                colors = CardDefaults.cardColors(containerColor = Color.White),
                elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(20.dp)) {
                    Text(tr("6 位數 PIN 快速登入"), fontSize = 18.sp, fontWeight = FontWeight.Bold, color = TextStrong)
                    Spacer(Modifier.height(8.dp))
                    if (loading) CircularProgressIndicator(Modifier.size(24.dp))
                    else Text(
                        if (enabled) tr("● 已開啟（本機）") else tr("○ 尚未開啟"),
                        color = if (enabled) Up else MaterialTheme.colorScheme.onSurfaceVariant,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(Modifier.height(16.dp))
                    if (!loading) {
                        LoadingButton(if (enabled) tr("變更 PIN") else tr("設定 PIN"), busy && step == 0, tr("處理中…"), enabled = !busy) { startSetup() }
                        if (enabled) {
                            Spacer(Modifier.height(10.dp))
                            OutlinedButton(
                                onClick = { confirmDisable = true }, enabled = !busy,
                                modifier = Modifier.fillMaxWidth().height(50.dp)
                            ) { Text(tr("停用 PIN 登入"), color = MaterialTheme.colorScheme.error) }
                        }
                    }
                }
            }

            Spacer(Modifier.height(12.dp))
            info?.let { Text(it, color = Up) }
            ErrorText(error)
            Spacer(Modifier.height(16.dp))
            Text(
                tr("說明：\n") +
                    tr("• PIN 由 APP 自行管理，不受手機指紋設定影響，手機新增或刪除指紋也不會失效。\n") +
                    tr("• PIN 只能在這支手機使用（綁定本機安全金鑰），別人知道 PIN 也無法在其他手機登入。\n") +
                    trf("• PIN 不會存在手機裡，由伺服器加密驗證。連續輸入錯誤 {0} 次會自動停用，需用帳號密碼登入後重新設定。\n", failLimit) +
                    tr("• 請勿使用生日、000000、123456 等容易被猜到的號碼。"),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(24.dp))
            OutlinedButton(onClick = onDone, modifier = Modifier.fillMaxWidth().height(50.dp), enabled = !busy) {
                Text(tr("前往遊戲清單"))
            }
        }
    }

    if (step > 0) {
        PinPadDialog(
            title = if (step == 1) tr("設定 6 位數 PIN") else tr("再輸入一次"),
            subtitle = if (step == 1) tr("請輸入新的 PIN") else tr("確認剛剛輸入的 PIN"),
            error = padError,
            busy = busy,
            resetKey = resetKey,
            onSubmit = ::onPin,
            onDismiss = { step = 0 }
        )
    }

    if (confirmDisable) {
        AlertDialog(
            onDismissRequest = { confirmDisable = false },
            title = { Text(tr("停用 PIN 登入")) },
            text = { Text(tr("停用後，這支手機將無法用 PIN 登入。")) },
            confirmButton = {
                TextButton(onClick = {
                    confirmDisable = false
                    busy = true
                    scope.launch {
                        try {
                            repo.disablePin()
                            info = tr("PIN 登入已停用")
                            reload()
                        } catch (e: Throwable) {
                            error = friendlyError(e)
                        } finally {
                            busy = false
                        }
                    }
                }) { Text(tr("停用"), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmDisable = false }) { Text(tr("取消")) } }
        )
    }
}

/** 登入頁的 PIN 登入流程狀態 */
class PinLoginState {
    var show by mutableStateOf(false)
    var busy by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
    var resetKey by mutableIntStateOf(0)
}

/** PIN 錯誤（還可再試）時留在鍵盤上；其他錯誤關閉鍵盤交給登入頁顯示 */
fun isRetryablePinError(e: Throwable) = e is ApiException && e.code == ErrorCode.PIN_WRONG
