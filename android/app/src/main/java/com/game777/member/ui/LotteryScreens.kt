package com.game777.member.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.game777.member.data.ApiException
import com.game777.member.data.ErrorCode
import com.game777.member.data.model.LotteryBet
import com.game777.member.data.model.LotteryDraw
import com.game777.member.data.model.LotteryInfo
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.math.BigDecimal
import java.text.DecimalFormat
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

// ======================================================================
// 共用：名稱、顏色、彩球
// ======================================================================

private val lotteryZone: ZoneId = ZoneOffset.ofHours(8) // 期數與開獎時間一律以台灣時間顯示
private val drawTimeFmt = DateTimeFormatter.ofPattern("yyyy/MM/dd HH:mm").withZone(lotteryZone)
private val betTimeFmt = DateTimeFormatter.ofPattern("MM/dd HH:mm:ss").withZone(ZoneId.systemDefault())
private val periodFmt = DateTimeFormatter.ofPattern("yyyyMMdd")
private val wholeFormat = DecimalFormat("#,##0")

/** 玩法：代碼、名稱、需選號碼數（0 = 單雙／大小） */
private enum class PlayType(val code: String, val label: String, val picks: Int) {
    Pick1("pick1", "單號", 1), Pick2("pick2", "雙號", 2), Pick3("pick3", "三號", 3),
    OddEven("odd_even", "單雙", 0), BigSmall("big_small", "大小", 0)
}

fun lotteryTypeName(t: String) = when (t) {
    "pick1" -> "單號"; "pick2" -> "雙號"; "pick3" -> "三號"; "odd_even" -> "單雙"; "big_small" -> "大小"; else -> t
}

fun lotterySideName(s: String) = when (s) {
    "odd" -> "單"; "even" -> "雙"; "big" -> "大"; "small" -> "小"; "tie" -> "和"; else -> s
}

/** 注單狀態（lottery_bets.status） */
private fun betStatusName(b: LotteryBet) = when (b.status) {
    0 -> "扣分處理中"
    1 -> "已投注"
    2 -> "已取消"
    3 -> "投注失敗"
    4 -> "未中獎"
    5 -> when (b.payoutStatus) { 2 -> "中獎・已派彩"; 3 -> "中獎・派彩確認中"; else -> "中獎・派彩中" }
    6 -> when (b.payoutStatus) { 2 -> "平局・已退回"; 3 -> "平局・退回確認中"; else -> "平局・退回中" }
    7 -> "取消處理中"
    else -> "待確認"
}

private fun betStatusColor(s: Int) = when (s) {
    5 -> Up
    4, 3 -> Color(0xFF8A8F8C)
    2 -> Color(0xFF8A8F8C)
    6 -> Color(0xFF3D7BD9)
    1 -> Brand
    else -> Color(0xFFE08A00)
}

/** 彩球顏色：依號碼區段 */
private fun ballColor(n: Int) = when ((n - 1) / 10) {
    0 -> Color(0xFFE0533D)
    1 -> Color(0xFF3D7BD9)
    2 -> Color(0xFF27A35F)
    3 -> Color(0xFFE08A00)
    else -> Color(0xFF8E52C9)
}

@Composable
fun LotteryBall(n: Int, size: Dp = 34.dp, dim: Boolean = false) {
    Box(
        Modifier.size(size).clip(CircleShape).background(if (dim) Color(0xFFD5D8D6) else ballColor(n)),
        contentAlignment = Alignment.Center
    ) {
        Text("%02d".format(n), color = Color.White, fontWeight = FontWeight.Bold, fontSize = (size.value * 0.42f).sp)
    }
}

@Composable
private fun SideBadge(text: String, color: Color) {
    Surface(shape = RoundedCornerShape(6.dp), color = color.copy(alpha = 0.14f)) {
        Text(text, Modifier.padding(horizontal = 8.dp, vertical = 3.dp), color = color, fontSize = 12.sp, fontWeight = FontWeight.Bold)
    }
}

