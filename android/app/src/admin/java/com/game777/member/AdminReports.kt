package com.game777.member

import com.game777.member.i18n.*
import androidx.compose.foundation.background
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
import com.game777.member.data.model.*
import com.game777.member.ui.*
import kotlinx.coroutines.launch
import java.math.BigDecimal
import java.time.LocalDate
import java.time.format.DateTimeFormatter

// ======================================================================
// 管理 APP 查詢頁：平台輸贏結算、注單查詢、玩家查詢、新增玩家統計
// （開獎紀錄直接使用會員 APP 的賽車 / Keno / 每日彩開獎紀錄頁）
// ======================================================================

private val GAMES get() = listOf("race" to tr("競速賽車"), "keno" to "Keno", "lottery" to tr("每日彩"))
private fun gameName(g: String) = GAMES.firstOrNull { it.first == g }?.second ?: g
private val mdFmt = DateTimeFormatter.ofPattern("MM/dd")

@Composable
private fun FChip(label: String, on: Boolean, onClick: () -> Unit) = FilterChip(
    selected = on, onClick = onClick, label = { Text(label) },
    colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Brand, selectedLabelColor = Color.White)
)

@Composable
private fun FilterLine(label: String, content: @Composable RowScope.() -> Unit) {
    Row(
        Modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, Modifier.width(40.dp), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        content()
    }
}

/** 起訖日期（台灣日期）選擇列 */
@Composable
private fun RangeLine(from: String?, to: String?, onChange: (String?, String?) -> Unit) {
    var pick by remember { mutableStateOf<String?>(null) } // "from" / "to"
    FilterLine(tr("期間")) {
        FChip(from ?: tr("起日…"), from != null) { pick = "from" }
        Text(tr("～"))
        FChip(to ?: tr("迄日…"), to != null) { pick = "to" }
        if (from != null || to != null) TextButton(onClick = { onChange(null, null) }) { Text(tr("預設")) }
    }
    pick?.let { which ->
        DayPickerDialog(if (which == "from") from else to, if (which == "from") tr("起始日期（台灣時間）") else tr("結束日期（台灣時間）"),
            onDismiss = { pick = null }) { d ->
            pick = null
            if (which == "from") onChange(d, to?.takeIf { it >= d }) else onChange(from?.takeIf { it <= d }, d)
        }
    }
}

@Composable
private fun Stat(label: String, value: String, modifier: Modifier = Modifier, color: Color = Color.Unspecified) {
    Column(modifier) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, fontWeight = FontWeight.Bold, color = color, maxLines = 1)
    }
}

private fun profitText(v: BigDecimal) = (if (v.signum() > 0) "+" else "") + formatMoney(v)
private fun profitColor(v: BigDecimal) = if (v.signum() >= 0) Up else Down

