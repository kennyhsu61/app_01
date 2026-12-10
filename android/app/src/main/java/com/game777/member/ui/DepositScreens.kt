package com.game777.member.ui

import com.game777.member.i18n.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.game777.member.data.model.Deposit
import com.game777.member.data.model.DepositStatus
import kotlinx.coroutines.launch
import java.math.BigDecimal
import java.text.DecimalFormat
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

// ======================================================================
// 遊戲儲值（會員申請 → 管理員審核 → 加入主帳戶）／儲值紀錄
// ======================================================================

private val depWhole = DecimalFormat("#,##0")
val depTimeFmt: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy/MM/dd HH:mm:ss").withZone(ZoneId.systemDefault())
private val depDayFmt = DateTimeFormatter.ofPattern("yyyy-MM-dd")

fun depositStatusName(s: Int) = when (s) {
    DepositStatus.PENDING -> tr("待審核")
    DepositStatus.APPROVED -> tr("已通過")
    DepositStatus.REJECTED -> tr("已拒絕")
    else -> tr("已取消")
}

fun depositStatusColor(s: Int) = when (s) {
    DepositStatus.PENDING -> Color(0xFFE08A00)
    DepositStatus.APPROVED -> Up
    DepositStatus.REJECTED -> Down
    else -> Color(0xFF8A8F8C)
}

fun depTime(s: String?) = s?.let { runCatching { depTimeFmt.format(Instant.parse(it)) }.getOrNull() } ?: ""

/** 一筆儲值紀錄 */
@Composable
fun DepositRow(d: Deposit, showAccount: Boolean = false, actions: (@Composable RowScope.() -> Unit)? = null) {
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    if (showAccount && d.account != null) Text(d.account, fontWeight = FontWeight.Bold, fontSize = 16.sp, color = Brand)
                    Text(trf("儲值 {0} 點", depWhole.format(d.amount)), fontWeight = FontWeight.Bold, fontSize = 17.sp)
                    Text(trf("申請：{0}・單號 #{1}", depTime(d.createdAt), d.id), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (showAccount && !d.ip.isNullOrEmpty()) {
                        Text(trf("申請 IP：{0}", d.ip), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (d.reviewedAt != null) {
                        Text(
                            trf("審核：{0}", depTime(d.reviewedAt)) + (d.reviewerAccount?.let { trf("（{0}）", it) } ?: ""),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (!d.note.isNullOrBlank()) Text(trf("原因：{0}", d.note), style = MaterialTheme.typography.bodySmall, color = Down)
                }
                Surface(shape = RoundedCornerShape(8.dp), color = depositStatusColor(d.status).copy(alpha = 0.14f)) {
                    Text(
                        depositStatusName(d.status), Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        color = depositStatusColor(d.status), fontWeight = FontWeight.Bold
                    )
                }
            }
            if (actions != null) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End), content = actions)
        }
    }
}