private fun periodTitle(p: String) = runCatching {
    val d = LocalDate.parse(p, periodFmt)
    "第 $p 期（${d.monthValue}/${d.dayOfMonth}）"
}.getOrDefault("第 $p 期")

private fun formatCountdown(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    val h = s / 3600
    return if (h > 0) "%d:%02d:%02d".format(h, (s % 3600) / 60, s % 60) else "%02d:%02d".format(s / 60, s % 60)
}

/** 玩法的賠率（單雙／大小選「和」時用和的賠率） */
private fun oddsFor(info: LotteryInfo, play: PlayType, side: String?) = when (play) {
    PlayType.Pick1 -> info.odds.pick1
    PlayType.Pick2 -> info.odds.pick2
    PlayType.Pick3 -> info.odds.pick3
    PlayType.OddEven -> if (side == "tie") info.odds.oddEvenTie else info.odds.oddEven
    PlayType.BigSmall -> if (side == "tie") info.odds.bigSmallTie else info.odds.bigSmall
}

/** 中獎可得（含本金），不足 1 分捨去 */
private fun winAmount(info: LotteryInfo, amount: Int, odds: BigDecimal): BigDecimal =
    BigDecimal(amount).multiply(if (info.payoutIncludesStake) odds else odds.add(BigDecimal.ONE))
        .setScale(2, java.math.RoundingMode.DOWN)

/** 賠率顯示：2.50 → 2.5、3.00 → 3 */
fun oddsText(o: BigDecimal): String = o.stripTrailingZeros().toPlainString()

private fun amountText(v: BigDecimal) = if (v.stripTrailingZeros().scale() <= 0) wholeFormat.format(v) else formatMoney(v)

/** 開獎號碼與單雙／大小結果 */
@Composable
private fun DrawResult(d: LotteryDraw, ballSize: Dp = 34.dp) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) { d.numbers.forEach { LotteryBall(it, ballSize) } }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            SideBadge("單${d.oddCount} 雙${d.evenCount} → ${lotterySideName(d.oddEven)}", if (d.oddEven == "tie") Color(0xFF3D7BD9) else Brand)
            SideBadge("大${d.bigCount} 小${d.smallCount} → ${lotterySideName(d.bigSmall)}", if (d.bigSmall == "tie") Color(0xFF3D7BD9) else Brand)
            if (d.late) SideBadge("補開", Color(0xFFE08A00))
        }
    }
}

