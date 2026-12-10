package com.game777.member.ui

import com.game777.member.i18n.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.game777.member.data.ApiException
import com.game777.member.data.ErrorCode
import com.game777.member.data.model.OrderStatus
import com.game777.member.data.model.OrderType
import com.game777.member.data.model.TransferResp
import com.game777.member.data.model.WalletOrder
import kotlinx.coroutines.launch
import java.math.BigDecimal
import java.math.RoundingMode
import java.text.DecimalFormat
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

private val intFormat = DecimalFormat("#,##0")
private val amountInputRe = Regex("""^\d{0,9}(\.\d{0,2})?$""")

// ======================================================================
// ======================================================================

// ======================================================================
// 交易紀錄查詢
// ======================================================================

private val dayFmt = DateTimeFormatter.ofPattern("yyyy-MM-dd")
private val showDayFmt = DateTimeFormatter.ofPattern("yyyy/MM/dd")
private val timeFmt = DateTimeFormatter.ofPattern("yyyy/MM/dd HH:mm:ss").withZone(ZoneId.systemDefault())
private val twZone: ZoneId = ZoneOffset.ofHours(8) // 後端日期篩選以台灣時間為準

private enum class DateRange(private val zh: String) { Today("今天"), Week("近 7 天"), Month("近 30 天"), Custom("自訂") ; val label: String get() = tr(zh) }

/** 交易來源（wallet_orders.source） */
fun orderSourceName(s: String?) = when (s) {
    "tigame_in" -> tr("主帳戶 → TiGame（進入遊戲）")
    "tigame_out" -> tr("TiGame → 主帳戶（離開遊戲）")
    "manual" -> tr("舊版手動上下分")
    "lottery_bet" -> tr("彩票投注")
    "lottery_cancel" -> tr("彩票取消退回")
    "lottery_win" -> tr("彩票中獎派彩")
    "lottery_tie" -> tr("彩票平局退回")
    "race_bet" -> tr("賽車投注")
    "race_win" -> tr("賽車中獎派彩")
    "keno_bet" -> tr("Keno 投注")
    "keno_win" -> tr("Keno 中獎派彩")
    else -> null
}

