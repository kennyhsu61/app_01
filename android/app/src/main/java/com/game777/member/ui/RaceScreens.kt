package com.game777.member.ui

import com.game777.member.i18n.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import com.game777.member.data.model.RaceBet
import com.game777.member.data.model.RaceInfo
import com.game777.member.data.model.RaceRound
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.math.BigDecimal
import java.text.DecimalFormat
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

private val raceZone: ZoneId = ZoneOffset.ofHours(8)
private val raceClockFmt = DateTimeFormatter.ofPattern("MM/dd HH:mm").withZone(raceZone)
private val raceBetTimeFmt = DateTimeFormatter.ofPattern("MM/dd HH:mm:ss").withZone(ZoneId.systemDefault())
private val raceDayFmt = DateTimeFormatter.ofPattern("yyyy-MM-dd")
private val raceWhole = DecimalFormat("#,##0")

private fun mmss(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    return "%02d:%02d".format(s / 60, s % 60)
}

private fun money(v: BigDecimal) = if (v.stripTrailingZeros().scale() <= 0) raceWhole.format(v) else formatMoney(v)

/** 車號徽章 */
@Composable
fun CarBadge(car: Int, size: Dp = 26.dp, dim: Boolean = false) {
    Box(
        Modifier.size(size).clip(CircleShape).background(if (dim) Color(0xFFD5D8D6) else raceCarColor(car)),
        contentAlignment = Alignment.Center
    ) {
        Text("$car", color = if (car == 3 && !dim) Color.Black else Color.White, fontWeight = FontWeight.Bold, fontSize = (size.value * 0.5f).sp)
    }
}

private fun raceBetStatusName(b: RaceBet) = when (b.status) {
    0 -> tr("扣分處理中")
    1 -> tr("等待開賽")
    3 -> tr("投注失敗")
    4 -> tr("未中獎")
    5 -> when (b.payoutStatus) { 2 -> tr("中獎・已派彩"); 3 -> tr("中獎・派彩確認中"); else -> tr("中獎・派彩中") }
    else -> tr("待確認")
}

private fun raceBetStatusColor(s: Int) = when (s) {
    5 -> Up
    1 -> Brand
    3, 4 -> Color(0xFF8A8F8C)
    else -> Color(0xFFE08A00)
}

fun raceTypeName(t: String) = if (t == "exacta") tr("連贏") else tr("獨贏")

// ======================================================================
// 競速賽車：比賽畫面 + 投注
// ======================================================================