// ======================================================================
// 每日彩票：倒數、投注、我的投注
// ======================================================================

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LotteryScreen(onDraws: () -> Unit, onNavigate: (MainSection) -> Unit, onLogout: () -> Unit) {
    val repo = appRepo()
    val scope = rememberCoroutineScope()
    var info by remember { mutableStateOf<LotteryInfo?>(null) }
    var infoError by remember { mutableStateOf<String?>(null) }
    var offset by remember { mutableLongStateOf(0L) } // 伺服器時間 - 手機時間
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var reloadInfo by remember { mutableIntStateOf(0) }
    var tab by rememberSaveable { mutableIntStateOf(0) } // 0=投注 1=我的投注

    LaunchedEffect(reloadInfo) {
        try {
            val i = repo.lotteryInfo()
            offset = Instant.parse(i.serverTime).toEpochMilli() - System.currentTimeMillis()
            info = i
            infoError = null
        } catch (e: Throwable) {
            infoError = friendlyError(e)
        }
    }
    LaunchedEffect(Unit) {
        repo.refreshBalance()
        while (true) { now = System.currentTimeMillis(); delay(1000) }
    }

    val i = info
    val serverNow = now + offset
    val closeAt = i?.let { Instant.parse(it.closeAt).toEpochMilli() } ?: 0L
    val drawAt = i?.let { Instant.parse(it.drawAt).toEpochMilli() } ?: 0L
    val open = i != null && serverNow < closeAt
    // 截止或開獎時間一到就重新取得最新狀態（開獎後最多約 20 秒內會開出號碼）
    LaunchedEffect(i?.period, serverNow >= closeAt, serverNow >= drawAt) {
        if (i != null && serverNow >= drawAt) { delay(5000); reloadInfo++ }
        else if (i != null && i.open && serverNow >= closeAt) reloadInfo++
    }
    LaunchedEffect(i?.lastDraw?.period) { if (i != null && i.lastDraw == null && serverNow >= drawAt) { delay(10000); reloadInfo++ } }

    var myBetsKey by remember { mutableIntStateOf(0) }

    MainScaffold(title = MainSection.Lottery.title, current = MainSection.Lottery, onNavigate = onNavigate, onLogout = onLogout) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            if (i == null) {
                CenterBox {
                    if (infoError != null) Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        ErrorText(infoError)
                        Spacer(Modifier.height(12.dp))
                        Button(onClick = { reloadInfo++ }) { Text("重新載入") }
                    } else CircularProgressIndicator()
                }
                return@Column
            }
            TabRow(selectedTabIndex = tab) {
                listOf("投注", "我的投注").forEachIndexed { idx, t ->
                    Tab(selected = tab == idx, onClick = { tab = idx }, text = { Text(t, fontWeight = FontWeight.Bold) })
                }
            }
            if (tab == 0) {
                BetTab(i, open, closeAt - serverNow, drawAt - serverNow, onDraws, myBetsKey) { myBetsKey++ }
            } else {
                MyBetsTab(myBetsKey) { myBetsKey++ }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BetTab(
    info: LotteryInfo, open: Boolean, toClose: Long, toDraw: Long,
    onDraws: () -> Unit, myBetsKey: Int, onBetsChanged: () -> Unit
) {
    val repo = appRepo()
    val scope = rememberCoroutineScope()
    var play by rememberSaveable { mutableStateOf(PlayType.Pick1) }
    var picked by remember { mutableStateOf(listOf<Int>()) }
    var side by remember { mutableStateOf<String?>(null) }
    var amountInput by rememberSaveable { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var confirm by remember { mutableStateOf(false) }
    var done by remember { mutableStateOf<List<LotteryBet>?>(null) }
    var showRules by remember { mutableStateOf(false) }
    val bal by repo.balance.collectAsState()

    val odds = oddsFor(info, play, side)
    val multi = play == PlayType.Pick1 // 單號可一次選多個號碼，每個號碼一注
    val betCount = if (multi) picked.size.coerceAtLeast(1) else 1
    val amount = amountInput.toIntOrNull()
    val total = amount?.let { it.toLong() * betCount }
    val amountError = when {
        amountInput.isEmpty() -> null
        amount == null || amount < info.minBet || amount > info.maxBet -> "每注金額需為 ${info.minBet} ~ ${wholeFormat.format(info.maxBet)}"
        bal.value != null && total != null && BigDecimal(total) > bal.value ->
            if (betCount > 1) "總金額 ${wholeFormat.format(total)} 超過目前遊戲餘額" else "投注金額超過目前遊戲餘額"
        else -> null
    }
    val selectionOk = when {
        multi -> picked.isNotEmpty()
        play.picks > 0 -> picked.size == play.picks
        else -> side != null
    }
    val canBet = open && selectionOk && amount != null && amountError == null && !busy

    // 本期我的注單（可取消）
    var periodBets by remember { mutableStateOf<List<LotteryBet>>(emptyList()) }
    LaunchedEffect(info.period, myBetsKey) {
        periodBets = runCatching { repo.lotteryBets(info.period, 1, 50).items }.getOrDefault(periodBets)
    }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // ---- 期數與倒數 ----
        item {
            Card(colors = CardDefaults.cardColors(containerColor = BrandLight)) {
                Column(Modifier.fillMaxWidth().padding(16.dp)) {
                    Text(periodTitle(info.period), fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
                    Text(
                        "每日 18:00 開獎（台灣時間），開獎前 30 分鐘停止投注",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(10.dp))
                    if (open) {
                        Text("距離停止投注", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(formatCountdown(toClose), fontSize = 30.sp, fontWeight = FontWeight.Bold, color = Brand)
                    } else if (toDraw > 0) {
                        Text("已停止投注，距離開獎", style = MaterialTheme.typography.labelMedium, color = Down)
                        Text(formatCountdown(toDraw), fontSize = 30.sp, fontWeight = FontWeight.Bold, color = Down)
                    } else {
                        Text("開獎中…", fontSize = 22.sp, fontWeight = FontWeight.Bold, color = Down)
                    }
                    Spacer(Modifier.height(10.dp))
                    HorizontalDivider()
                    Spacer(Modifier.height(10.dp))
                    BalanceRow()
                }
            }
        }
        // ---- 上期開獎 ----
        info.lastDraw?.let { d ->
            item {
                OutlinedCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(14.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("上期開獎 ${d.period}", fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                            TextButton(onClick = onDraws) { Text("開獎紀錄 ›") }
                        }
                        DrawResult(d, 32.dp)
                    }
                }
            }
        }
        // ---- 玩法 ----
        item {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("選擇玩法", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                    TextButton(onClick = { showRules = true }) { Text("玩法說明") }
                }
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PlayType.entries.forEach { p ->
                        val o = oddsFor(info, p, null)
                        FilterChip(
                            selected = play == p,
                            onClick = { play = p; picked = emptyList(); side = null; error = null },
                            label = { Text("${p.label}  1賠${oddsText(o)}") },
                            colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Brand, selectedLabelColor = Color.White)
                        )
                    }
                }
            }
        }
        // ---- 選號 ----
        item {
            if (play.picks > 0) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            if (multi) "可選多個號碼，每個號碼各算一注（已選 ${picked.size} 個）"
                            else "請選 ${play.picks} 個號碼（已選 ${picked.size}/${play.picks}）",
                            style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f)
                        )
                        if (picked.isNotEmpty()) TextButton(onClick = { picked = emptyList() }) { Text("清除") }
                    }
                    NumberGrid(info.balls, picked) { n ->
                        picked = when {
                            n in picked -> picked - n
                            multi || picked.size < play.picks -> picked + n
                            else -> picked.drop(1) + n // 已選滿：換掉最早選的
                        }
                        error = null
                    }
                }
            } else {
                val half = info.balls / 2
                val options = if (play == PlayType.OddEven)
                    listOf("odd" to "單" to "單數較多", "even" to "雙" to "雙數較多", "tie" to "和" to "單雙各 3 個")
                else
                    listOf(
                        "big" to "大" to "%02d~%02d 較多".format(info.balls - half + 1, info.balls),
                        "small" to "小" to "01~%02d 較多".format(half),
                        "tie" to "和" to "大小各 3 個"
                    )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    options.forEach { (kv, hint) ->
                        val (v, label) = kv
                        val on = side == v
                        val o = oddsFor(info, play, v)
                        OutlinedCard(
                            onClick = { side = v; error = null },
                            border = BorderStroke(if (on) 2.dp else 1.dp, if (on) Brand else MaterialTheme.colorScheme.outlineVariant),
                            colors = CardDefaults.outlinedCardColors(containerColor = if (on) BrandLight else MaterialTheme.colorScheme.surface),
                            modifier = Modifier.weight(1f).height(104.dp)
                        ) {
                            Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                                Text(label, fontSize = 28.sp, fontWeight = FontWeight.Bold, color = if (on) Brand else TextStrong)
                                Text(hint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text("1賠${oddsText(o)}", style = MaterialTheme.typography.labelSmall, color = if (on) Brand else MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
                Text(
                    if (play == PlayType.OddEven) "開出的 6 個號碼中單、雙各 3 個為「和」；開出和時押單、雙算輸"
                    else "01~%02d 為小、%02d~%02d 為大；大、小各 3 個為「和」，開出和時押大、小算輸".format(half, info.balls - half + 1, info.balls),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 6.dp)
                )
            }
        }
        // ---- 金額 ----
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(if (multi) "每注金額" else "投注金額", style = MaterialTheme.typography.titleSmall)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(10, 50, 100, 500, 1000).filter { it in info.minBet..info.maxBet }.forEach { v ->
                        FilterChip(
                            selected = amount == v, onClick = { amountInput = v.toString(); error = null },
                            label = { Text(wholeFormat.format(v)) },
                            colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Brand, selectedLabelColor = Color.White)
                        )
                    }
                }
                OutlinedTextField(
                    value = amountInput,
                    onValueChange = { v -> if (v.length <= 9 && v.all { it.isDigit() }) { amountInput = v.trimStart('0'); error = null } },
                    label = { Text((if (multi) "每注金額" else "金額") + "（${info.minBet} ~ ${wholeFormat.format(info.maxBet)}）") },
                    singleLine = true,
                    isError = amountError != null,
                    supportingText = {
                        Text(
                            amountError ?: amount?.let {
                                if (multi && betCount > 1)
                                    "共 $betCount 注，總金額 ${wholeFormat.format(total)}；每個號碼中獎可得 ${amountText(winAmount(info, it, odds))}（含本金）"
                                else "中獎可得 ${amountText(winAmount(info, it, odds))}（含本金）"
                            } ?: "請輸入整數金額"
                        )
                    },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth()
                )
                ErrorText(error)
                LoadingButton(
                    text = if (!open) "本期已停止投注" else if (multi && betCount > 1 && total != null) "確認投注 $betCount 注（${wholeFormat.format(total)}）" else "確認投注",
                    loading = busy, loadingText = "投注中…", enabled = canBet
                ) { confirm = true }
            }
        }
        // ---- 本期注單 ----
        if (periodBets.isNotEmpty()) {
            item { Text("本期我的投注（${periodBets.size}）", style = MaterialTheme.typography.titleSmall) }
            items(periodBets, key = { it.id }) { b -> BetRow(b, onChanged = onBetsChanged) }
        }
    }

    if (confirm && amount != null) {
        val selText = if (play.picks > 0) picked.sorted().joinToString(" ") { "%02d".format(it) } else lotterySideName(side.orEmpty())
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text("確認投注") },
            text = {
                Text(
                    "期數：${info.period}\n玩法：${play.label}（1賠${oddsText(odds)}）\n選號：$selText\n" +
                        (if (betCount > 1)
                            "共 $betCount 注，每注 ${wholeFormat.format(amount)}\n總金額：${wholeFormat.format(total)}（將從遊戲餘額扣除）\n" +
                                "每個號碼中獎可得：${amountText(winAmount(info, amount, odds))}（含本金）"
                        else "金額：${wholeFormat.format(amount)}（將從遊戲餘額扣除）\n中獎可得：${amountText(winAmount(info, amount, odds))}（含本金）")
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirm = false
                    busy = true
                    error = null
                    scope.launch {
                        try {
                            done = repo.placeBet(play.code, picked.takeIf { play.picks > 0 }, side.takeIf { play.picks == 0 }, amount)
                            picked = emptyList(); side = null
                            onBetsChanged()
                        } catch (e: Throwable) {
                            error = friendlyError(e)
                            if (e is ApiException && e.code == ErrorCode.TRANSFER_UNKNOWN) onBetsChanged()
                        } finally {
                            busy = false
                        }
                    }
                }) { Text("確認投注") }
            },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("取消") } }
        )
    }
    done?.takeIf { it.isNotEmpty() }?.let { list ->
        val b = list.first()
        val sum = list.fold(BigDecimal.ZERO) { acc, x -> acc.add(x.amount) }
        AlertDialog(
            onDismissRequest = { done = null },
            title = { Text(if (list.size > 1) "投注成功（${list.size} 注）" else "投注成功") },
            text = {
                Text(
                    "${periodTitle(b.period)}\n${lotteryTypeName(b.type)}：${list.joinToString(" ") { selectionText(it.selection) }}\n" +
                        (if (list.size > 1) "每注 ${amountText(b.amount)}，總金額 ${amountText(sum)}" else "金額：${amountText(b.amount)}") +
                        "\n開獎前 30 分鐘以前都可以取消（每注可個別取消）"
                )
            },
            confirmButton = { TextButton(onClick = { done = null }) { Text("確定") } }
        )
    }
    if (showRules) {
        AlertDialog(
            onDismissRequest = { showRules = false },
            title = { Text("玩法說明") },
            text = {
                Text(
                    "每天台灣時間 18:00 從 01~%02d 開出 6 個號碼，開獎前 30 分鐘停止投注。\n\n".format(info.balls) +
                        "・單號：選 1 個號碼，有開出即中獎，1 賠 ${oddsText(info.odds.pick1)}；可一次選多個號碼，每個號碼各算一注\n" +
                        "・雙號：選 2 個號碼，2 個都開出才中獎，1 賠 ${oddsText(info.odds.pick2)}\n" +
                        "・三號：選 3 個號碼，3 個都開出才中獎，1 賠 ${oddsText(info.odds.pick3)}\n" +
                        "・單雙：猜 6 個號碼中單數多（單）、雙數多（雙）或各 3 個（和），單、雙 1 賠 ${oddsText(info.odds.oddEven)}，和 1 賠 ${oddsText(info.odds.oddEvenTie)}\n" +
                        "・大小：01~%02d 為小、%02d~%02d 為大，猜大多、小多或各 3 個（和），大、小 1 賠 ${oddsText(info.odds.bigSmall)}，和 1 賠 ${oddsText(info.odds.bigSmallTie)}\n\n".format(info.balls / 2, info.balls - info.balls / 2 + 1, info.balls) +
                        "開出「和」時，押單、雙或大、小的注單算輸。\n" +
                        (if (info.payoutIncludesStake) "「1 賠 N」：中獎拿回投注金額的 N 倍（含本金），例如單號投 100 中獎可得 ${amountText(winAmount(info, 100, info.odds.pick1))}。\n"
                        else "「1 賠 N」：中獎拿回本金再加 N 倍，例如單號投 100 中獎可得 ${amountText(winAmount(info, 100, info.odds.pick1))}。\n") +
                        "投注時從遊戲餘額扣分，停止投注前可取消並退回；中獎後自動加回遊戲餘額。"
                )
            },
            confirmButton = { TextButton(onClick = { showRules = false }) { Text("知道了") } }
        )
    }
}

