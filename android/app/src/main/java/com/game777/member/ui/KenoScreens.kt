package com.game777.member.ui

import com.game777.member.i18n.*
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
import com.game777.member.data.model.KenoBet
import com.game777.member.data.model.KenoInfo
import com.game777.member.data.model.KenoRound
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
// Keno：01~80 開 20 個號碼
// ======================================================================

private const val KENO_BALLS = 80
private const val KENO_DRAW = 20
private val kenoZone: ZoneId = ZoneOffset.ofHours(8)
private val kenoClockFmt = DateTimeFormatter.ofPattern("MM/dd HH:mm").withZone(kenoZone)
private val kenoBetTimeFmt = DateTimeFormatter.ofPattern("MM/dd HH:mm:ss").withZone(ZoneId.systemDefault())
private val kenoDayFmt = DateTimeFormatter.ofPattern("yyyy-MM-dd")
private val kWhole = DecimalFormat("#,##0")
private val Gold = Color(0xFFFFB300)

private fun kMmss(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    return "%02d:%02d".format(s / 60, s % 60)
}

private fun kMoney(v: BigDecimal) = if (v.stripTrailingZeros().scale() <= 0) kWhole.format(v) else formatMoney(v)

/** 號碼顏色：每 20 號一個顏色 */
private fun kenoColor(n: Int) = when ((n - 1) / 20) {
    0 -> Color(0xFFE0533D)
    1 -> Color(0xFF3D7BD9)
    2 -> Color(0xFF27A35F)
    else -> Color(0xFF8E52C9)
}

enum class KenoPhase { Waiting, Betting, Drawing }

private fun kenoPhase(r: KenoRound?, now: Long, cycleMs: Long): KenoPhase = when {
    r == null -> KenoPhase.Waiting
    now >= isoMs(r.startAt) + cycleMs -> KenoPhase.Waiting
    now < isoMs(r.closeAt) -> KenoPhase.Betting
    now < isoMs(r.doneAt) -> KenoPhase.Drawing
    else -> KenoPhase.Waiting
}

/** 開獎動畫目前已開出幾顆（前 1.5 秒準備，最後 1.5 秒停留） */
private fun revealedCount(r: KenoRound, now: Long, drawSec: Int): Int {
    val start = isoMs(r.closeAt) + 1500
    val per = ((drawSec * 1000L - 3000) / KENO_DRAW).coerceAtLeast(200)
    if (now < start) return 0
    return (((now - start) / per) + 1).toInt().coerceIn(0, KENO_DRAW)
}

fun kenoTypeName(t: String) = when (t) {
    "pick" -> tr("選號"); "super" -> tr("超級號"); "big_small" -> tr("大小"); "odd_even" -> tr("單雙"); "up_down" -> tr("上下盤"); else -> t
}

fun kenoSideName(s: String) = when (s) {
    "big" -> tr("大"); "small" -> tr("小"); "odd" -> tr("單"); "even" -> tr("雙"); "up" -> tr("上"); "down" -> tr("下"); "tie" -> tr("和"); else -> s
}

private fun kenoBetStatusName(b: KenoBet) = when (b.status) {
    0 -> tr("扣分處理中")
    1 -> tr("等待開獎")
    3 -> tr("投注失敗")
    4 -> tr("未中獎")
    5 -> when (b.payoutStatus) { 2 -> tr("中獎・已派彩"); 3 -> tr("中獎・派彩確認中"); else -> tr("中獎・派彩中") }
    else -> tr("待確認")
}

private fun kenoStatusColor(s: Int) = when (s) {
    5 -> Up
    1 -> Brand
    3, 4 -> Color(0xFF8A8F8C)
    else -> Color(0xFFE08A00)
}

@Composable
fun KenoBall(n: Int, size: Dp = 28.dp, gold: Boolean = false, dim: Boolean = false) {
    Box(
        Modifier.size(size).clip(CircleShape)
            .background(if (dim) Color(0xFFD5D8D6) else if (gold) Gold else kenoColor(n))
            .then(if (gold) Modifier.border(2.dp, Color(0xFFFF6F00), CircleShape) else Modifier),
        contentAlignment = Alignment.Center
    ) {
        Text("%02d".format(n), color = if (gold) Color.Black else Color.White, fontWeight = FontWeight.Bold, fontSize = (size.value * 0.4f).sp)
    }
}