@Composable
fun RaceScreen(onHistory: () -> Unit, onBets: () -> Unit, onNavigate: (MainSection) -> Unit, onLogout: () -> Unit) {
    val repo = appRepo()
    var info by remember { mutableStateOf<RaceInfo?>(null) }
    var infoError by remember { mutableStateOf<String?>(null) }
    var offset by remember { mutableLongStateOf(0L) }
    var reload by remember { mutableIntStateOf(0) }
    var betsKey by remember { mutableIntStateOf(0) }

    LaunchedEffect(reload) {
        try {
            val i = repo.raceInfo()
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

    // 每幀更新的伺服器時間（只給動畫讀取）與每 0.25 秒更新的時間（倒數、階段判斷）
    val clock = remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(offset) { while (true) withFrameMillis { clock.longValue = System.currentTimeMillis() + offset } }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(offset) { while (true) { now = System.currentTimeMillis() + offset; delay(250) } }

    val i = info
    val cycleMs = (i?.cycleSec ?: 180) * 1000L
    val round = i?.current
    val phase = racePhase(round, now, cycleMs)

    // 階段切換時更新資料
    LaunchedEffect(round?.roundId, phase, round?.result?.size, i?.nextStartAt) {
        if (i == null) return@LaunchedEffect
        when (phase) {
            RacePhase.Waiting -> {
                val next = if (round == null) isoMs(i.nextStartAt) else 0L
                delay((next - (System.currentTimeMillis() + offset)).coerceIn(500L, 15_000L))
                reload++
            }
            RacePhase.Prep -> {}
            RacePhase.Racing -> if (round?.result.isNullOrEmpty()) { delay(400); reload++ }
            RacePhase.Result -> { delay(2500); repo.refreshBalance(); betsKey++ }
            RacePhase.Betting -> betsKey++
        }
    }

    val sim = remember(round?.roundId, round?.result) {
        round?.takeIf { it.result.size == RACE_CARS }?.let { RaceSim(it, i?.raceSec ?: 20) }
    }

    MainScaffold(title = MainSection.Race.title, current = MainSection.Race, onNavigate = onNavigate, onLogout = onLogout) { pad ->
        if (i == null) {
            Box(Modifier.padding(pad).fillMaxSize(), contentAlignment = Alignment.Center) {
                if (infoError != null) ErrorText(infoError) else CircularProgressIndicator()
            }
            return@MainScaffold
        }
        val track = round?.track ?: i.last?.track ?: 1
        LazyColumn(Modifier.padding(pad).fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            // ---- 狀態列 ----
            item {
                RaceStatusBar(i, round, phase, now, cycleMs)
            }
            // ---- 比賽畫面 ----
            item {
                val view = when {
                    phase == RacePhase.Racing && sim != null -> RaceView.Live
                    phase == RacePhase.Result && sim != null -> RaceView.PhotoFinish
                    else -> RaceView.Grid
                }
                Box(Modifier.fillMaxWidth().padding(horizontal = 12.dp).clip(RoundedCornerShape(14.dp))) {
                    RaceCanvas(
                        Modifier.fillMaxWidth().aspectRatio(1.55f),
                        track = track, sim = sim, clock = clock, view = view,
                        raceStart = round?.let { isoMs(it.raceAt) } ?: 0L,
                        prepFrom = round?.let { isoMs(it.closeAt) } ?: 0L,
                        prepTo = round?.let { isoMs(it.raceAt) } ?: 0L,
                    )
                    if (phase == RacePhase.Racing && sim == null) {
                        Text(tr("比賽資料載入中…"), Modifier.align(Alignment.Center), color = Color.White, fontWeight = FontWeight.Bold)
                    }
                    if (phase == RacePhase.Prep) {
                        val left = ((isoMs(round!!.raceAt) - now + 999) / 1000).coerceAtLeast(0)
                        Text(
                            if (left > 0) "$left" else "GO!", Modifier.align(Alignment.Center),
                            color = Color.White, fontSize = 56.sp, fontWeight = FontWeight.Black
                        )
                    }
                }
            }
            // ---- 結果（本場結束後；投注中則顯示上一場） ----
            val shown = if (phase == RacePhase.Result) round else i.last
            if (shown != null && shown.result.size == RACE_CARS) {
                item {
                    ResultCard(
                        shown, i, title = if (shown === round) tr("本場結果") else tr("上一場結果"),
                        compact = phase != RacePhase.Result
                    )
                }
            }
            // ---- 投注 ----
            item { RaceBetPanel(i, round, phase) { betsKey++ } }
            // ---- 本場我的投注 ----
            if (round != null) {
                item { RoundBets(round.roundId, betsKey) }
            }
            item {
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedButton(onClick = onHistory, modifier = Modifier.weight(1f)) { Text(tr("歷史結果")) }
                    OutlinedButton(onClick = onBets, modifier = Modifier.weight(1f)) { Text(tr("我的投注紀錄")) }
                }
                Spacer(Modifier.height(16.dp))
            }
        }
    }
}

@Composable
private fun RaceStatusBar(i: RaceInfo, round: RaceRound?, phase: RacePhase, now: Long, cycleMs: Long) {
    val (label, color, countdown) = when (phase) {
        RacePhase.Betting -> Triple(tr("投注中"), Brand, tr("停止投注 ") + mmss(isoMs(round!!.closeAt) - now))
        RacePhase.Prep -> Triple(tr("準備起跑"), Color(0xFFE08A00), tr("停止投注"))
        RacePhase.Racing -> Triple(tr("比賽進行中"), Down, "")
        RacePhase.Result -> Triple(tr("比賽結束"), Color(0xFF3D7BD9), tr("下一場 ") + mmss(isoMs(round!!.startAt) + cycleMs - now))
        RacePhase.Waiting -> Triple(tr("等待下一場"), Color(0xFF8A8F8C), if (round == null) tr("開始 ") + mmss(isoMs(i.nextStartAt) - now) else "")
    }
    Card(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 12.dp), colors = CardDefaults.cardColors(containerColor = BrandLight)) {
        Column(Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        round?.let { trf("第 {0} 場", it.roundId) } ?: tr("競速賽車"),
                        fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium
                    )
                    Text(
                        (round?.let { raceTrackName(it.track) + "・" } ?: "") + tr("8 台賽車同場競速"),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Column(horizontalAlignment = Alignment.End) {
                    Surface(shape = RoundedCornerShape(8.dp), color = color) {
                        Text(label, Modifier.padding(horizontal = 10.dp, vertical = 4.dp), color = Color.White, fontWeight = FontWeight.Bold)
                    }
                    if (countdown.isNotEmpty()) Text(countdown, fontWeight = FontWeight.Bold, color = color, fontSize = 18.sp)
                }
            }
            Spacer(Modifier.height(8.dp))
            HorizontalDivider()
            Spacer(Modifier.height(8.dp))
            BalanceRow()
        }
    }
}

