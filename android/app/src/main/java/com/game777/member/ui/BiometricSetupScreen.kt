package com.game777.member.ui

import com.game777.member.i18n.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.game777.member.R
import com.game777.member.data.model.Credential
import com.game777.member.security.BiometricException
import com.game777.member.security.BiometricKeys
import kotlinx.coroutines.launch

@Composable
fun BiometricSetupScreen(
    first: Boolean,
    onDone: () -> Unit,
    onNavigate: (MainSection) -> Unit,
    onLogout: () -> Unit
) {
    val repo = appRepo()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val unavailable = remember { BiometricKeys.unavailableReason(context) }

    var items by remember { mutableStateOf<List<Credential>>(emptyList()) }
    var max by remember { mutableIntStateOf(3) }
    var loadingList by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var info by remember { mutableStateOf<String?>(null) }
    var deleting by remember { mutableStateOf<Credential?>(null) }
    var renaming by remember { mutableStateOf<Credential?>(null) }
    var showGuide by remember { mutableStateOf(false) }
    var guideLocked by remember { mutableStateOf(false) }

    suspend fun reload() {
        try {
            val r = repo.credentials()
            items = r.items
            max = r.max
            if (name.isBlank()) name = trf("我的指紋 {0}", r.items.size + 1)
        } catch (e: Throwable) {
            error = friendlyError(e)
        } finally {
            loadingList = false
        }
    }
    LaunchedEffect(Unit) { reload() }

    MainScaffold(
        title = if (first) tr("創建指紋登入") else tr("指紋登入設定"),
        current = MainSection.Fingerprint,
        onNavigate = onNavigate,
        onLogout = onLogout
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp)) {
            if (first) {
                Text(tr("帳號建立完成！"), style = MaterialTheme.typography.titleLarge, color = Up, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(4.dp))
                Text(tr("設定指紋後，下次可直接用指紋登入。"), color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(16.dp))
            }

            Text(trf("已設定 {0} / {1} 組", items.size, max), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(8.dp))
            if (loadingList) CircularProgressIndicator()
            items.forEach { c ->
                val local = repo.isThisDevice(c)
                Card(
                    Modifier.fillMaxWidth().padding(vertical = 5.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                ) {
                    Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(painterResource(R.drawable.ic_fingerprint), null, Modifier.size(32.dp), tint = if (local) Brand else MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(c.name, fontWeight = FontWeight.Bold)
                            Text(
                                if (local) tr("本機") else tr("其他裝置"),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        TextButton(onClick = { renaming = c }, enabled = !busy) { Text(tr("改名")) }
                        TextButton(onClick = { deleting = c }, enabled = !busy) {
                            Text(tr("刪除"), color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            }

            Spacer(Modifier.height(20.dp))
            HorizontalDivider()
            Spacer(Modifier.height(20.dp))

            when {
                unavailable != null -> InfoCard(unavailable)
                items.size >= max -> InfoCard(trf("已達上限 {0} 組，若要新增請先刪除一組。", max))
                else -> {
                    Text(tr("新增指紋"), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(8.dp))
                    Card(
                        colors = CardDefaults.cardColors(containerColor = BrandLight),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(Modifier.padding(14.dp)) {
                            Text(tr("⚠ 請使用「已登錄在手機」的手指驗證"), fontWeight = FontWeight.Bold, color = TextStrong)
                            Spacer(Modifier.height(4.dp))
                            Text(
                                tr("APP 無法錄製新的手指。若要用另一根手指，請先到手機設定新增該指紋。") +
                                    tr("用未登錄的手指連續失敗，手機系統會暫時鎖定指紋辨識（連帶影響指紋登入）。"),
                                style = MaterialTheme.typography.bodySmall, color = TextStrong
                            )
                            TextButton(onClick = { BiometricKeys.openSystemEnroll(context) }, contentPadding = PaddingValues(0.dp)) {
                                Text(tr("前往手機設定新增指紋 ›"), fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    OutlinedTextField(
                        value = name, onValueChange = { name = it.take(20) },
                        label = { Text(tr("指紋名稱（例如：右手拇指）")) }, singleLine = true, enabled = !busy,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(12.dp))
                    LoadingButton(tr("驗證指紋並建立"), busy, tr("請依提示驗證指紋…"), enabled = name.isNotBlank() && !loadingList) {
                        error = null
                        info = null
                        busy = true
                        scope.launch {
                            try {
                                val c = repo.addCredential(context.findActivity(), name.trim())
                                info = trf("已建立「{0}」", c.name)
                                name = ""
                                reload()
                            } catch (e: Throwable) {
                                if (BiometricKeys.needsEnrollGuide(e)) {
                                    guideLocked = (e as BiometricException).errorCode != BiometricKeys.ERROR_TOO_MANY_FAILS
                                    showGuide = true
                                } else {
                                    error = friendlyError(e)
                                }
                            } finally {
                                busy = false
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(4.dp))
            TextButton(onClick = { onNavigate(MainSection.Pin) }, enabled = !busy, contentPadding = PaddingValues(0.dp)) {
                Text(tr("不想用指紋？改設定 6 位數 PIN 快速登入 ›"), fontWeight = FontWeight.Bold)
            }
            Spacer(Modifier.height(8.dp))
            info?.let { Text(it, color = Up) }
            ErrorText(error)
            Spacer(Modifier.height(16.dp))
            Text(
                tr("說明：Android 基於隱私不會告訴 APP 是哪一根手指，手機上任何已登錄的指紋都能通過驗證，名稱僅供你管理辨識。") +
                    tr("注意：在手機設定新增或刪除指紋後，基於安全，本機已建立的指紋登入會自動失效，需要回到這裡重新建立。"),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(24.dp))
            OutlinedButton(onClick = onDone, modifier = Modifier.fillMaxWidth().height(50.dp), enabled = !busy) {
                Text(if (first) (if (items.isEmpty()) tr("略過，前往遊戲清單") else tr("完成，前往遊戲清單")) else tr("前往遊戲清單"))
            }
        }
    }

    if (showGuide) {
        EnrollGuideDialog(
            locked = guideLocked,
            onOpenSettings = { showGuide = false; BiometricKeys.openSystemEnroll(context) },
            onDismiss = { showGuide = false }
        )
    }

    renaming?.let { c ->
        var newName by remember(c.credentialId) { mutableStateOf(c.name) }
        AlertDialog(
            onDismissRequest = { renaming = null },
            title = { Text(tr("更改指紋名稱")) },
            text = {
                OutlinedTextField(
                    value = newName, onValueChange = { newName = it.take(20) },
                    label = { Text(tr("名稱（1~20 字）")) }, singleLine = true
                )
            },
            confirmButton = {
                TextButton(
                    enabled = newName.isNotBlank() && newName.trim() != c.name,
                    onClick = {
                        val target = c
                        renaming = null
                        busy = true
                        scope.launch {
                            try {
                                repo.renameCredential(target.credentialId, newName.trim())
                                info = trf("已改名為「{0}」", newName.trim())
                                reload()
                            } catch (e: Throwable) {
                                error = friendlyError(e)
                            } finally {
                                busy = false
                            }
                        }
                    }
                ) { Text(tr("儲存")) }
            },
            dismissButton = { TextButton(onClick = { renaming = null }) { Text(tr("取消")) } }
        )
    }

    deleting?.let { c ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text(tr("刪除指紋")) },
            text = { Text(trf("確定刪除「{0}」？刪除後該指紋將無法登入。", c.name)) },
            confirmButton = {
                TextButton(onClick = {
                    deleting = null
                    busy = true
                    scope.launch {
                        try {
                            repo.deleteCredential(c.credentialId)
                            reload()
                        } catch (e: Throwable) {
                            error = friendlyError(e)
                        } finally {
                            busy = false
                        }
                    }
                }) { Text(tr("刪除"), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text(tr("取消")) } }
        )
    }
}

/** 新增指紋連續失敗時顯示的「正確新增方式」說明 */
@Composable
private fun EnrollGuideDialog(locked: Boolean, onOpenSettings: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(tr("指紋驗證失敗"), fontWeight = FontWeight.Bold) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (locked) {
                    Text(
                        tr("手機系統已暫時鎖定指紋辨識。請等約 30 秒，或關閉螢幕後用手機的螢幕密碼／圖形解鎖一次即可恢復。"),
                        color = MaterialTheme.colorScheme.error
                    )
                    Spacer(Modifier.height(12.dp))
                } else {
                    Text(tr("已連續 3 次驗證失敗，為避免手機鎖定指紋辨識，已先停止驗證。"), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(12.dp))
                }
                Text(tr("APP 無法錄製新的手指，只能使用「已登錄在手機」的指紋。"), fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(12.dp))
                Text(tr("正確新增方式："), fontWeight = FontWeight.Bold, color = Brand)
                Spacer(Modifier.height(6.dp))
                GuideStep("1", tr("想用另一根手指，請先到手機「設定 → 生物辨識 → 指紋」把它登錄進手機（可按下方按鈕直接前往）。"))
                GuideStep("2", tr("回到 APP 的「指紋登入設定」重新建立。手機新增指紋後，原本建立的指紋登入會因安全機制失效，需重新建立。"))
                GuideStep("3", tr("驗證時使用任何一根已登錄在手機的手指即可。"))
            }
        },
        confirmButton = { TextButton(onClick = onOpenSettings) { Text(tr("前往手機設定新增指紋")) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(tr("我知道了")) } }
    )
}

@Composable
private fun GuideStep(no: String, text: String) {
    Row(Modifier.padding(vertical = 4.dp)) {
        Surface(shape = androidx.compose.foundation.shape.CircleShape, color = Brand, modifier = Modifier.size(22.dp)) {
            Box(contentAlignment = Alignment.Center) {
                Text(no, color = androidx.compose.ui.graphics.Color.White, style = MaterialTheme.typography.labelMedium)
            }
        }
        Spacer(Modifier.width(10.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium)
    }
}