/** 01~balls 選號盤（每列 7 個） */
@Composable
private fun NumberGrid(balls: Int, picked: List<Int>, onToggle: (Int) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        (1..balls).chunked(7).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                row.forEach { n ->
                    val on = n in picked
                    Box(
                        Modifier.weight(1f).aspectRatio(1f).clip(CircleShape)
                            .background(if (on) ballColor(n) else Color.White)
                            .border(1.5.dp, ballColor(n).copy(alpha = if (on) 1f else 0.55f), CircleShape)
                            .clickable { onToggle(n) },
                        contentAlignment = Alignment.Center
                    ) {
                        Text("%02d".format(n), fontWeight = FontWeight.Bold, color = if (on) Color.White else ballColor(n), fontSize = 15.sp)
                    }
                }
                repeat(7 - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

private fun selectionText(sel: String) =
    if (sel.firstOrNull()?.isDigit() == true) sel.replace(",", " ") else lotterySideName(sel)

/** 一張注單：玩法、選號、金額、狀態、開獎號碼（命中號碼標色）、取消按鈕 */
@Composable
private fun BetRow(b: LotteryBet, showPeriod: Boolean = false, onChanged: () -> Unit) {
    val repo = appRepo()
    val scope = rememberCoroutineScope()
    var askCancel by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val picks = if (b.selection.firstOrNull()?.isDigit() == true) b.selection.split(",").mapNotNull { it.toIntOrNull() } else emptyList()
    val drawn = b.drawNumbers.orEmpty()

    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        (if (showPeriod) "${b.period}・" else "") + "${lotteryTypeName(b.type)}（1賠${oddsText(b.odds)}）",
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        "投注 ${amountText(b.amount)}・${runCatching { betTimeFmt.format(Instant.parse(b.createdAt)) }.getOrDefault("")}",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text(betStatusName(b), color = betStatusColor(b.status), fontWeight = FontWeight.Bold, fontSize = 14.sp)
                    if (b.payout.signum() > 0) Text("+${amountText(b.payout)}", color = Up, fontWeight = FontWeight.Bold)
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("選號", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (picks.isNotEmpty()) picks.forEach { LotteryBall(it, 28.dp, dim = drawn.isNotEmpty() && it !in drawn) }
                else SideBadge(lotterySideName(b.selection), Brand)
            }
            if (drawn.isNotEmpty()) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("開獎", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    drawn.forEach { LotteryBall(it, 24.dp, dim = picks.isNotEmpty() && it !in picks) }
                }
            }
            ErrorText(error)
            if (b.cancelable) {
                OutlinedButton(onClick = { askCancel = true }, enabled = !busy, modifier = Modifier.align(Alignment.End)) {
                    if (busy) { CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp); Spacer(Modifier.width(6.dp)) }
                    Text("取消投注")
                }
            }
        }
    }
    if (askCancel) {
        AlertDialog(
            onDismissRequest = { askCancel = false },
            title = { Text("取消投注") },
            text = { Text("確定取消這張注單？投注金額 ${amountText(b.amount)} 會退回遊戲餘額。") },
            confirmButton = {
                TextButton(onClick = {
                    askCancel = false
                    busy = true
                    error = null
                    scope.launch {
                        try {
                            repo.cancelBet(b.id)
                            onChanged()
                        } catch (e: Throwable) {
                            error = friendlyError(e)
                            onChanged()
                        } finally {
                            busy = false
                        }
                    }
                }) { Text("確定取消") }
            },
            dismissButton = { TextButton(onClick = { askCancel = false }) { Text("返回") } }
        )
    }
}