fun orderStatusName(s: Int) = when (s) {
    OrderStatus.SUCCESS -> tr("成功")
    OrderStatus.FAILED -> tr("失敗")
    OrderStatus.UNKNOWN -> tr("待確認")
    else -> tr("處理中")
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OrdersScreen(onNavigate: (MainSection) -> Unit, onLogout: () -> Unit) {
    val repo = appRepo()
    val scope = rememberCoroutineScope()
    var type by rememberSaveable { mutableIntStateOf(0) }      // 0=全部 2=上分 3=下分
    var status by rememberSaveable { mutableIntStateOf(-1) }   // -1=全部
    var range by rememberSaveable { mutableStateOf(DateRange.Week) }
    var customFrom by rememberSaveable { mutableStateOf<String?>(null) }
    var customTo by rememberSaveable { mutableStateOf<String?>(null) }
    var showPicker by remember { mutableStateOf(false) }
    var reload by remember { mutableIntStateOf(0) }

    val items = remember { mutableStateListOf<WalletOrder>() }
    var total by remember { mutableIntStateOf(0) }
    var page by remember { mutableIntStateOf(1) }
    var sumDep by remember { mutableStateOf(BigDecimal.ZERO) }
    var sumWd by remember { mutableStateOf(BigDecimal.ZERO) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    val today = LocalDate.now(twZone)
    val (from, to) = when (range) {
        DateRange.Today -> today.format(dayFmt) to today.format(dayFmt)
        DateRange.Week -> today.minusDays(6).format(dayFmt) to today.format(dayFmt)
        DateRange.Month -> today.minusDays(29).format(dayFmt) to today.format(dayFmt)
        DateRange.Custom -> customFrom to customTo
    }

    suspend fun load(p: Int) {
        loading = true
        error = null
        try {
            val r = repo.walletOrders(type, status, from, to, p)
            if (p == 1) items.clear()
            items.addAll(r.items)
            total = r.total; page = r.page; sumDep = r.sumDeposit; sumWd = r.sumWithdraw
        } catch (e: Throwable) {
            error = friendlyError(e)
        } finally {
            loading = false
        }
    }
    LaunchedEffect(type, status, from, to, reload) { load(1) }

    MainScaffold(title = MainSection.Orders.title, current = MainSection.Orders, onNavigate = onNavigate, onLogout = onLogout) { pad ->
        LazyColumn(
            Modifier.padding(pad).fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // ---- TiGame 遊戲內點數 ----
            item { TigameBalanceCard() }
            // ---- 篩選 ----
            item {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    FilterRow(tr("類型"), listOf(0 to tr("全部"), OrderType.DEPOSIT to tr("轉入遊戲"), OrderType.WITHDRAW to tr("轉回主帳戶")), type) { type = it }
                    FilterRow(
                        tr("狀態"),
                        listOf(-1 to tr("全部"), OrderStatus.SUCCESS to tr("成功"), OrderStatus.FAILED to tr("失敗"), OrderStatus.UNKNOWN to tr("待確認"), OrderStatus.PENDING to tr("處理中")),
                        status
                    ) { status = it }
                    FilterRow(tr("日期"), DateRange.entries.map { it.ordinal to it.label }, range.ordinal) {
                        if (it == DateRange.Custom.ordinal) showPicker = true else range = DateRange.entries[it]
                    }
                    if (from != null && to != null) {
                        Text(
                            trf("{0} ～ {1}（台灣時間）", LocalDate.parse(from).format(showDayFmt), LocalDate.parse(to).format(showDayFmt)),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
            // ---- 合計 ----
            item {
                Card(colors = CardDefaults.cardColors(containerColor = BrandLight)) {
                    Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                        SummaryCell(tr("筆數"), total.toString(), TextStrong, Modifier.weight(1f))
                        SummaryCell(tr("轉入合計"), formatMoney(sumDep), Up, Modifier.weight(1.3f))
                        SummaryCell(tr("轉回合計"), formatMoney(sumWd), Down, Modifier.weight(1.3f))
                        TextButton(onClick = { reload++ }, enabled = !loading) { Text(tr("重新整理")) }
                    }
                }
            }
            if (error != null) item { ErrorText(error) }
            if (!loading && error == null && items.isEmpty()) {
                item {
                    Text(tr("查無交易紀錄"), Modifier.fillMaxWidth().padding(32.dp), textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            items(items, key = { it.orderId }) { OrderRow(it) }
            item {
                Box(Modifier.fillMaxWidth().padding(8.dp), contentAlignment = Alignment.Center) {
                    when {
                        loading -> CircularProgressIndicator(Modifier.size(28.dp))
                        items.size < total -> OutlinedButton(onClick = { scope.launch { load(page + 1) } }) {
                            Text(trf("載入更多（{0} / {1}）", items.size, total))
                        }
                        items.isNotEmpty() -> Text(trf("已顯示全部 {0} 筆", total), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }

    if (showPicker) {
        val utc = ZoneOffset.UTC
        val st = rememberDateRangePickerState(
            initialSelectedStartDateMillis = customFrom?.let { LocalDate.parse(it).atStartOfDay(utc).toInstant().toEpochMilli() },
            initialSelectedEndDateMillis = customTo?.let { LocalDate.parse(it).atStartOfDay(utc).toInstant().toEpochMilli() },
            selectableDates = object : SelectableDates {
                override fun isSelectableDate(utcTimeMillis: Long) = utcTimeMillis <= today.atStartOfDay(utc).toInstant().toEpochMilli()
            }
        )
        val s = st.selectedStartDateMillis?.let { Instant.ofEpochMilli(it).atZone(utc).toLocalDate() }
        val e = st.selectedEndDateMillis?.let { Instant.ofEpochMilli(it).atZone(utc).toLocalDate() }
        val tooLong = s != null && e != null && e.toEpochDay() - s.toEpochDay() > 91
        DatePickerDialog(
            onDismissRequest = { showPicker = false },
            confirmButton = {
                TextButton(enabled = s != null && !tooLong, onClick = {
                    customFrom = s!!.format(dayFmt)
                    customTo = (e ?: s).format(dayFmt)
                    range = DateRange.Custom
                    showPicker = false
                }) { Text(tr("確定")) }
            },
            dismissButton = { TextButton(onClick = { showPicker = false }) { Text(tr("取消")) } }
        ) {
            DateRangePicker(
                state = st,
                title = { Text(tr("選擇查詢區間（最多 92 天）"), Modifier.padding(start = 24.dp, top = 16.dp)) },
                headline = {
                    Text(
                        if (tooLong) tr("區間超過 92 天") else trf("{0} ～ {1}", s?.format(showDayFmt) ?: tr("起日"), e?.format(showDayFmt) ?: tr("迄日")),
                        Modifier.padding(start = 24.dp, bottom = 8.dp),
                        color = if (tooLong) MaterialTheme.colorScheme.error else Color.Unspecified
                    )
                },
                showModeToggle = false,
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FilterRow(label: String, options: List<Pair<Int, String>>, selected: Int, onSelect: (Int) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.width(40.dp), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            options.forEach { (v, t) ->
                FilterChip(
                    selected = v == selected, onClick = { onSelect(v) }, label = { Text(t) },
                    colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Brand, selectedLabelColor = Color.White)
                )
            }
        }
    }
}

@Composable
private fun SummaryCell(label: String, value: String, color: Color, modifier: Modifier) {
    Column(modifier) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, fontWeight = FontWeight.Bold, color = color, fontSize = 15.sp)
    }
}

@Composable
private fun OrderRow(o: WalletOrder) {
    val dep = o.type == OrderType.DEPOSIT
    val statusColor = when (o.status) {
        OrderStatus.SUCCESS -> Up
        OrderStatus.FAILED -> Down
        else -> Color(0xFFE08A00)
    }
    val time = runCatching { timeFmt.format(Instant.parse(o.createdAt)) }.getOrDefault(o.createdAt)
    OutlinedCard {
        Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Surface(shape = RoundedCornerShape(8.dp), color = if (dep) BrandLight else Color(0xFFFBE3E3)) {
                Text(
                    if (dep) tr("轉入") else tr("轉回"),
                    Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    color = if (dep) Up else Down, fontWeight = FontWeight.Bold
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(time, style = MaterialTheme.typography.bodyMedium)
                orderSourceName(o.source)?.let {
                    Text(it, style = MaterialTheme.typography.labelMedium, color = Color(0xFF8E52C9), fontWeight = FontWeight.Bold)
                }
                Text(o.orderId, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                o.balanceAfter?.let {
                    Text(trf("交易後餘額 {0}", formatMoney(it)), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Column(horizontalAlignment = Alignment.End) {
                Text(
                    (if (dep) "+" else "-") + formatMoney(o.amount),
                    fontWeight = FontWeight.Bold, fontSize = 17.sp,
                    color = if (o.status == OrderStatus.SUCCESS) (if (dep) Up else Down) else MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(orderStatusName(o.status), style = MaterialTheme.typography.labelMedium, color = statusColor)
            }
        }
    }
}

/** TiGame 遊戲內點數（正常情況離開遊戲後為 0；若不為 0 可按「轉回主帳戶」） */
@Composable
private fun TigameBalanceCard() {
    val repo = appRepo()
    val scope = rememberCoroutineScope()
    var bal by remember { mutableStateOf<BigDecimal?>(null) }
    var busy by remember { mutableStateOf(false) }
    var msg by remember { mutableStateOf<String?>(null) }
    suspend fun load() { bal = runCatching { repo.tigameBalance() }.getOrNull() }
    LaunchedEffect(Unit) { load() }
    OutlinedCard(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(tr("TiGame 遊戲內點數"), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(bal?.let { formatMoney(it) } ?: "--", fontWeight = FontWeight.Bold, fontSize = 18.sp)
                Text(msg ?: tr("進入遊戲時主帳戶整數點數轉入，離開時整數點數轉回（只轉整數，小數不轉）"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            OutlinedButton(onClick = {
                busy = true
                scope.launch {
                    val r = repo.recallTigame()
                    msg = when {
                        r == null -> tr("轉回失敗，請稍後再試")
                        r.recalled.signum() == 0 -> tr("遊戲內點數不足 1 點，不需轉回")
                        else -> trf("已轉回 {0} 點", formatMoney(r.recalled))
                    }
                    load()
                    busy = false
                }
            }, enabled = !busy && (bal ?: BigDecimal.ZERO) >= BigDecimal.ONE) { Text(tr("轉回主帳戶")) }
        }
    }
}