/** 名次與競賽統計 */
@Composable
private fun ResultCard(r: RaceRound, i: RaceInfo, title: String, compact: Boolean) {
    val length = i.tracks[r.track.toString()]?.lengthM ?: 2400
    var expanded by remember(r.roundId, compact) { mutableStateOf(!compact) }
    OutlinedCard(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("$title・${r.roundId}", fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                if (r.late) {
                    Surface(shape = RoundedCornerShape(6.dp), color = Color(0x22E08A00)) {
                        Text(tr("補開"), Modifier.padding(horizontal = 6.dp, vertical = 2.dp), color = Color(0xFFE08A00), fontSize = 12.sp)
                    }
                    Spacer(Modifier.width(6.dp))
                }
                TextButton(onClick = { expanded = !expanded }) { Text(if (expanded) tr("收合") else tr("詳細")) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                r.result.forEachIndexed { idx, car ->
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CarBadge(car, if (idx == 0) 34.dp else 28.dp)
                        Text("${idx + 1}", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            if (expanded) {
                Text(
                    trf("{0}（{1} m）", raceTrackName(r.track), raceWhole.format(length)),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(Modifier.fillMaxWidth()) {
                    listOf(tr("名次") to 0.6f, tr("賽車") to 1.4f, tr("完賽時間") to 1.2f, tr("差距") to 0.9f, tr("平均時速") to 1.2f).forEach { (t, w) ->
                        Text(t, Modifier.weight(w), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                r.result.forEachIndexed { idx, car ->
                    val ms = r.finishMs.getOrElse(idx) { 0L }
                    val gap = ms - r.finishMs.firstOrNull().let { it ?: 0L }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("${idx + 1}", Modifier.weight(0.6f), fontWeight = FontWeight.Bold)
                        Row(Modifier.weight(1.4f), verticalAlignment = Alignment.CenterVertically) {
                            CarBadge(car, 20.dp)
                            Spacer(Modifier.width(4.dp))
                            Text(raceCarName(car), fontSize = 13.sp)
                        }
                        Text(raceTimeText(ms), Modifier.weight(1.2f), fontSize = 13.sp)
                        Text(if (idx == 0) "-" else "+%.3f".format(gap / 1000.0), Modifier.weight(0.9f), fontSize = 13.sp)
                        Text(raceSpeedText(length, ms), Modifier.weight(1.2f), fontSize = 13.sp)
                    }
                }
            }
        }
    }
}

/** 投注面板：獨贏（可多選）/ 連贏（第1名-第2名） */
@Composable
private fun RaceBetPanel(i: RaceInfo, round: RaceRound?, phase: RacePhase, onBetsChanged: () -> Unit) {
    val repo = appRepo()
    val scope = rememberCoroutineScope()
    val bal by repo.balance.collectAsState()
    var tab by rememberSaveable { mutableIntStateOf(0) } // 0=獨贏 1=連贏
    var winCars by remember { mutableStateOf(listOf<Int>()) }
    var first by remember { mutableStateOf<Int?>(null) }
    var second by remember { mutableStateOf<Int?>(null) }
    var amountInput by rememberSaveable { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var confirm by remember { mutableStateOf(false) }
    var done by remember { mutableStateOf<List<RaceBet>?>(null) }
    // 換場時清除選擇
    LaunchedEffect(round?.roundId) { winCars = emptyList(); first = null; second = null }

    val open = phase == RacePhase.Betting
    val odds = if (tab == 0) i.odds.win else i.odds.exacta
    val count = if (tab == 0) winCars.size else if (first != null && second != null) 1 else 0
    val amount = amountInput.toIntOrNull()
    val total = amount?.let { it.toLong() * count.coerceAtLeast(1) }
    val amountError = when {
        amountInput.isEmpty() -> null
        amount == null || amount < i.minBet || amount > i.maxBet -> trf("每注金額需為 {0} ~ {1}", i.minBet, raceWhole.format(i.maxBet))
        bal.value != null && total != null && BigDecimal(total) > bal.value -> tr("總金額超過目前遊戲餘額")
        else -> null
    }
    val win = amount?.let { BigDecimal(it).multiply(odds) }
    val canBet = open && count > 0 && amount != null && amountError == null && !busy

    Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp), colors = CardDefaults.cardColors(containerColor = Color.White)) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            TabRow(selectedTabIndex = tab, containerColor = Color.White) {
                Tab(selected = tab == 0, onClick = { tab = 0; error = null }, text = { Text(trf("獨贏 1賠{0}", oddsText(i.odds.win)), fontWeight = FontWeight.Bold) })
                Tab(selected = tab == 1, onClick = { tab = 1; error = null }, text = { Text(trf("連贏 1賠{0}", oddsText(i.odds.exacta)), fontWeight = FontWeight.Bold) })
            }
            if (tab == 0) {
                Text(tr("猜第 1 名，可一次選多台（每台一注）"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                CarGrid(selected = winCars, disabled = emptyList(), enabled = open) { c ->
                    winCars = if (c in winCars) winCars - c else (winCars + c).sorted()
                    error = null
                }
            } else {
                Text(tr("猜第 1 名與第 2 名，順序須正確"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(tr("第 1 名"), fontWeight = FontWeight.Bold)
                CarRow(selected = first, disabled = second, enabled = open) { first = if (first == it) null else it; error = null }
                Text(tr("第 2 名"), fontWeight = FontWeight.Bold)
                CarRow(selected = second, disabled = first, enabled = open) { second = if (second == it) null else it; error = null }
            }
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(10, 50, 100, 500, 1000).filter { it in i.minBet..i.maxBet }.forEach { v ->
                    FilterChip(
                        selected = amount == v, onClick = { amountInput = v.toString(); error = null },
                        label = { Text(raceWhole.format(v)) },
                        colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Brand, selectedLabelColor = Color.White)
                    )
                }
            }
            OutlinedTextField(
                value = amountInput,
                onValueChange = { v -> if (v.length <= 9 && v.all { it.isDigit() }) { amountInput = v.trimStart('0'); error = null } },
                label = { Text(trf("每注金額（{0} ~ {1}）", i.minBet, raceWhole.format(i.maxBet))) },
                singleLine = true,
                isError = amountError != null,
                supportingText = {
                    Text(
                        amountError ?: if (amount != null && count > 0)
                            (if (count > 1) trf("共 {0} 注，總金額 {1}；", count, raceWhole.format(total)) else "") + trf("每注中獎可得 {0}（含本金）", money(win!!))
                        else tr("請選擇賽車並輸入金額")
                    )
                },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth()
            )
            ErrorText(error)
            LoadingButton(
                text = when {
                    !open -> if (phase == RacePhase.Waiting) tr("等待下一場開放投注") else tr("本場已停止投注")
                    // 尚未輸入金額時 total 為 null，不可直接格式化（會閃退）
                    count > 1 -> trf("確認投注 {0} 注", count) + (total?.let { trf("（{0}）", raceWhole.format(it)) } ?: "")
                    else -> tr("確認投注")
                },
                loading = busy, loadingText = tr("投注中…"), enabled = canBet
            ) { confirm = true }
        }
    }

    if (confirm && amount != null && round != null) {
        val selText = if (tab == 0) winCars.joinToString(tr("、")) { raceCarName(it) } else trf("第1名 {0} → 第2名 {1}", raceCarName(first!!), raceCarName(second!!))
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text(tr("確認投注")) },
            text = {
                Text(
                    trf("場次：{0}\n玩法：{1}（1賠{2}）\n選擇：{3}\n", round.roundId, if (tab == 0) tr("獨贏") else tr("連贏"), oddsText(odds), selText) +
                        (if (count > 1) trf("共 {0} 注，每注 {1}\n", count, raceWhole.format(amount)) else "") +
                        trf("總金額：{0}（將從遊戲餘額扣除）\n每注中獎可得：{1}（含本金）", raceWhole.format(total), money(win!!))
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirm = false
                    busy = true
                    error = null
                    scope.launch {
                        try {
                            done = if (tab == 0) repo.placeRaceBet("win", winCars, amount)
                            else repo.placeRaceBet("exacta", listOf(first!!, second!!), amount)
                            winCars = emptyList(); first = null; second = null
                            onBetsChanged()
                        } catch (e: Throwable) {
                            error = friendlyError(e)
                            if (e is ApiException && e.code == ErrorCode.TRANSFER_UNKNOWN) onBetsChanged()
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
            text = {
                Text(
                    trf("場次：{0}\n{1}：", list.first().roundId, raceTypeName(list.first().type)) +
                        list.joinToString(tr("、")) { selectionLabel(it) } + trf("\n每注 {0}", money(list.first().amount))
                )
            },
            confirmButton = { TextButton(onClick = { done = null }) { Text(tr("確定")) } }
        )
    }
}

private fun selectionLabel(b: RaceBet): String =
    if (b.type == "exacta") b.selection.split("-").let { "${it.getOrNull(0)} → ${it.getOrNull(1)}" } else trf("{0} 號", b.selection)

/** 8 台車選擇（4 x 2） */
@Composable
private fun CarGrid(selected: List<Int>, disabled: List<Int>, enabled: Boolean, onToggle: (Int) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        (1..RACE_CARS).chunked(4).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { car ->
                    val on = car in selected
                    OutlinedCard(
                        onClick = { onToggle(car) },
                        enabled = enabled && car !in disabled,
                        border = BorderStroke(if (on) 2.dp else 1.dp, if (on) raceCarColor(car) else MaterialTheme.colorScheme.outlineVariant),
                        colors = CardDefaults.outlinedCardColors(containerColor = if (on) raceCarColor(car).copy(alpha = 0.14f) else Color.White),
                        modifier = Modifier.weight(1f)
                    ) {
                        Column(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            CarBadge(car, 30.dp)
                            Text(raceCarName(car), fontSize = 11.sp, fontWeight = if (on) FontWeight.Bold else null)
                        }
                    }
                }
            }
        }
    }
}

/** 單選一台車（連贏用） */
@Composable
private fun CarRow(selected: Int?, disabled: Int?, enabled: Boolean, onSelect: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        (1..RACE_CARS).forEach { car ->
            val on = selected == car
            val off = disabled == car
            Box(
                Modifier.size(36.dp).clip(CircleShape)
                    .background(if (on) raceCarColor(car) else if (off) Color(0xFFE0E0E0) else raceCarColor(car).copy(alpha = 0.18f))
                    .clickable(enabled = enabled && !off) { onSelect(car) },
                contentAlignment = Alignment.Center
            ) {
                Text(
                    "$car", fontWeight = FontWeight.Bold,
                    color = when { on -> if (car == 3) Color.Black else Color.White; off -> Color(0xFFBDBDBD); else -> raceCarColor(car) }
                )
            }
        }
    }
}

/** 本場我的投注 */
@Composable
private fun RoundBets(roundId: String, key: Int) {
    val repo = appRepo()
    var bets by remember(roundId) { mutableStateOf<List<RaceBet>>(emptyList()) }
    LaunchedEffect(roundId, key) { bets = runCatching { repo.raceBets(null, roundId, null, null, 1, 50).items }.getOrDefault(bets) }
    if (bets.isEmpty()) return
    Column(Modifier.padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(trf("本場我的投注（{0}）", bets.size), style = MaterialTheme.typography.titleSmall)
        bets.forEach { RaceBetRow(it, showRound = false) }
    }
}

@Composable
private fun RaceBetRow(b: RaceBet, showRound: Boolean) {
    val result = b.result.orEmpty()
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text((if (showRound) "${b.roundId}・" else "") + trf("{0}（1賠{1}）", raceTypeName(b.type), oddsText(b.odds)), fontWeight = FontWeight.Bold)
                    Text(
                        trf("投注 {0}・{1}", money(b.amount), runCatching { raceBetTimeFmt.format(Instant.parse(b.createdAt)) }.getOrDefault("")),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text(raceBetStatusName(b), color = raceBetStatusColor(b.status), fontWeight = FontWeight.Bold, fontSize = 14.sp)
                    if (b.payout.signum() > 0) Text("+${money(b.payout)}", color = Up, fontWeight = FontWeight.Bold)
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(tr("選擇"), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (b.type == "exacta") {
                    val p = b.selection.split("-").mapNotNull { it.toIntOrNull() }
                    p.getOrNull(0)?.let { CarBadge(it, 24.dp) }
                    Text("→", fontWeight = FontWeight.Bold)
                    p.getOrNull(1)?.let { CarBadge(it, 24.dp) }
                } else {
                    b.selection.toIntOrNull()?.let { CarBadge(it, 24.dp) }
                }
            }
            if (result.size >= 2) {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(tr("結果"), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    result.take(3).forEachIndexed { idx, car ->
                        Text("${idx + 1}", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        CarBadge(car, 22.dp)
                    }
                    Text("…", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

// ======================================================================
// 歷史結果搜尋
// ======================================================================

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RaceHistoryScreen(onNavigate: (MainSection) -> Unit, onLogout: () -> Unit) {
    val repo = appRepo()
    val scope = rememberCoroutineScope()
    var date by rememberSaveable { mutableStateOf<String?>(null) }
    var roundInput by rememberSaveable { mutableStateOf("") }
    var roundId by rememberSaveable { mutableStateOf<String?>(null) }
    var showPicker by remember { mutableStateOf(false) }
    var info by remember { mutableStateOf<RaceInfo?>(null) }
    val items = remember { mutableStateListOf<RaceRound>() }
    var total by remember { mutableIntStateOf(0) }
    var page by remember { mutableIntStateOf(1) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var reload by remember { mutableIntStateOf(0) }

    LaunchedEffect(Unit) { info = runCatching { repo.raceInfo() }.getOrNull() }
    suspend fun load(p: Int) {
        loading = true
        error = null
        try {
            val r = repo.raceRounds(date, roundId, p)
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

    MainScaffold(title = MainSection.RaceHistory.title, current = MainSection.RaceHistory, onNavigate = onNavigate, onLogout = onLogout) { pad ->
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
                            selected = date != null, onClick = { showPicker = true },
                            label = { Text(date ?: tr("選擇日期…")) },
                            colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Brand, selectedLabelColor = Color.White)
                        )
                        Spacer(Modifier.weight(1f))
                        TextButton(onClick = { reload++ }, enabled = !loading) { Text(tr("重新整理")) }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = roundInput,
                            onValueChange = { v -> if (v.length <= 12 && v.all { it.isDigit() }) roundInput = v },
                            label = { Text(tr("Round ID（12 碼）")) }, singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.weight(1f)
                        )
                        Button(onClick = { roundId = roundInput.takeIf { it.length == 12 } }, enabled = roundInput.length == 12) { Text(tr("搜尋")) }
                    }
                }
            }
            if (error != null) item { ErrorText(error) }
            if (!loading && error == null && items.isEmpty()) {
                item { Text(tr("查無比賽結果"), Modifier.fillMaxWidth().padding(32.dp), textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
            items(items, key = { it.roundId }) { r ->
                val i = info
                if (i != null) ResultCard(r, i, title = runCatching { raceClockFmt.format(Instant.parse(r.raceAt)) }.getOrDefault(""), compact = true)
                else Text(r.roundId)
            }
            item {
                Box(Modifier.fillMaxWidth().padding(8.dp), contentAlignment = Alignment.Center) {
                    when {
                        loading -> CircularProgressIndicator(Modifier.size(28.dp))
                        items.size < total -> OutlinedButton(onClick = { scope.launch { load(page + 1) } }) { Text(trf("載入更多（{0} / {1}）", items.size, total)) }
                        items.isNotEmpty() -> Text(trf("已顯示全部 {0} 場", total), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
    if (showPicker) RaceDatePicker(date, onDismiss = { showPicker = false }) { date = it; roundId = null; roundInput = ""; showPicker = false }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RaceDatePicker(current: String?, onDismiss: () -> Unit, onPick: (String) -> Unit) {
    val utc = ZoneOffset.UTC
    val today = LocalDate.now(raceZone)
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
                onPick(Instant.ofEpochMilli(st.selectedDateMillis!!).atZone(utc).toLocalDate().format(raceDayFmt))
            }) { Text(tr("確定")) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(tr("取消")) } }
    ) {
        DatePicker(state = st, title = { Text(tr("選擇日期（台灣時間）"), Modifier.padding(start = 24.dp, top = 16.dp)) }, showModeToggle = false)
    }
}

// ======================================================================
// 我的投注紀錄
// ======================================================================

@Composable
fun RaceBetsScreen(onNavigate: (MainSection) -> Unit, onLogout: () -> Unit) {
    val repo = appRepo()
    val scope = rememberCoroutineScope()
    var date by rememberSaveable { mutableStateOf<String?>(null) }
    var type by rememberSaveable { mutableStateOf<String?>(null) }
    var status by rememberSaveable { mutableStateOf<String?>(null) }
    var roundInput by rememberSaveable { mutableStateOf("") }
    var roundId by rememberSaveable { mutableStateOf<String?>(null) }
    var showPicker by remember { mutableStateOf(false) }
    val items = remember { mutableStateListOf<RaceBet>() }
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
            val r = repo.raceBets(date, roundId, type, status, p)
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

    MainScaffold(title = MainSection.RaceBets.title, current = MainSection.RaceBets, onNavigate = onNavigate, onLogout = onLogout) { pad ->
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
                        chip(tr("獨贏"), type == "win") { type = "win" }
                        chip(tr("連贏"), type == "exacta") { type = "exacta" }
                    }
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(tr("結果"), Modifier.width(40.dp), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        chip(tr("全部"), status == null) { status = null }
                        chip(tr("未開賽"), status == "pending") { status = "pending" }
                        chip(tr("中獎"), status == "won") { status = "won" }
                        chip(tr("未中獎"), status == "lost") { status = "lost" }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = roundInput,
                            onValueChange = { v -> if (v.length <= 12 && v.all { it.isDigit() }) { roundInput = v; if (v.isEmpty()) roundId = null } },
                            label = { Text(tr("Round ID（12 碼）")) }, singleLine = true,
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
                        listOf(tr("筆數") to total.toString(), tr("投注總額") to money(sumBet), tr("派彩總額") to money(sumPay)).forEach { (l, v) ->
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
            items(items, key = { it.id }) { RaceBetRow(it, showRound = true) }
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
    if (showPicker) RaceDatePicker(date, onDismiss = { showPicker = false }) { date = it; showPicker = false }
}