@Composable
fun DepositScreen(onHistory: () -> Unit, onNavigate: (MainSection) -> Unit, onLogout: () -> Unit) {
    val repo = appRepo()
    val scope = rememberCoroutineScope()
    var options by remember { mutableStateOf<List<Int>>(emptyList()) }
    var selected by rememberSaveable { mutableStateOf<Int?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var confirm by remember { mutableStateOf(false) }
    var done by remember { mutableStateOf<Deposit?>(null) }
    var pending by remember { mutableStateOf<List<Deposit>>(emptyList()) }
    var reload by remember { mutableIntStateOf(0) }
    var cancelTarget by remember { mutableStateOf<Deposit?>(null) }

    LaunchedEffect(Unit) {
        repo.refreshBalance()
        options = runCatching { repo.depositOptions() }.getOrElse { error = friendlyError(it); emptyList() }
    }
    // 審核結果出來時更新待審核清單
    LaunchedEffect(Unit) { repo.depositEvents.collect { reload++ } }
    LaunchedEffect(reload) {
        pending = runCatching { repo.myDeposits(DepositStatus.PENDING, null, 1, 20).items }.getOrDefault(pending)
    }

    MainScaffold(title = MainSection.Deposit.title, current = MainSection.Deposit, onNavigate = onNavigate, onLogout = onLogout) { pad ->
        LazyColumn(Modifier.padding(pad).fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            item {
                Card(colors = CardDefaults.cardColors(containerColor = BrandLight)) {
                    Column(Modifier.padding(16.dp)) {
                        Text(repo.currentAccount.orEmpty(), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        Spacer(Modifier.height(6.dp))
                        BalanceRow(large = true)
                    }
                }
            }
            item {
                Text(tr("選擇儲值點數"), style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.height(4.dp))
                Text(
                    tr("送出後由管理員審核，通過後點數會加入主帳戶，可用於所有遊戲。"),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            item {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    options.chunked(3).forEach { row ->
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            row.forEach { v ->
                                val on = selected == v
                                OutlinedCard(
                                    onClick = { selected = v; error = null }, enabled = !busy,
                                    border = BorderStroke(if (on) 2.dp else 1.dp, if (on) Brand else MaterialTheme.colorScheme.outlineVariant),
                                    colors = CardDefaults.outlinedCardColors(containerColor = if (on) BrandLight else MaterialTheme.colorScheme.surface),
                                    modifier = Modifier.weight(1f).height(64.dp)
                                ) {
                                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                        Text(depWhole.format(v), fontSize = 20.sp, fontWeight = FontWeight.Bold, color = if (on) Brand else TextStrong)
                                    }
                                }
                            }
                            repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
                        }
                    }
                }
            }
            item {
                ErrorText(error)
                LoadingButton(
                    text = selected?.let { trf("申請儲值 {0} 點", depWhole.format(it)) } ?: tr("請選擇點數"),
                    loading = busy, loadingText = tr("送出中…"), enabled = selected != null
                ) { confirm = true }
            }
            if (pending.isNotEmpty()) {
                item { Text(trf("待審核的申請（{0}）", pending.size), style = MaterialTheme.typography.titleSmall) }
                items(pending, key = { it.id }) { d ->
                    DepositRow(d) { TextButton(onClick = { cancelTarget = d }) { Text(tr("取消申請"), color = Down) } }
                }
            }
            item {
                OutlinedButton(onClick = onHistory, modifier = Modifier.fillMaxWidth()) { Text(tr("查看儲值紀錄")) }
            }
        }
    }

    if (confirm && selected != null) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text(tr("確認申請儲值")) },
            text = { Text(trf("帳號：{0}\n儲值點數：{1}\n\n送出後需等待管理員審核。", repo.currentAccount, depWhole.format(selected))) },
            confirmButton = {
                TextButton(onClick = {
                    confirm = false
                    busy = true
                    error = null
                    scope.launch {
                        try {
                            done = repo.createDeposit(selected!!)
                            selected = null
                            reload++
                        } catch (e: Throwable) {
                            error = friendlyError(e)
                        } finally {
                            busy = false
                        }
                    }
                }) { Text(tr("送出申請")) }
            },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text(tr("取消")) } }
        )
    }
    done?.let { d ->
        AlertDialog(
            onDismissRequest = { done = null },
            title = { Text(tr("已送出申請")) },
            text = { Text(trf("儲值 {0} 點（單號 #{1}）\n管理員審核通過後點數會加入主帳戶。", depWhole.format(d.amount), d.id)) },
            confirmButton = { TextButton(onClick = { done = null }) { Text(tr("確定")) } }
        )
    }
    cancelTarget?.let { d ->
        AlertDialog(
            onDismissRequest = { cancelTarget = null },
            title = { Text(tr("取消儲值申請")) },
            text = { Text(trf("確定取消儲值 {0} 點的申請？", depWhole.format(d.amount))) },
            confirmButton = {
                TextButton(onClick = {
                    cancelTarget = null
                    scope.launch {
                        runCatching { repo.cancelDeposit(d.id) }.onFailure { error = friendlyError(it) }
                        reload++
                    }
                }) { Text(tr("確定取消"), color = Down) }
            },
            dismissButton = { TextButton(onClick = { cancelTarget = null }) { Text(tr("返回")) } }
        )
    }
}

/** 儲值紀錄：會員查自己的；管理 APP 也共用這些篩選元件 */
@Composable
fun DepositHistoryScreen(onNavigate: (MainSection) -> Unit, onLogout: () -> Unit) {
    val repo = appRepo()
    DepositListScreen(
        section = MainSection.DepositHistory, showAccountSearch = false, onNavigate = onNavigate, onLogout = onLogout,
        load = { status, _, date, page -> repo.myDeposits(status, date, page) }
    )
}

/**
 * 儲值紀錄清單（篩選：狀態、日期；管理員多一個帳號搜尋）。
 * load(status, account, date, page)
 */