/** 開獎結果統計 */
@Composable
private fun KenoStatsRow(r: KenoRound) {
    val st = r.stats ?: return
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        StatBadge(trf("總和 {0} {1}", st.sum, kenoSideName(st.bigSmall)), st.bigSmall)
        StatBadge(trf("單{0} 雙{1} {2}", st.odd, st.even, kenoSideName(st.oddEven)), st.oddEven)
        StatBadge(trf("上{0} 下{1} {2}", st.up, st.down, kenoSideName(st.upDown)), st.upDown)
        Text(tr("超級號"), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        KenoBall(st.`super`, 24.dp, gold = true)
    }
}

@Composable
private fun StatBadge(text: String, result: String) {
    val c = if (result == "tie") Color(0xFF3D7BD9) else Brand
    Surface(shape = RoundedCornerShape(6.dp), color = c.copy(alpha = 0.14f)) {
        Text(text, Modifier.padding(horizontal = 8.dp, vertical = 4.dp), color = c, fontSize = 12.sp, fontWeight = FontWeight.Bold)
    }
}

/** 20 個開獎號碼（由小到大排列，超級號金色） */
@Composable
private fun KenoNumbers(r: KenoRound, picks: Set<Int> = emptySet(), ball: Dp = 26.dp) {
    val superBall = r.numbers.lastOrNull()
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        r.numbers.sorted().chunked(10).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                row.forEach { n -> KenoBall(n, ball, gold = n == superBall, dim = picks.isNotEmpty() && n !in picks) }
            }
        }
    }
}

// ======================================================================
// Keno 遊戲畫面
// ======================================================================

private enum class KenoTab(private val zh: String) { Pick("選號"), Super("超級號"), BigSmall("大小"), OddEven("單雙"), UpDown("上下") ; val label: String get() = tr(zh) }