@Composable
private fun EmptyText(text: String) =
    Text(text, Modifier.fillMaxWidth().padding(32.dp), textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
private fun StatusTag(text: String, color: Color) {
    Surface(shape = RoundedCornerShape(8.dp), color = color.copy(alpha = 0.14f)) {
        Text(text, Modifier.padding(horizontal = 8.dp, vertical = 3.dp), color = color, fontWeight = FontWeight.Bold, fontSize = 13.sp)
    }
}

/** 分頁載入的底部列 */
@Composable
private fun PagerFooter(loading: Boolean, shown: Int, total: Int, onMore: () -> Unit) {
    Box(Modifier.fillMaxWidth().padding(8.dp), contentAlignment = Alignment.Center) {
        when {
            loading -> CircularProgressIndicator(Modifier.size(28.dp))
            shown < total -> OutlinedButton(onClick = onMore) { Text(trf("載入更多（{0} / {1}）", shown, total)) }
            shown > 0 -> Text(trf("已顯示全部 {0} 筆", total), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

// ---------------------------------------------------------------------
// 平台輸贏結算（每日 / 每週 / 每月）
// ---------------------------------------------------------------------

@Composable
fun AdminReportScreen(onNavigate: (MainSection) -> Unit, onLogout: () -> Unit) {
    val repo = appRepo()
    var unit by rememberSaveable { mutableStateOf("day") }
    var from by rememberSaveable { mutableStateOf<String?>(null) }
    var to by rememberSaveable { mutableStateOf<String?>(null) }
    var data by remember { mutableStateOf<AdminReport?>(null) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var reload by remember { mutableIntStateOf(0) }

    LaunchedEffect(unit, from, to, reload) {
        loading = true
        error = null
        try { data = repo.adminReport(unit, from, to) } catch (e: Throwable) { error = friendlyError(e) } finally { loading = false }
    }

    MainScaffold(title = MainSection.AdminReport.title, current = MainSection.AdminReport, onNavigate = onNavigate, onLogout = onLogout) { pad ->
        LazyColumn(Modifier.padding(pad).fillMaxSize(), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    FilterLine(tr("單位")) {
                        listOf("day" to tr("每日"), "week" to tr("每週"), "month" to tr("每月")).forEach { (k, v) -> FChip(v, unit == k) { unit = k } }
                    }
                    RangeLine(from, to) { f, t -> from = f; to = t }
                    Text(
                        tr("依下注時間（台灣時間）統計；平台輸贏 = 已開獎投注 − 派彩，正數為平台贏。"),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            data?.let { d ->
                item {
                    Card(colors = CardDefaults.cardColors(containerColor = BrandLight)) {
                        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(trf("{0} ～ {1} 合計", d.from, d.to), Modifier.weight(1f), fontWeight = FontWeight.Bold)
                                TextButton(onClick = { reload++ }, enabled = !loading) { Text(tr("重新整理")) }
                            }
                            Row {
                                Stat(tr("平台輸贏"), profitText(d.total.profit), Modifier.weight(1f), profitColor(d.total.profit))
                                Stat(tr("有效投注"), formatMoney(d.total.bet), Modifier.weight(1f))
                                Stat(tr("派彩"), formatMoney(d.total.payout), Modifier.weight(1f))
                            }
                            Row {
                                Stat(tr("注單數"), "${d.total.count}", Modifier.weight(1f))
                                Stat(tr("下注人數"), "${d.total.players}", Modifier.weight(1f))
                                Stat(tr("儲值通過"), formatMoney(d.deposit), Modifier.weight(1f))
                            }
                        }
                    }
                }
            }
            if (error != null) item { ErrorText(error) }
            if (loading && data == null) item { Box(Modifier.fillMaxWidth().padding(24.dp), Alignment.Center) { CircularProgressIndicator() } }
            data?.let { d ->
                if (d.rows.isEmpty()) item { EmptyText(tr("此期間沒有投注")) }
                items(d.rows, key = { it.period }) { row -> ReportRowCard(d.unit, row) }
            }
        }
    }
}

private fun periodLabel(unit: String, p: String): String = when (unit) {
    "week" -> runCatching { val d = LocalDate.parse(p); trf("{0} {1} ～ {2}", p.take(4), d.format(mdFmt), d.plusDays(6).format(mdFmt)) }.getOrDefault(p)
    "month" -> p.replace("-", tr(" 年 ")) + tr(" 月")
    else -> runCatching { val d = LocalDate.parse(p); p + tr("（") + d.dayOfWeek.getDisplayName(java.time.format.TextStyle.SHORT, Lang.current.locale) + tr("）") }.getOrDefault(p)
}

@Composable
private fun ReportRowCard(unit: String, row: ReportRow) {
    var open by remember { mutableStateOf(false) }
    OutlinedCard(onClick = { open = !open }, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(periodLabel(unit, row.period), Modifier.weight(1f), fontWeight = FontWeight.Bold)
                Text(profitText(row.total.profit), color = profitColor(row.total.profit), fontWeight = FontWeight.Bold, fontSize = 17.sp)
            }
            Row {
                Stat(tr("有效投注"), formatMoney(row.total.bet), Modifier.weight(1f))
                Stat(tr("派彩"), formatMoney(row.total.payout), Modifier.weight(1f))
                Stat(tr("注單／人數"), trf("{0}／{1}", row.total.count, row.total.players), Modifier.weight(1f))
            }
            if (row.deposit.signum() > 0) {
                Text(trf("儲值通過：{0}", formatMoney(row.deposit)), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (open) {
                HorizontalDivider()
                GAMES.forEach { (g, name) ->
                    val c = row.games?.get(g)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(name, Modifier.width(78.dp), fontWeight = FontWeight.Medium)
                        if (c == null) {
                            Text(tr("無投注"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        } else {
                            Text(
                                trf("投注 {0}・派彩 {1}・{2} 注 {3} 人", formatMoney(c.bet), formatMoney(c.payout), c.count, c.players),
                                Modifier.weight(1f), style = MaterialTheme.typography.bodySmall
                            )
                            Text(profitText(c.profit), color = profitColor(c.profit), fontWeight = FontWeight.Bold, fontSize = 14.sp)
                        }
                    }
                }
            } else {
                Text(tr("點一下查看各遊戲"), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

// ---------------------------------------------------------------------
// 注單查詢（輸贏資訊）
// ---------------------------------------------------------------------

private fun betStatusName(s: Int) = when (s) {
    0 -> tr("扣分處理中"); 1 -> tr("等待開獎"); 2 -> tr("已取消"); 3 -> tr("投注失敗"); 4 -> tr("未中獎")
    5 -> tr("中獎"); 6 -> tr("平局"); 7 -> tr("取消處理中"); 8 -> tr("待確認"); else -> trf("狀態 {0}", s)
}

private fun betStatusColor(s: Int) = when (s) {
    1 -> Color(0xFFE08A00); 4 -> Color(0xFF8A8F8C); 5 -> Up; 2, 3 -> Down; else -> Color(0xFF5E6AD2)
}

private fun betLabel(game: String, b: AdminBet): String = when (game) {
    "race" -> raceTypeName(b.type) + tr("：") +
        if (b.type == "exacta") b.selection.replace("-", " → ") else trf("{0} 號", b.selection)
    "keno" -> when (b.type) {
        "pick" -> trf("選號 {0} 星：{1}", b.selection.split(",").size, b.selection) + (b.hits?.let { trf("（中 {0}）", it) } ?: "")
        "super" -> trf("超級號：{0}", b.selection)
        else -> kenoTypeName(b.type) + tr("：") + kenoSideName(b.selection)
    }
    else -> lotteryTypeName(b.type) + tr("：") +
        if (b.type.startsWith("pick")) b.selection else lotterySideName(b.selection)
}

@Composable
fun AdminBetsScreen(onNavigate: (MainSection) -> Unit, onLogout: () -> Unit) {
    val repo = appRepo()
    val scope = rememberCoroutineScope()
    var game by rememberSaveable { mutableStateOf("race") }
    var status by rememberSaveable { mutableStateOf<Int?>(null) }
    var date by rememberSaveable { mutableStateOf<String?>(null) }
    var accountInput by rememberSaveable { mutableStateOf("") }
    var roundInput by rememberSaveable { mutableStateOf("") }
    var account by rememberSaveable { mutableStateOf<String?>(null) }
    var round by rememberSaveable { mutableStateOf<String?>(null) }
    var showPicker by remember { mutableStateOf(false) }
    val items = remember { mutableStateListOf<AdminBet>() }
    var total by remember { mutableIntStateOf(0) }
    var page by remember { mutableIntStateOf(1) }
    var summary by remember { mutableStateOf<AdminBetSummary?>(null) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var reload by remember { mutableIntStateOf(0) }

    suspend fun fetch(p: Int) {
        loading = true
        error = null
        try {
            val r = repo.adminBets(game, account, date, round, status, p)
            if (p == 1) items.clear()
            items.addAll(r.items)
            total = r.total; page = r.page; summary = r.summary
        } catch (e: Throwable) {
            if (p == 1) { items.clear(); total = 0; summary = null }
            error = friendlyError(e)
        } finally {
            loading = false
        }
    }
    LaunchedEffect(game, status, date, account, round, reload) { fetch(1) }

    MainScaffold(title = MainSection.AdminBets.title, current = MainSection.AdminBets, onNavigate = onNavigate, onLogout = onLogout) { pad ->
        LazyColumn(Modifier.padding(pad).fillMaxSize(), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    FilterLine(tr("遊戲")) {
                        GAMES.forEach { (k, v) -> FChip(v, game == k) { game = k; if (status == 2 && k != "lottery") status = null } }
                    }
                    FilterLine(tr("結果")) {
                        FChip(tr("全部"), status == null) { status = null }
                        (listOf(1, 5, 4) + if (game == "lottery") listOf(2) else emptyList()).forEach { s ->
                            FChip(betStatusName(s), status == s) { status = s }
                        }
                    }
                    FilterLine(tr("日期")) {
                        FChip(tr("全部"), date == null) { date = null }
                        FChip(date ?: tr("選擇日期…"), date != null) { showPicker = true }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = accountInput, onValueChange = { v -> if (v.length <= 20) { accountInput = v.trim(); if (v.isBlank()) account = null } },
                            label = { Text(tr("會員帳號")) }, singleLine = true, modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = roundInput, onValueChange = { v -> if (v.length <= 12 && v.all(Char::isDigit)) { roundInput = v; if (v.isBlank()) round = null } },
                            label = { Text(tr("期號")) }, singleLine = true, modifier = Modifier.weight(1f)
                        )
                        Button(onClick = {
                            account = accountInput.lowercase().takeIf { it.isNotBlank() }
                            round = roundInput.takeIf { it.isNotBlank() }
                        }) { Text(tr("搜尋")) }
                    }
                }
            }
            item {
                Card(colors = CardDefaults.cardColors(containerColor = BrandLight)) {
                    Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Stat(tr("筆數"), "$total", Modifier.weight(1f))
                            Stat(tr("平台輸贏"), summary?.let { profitText(it.profit) } ?: "-", Modifier.weight(1.3f),
                                summary?.let { profitColor(it.profit) } ?: Color.Unspecified)
                            TextButton(onClick = { reload++ }, enabled = !loading) { Text(tr("重新整理")) }
                        }
                        Row {
                            Stat(tr("有效投注"), summary?.let { formatMoney(it.bet) } ?: "-", Modifier.weight(1f))
                            Stat(tr("已開獎投注"), summary?.let { formatMoney(it.settled) } ?: "-", Modifier.weight(1f))
                            Stat(tr("派彩"), summary?.let { formatMoney(it.payout) } ?: "-", Modifier.weight(1f))
                        }
                    }
                }
            }
            if (error != null) item { ErrorText(error) }
            if (!loading && error == null && items.isEmpty()) item { EmptyText(tr("查無注單")) }
            items(items, key = { it.id }) { b -> AdminBetRow(game, b) }
            item { PagerFooter(loading, items.size, total) { scope.launch { fetch(page + 1) } } }
        }
    }
    if (showPicker) DayPickerDialog(date, tr("下注日期（台灣時間）"), onDismiss = { showPicker = false }) { date = it; showPicker = false }
}

@Composable
private fun AdminBetRow(game: String, b: AdminBet) {
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(b.account, Modifier.weight(1f), fontWeight = FontWeight.Bold, color = Brand)
                StatusTag(betStatusName(b.status), betStatusColor(b.status))
            }
            Text(betLabel(game, b), fontWeight = FontWeight.Medium)
            Row {
                Stat(tr("投注"), formatMoney(b.amount), Modifier.weight(1f))
                Stat(if (game == "keno" && b.type == "pick") tr("最高賠率") else tr("賠率"), oddsText(b.odds), Modifier.weight(1f))
                Stat(tr("派彩"), formatMoney(b.payout), Modifier.weight(1f), if (b.payout.signum() > 0) Up else Color.Unspecified)
            }
            Text(
                trf("期號 {0}・{1}・#{2}", b.round, depTime(b.createdAt), b.id) + (b.ip?.takeIf { it.isNotEmpty() }?.let { "・$it" } ?: ""),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

// ---------------------------------------------------------------------
// 玩家查詢
// ---------------------------------------------------------------------

@Composable
fun AdminUsersScreen(onNavigate: (MainSection) -> Unit, onLogout: () -> Unit) {
    val repo = appRepo()
    val scope = rememberCoroutineScope()
    var input by rememberSaveable { mutableStateOf("") }
    var account by rememberSaveable { mutableStateOf<String?>(null) }
    var from by rememberSaveable { mutableStateOf<String?>(null) }
    var to by rememberSaveable { mutableStateOf<String?>(null) }
    val items = remember { mutableStateListOf<AdminUser>() }
    var total by remember { mutableIntStateOf(0) }
    var page by remember { mutableIntStateOf(1) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    var creditFor by remember { mutableStateOf<String?>(null) } // 非 null = 顯示加點視窗（"" = 自行輸入帳號）
    var creditMsg by remember { mutableStateOf<String?>(null) }

    suspend fun fetch(p: Int) {
        loading = true
        error = null
        try {
            val r = repo.adminUsers(account, from, to, p)
            if (p == 1) items.clear()
            items.addAll(r.items)
            total = r.total; page = r.page
        } catch (e: Throwable) {
            error = friendlyError(e)
        } finally {
            loading = false
        }
    }
    LaunchedEffect(account, from, to, reload) { fetch(1) }

    MainScaffold(title = MainSection.AdminUsers.title, current = MainSection.AdminUsers, onNavigate = onNavigate, onLogout = onLogout) { pad ->
        LazyColumn(Modifier.padding(pad).fillMaxSize(), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = input, onValueChange = { v -> if (v.length <= 20) { input = v.trim(); if (v.isBlank()) account = null } },
                            label = { Text(tr("帳號（開頭符合）")) }, singleLine = true, modifier = Modifier.weight(1f)
                        )
                        Button(onClick = { account = input.lowercase().takeIf { it.isNotBlank() } }) { Text(tr("搜尋")) }
                    }
                    RangeLine(from, to) { f, t -> from = f; to = t }
                    Text(tr("期間為帳號建立日期；不選則顯示全部玩家"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            item {
                Card(colors = CardDefaults.cardColors(containerColor = BrandLight)) {
                    Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Stat(tr("符合的帳號"), "$total", Modifier.weight(1f))
                        FilledTonalButton(onClick = { creditFor = "" }) { Text(tr("玩家加點")) }
                        TextButton(onClick = { reload++ }, enabled = !loading) { Text(tr("重新整理")) }
                    }
                }
            }
            creditMsg?.let { m -> item { Text(m, color = Up, fontWeight = FontWeight.Bold) } }
            if (error != null) item { ErrorText(error) }
            if (!loading && error == null && items.isEmpty()) item { EmptyText(tr("查無玩家")) }
            items(items, key = { it.id }) { u -> AdminUserRow(u) { creditFor = u.account } }
            item { PagerFooter(loading, items.size, total) { scope.launch { fetch(page + 1) } } }
        }
    }
    creditFor?.let { acc ->
        AdminCreditDialog(acc, onDismiss = { creditFor = null }) { r ->
            creditFor = null
            creditMsg = trf("已為 {0} 加 {1} 點，目前餘額 {2}", r.account, formatMoney(r.amount), formatMoney(r.balance))
            reload++
        }
    }
}

/** 管理員加點視窗：填寫 → 確認 → 送出。requestId 在視窗開啟時產生，重試也沿用，後端保證只加點一次。 */
@Composable
private fun AdminCreditDialog(initialAccount: String, onDismiss: () -> Unit, onDone: (AdminCreditResult) -> Unit) {
    val repo = appRepo()
    val scope = rememberCoroutineScope()
    val requestId = remember { java.util.UUID.randomUUID().toString() }
    var account by remember { mutableStateOf(initialAccount) }
    var amount by remember { mutableStateOf("") }
    var reason by remember { mutableStateOf("") }
    var confirming by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    val accountOk = Regex("^[a-z0-9_]{4,20}$").matches(account)
    val amountVal = amount.toBigDecimalOrNull()
    val amountOk = Regex("^\\d{1,7}(\\.\\d{1,2})?$").matches(amount) && amountVal != null &&
        amountVal > BigDecimal.ZERO && amountVal <= BigDecimal(1_000_000)
    val reasonOk = reason.isNotBlank() && reason.length <= 100

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(if (confirming) tr("確認加點") else tr("玩家加點")) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!confirming) {
                    OutlinedTextField(
                        value = account, onValueChange = { if (it.length <= 20) account = it.trim().lowercase() },
                        label = { Text(tr("會員帳號")) }, singleLine = true, enabled = initialAccount.isEmpty(),
                        isError = account.isNotEmpty() && !accountOk, modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = amount, onValueChange = { if (it.length <= 10) amount = it.trim() },
                        label = { Text(tr("加點金額")) }, singleLine = true,
                        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Decimal),
                        isError = amount.isNotEmpty() && !amountOk, modifier = Modifier.fillMaxWidth()
                    )
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("100", "500", "1000", "5000", "10000").forEach { v -> FChip(v, amount == v) { amount = v } }
                    }
                    OutlinedTextField(
                        value = reason, onValueChange = { if (it.length <= 100) reason = it },
                        label = { Text(tr("加點原因（必填，會員看得到）")) }, modifier = Modifier.fillMaxWidth()
                    )
                    Text(tr("單次最多 1000000 點；加點會記錄為已通過的儲值，並記下操作的管理員"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    Text(trf("會員帳號：{0}", account), fontWeight = FontWeight.Bold)
                    Text(trf("加點金額：{0} 點", formatMoney(amountVal ?: BigDecimal.ZERO)), fontWeight = FontWeight.Bold, color = Up, fontSize = 18.sp)
                    Text(trf("原因：{0}", reason.trim()))
                    Text(tr("送出後點數會立即加入會員主帳戶，無法撤回。"), color = Down, style = MaterialTheme.typography.bodySmall)
                }
                error?.let { ErrorText(it) }
            }
        },
        confirmButton = {
            if (!confirming) {
                Button(onClick = { error = null; confirming = true }, enabled = accountOk && amountOk && reasonOk) { Text(tr("下一步")) }
            } else {
                Button(enabled = !busy, onClick = {
                    busy = true; error = null
                    scope.launch {
                        try { onDone(repo.adminCredit(account, amount, reason.trim(), requestId)) }
                        catch (e: Throwable) { error = friendlyError(e) }
                        finally { busy = false }
                    }
                }) { Text(if (busy) tr("處理中…") else tr("確定加點")) }
            }
        },
        dismissButton = {
            TextButton(enabled = !busy, onClick = { if (confirming) confirming = false else onDismiss() }) {
                Text(if (confirming) tr("返回修改") else tr("取消"))
            }
        }
    )
}

@Composable
private fun AdminUserRow(u: AdminUser, onCredit: () -> Unit) {
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(u.account, Modifier.weight(1f), fontWeight = FontWeight.Bold, fontSize = 16.sp, color = Brand)
                if (u.role == 1) StatusTag(tr("管理員"), Color(0xFF5E6AD2))
                if (u.status == 1) StatusTag(tr("正常"), Up) else StatusTag(tr("停用"), Down)
                if (u.status == 1) OutlinedButton(onClick = onCredit, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp), modifier = Modifier.height(30.dp)) {
                    Text(tr("加點"), fontSize = 13.sp)
                }
            }
            Row {
                Stat(tr("主帳戶點數"), formatMoney(u.balance), Modifier.weight(1f))
                Stat(tr("會員編號"), "#${u.id}", Modifier.weight(1f))
            }
            val sub = MaterialTheme.typography.bodySmall
            val gray = MaterialTheme.colorScheme.onSurfaceVariant
            Text(trf("建立時間：{0}", depTime(u.createdAt)) + (u.registerIp?.takeIf { it.isNotEmpty() }?.let { trf("（{0}）", it) } ?: ""), style = sub, color = gray)
            Text(
                tr("最後登入：") + (u.lastLoginAt?.let { depTime(it) + (u.lastLoginIp?.takeIf { ip -> ip.isNotEmpty() }?.let { ip -> trf("（{0}）", ip) } ?: "") } ?: tr("尚未登入")),
                style = sub, color = gray
            )
        }
    }
}

