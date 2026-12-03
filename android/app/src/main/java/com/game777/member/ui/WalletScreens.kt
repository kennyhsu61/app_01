package com.game777.member.ui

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
// 上分 / 下分
// ======================================================================

@Composable
fun WalletScreen(onOrders: () -> Unit, onNavigate: (MainSection) -> Unit, onLogout: () -> Unit) {
    val repo = appRepo()
    val scope = rememberCoroutineScope()
    val bal by repo.balance.collectAsState()
    var tab by rememberSaveable { mutableIntStateOf(0) } // 0=上分 1=下分
    var options by remember { mutableStateOf<List<Int>>(emptyList()) }
    var optionsError by remember { mutableStateOf<String?>(null) }
    var selected by rememberSaveable { mutableStateOf<Int?>(null) }
    var input by rememberSaveable { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var confirm by remember { mutableStateOf<Pair<Int, BigDecimal>?>(null) } // (類型, 金額)
    var result by remember { mutableStateOf<TransferResp?>(null) }
    var unknown by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        repo.refreshBalance()
        try {
            options = repo.depositOptions()
        } catch (e: Throwable) {
            optionsError = friendlyError(e)
        }
    }

    // 下分輸入檢查：格式、> 0、不可超過目前餘額
    val withdrawAmount = input.toBigDecimalOrNull()
    val balanceValue = bal.value
    val withdrawError = when {
        input.isEmpty() -> null
        withdrawAmount == null || withdrawAmount.signum() <= 0 -> "請輸入大於 0 的金額"
        balanceValue != null && withdrawAmount > balanceValue -> "下分金額超過目前遊戲餘額（${formatMoney(balanceValue)}）"
        else -> null
    }

    fun submit(type: Int, amount: BigDecimal) {
        busy = true
        error = null
        scope.launch {
            try {
                result = if (type == OrderType.DEPOSIT) repo.deposit(amount) else repo.withdraw(amount)
                if (type == OrderType.DEPOSIT) selected = null else input = ""
            } catch (e: ApiException) {
                if (e.code == ErrorCode.TRANSFER_UNKNOWN) unknown = e.message else error = friendlyError(e)
            } catch (e: Throwable) {
                error = friendlyError(e)
            } finally {
                busy = false
            }
        }
    }

    MainScaffold(title = MainSection.Wallet.title, current = MainSection.Wallet, onNavigate = onNavigate, onLogout = onLogout) { pad ->
        Column(
            Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // 上方：目前遊戲餘額
            Card(colors = CardDefaults.cardColors(containerColor = BrandLight)) {
                Column(Modifier.padding(16.dp)) {
                    Text(repo.currentAccount.orEmpty(), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(6.dp))
                    BalanceRow(large = true)
                }
            }

            TabRow(selectedTabIndex = tab) {
                listOf("上分", "下分").forEachIndexed { i, t ->
                    Tab(selected = tab == i, onClick = { tab = i; error = null }, text = { Text(t, fontWeight = FontWeight.Bold) })
                }
            }

            if (tab == 0) {
                Text("選擇上分金額", style = MaterialTheme.typography.titleSmall)
                if (optionsError != null) ErrorText(optionsError)
                options.chunked(3).forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        row.forEach { v ->
                            val on = selected == v
                            OutlinedCard(
                                onClick = { selected = v; error = null },
                                enabled = !busy,
                                border = BorderStroke(if (on) 2.dp else 1.dp, if (on) Brand else MaterialTheme.colorScheme.outlineVariant),
                                colors = CardDefaults.outlinedCardColors(containerColor = if (on) BrandLight else MaterialTheme.colorScheme.surface),
                                modifier = Modifier.weight(1f).height(64.dp)
                            ) {
                                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                    Text(intFormat.format(v), fontSize = 20.sp, fontWeight = FontWeight.Bold, color = if (on) Brand else TextStrong)
                                }
                            }
                        }
                        repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
                ErrorText(error)
                LoadingButton(
                    text = selected?.let { "確認上分 ${intFormat.format(it)}" } ?: "請選擇金額",
                    loading = busy, loadingText = "上分處理中…", enabled = selected != null
                ) { selected?.let { confirm = OrderType.DEPOSIT to BigDecimal(it) } }
            } else {
                Text("輸入下分金額", style = MaterialTheme.typography.titleSmall)
                OutlinedTextField(
                    value = input,
                    onValueChange = { v -> if (amountInputRe.matches(v)) { input = v; error = null } },
                    label = { Text("下分金額") },
                    placeholder = { Text("最多兩位小數") },
                    singleLine = true,
                    enabled = !busy,
                    isError = withdrawError != null,
                    supportingText = { Text(withdrawError ?: (balanceValue?.let { "可下分：${formatMoney(it)}" } ?: "請先更新餘額")) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    trailingIcon = {
                        TextButton(
                            onClick = { balanceValue?.let { input = it.setScale(2, RoundingMode.DOWN).stripTrailingZeros().toPlainString() } },
                            enabled = !busy && balanceValue != null && balanceValue.signum() > 0
                        ) { Text("全部") }
                    },
                    modifier = Modifier.fillMaxWidth()
                )
                ErrorText(error)
                LoadingButton(
                    text = "確認下分",
                    loading = busy, loadingText = "下分處理中…",
                    enabled = withdrawAmount != null && withdrawAmount.signum() > 0 && withdrawError == null && balanceValue != null && !bal.loading
                ) { withdrawAmount?.let { confirm = OrderType.WITHDRAW to it } }
            }

            TextButton(onClick = onOrders, modifier = Modifier.align(Alignment.CenterHorizontally)) { Text("查看交易紀錄 ›") }
        }
    }

    confirm?.let { (type, amount) ->
        val name = if (type == OrderType.DEPOSIT) "上分" else "下分"
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text("確認$name") },
            text = { Text("帳號：${repo.currentAccount}\n$name 金額：${formatMoney(amount)}") },
            confirmButton = { TextButton(onClick = { confirm = null; submit(type, amount) }) { Text("確認$name") } },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("取消") } }
        )
    }
    result?.let { r ->
        AlertDialog(
            onDismissRequest = { result = null },
            title = { Text(if (r.type == OrderType.DEPOSIT) "上分成功" else "下分成功") },
            text = {
                Text(buildString {
                    append("金額：${formatMoney(r.amount)}\n")
                    r.balance?.let { append("目前餘額：${formatMoney(it)}\n") }
                    append("單號：${r.orderId}")
                })
            },
            confirmButton = { TextButton(onClick = { result = null }) { Text("確定") } }
        )
    }
    unknown?.let { msg ->
        AlertDialog(
            onDismissRequest = { unknown = null },
            title = { Text("交易確認中") },
            text = { Text(msg) },
            confirmButton = { TextButton(onClick = { unknown = null; onOrders() }) { Text("查看交易紀錄") } },
            dismissButton = { TextButton(onClick = { unknown = null }) { Text("關閉") } }
        )
    }
}