@Composable
fun KenoScreen(onHistory: () -> Unit, onBets: () -> Unit, onNavigate: (MainSection) -> Unit, onLogout: () -> Unit) {
    val repo = appRepo()
    val scope = rememberCoroutineScope()
    var info by remember { mutableStateOf<KenoInfo?>(null) }
    var infoError by remember { mutableStateOf<String?>(null) }
    var offset by remember { mutableLongStateOf(0L) }
    var reload by remember { mutableIntStateOf(0) }
    var betsKey by remember { mutableIntStateOf(0) }

    LaunchedEffect(reload) {
        try {
            val i = repo.kenoInfo()
            offset = isoMs(i.serverTime) - System.currentTimeMillis()
            info = i
            infoError = null
        } catch (e: Throwable) {
            infoError = friendlyError(e)
            delay(3000)
            reload++
        }
    }
    LaunchedEffect(Unit) { repo.refreshBalance() }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(offset) { while (true) { now = System.currentTimeMillis() + offset; delay(200) } }

    val i = info
    val cycleMs = (i?.cycleSec ?: 300) * 1000L
    val round = i?.current
    val phase = kenoPhase(round, now, cycleMs)

    LaunchedEffect(round?.roundId, phase, round?.numbers?.size, i?.nextStartAt) {
        if (i == null) return@LaunchedEffect
        when (phase) {
            KenoPhase.Waiting -> {
                val next = if (round == null) isoMs(i.nextStartAt) else 0L
                delay((next - (System.currentTimeMillis() + offset)).coerceIn(800L, 15_000L))
                repo.refreshBalance()
                reload++
            }
            KenoPhase.Drawing -> if (round?.numbers.isNullOrEmpty()) { delay(500); reload++ }
            KenoPhase.Betting -> betsKey++
        }
    }

    // 投注狀態
    var tab by rememberSaveable { mutableStateOf(KenoTab.Pick) }
    var picks by remember { mutableStateOf(listOf<Int>()) }
    var side by remember { mutableStateOf<String?>(null) }
    var amountInput by rememberSaveable { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var confirm by remember { mutableStateOf(false) }
    var done by remember { mutableStateOf<List<KenoBet>?>(null) }
    LaunchedEffect(round?.roundId) { picks = emptyList(); side = null }

    MainScaffold(title = MainSection.Keno.title, current = MainSection.Keno, onNavigate = onNavigate, onLogout = onLogout) { pad ->
        if (i == null) {
            Box(Modifier.padding(pad).fillMaxSize(), contentAlignment = Alignment.Center) {
                if (infoError != null) ErrorText(infoError) else CircularProgressIndicator()
            }
            return@MainScaffold
        }
        val bal by repo.balance.collectAsState()
        val open = phase == KenoPhase.Betting
        val revealed = if (phase == KenoPhase.Drawing && round != null) round.numbers.take(revealedCount(round, now, i.drawSec)) else emptyList()
        val maxPicks = if (tab == KenoTab.Pick) 10 else KENO_BALLS
        val selectable = open && (tab == KenoTab.Pick || tab == KenoTab.Super)
        val odds: BigDecimal? = when (tab) {
            KenoTab.Pick -> i.paytable[picks.size.toString()]?.values?.maxOrNull()
            KenoTab.Super -> i.odds.`super`
            KenoTab.BigSmall -> side?.let { if (it == "tie") i.odds.sumTie else i.odds.bigSmall }
            KenoTab.OddEven -> side?.let { if (it == "tie") i.odds.oddEvenTie else i.odds.oddEven }
            KenoTab.UpDown -> side?.let { if (it == "tie") i.odds.upDownTie else i.odds.upDown }
        }
        val count = when (tab) {
            KenoTab.Pick -> if (picks.isNotEmpty()) 1 else 0
            KenoTab.Super -> picks.size
            else -> if (side != null) 1 else 0
        }
        val amount = amountInput.toIntOrNull()
        val total = amount?.let { it.toLong() * count.coerceAtLeast(1) }
        val amountError = when {
            amountInput.isEmpty() -> null
            amount == null || amount < i.minBet || amount > i.maxBet -> trf("每注金額需為 {0} ~ {1}", i.minBet, kWhole.format(i.maxBet))
            bal.value != null && total != null && BigDecimal(total) > bal.value -> tr("總金額超過目前遊戲餘額")
            else -> null
        }
        val canBet = open && count > 0 && amount != null && amountError == null && !busy

        LazyColumn(Modifier.padding(pad).fillMaxSize(), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            // ---- 狀態 ----
            item {
                val (label, color, countdown) = when (phase) {
                    KenoPhase.Betting -> Triple(tr("投注中"), Brand, tr("停止投注 ") + kMmss(isoMs(round!!.closeAt) - now))
                    KenoPhase.Drawing -> Triple(tr("開獎中"), Down, "${revealed.size} / $KENO_DRAW")
                    KenoPhase.Waiting -> Triple(tr("等待下一期"), Color(0xFF8A8F8C), if (round == null) tr("開始 ") + kMmss(isoMs(i.nextStartAt) - now) else "")
                }
                Card(colors = CardDefaults.cardColors(containerColor = BrandLight)) {
                    Column(Modifier.padding(14.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(round?.let { trf("第 {0} 期", it.roundId) } ?: tr("Keno 彩票"), fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
                                Text(trf("01~80 每期開出 20 個號碼・每 {0} 分鐘一期", i.cycleSec / 60), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Column(horizontalAlignment = Alignment.End) {
                                Surface(shape = RoundedCornerShape(8.dp), color = color) {
                                    Text(label, Modifier.padding(horizontal = 10.dp, vertical = 4.dp), color = Color.White, fontWeight = FontWeight.Bold)
                                }
                                if (countdown.isNotEmpty()) Text(countdown, fontWeight = FontWeight.Bold, color = color, fontSize = 18.sp)
                            }
                        }
                        Spacer(Modifier.height(8.dp)); HorizontalDivider(); Spacer(Modifier.height(8.dp))
                        BalanceRow()
                    }
                }
            }
            // ---- 開獎動畫：依序開出的球 ----
            if (phase == KenoPhase.Drawing && round != null) {
                item {
                    Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF1C2541))) {
                        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(tr("開獎中…"), color = Color.White, fontWeight = FontWeight.Bold)
                            val last = revealed.lastOrNull()
                            Box(Modifier.fillMaxWidth().height(84.dp), contentAlignment = Alignment.Center) {
                                if (last != null) KenoBall(last, 72.dp, gold = revealed.size == KENO_DRAW)
                                else CircularProgressIndicator(color = Color.White)
                            }
                            if (revealed.size == KENO_DRAW) Text(tr("超級號 %02d").format(last), color = Gold, fontWeight = FontWeight.Bold, modifier = Modifier.align(Alignment.CenterHorizontally))
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                revealed.chunked(10).forEach { row ->
                                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) { row.forEach { KenoBall(it, 26.dp) } }
                                }
                            }
                        }
                    }
                }
            }
            // ---- 上一期結果（投注中顯示） ----
            val lastRound = i.last
            if (phase != KenoPhase.Drawing && lastRound != null && lastRound.numbers.size == KENO_DRAW) {
                item {
                    OutlinedCard(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(trf("上一期 {0}", lastRound.roundId), fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                                TextButton(onClick = onHistory) { Text(tr("開獎紀錄 ›")) }
                            }
                            KenoNumbers(lastRound)
                            KenoStatsRow(lastRound)
                        }
                    }
                }
            }
            // ---- 玩法 ----
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        KenoTab.entries.forEach { t ->
                            FilterChip(
                                selected = tab == t, onClick = { tab = t; picks = emptyList(); side = null; error = null },
                                label = { Text(t.label) },
                                colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Brand, selectedLabelColor = Color.White)
                            )
                        }
                    }
                    when (tab) {
                        KenoTab.Pick -> {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(trf("選 1~10 個號碼（已選 {0} 個 = {1} 星）", picks.size, picks.size), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                                if (picks.isNotEmpty()) TextButton(onClick = { picks = emptyList() }) { Text(tr("清除")) }
                            }
                            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(tr("快選"), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                (1..10).forEach { n ->
                                    AssistChip(onClick = { picks = (1..KENO_BALLS).shuffled().take(n).sorted(); error = null }, label = { Text("$n") }, enabled = open)
                                }
                            }
                            if (picks.isNotEmpty()) PaytableCard(i, picks.size)
                        }
                        KenoTab.Super -> Text(
                            trf("猜第 20 顆（最後開出）的號碼，可多選，每個號碼一注，1賠{0}", oddsText(i.odds.`super`)),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        KenoTab.BigSmall -> SideOptions(
                            listOf(Triple("big", tr("大"), tr("總和 > 810")), Triple("small", tr("小"), tr("總和 < 810")), Triple("tie", tr("和"), tr("總和 = 810"))),
                            side, open, { if (it == "tie") i.odds.sumTie else i.odds.bigSmall }
                        ) { side = it; error = null }
                        KenoTab.OddEven -> SideOptions(
                            listOf(Triple("odd", tr("單"), tr("單數號碼較多")), Triple("even", tr("雙"), tr("雙數號碼較多")), Triple("tie", tr("和"), tr("各 10 個"))),
                            side, open, { if (it == "tie") i.odds.oddEvenTie else i.odds.oddEven }
                        ) { side = it; error = null }
                        KenoTab.UpDown -> SideOptions(
                            listOf(Triple("up", tr("上"), tr("01~40 較多")), Triple("down", tr("下"), tr("41~80 較多")), Triple("tie", tr("和"), tr("各 10 個"))),
                            side, open, { if (it == "tie") i.odds.upDownTie else i.odds.upDown }
                        ) { side = it; error = null }
                    }
                    if (tab == KenoTab.BigSmall || tab == KenoTab.OddEven || tab == KenoTab.UpDown) {
                        Text(tr("開出「和」時，押另外兩邊算輸"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            // ---- 號碼盤（選號／超級號可點選；開獎中顯示已開出的號碼） ----
            if (selectable || phase == KenoPhase.Drawing) {
                item {
                    KenoBoard(
                        picked = picks.toSet(), drawn = revealed.toSet(), superBall = if (revealed.size == KENO_DRAW) revealed.last() else null,
                        enabled = selectable
                    ) { n ->
                        picks = when {
                            n in picks -> picks - n
                            picks.size < maxPicks -> (picks + n).sorted()
                            else -> picks
                        }
                        error = null
                    }
                }
            }
            // ---- 金額 ----
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(10, 50, 100, 500, 1000).filter { it in i.minBet..i.maxBet }.forEach { v ->
                            FilterChip(
                                selected = amount == v, onClick = { amountInput = v.toString(); error = null },
                                label = { Text(kWhole.format(v)) },
                                colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Brand, selectedLabelColor = Color.White)
                            )
                        }
                    }
                    OutlinedTextField(
                        value = amountInput,
                        onValueChange = { v -> if (v.length <= 9 && v.all { it.isDigit() }) { amountInput = v.trimStart('0'); error = null } },
                        label = { Text(trf("每注金額（{0} ~ {1}）", i.minBet, kWhole.format(i.maxBet))) },
                        singleLine = true,
                        isError = amountError != null,
                        supportingText = {
                            Text(
                                amountError ?: if (amount != null && count > 0 && odds != null)
                                    (if (count > 1) trf("共 {0} 注，總金額 {1}；", count, kWhole.format(total)) else "") +
                                        (if (tab == KenoTab.Pick) tr("最高可得 ") else tr("每注中獎可得 ")) + kMoney(BigDecimal(amount).multiply(odds)) + tr("（含本金）")
                                else tr("請選擇投注內容並輸入金額")
                            )
                        },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth()
                    )
                    ErrorText(error)
                    LoadingButton(
                        text = when {
                            !open -> if (phase == KenoPhase.Drawing) tr("開獎中，請等下一期") else tr("等待下一期開放投注")
                            // 尚未輸入金額時 total 為 null，不可直接格式化（會閃退）
                            count > 1 -> trf("確認投注 {0} 注", count) + (total?.let { trf("（{0}）", kWhole.format(it)) } ?: "")
                            else -> tr("確認投注")
                        },
                        loading = busy, loadingText = tr("投注中…"), enabled = canBet
                    ) { confirm = true }
                }
            }
            // ---- 本期我的投注 ----
            if (round != null) item { KenoRoundBets(round.roundId, betsKey, revealed.toSet()) }
            item {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedButton(onClick = onHistory, modifier = Modifier.weight(1f)) { Text(tr("開獎紀錄")) }
                    OutlinedButton(onClick = onBets, modifier = Modifier.weight(1f)) { Text(tr("我的投注紀錄")) }
                }
            }
        }

        if (confirm && amount != null && round != null) {
            val desc = when (tab) {
                KenoTab.Pick -> trf("{0} 星：", picks.size) + picks.joinToString(" ") { "%02d".format(it) }
                KenoTab.Super -> tr("超級號：") + picks.joinToString(" ") { "%02d".format(it) }
                else -> trf("{0}：{1}（1賠{2}）", tab.label, kenoSideName(side.orEmpty()), odds?.let { oddsText(it) })
            }
            AlertDialog(
                onDismissRequest = { confirm = false },
                title = { Text(tr("確認投注")) },
                text = {
                    Text(
                        trf("期號：{0}\n{1}\n", round.roundId, desc) + (if (count > 1) trf("共 {0} 注，每注 {1}\n", count, kWhole.format(amount)) else "") +
                            trf("總金額：{0}（將從遊戲餘額扣除）", kWhole.format(total))
                    )
                },
                confirmButton = {
                    TextButton(onClick = {
                        confirm = false
                        busy = true
                        error = null
                        scope.launch {
                            try {
                                done = when (tab) {
                                    KenoTab.Pick -> repo.placeKenoBet("pick", picks, null, amount)
                                    KenoTab.Super -> repo.placeKenoBet("super", picks, null, amount)
                                    KenoTab.BigSmall -> repo.placeKenoBet("big_small", null, side, amount)
                                    KenoTab.OddEven -> repo.placeKenoBet("odd_even", null, side, amount)
                                    KenoTab.UpDown -> repo.placeKenoBet("up_down", null, side, amount)
                                }
                                picks = emptyList(); side = null
                                betsKey++
                            } catch (e: Throwable) {
                                error = friendlyError(e)
                                if (e is ApiException && e.code == ErrorCode.TRANSFER_UNKNOWN) betsKey++
                            } finally {
                                busy = false
                            }
                        }
                    }) { Text(tr("確認投注")) }
                },
                dismissButton = { TextButton(onClick = { confirm = false }) { Text(tr("取消")) } }
            )
        }
        done?.takeIf { it.isNotEmpty() }?.let { list ->
            AlertDialog(
                onDismissRequest = { done = null },
                title = { Text(if (list.size > 1) trf("投注成功（{0} 注）", list.size) else tr("投注成功")) },
                text = { Text(trf("期號：{0}\n{1}：", list.first().roundId, kenoTypeName(list.first().type)) + list.joinToString(tr("、")) { kenoSelText(it) } + trf("\n每注 {0}", kMoney(list.first().amount))) },
                confirmButton = { TextButton(onClick = { done = null }) { Text(tr("確定")) } }
            )
        }
    }
}