// ---------------------------------------------------------------------
// 新增玩家統計（每日 / 每月）
// ---------------------------------------------------------------------

@Composable
fun AdminUserStatsScreen(onNavigate: (MainSection) -> Unit, onLogout: () -> Unit) {
    val repo = appRepo()
    var unit by rememberSaveable { mutableStateOf("day") }
    var from by rememberSaveable { mutableStateOf<String?>(null) }
    var to by rememberSaveable { mutableStateOf<String?>(null) }
    var data by remember { mutableStateOf<AdminUserStats?>(null) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var reload by remember { mutableIntStateOf(0) }

    LaunchedEffect(unit, from, to, reload) {
        loading = true
        error = null
        try { data = repo.adminUserStats(unit, from, to) } catch (e: Throwable) { error = friendlyError(e) } finally { loading = false }
    }

    MainScaffold(title = MainSection.AdminUserStats.title, current = MainSection.AdminUserStats, onNavigate = onNavigate, onLogout = onLogout) { pad ->
        LazyColumn(Modifier.padding(pad).fillMaxSize(), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    FilterLine(tr("單位")) {
                        listOf("day" to tr("每日"), "month" to tr("每月")).forEach { (k, v) -> FChip(v, unit == k) { unit = k } }
                    }
                    RangeLine(from, to) { f, t -> from = f; to = t }
                    Text(tr("只統計會員帳號（不含管理員），依帳號建立時間（台灣時間）"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            data?.let { d ->
                item {
                    Card(colors = CardDefaults.cardColors(containerColor = BrandLight)) {
                        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(trf("{0} ～ {1}", d.from, d.to), Modifier.weight(1f), fontWeight = FontWeight.Bold)
                                TextButton(onClick = { reload++ }, enabled = !loading) { Text(tr("重新整理")) }
                            }
                            Row {
                                Stat(tr("期間新增"), trf("{0} 人", d.inRange), Modifier.weight(1f), Up)
                                Stat(tr("目前全部玩家"), trf("{0} 人", d.allPlayers), Modifier.weight(1f))
                            }
                        }
                    }
                }
            }
            if (error != null) item { ErrorText(error) }
            if (loading && data == null) item { Box(Modifier.fillMaxWidth().padding(24.dp), Alignment.Center) { CircularProgressIndicator() } }
            data?.let { d ->
                if (d.rows.isEmpty()) item { EmptyText(tr("此期間沒有新增玩家")) }
                val max = d.rows.maxOfOrNull { it.count }?.coerceAtLeast(1) ?: 1
                items(d.rows, key = { it.period }) { r ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(periodLabel(d.unit, r.period), Modifier.width(150.dp), style = MaterialTheme.typography.bodyMedium)
                        Box(Modifier.weight(1f).height(18.dp)) {
                            Box(
                                Modifier.fillMaxHeight().fillMaxWidth(r.count.toFloat() / max)
                                    .background(Brand.copy(alpha = 0.75f), RoundedCornerShape(4.dp))
                            )
                        }
                        Text(trf("{0} 人", r.count), Modifier.width(56.dp), textAlign = TextAlign.End, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}