// ======================================================================
// 交易紀錄查詢
// ======================================================================

private val dayFmt = DateTimeFormatter.ofPattern("yyyy-MM-dd")
private val showDayFmt = DateTimeFormatter.ofPattern("yyyy/MM/dd")
private val timeFmt = DateTimeFormatter.ofPattern("yyyy/MM/dd HH:mm:ss").withZone(ZoneId.systemDefault())
private val twZone: ZoneId = ZoneOffset.ofHours(8) // 後端日期篩選以台灣時間為準

private enum class DateRange(val label: String) { Today("今天"), Week("近 7 天"), Month("近 30 天"), Custom("自訂") }

/** 交易來源（wallet_orders.source） */
fun orderSourceName(s: String?) = when (s) {
    "lottery_bet" -> "彩票投注"
    "lottery_cancel" -> "彩票取消退回"
    "lottery_win" -> "彩票中獎派彩"
    "lottery_tie" -> "彩票平局退回"
    "race_bet" -> "賽車投注"
    "race_win" -> "賽車中獎派彩"
    "keno_bet" -> "Keno 投注"
    "keno_win" -> "Keno 中獎派彩"
    else -> null
}

fun orderStatusName(s: Int) = when (s) {
    OrderStatus.SUCCESS -> "成功"
    OrderStatus.FAILED -> "失敗"
    OrderStatus.UNKNOWN -> "待確認"
    else -> "處理中"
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
            // ---- 篩選 ----
            item {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    FilterRow("類型", listOf(0 to "全部", OrderType.DEPOSIT to "上分", OrderType.WITHDRAW to "下分"), type) { type = it }
                    FilterRow(
                        "狀態",
                        listOf(-1 to "全部", OrderStatus.SUCCESS to "成功", OrderStatus.FAILED to "失敗", OrderStatus.UNKNOWN to "待確認", OrderStatus.PENDING to "處理中"),
                        status
                    ) { status = it }
                    FilterRow("日期", DateRange.entries.map { it.ordinal to it.label }, range.ordinal) {
                        if (it == DateRange.Custom.ordinal) showPicker = true else range = DateRange.entries[it]
                    }
                    if (from != null && to != null) {
                        Text(
                            "${LocalDate.parse(from).format(showDayFmt)} ～ ${LocalDate.parse(to).format(showDayFmt)}（台灣時間）",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
            // ---- 合計 ----
            item {
                Card(colors = CardDefaults.cardColors(containerColor = BrandLight)) {
                    Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                        SummaryCell("筆數", total.toString(), TextStrong, Modifier.weight(1f))
                        SummaryCell("成功上分", formatMoney(sumDep), Up, Modifier.weight(1.3f))
                        SummaryCell("成功下分", formatMoney(sumWd), Down, Modifier.weight(1.3f))
                        TextButton(onClick = { reload++ }, enabled = !loading) { Text("重新整理") }
                    }
                }
            }
            if (error != null) item { ErrorText(error) }
            if (!loading && error == null && items.isEmpty()) {
                item {
                    Text("查無交易紀錄", Modifier.fillMaxWidth().padding(32.dp), textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            items(items, key = { it.orderId }) { OrderRow(it) }
            item {
                Box(Modifier.fillMaxWidth().padding(8.dp), contentAlignment = Alignment.Center) {
                    when {
                        loading -> CircularProgressIndicator(Modifier.size(28.dp))
                        items.size < total -> OutlinedButton(onClick = { scope.launch { load(page + 1) } }) {
                            Text("載入更多（${items.size} / $total）")
                        }
                        items.isNotEmpty() -> Text("已顯示全部 $total 筆", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
                }) { Text("確定") }
            },
            dismissButton = { TextButton(onClick = { showPicker = false }) { Text("取消") } }
        ) {
            DateRangePicker(
                state = st,
                title = { Text("選擇查詢區間（最多 92 天）", Modifier.padding(start = 24.dp, top = 16.dp)) },
                headline = {
                    Text(
                        if (tooLong) "區間超過 92 天" else "${s?.format(showDayFmt) ?: "起日"} ～ ${e?.format(showDayFmt) ?: "迄日"}",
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
                    if (dep) "上分" else "下分",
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
                    Text("交易後餘額 ${formatMoney(it)}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