/** 我的投注（所有期數） */
@Composable
private fun MyBetsTab(reloadKey: Int, onChanged: () -> Unit) {
    val repo = appRepo()
    val scope = rememberCoroutineScope()
    val items = remember { mutableStateListOf<LotteryBet>() }
    var total by remember { mutableIntStateOf(0) }
    var page by remember { mutableIntStateOf(1) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    suspend fun load(p: Int) {
        loading = true
        error = null
        try {
            val r = repo.lotteryBets(null, p)
            if (p == 1) items.clear()
            items.addAll(r.items)
            total = r.total; page = r.page
        } catch (e: Throwable) {
            error = friendlyError(e)
        } finally {
            loading = false
        }
    }
    LaunchedEffect(reloadKey) { load(1) }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (error != null) item { ErrorText(error) }
        if (!loading && error == null && items.isEmpty()) {
            item { Text("還沒有投注紀錄", Modifier.fillMaxWidth().padding(32.dp), textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        items(items, key = { it.id }) { b -> BetRow(b, showPeriod = true, onChanged = onChanged) }
        item {
            Box(Modifier.fillMaxWidth().padding(8.dp), contentAlignment = Alignment.Center) {
                when {
                    loading -> CircularProgressIndicator(Modifier.size(28.dp))
                    items.size < total -> OutlinedButton(onClick = { scope.launch { load(page + 1) } }) { Text("載入更多（${items.size} / $total）") }
                    items.isNotEmpty() -> Text("已顯示全部 $total 筆", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

// ======================================================================
// 開獎紀錄
// ======================================================================

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LotteryDrawsScreen(onNavigate: (MainSection) -> Unit, onLogout: () -> Unit) {
    val repo = appRepo()
    val scope = rememberCoroutineScope()
    var period by rememberSaveable { mutableStateOf<String?>(null) } // 指定期數查詢
    var showPicker by remember { mutableStateOf(false) }
    val items = remember { mutableStateListOf<LotteryDraw>() }
    var total by remember { mutableIntStateOf(0) }
    var page by remember { mutableIntStateOf(1) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var reload by remember { mutableIntStateOf(0) }

    suspend fun load(p: Int) {
        loading = true
        error = null
        try {
            val r = repo.lotteryDraws(period, p)
            if (p == 1) items.clear()
            items.addAll(r.items)
            total = r.total; page = r.page
        } catch (e: Throwable) {
            error = friendlyError(e)
        } finally {
            loading = false
        }
    }
    LaunchedEffect(period, reload) { load(1) }

    MainScaffold(title = MainSection.LotteryDraws.title, current = MainSection.LotteryDraws, onNavigate = onNavigate, onLogout = onLogout) { pad ->
        LazyColumn(Modifier.padding(pad).fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = period == null, onClick = { period = null },
                        label = { Text("全部期數") },
                        colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Brand, selectedLabelColor = Color.White)
                    )
                    FilterChip(
                        selected = period != null, onClick = { showPicker = true },
                        label = { Text(period?.let { "第 $it 期" } ?: "查詢日期…") },
                        colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Brand, selectedLabelColor = Color.White)
                    )
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = { reload++ }, enabled = !loading) { Text("重新整理") }
                }
            }
            if (error != null) item { ErrorText(error) }
            if (!loading && error == null && items.isEmpty()) {
                item {
                    Text(
                        if (period != null) "第 $period 期尚未開獎或查無資料" else "尚無開獎紀錄",
                        Modifier.fillMaxWidth().padding(32.dp), textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            items(items, key = { it.period }) { d ->
                OutlinedCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("第 ${d.period} 期", fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                            Text(
                                runCatching { drawTimeFmt.format(Instant.parse(d.drawAt)) }.getOrDefault(""),
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        DrawResult(d, 36.dp)
                        if (d.late) {
                            Text(
                                "開獎時服務未開啟，於 ${runCatching { drawTimeFmt.format(Instant.parse(d.drawnAt)) }.getOrDefault("")} 補開",
                                style = MaterialTheme.typography.bodySmall, color = Color(0xFFE08A00)
                            )
                        }
                    }
                }
            }
            item {
                Box(Modifier.fillMaxWidth().padding(8.dp), contentAlignment = Alignment.Center) {
                    when {
                        loading -> CircularProgressIndicator(Modifier.size(28.dp))
                        items.size < total -> OutlinedButton(onClick = { scope.launch { load(page + 1) } }) { Text("載入更多（${items.size} / $total）") }
                        items.isNotEmpty() -> Text("已顯示全部 $total 期", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }

    if (showPicker) {
        val utc = ZoneOffset.UTC
        val today = LocalDate.now(lotteryZone)
        val st = rememberDatePickerState(
            initialSelectedDateMillis = (period?.let { LocalDate.parse(it, periodFmt) } ?: today).atStartOfDay(utc).toInstant().toEpochMilli(),
            selectableDates = object : SelectableDates {
                override fun isSelectableDate(utcTimeMillis: Long) = utcTimeMillis <= today.atStartOfDay(utc).toInstant().toEpochMilli()
            }
        )
        DatePickerDialog(
            onDismissRequest = { showPicker = false },
            confirmButton = {
                TextButton(enabled = st.selectedDateMillis != null, onClick = {
                    period = Instant.ofEpochMilli(st.selectedDateMillis!!).atZone(utc).toLocalDate().format(periodFmt)
                    showPicker = false
                }) { Text("查詢") }
            },
            dismissButton = { TextButton(onClick = { showPicker = false }) { Text("取消") } }
        ) {
            DatePicker(state = st, title = { Text("選擇開獎日期", Modifier.padding(start = 24.dp, top = 16.dp)) }, showModeToggle = false)
        }
    }
}