@Composable
fun DepositListScreen(
    section: MainSection,
    showAccountSearch: Boolean,
    onNavigate: (MainSection) -> Unit,
    onLogout: () -> Unit,
    rowActions: (@Composable (Deposit, () -> Unit) -> Unit)? = null,
    initialStatus: Int? = null,
    autoRefreshMs: Long = 0,
    load: suspend (Int?, String?, String?, Int) -> com.game777.member.data.model.DepositPage,
) {
    val scope = rememberCoroutineScope()
    var status by rememberSaveable { mutableStateOf(initialStatus) }
    var date by rememberSaveable { mutableStateOf<String?>(null) }
    var accountInput by rememberSaveable { mutableStateOf("") }
    var account by rememberSaveable { mutableStateOf<String?>(null) }
    var showPicker by remember { mutableStateOf(false) }
    val items = remember { mutableStateListOf<Deposit>() }
    var total by remember { mutableIntStateOf(0) }
    var page by remember { mutableIntStateOf(1) }
    var sum by remember { mutableStateOf(BigDecimal.ZERO) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var reload by remember { mutableIntStateOf(0) }

    suspend fun fetch(p: Int) {
        loading = true
        error = null
        try {
            val r = load(status, account, date, p)
            if (p == 1) items.clear()
            items.addAll(r.items)
            total = r.total; page = r.page; sum = r.sumApproved
        } catch (e: Throwable) {
            error = friendlyError(e)
        } finally {
            loading = false
        }
    }
    LaunchedEffect(status, date, account, reload) { fetch(1) }
    // 自動重新整理（管理 APP 待審核清單）
    if (autoRefreshMs > 0) LaunchedEffect(status, date, account) {
        while (true) { kotlinx.coroutines.delay(autoRefreshMs); if (!loading) fetch(1) }
    }

    @Composable
    fun chip(label: String, on: Boolean, onClick: () -> Unit) = FilterChip(
        selected = on, onClick = onClick, label = { Text(label) },
        colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Brand, selectedLabelColor = Color.White)
    )

    MainScaffold(title = section.title, current = section, onNavigate = onNavigate, onLogout = onLogout) { pad ->
        LazyColumn(Modifier.padding(pad).fillMaxSize(), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(tr("狀態"), Modifier.width(40.dp), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        chip(tr("全部"), status == null) { status = null }
                        listOf(DepositStatus.PENDING, DepositStatus.APPROVED, DepositStatus.REJECTED, DepositStatus.CANCELLED).forEach { s ->
                            chip(depositStatusName(s), status == s) { status = s }
                        }
                    }
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(tr("日期"), Modifier.width(40.dp), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        chip(tr("全部"), date == null) { date = null }
                        chip(date ?: tr("選擇日期…"), date != null) { showPicker = true }
                    }
                    if (showAccountSearch) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = accountInput,
                                onValueChange = { v -> if (v.length <= 20) { accountInput = v.trim(); if (v.isBlank()) account = null } },
                                label = { Text(tr("會員帳號")) }, singleLine = true, modifier = Modifier.weight(1f)
                            )
                            Button(onClick = { account = accountInput.lowercase().takeIf { it.isNotBlank() } }) { Text(tr("搜尋")) }
                        }
                    }
                }
            }
            item {
                Card(colors = CardDefaults.cardColors(containerColor = BrandLight)) {
                    Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(tr("筆數"), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text("$total", fontWeight = FontWeight.Bold)
                        }
                        Column(Modifier.weight(1.4f)) {
                            Text(tr("已通過合計"), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(depWhole.format(sum), fontWeight = FontWeight.Bold, color = Up)
                        }
                        TextButton(onClick = { reload++ }, enabled = !loading) { Text(tr("重新整理")) }
                    }
                }
            }
            if (error != null) item { ErrorText(error) }
            if (!loading && error == null && items.isEmpty()) {
                item { Text(tr("查無儲值紀錄"), Modifier.fillMaxWidth().padding(32.dp), textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
            items(items, key = { it.id }) { d ->
                if (rowActions != null && d.status == DepositStatus.PENDING) {
                    DepositRow(d, showAccount = showAccountSearch) { rowActions(d) { reload++ } }
                } else {
                    DepositRow(d, showAccount = showAccountSearch)
                }
            }
            item {
                Box(Modifier.fillMaxWidth().padding(8.dp), contentAlignment = Alignment.Center) {
                    when {
                        loading -> CircularProgressIndicator(Modifier.size(28.dp))
                        items.size < total -> OutlinedButton(onClick = { scope.launch { fetch(page + 1) } }) { Text(trf("載入更多（{0} / {1}）", items.size, total)) }
                        items.isNotEmpty() -> Text(trf("已顯示全部 {0} 筆", total), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
    if (showPicker) DayPickerDialog(date, tr("選擇申請日期（台灣時間）"), onDismiss = { showPicker = false }) { date = it; showPicker = false }
}

/** 選擇日期（yyyy-MM-dd，台灣時間，不可選未來日期） */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DayPickerDialog(current: String?, title: String, onDismiss: () -> Unit, onPick: (String) -> Unit) {
    val utc = ZoneOffset.UTC
    val today = LocalDate.now(ZoneOffset.ofHours(8))
    val st = rememberDatePickerState(
        initialSelectedDateMillis = (current?.let { LocalDate.parse(it) } ?: today).atStartOfDay(utc).toInstant().toEpochMilli(),
        selectableDates = object : SelectableDates {
            override fun isSelectableDate(utcTimeMillis: Long) = utcTimeMillis <= today.atStartOfDay(utc).toInstant().toEpochMilli()
        }
    )
    DatePickerDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(enabled = st.selectedDateMillis != null, onClick = {
                onPick(Instant.ofEpochMilli(st.selectedDateMillis!!).atZone(utc).toLocalDate().format(depDayFmt))
            }) { Text(tr("確定")) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(tr("取消")) } }
    ) {
        DatePicker(state = st, title = { Text(title, Modifier.padding(start = 24.dp, top = 16.dp)) }, showModeToggle = false)
    }
}