private fun kenoSelText(b: KenoBet) = when (b.type) {
    "pick" -> b.selection.split(",").size.toString() + tr(" 星 ") + b.selection.replace(",", " ")
    "super" -> b.selection
    else -> kenoSideName(b.selection)
}

/** 選號賠率表 */
@Composable
private fun PaytableCard(i: KenoInfo, spots: Int) {
    val row = i.paytable[spots.toString()] ?: return
    Surface(shape = RoundedCornerShape(10.dp), color = BrandLight) {
        Column(Modifier.fillMaxWidth().padding(10.dp)) {
            Text(trf("{0} 星賠率（含本金）", spots), fontWeight = FontWeight.Bold, fontSize = 13.sp)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                row.entries.sortedByDescending { it.key.toInt() }.forEach { (hits, mult) ->
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(if (hits == "0") tr("全槓") else trf("中{0}", hits), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text("x${oddsText(mult)}", fontWeight = FontWeight.Bold, color = Brand)
                    }
                }
            }
        }
    }
}

@Composable
private fun SideOptions(
    options: List<Triple<String, String, String>>, selected: String?, enabled: Boolean,
    oddsOf: (String) -> BigDecimal, onSelect: (String) -> Unit
) {
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        options.forEach { (v, label, hint) ->
            val on = selected == v
            OutlinedCard(
                onClick = { onSelect(v) }, enabled = enabled,
                border = BorderStroke(if (on) 2.dp else 1.dp, if (on) Brand else MaterialTheme.colorScheme.outlineVariant),
                colors = CardDefaults.outlinedCardColors(containerColor = if (on) BrandLight else MaterialTheme.colorScheme.surface),
                modifier = Modifier.weight(1f).height(100.dp)
            ) {
                Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                    Text(label, fontSize = 26.sp, fontWeight = FontWeight.Bold, color = if (on) Brand else TextStrong)
                    Text(hint, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
                    Text(trf("1賠{0}", oddsText(oddsOf(v))), fontSize = 12.sp, color = if (on) Brand else MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

/** 01~80 號碼盤（10 x 8）：選取的號碼實心、已開出的號碼亮色、命中加外框 */
@Composable
private fun KenoBoard(picked: Set<Int>, drawn: Set<Int>, superBall: Int?, enabled: Boolean, onToggle: (Int) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        (1..KENO_BALLS).chunked(10).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                row.forEach { n ->
                    val isPicked = n in picked
                    val isDrawn = n in drawn
                    val c = kenoColor(n)
                    val bg = when {
                        n == superBall -> Gold
                        isDrawn -> c
                        isPicked && drawn.isEmpty() -> c
                        else -> Color.White
                    }
                    Box(
                        Modifier.weight(1f).aspectRatio(1f).clip(CircleShape).background(bg)
                            .border(
                                if (isPicked && isDrawn) 3.dp else 1.dp,
                                if (isPicked && isDrawn) Color.Black else if (isPicked) c else c.copy(alpha = 0.45f), CircleShape
                            )
                            .clickable(enabled = enabled) { onToggle(n) },
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            "%02d".format(n), fontSize = 12.sp, fontWeight = FontWeight.Bold,
                            color = if (bg == Color.White) (if (isPicked) c else c.copy(alpha = 0.8f)) else if (n == superBall) Color.Black else Color.White
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun KenoRoundBets(roundId: String, key: Int, revealed: Set<Int>) {
    val repo = appRepo()
    var bets by remember(roundId) { mutableStateOf<List<KenoBet>>(emptyList()) }
    LaunchedEffect(roundId, key) { bets = runCatching { repo.kenoBets(null, roundId, null, null, 1, 50).items }.getOrDefault(bets) }
    if (bets.isEmpty()) return
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(trf("本期我的投注（{0}）", bets.size), style = MaterialTheme.typography.titleSmall)
        bets.forEach { KenoBetRow(it, showRound = false, live = revealed) }
    }
}

@Composable
private fun KenoBetRow(b: KenoBet, showRound: Boolean, live: Set<Int> = emptySet()) {
    val drawn = b.numbers.orEmpty().toSet().ifEmpty { live }
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        (if (showRound) "${b.roundId}・" else "") + kenoTypeName(b.type) +
                            (if (b.type == "pick") trf("（{0} 星）", b.selection.split(",").size) else trf("（1賠{0}）", oddsText(b.odds))),
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        trf("投注 {0}・{1}", kMoney(b.amount), runCatching { kenoBetTimeFmt.format(Instant.parse(b.createdAt)) }.getOrDefault("")),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text(kenoBetStatusName(b), color = kenoStatusColor(b.status), fontWeight = FontWeight.Bold, fontSize = 14.sp)
                    if (b.payout.signum() > 0) Text("+${kMoney(b.payout)}", color = Up, fontWeight = FontWeight.Bold)
                }
            }
            when (b.type) {
                "pick", "super" -> {
                    val nums = b.selection.split(",").mapNotNull { it.trim().toIntOrNull() }
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                        nums.forEach { KenoBall(it, 24.dp, dim = drawn.isNotEmpty() && it !in drawn) }
                        if (b.hits != null) Text(trf("  中 {0} 個", b.hits), fontWeight = FontWeight.Bold, color = Brand)
                    }
                }
                else -> StatBadge(trf("押 {0}", kenoSideName(b.selection)), b.selection)
            }
        }
    }
}

// ======================================================================
// Keno 開獎紀錄
// ======================================================================

@Composable
fun KenoHistoryScreen(onNavigate: (MainSection) -> Unit, onLogout: () -> Unit) {
    val repo = appRepo()
    val scope = rememberCoroutineScope()
    var date by rememberSaveable { mutableStateOf<String?>(null) }
    var roundInput by rememberSaveable { mutableStateOf("") }
    var roundId by rememberSaveable { mutableStateOf<String?>(null) }
    var showPicker by remember { mutableStateOf(false) }
    val items = remember { mutableStateListOf<KenoRound>() }
    var total by remember { mutableIntStateOf(0) }
    var page by remember { mutableIntStateOf(1) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var reload by remember { mutableIntStateOf(0) }

    suspend fun load(p: Int) {
        loading = true
        error = null
        try {
            val r = repo.kenoRounds(date, roundId, p)
            if (p == 1) items.clear()
            items.addAll(r.items)
            total = r.total; page = r.page
        } catch (e: Throwable) {
            error = friendlyError(e)
        } finally {
            loading = false
        }
    }
    LaunchedEffect(date, roundId, reload) { load(1) }

    MainScaffold(title = MainSection.KenoHistory.title, current = MainSection.KenoHistory, onNavigate = onNavigate, onLogout = onLogout) { pad ->
        LazyColumn(Modifier.padding(pad).fillMaxSize(), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = date == null && roundId == null, onClick = { date = null; roundId = null; roundInput = "" },
                            label = { Text(tr("全部")) },
                            colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Brand, selectedLabelColor = Color.White)
                        )
                        FilterChip(
                            selected = date != null, onClick = { showPicker = true }, label = { Text(date ?: tr("選擇日期…")) },
                            colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Brand, selectedLabelColor = Color.White)
                        )
                        Spacer(Modifier.weight(1f))
                        TextButton(onClick = { reload++ }, enabled = !loading) { Text(tr("重新整理")) }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = roundInput,
                            onValueChange = { v -> if (v.length <= 12 && v.all { it.isDigit() }) roundInput = v },
                            label = { Text(tr("期號（12 碼）")) }, singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.weight(1f)
                        )
                        Button(onClick = { roundId = roundInput.takeIf { it.length == 12 } }, enabled = roundInput.length == 12) { Text(tr("搜尋")) }
                    }
                }
            }
            if (error != null) item { ErrorText(error) }
            if (!loading && error == null && items.isEmpty()) {
                item { Text(tr("查無開獎紀錄"), Modifier.fillMaxWidth().padding(32.dp), textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
            items(items, key = { it.roundId }) { r ->
                OutlinedCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(trf("第 {0} 期", r.roundId), fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                            if (r.late) {
                                Surface(shape = RoundedCornerShape(6.dp), color = Color(0x22E08A00)) {
                                    Text(tr("補開"), Modifier.padding(horizontal = 6.dp, vertical = 2.dp), color = Color(0xFFE08A00), fontSize = 12.sp)
                                }
                                Spacer(Modifier.width(6.dp))
                            }
                            Text(runCatching { kenoClockFmt.format(Instant.parse(r.closeAt)) }.getOrDefault(""), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        KenoNumbers(r)
                        KenoStatsRow(r)
                    }
                }
            }
            item {
                Box(Modifier.fillMaxWidth().padding(8.dp), contentAlignment = Alignment.Center) {
                    when {
                        loading -> CircularProgressIndicator(Modifier.size(28.dp))
                        items.size < total -> OutlinedButton(onClick = { scope.launch { load(page + 1) } }) { Text(trf("載入更多（{0} / {1}）", items.size, total)) }
                        items.isNotEmpty() -> Text(trf("已顯示全部 {0} 期", total), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
    if (showPicker) KenoDatePicker(date, onDismiss = { showPicker = false }) { date = it; roundId = null; roundInput = ""; showPicker = false }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun KenoDatePicker(current: String?, onDismiss: () -> Unit, onPick: (String) -> Unit) {
    val utc = ZoneOffset.UTC
    val today = LocalDate.now(kenoZone)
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
                onPick(Instant.ofEpochMilli(st.selectedDateMillis!!).atZone(utc).toLocalDate().format(kenoDayFmt))
            }) { Text(tr("確定")) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(tr("取消")) } }
    ) {
        DatePicker(state = st, title = { Text(tr("選擇日期（台灣時間）"), Modifier.padding(start = 24.dp, top = 16.dp)) }, showModeToggle = false)
    }
}

// ======================================================================
// Keno 投注紀錄
// ======================================================================

@Composable
fun KenoBetsScreen(onNavigate: (MainSection) -> Unit, onLogout: () -> Unit) {
    val repo = appRepo()
    val scope = rememberCoroutineScope()
    var date by rememberSaveable { mutableStateOf<String?>(null) }
    var type by rememberSaveable { mutableStateOf<String?>(null) }
    var status by rememberSaveable { mutableStateOf<String?>(null) }
    var roundInput by rememberSaveable { mutableStateOf("") }
    var roundId by rememberSaveable { mutableStateOf<String?>(null) }
    var showPicker by remember { mutableStateOf(false) }
    val items = remember { mutableStateListOf<KenoBet>() }
    var total by remember { mutableIntStateOf(0) }
    var page by remember { mutableIntStateOf(1) }
    var sumBet by remember { mutableStateOf(BigDecimal.ZERO) }
    var sumPay by remember { mutableStateOf(BigDecimal.ZERO) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var reload by remember { mutableIntStateOf(0) }

    suspend fun load(p: Int) {
        loading = true
        error = null
        try {
            val r = repo.kenoBets(date, roundId, type, status, p)
            if (p == 1) items.clear()
            items.addAll(r.items)
            total = r.total; page = r.page; sumBet = r.sumBet; sumPay = r.sumPayout
        } catch (e: Throwable) {
            error = friendlyError(e)
        } finally {
            loading = false
        }
    }
    LaunchedEffect(date, roundId, type, status, reload) { load(1) }

    @Composable
    fun chip(label: String, on: Boolean, onClick: () -> Unit) = FilterChip(
        selected = on, onClick = onClick, label = { Text(label) },
        colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Brand, selectedLabelColor = Color.White)
    )

    MainScaffold(title = MainSection.KenoBets.title, current = MainSection.KenoBets, onNavigate = onNavigate, onLogout = onLogout) { pad ->
        LazyColumn(Modifier.padding(pad).fillMaxSize(), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(tr("日期"), Modifier.width(40.dp), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        chip(tr("全部"), date == null) { date = null }
                        chip(date ?: tr("選擇日期…"), date != null) { showPicker = true }
                    }
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(tr("玩法"), Modifier.width(40.dp), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        chip(tr("全部"), type == null) { type = null }
                        listOf("pick", "super", "big_small", "odd_even", "up_down").forEach { t -> chip(kenoTypeName(t), type == t) { type = t } }
                    }
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(tr("結果"), Modifier.width(40.dp), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        chip(tr("全部"), status == null) { status = null }
                        chip(tr("未開獎"), status == "pending") { status = "pending" }
                        chip(tr("中獎"), status == "won") { status = "won" }
                        chip(tr("未中獎"), status == "lost") { status = "lost" }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = roundInput,
                            onValueChange = { v -> if (v.length <= 12 && v.all { it.isDigit() }) { roundInput = v; if (v.isEmpty()) roundId = null } },
                            label = { Text(tr("期號（12 碼）")) }, singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.weight(1f)
                        )
                        Button(onClick = { roundId = roundInput.takeIf { it.length == 12 } }, enabled = roundInput.length == 12) { Text(tr("搜尋")) }
                    }
                }
            }
            item {
                Card(colors = CardDefaults.cardColors(containerColor = BrandLight)) {
                    Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                        listOf(tr("筆數") to total.toString(), tr("投注總額") to kMoney(sumBet), tr("派彩總額") to kMoney(sumPay)).forEach { (l, v) ->
                            Column(Modifier.weight(1f)) {
                                Text(l, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text(v, fontWeight = FontWeight.Bold, color = if (l == tr("派彩總額")) Up else TextStrong)
                            }
                        }
                        TextButton(onClick = { reload++ }, enabled = !loading) { Text(tr("重新整理")) }
                    }
                }
            }
            if (error != null) item { ErrorText(error) }
            if (!loading && error == null && items.isEmpty()) {
                item { Text(tr("查無投注紀錄"), Modifier.fillMaxWidth().padding(32.dp), textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
            items(items, key = { it.id }) { KenoBetRow(it, showRound = true) }
            item {
                Box(Modifier.fillMaxWidth().padding(8.dp), contentAlignment = Alignment.Center) {
                    when {
                        loading -> CircularProgressIndicator(Modifier.size(28.dp))
                        items.size < total -> OutlinedButton(onClick = { scope.launch { load(page + 1) } }) { Text(trf("載入更多（{0} / {1}）", items.size, total)) }
                        items.isNotEmpty() -> Text(trf("已顯示全部 {0} 筆", total), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
    if (showPicker) KenoDatePicker(date, onDismiss = { showPicker = false }) { date = it; showPicker = false }
}
