package com.game777.member.ui

import com.game777.member.i18n.*
import android.annotation.SuppressLint
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.compose.ui.viewinterop.AndroidView
import coil.compose.AsyncImage
import com.game777.member.R
import com.game777.member.data.model.Game

/** 內建遊戲圖（後端 icon_url 空白時使用） */
private fun builtinIcon(code: String) = when (code) {
    "stockwarrior" -> R.drawable.game_stockwarrior
    else -> R.drawable.ic_launcher_foreground
}

/** 遊戲公司顯示名稱（games.company）；未列出的直接顯示代碼 */
fun companyName(c: String?) = when (c) {
    "tigame" -> "TiGame"
    null, "" -> tr("其他")
    else -> c
}

/** 遊戲類型名稱（games.game_type） */
fun gameTypeName(t: Int) = when (t) {
    1 -> tr("百人遊戲")
    3 -> tr("捕魚機")
    4 -> tr("老虎機")
    else -> tr("其他")
}

@Composable
fun GameListScreen(onPlay: (Game) -> Unit, onNavigate: (MainSection) -> Unit, onLogout: () -> Unit) {
    val repo = appRepo()
    var games by remember { mutableStateOf(repo.games) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var reloadKey by remember { mutableIntStateOf(0) }
    var filter by remember { mutableStateOf<Int?>(null) } // null = 全部
    var companyFilter by remember { mutableStateOf(repo.selectedCompany) } // null = 全部公司

    LaunchedEffect(reloadKey) {
        loading = true
        error = null
        try {
            games = repo.loadGames()
        } catch (e: Throwable) {
            error = friendlyError(e)
        } finally {
            loading = false
        }
    }

    // 進入遊戲清單（含從遊戲返回）時自動更新餘額
    // 進入遊戲清單時把 TiGame 內的點數轉回主帳戶（APP 在遊戲中被關閉也能找回）
    LaunchedEffect(Unit) { repo.recallTigame(); repo.refreshBalance() }

    val companies = games.map { it.company.orEmpty() }.distinct()
    val company = companyFilter?.takeIf { it in companies } // 記住的公司已不存在時視為全部
    val byCompany = if (company == null) games else games.filter { it.company.orEmpty() == company }
    val types = byCompany.map { it.gameType }.distinct().sorted()
    val shown = if (filter == null || filter !in types) byCompany else byCompany.filter { it.gameType == filter }

    MainScaffold(title = tr("遊戲清單"), current = MainSection.Games, onNavigate = onNavigate, onLogout = onLogout) { pad ->
        Box(Modifier.padding(pad).fillMaxSize()) {
            when {
                loading && games.isEmpty() -> CenterBox { CircularProgressIndicator() }
                error != null && games.isEmpty() -> CenterBox {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        ErrorText(error)
                        Spacer(Modifier.height(12.dp))
                        Button(onClick = { reloadKey++ }) { Text(tr("重新載入")) }
                    }
                }
                games.isEmpty() -> CenterBox { Text(tr("目前沒有可玩的遊戲")) }
                else -> LazyVerticalGrid(
                    columns = GridCells.Adaptive(minSize = 150.dp),
                    contentPadding = PaddingValues(16.dp),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    // 帳號 + 遊戲餘額
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        Card(
                            shape = RoundedCornerShape(16.dp),
                            colors = CardDefaults.cardColors(containerColor = Color.White),
                            elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
                        ) {
                            Column(Modifier.padding(16.dp)) {
                                Text(tr("帳號"), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text(repo.currentAccount.orEmpty(), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                                Spacer(Modifier.height(10.dp))
                                BalanceRow(large = true)
                            }
                        }
                    }
                    // 遊戲公司切換（單選）
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        CompanySelector(
                            companies = companies.map { c -> c to games.count { it.company.orEmpty() == c } },
                            total = games.size,
                            selected = company
                        ) { c ->
                            companyFilter = c
                            repo.selectedCompany = c
                            filter = null
                        }
                    }
                    if (types.size > 1) {
                        item(span = { GridItemSpan(maxLineSpan) }) {
                            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                TypeChip(tr("全部"), filter == null || filter !in types) { filter = null }
                                types.forEach { t -> TypeChip(gameTypeName(t), filter == t) { filter = t } }
                            }
                        }
                    }
                    items(shown, key = { it.code }) { g -> GameCard(g) { onPlay(g) } }
                }
            }
        }
    }
}

/** 遊戲公司下拉選單：全部公司 / 各公司（括號內為遊戲數） */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CompanySelector(companies: List<Pair<String, Int>>, total: Int, selected: String?, onSelect: (String?) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    val label = selected?.let { s -> trf("{0}（{1}）", companyName(s), companies.firstOrNull { it.first == s }?.second ?: 0) } ?: trf("全部公司（{0}）", total)
    ExposedDropdownMenuBox(expanded = expanded, onExpandedChange = { expanded = it }) {
        OutlinedTextField(
            value = label,
            onValueChange = {},
            readOnly = true,
            singleLine = true,
            label = { Text(tr("遊戲公司")) },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = Brand, focusedLabelColor = Brand,
                focusedContainerColor = Color.White, unfocusedContainerColor = Color.White
            ),
            modifier = Modifier.fillMaxWidth().menuAnchor(MenuAnchorType.PrimaryNotEditable)
        )
        ExposedDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(
                text = { Text(trf("全部公司（{0}）", total), fontWeight = if (selected == null) FontWeight.Bold else null) },
                onClick = { expanded = false; onSelect(null) },
                trailingIcon = { if (selected == null) Text("✓", color = Brand) }
            )
            companies.forEach { (c, n) ->
                DropdownMenuItem(
                    text = { Text(trf("{0}（{1}）", companyName(c), n), fontWeight = if (selected == c) FontWeight.Bold else null) },
                    onClick = { expanded = false; onSelect(c) },
                    trailingIcon = { if (selected == c) Text("✓", color = Brand) }
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TypeChip(label: String, selected: Boolean, onClick: () -> Unit) {
    FilterChip(
        selected = selected, onClick = onClick, label = { Text(label) },
        colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Brand, selectedLabelColor = Color.White)
    )
}

@Composable
private fun GameCard(game: Game, onClick: () -> Unit) {
    Card(
        Modifier.fillMaxWidth().clickable(onClick = onClick),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = Color.White),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
    ) {
        val placeholder = painterResource(builtinIcon(game.code))
        val imgModifier = Modifier.fillMaxWidth().aspectRatio(1f)
            .clip(RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp))
        if (game.iconUrl.isNullOrBlank()) {
            Image(placeholder, game.name, imgModifier, contentScale = ContentScale.Crop)
        } else {
            // 推廣圖（正方形）；Coil 會依顯示尺寸縮小解碼並快取
            AsyncImage(
                model = game.iconUrl, contentDescription = game.name,
                placeholder = placeholder, error = placeholder,
                modifier = imgModifier, contentScale = ContentScale.Crop
            )
        }
        Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
            Text(
                game.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold,
                maxLines = 1, overflow = TextOverflow.Ellipsis
            )
            Text(
                "${companyName(game.company)} · ${gameTypeName(game.gameType)}",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/** games.orientation → Android 螢幕方向（sensor* 允許 180° 翻轉） */
private fun screenOrientationOf(o: Int) = when (o) {
    1 -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
    2 -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
    else -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED // 自動：跟隨手機旋轉（遵守使用者的旋轉鎖定）
}


@SuppressLint("SetJavaScriptEnabled")
@Composable
fun GameScreen(code: String, onBack: () -> Unit, onLogout: () -> Unit) {
    val repo = appRepo()
    val context = LocalContext.current
    val activity = context.findActivity()
    var game by remember(code) { mutableStateOf(repo.games.firstOrNull { it.code == code }) }
    var url by remember(code) { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var retryKey by remember { mutableIntStateOf(0) }
    var progress by remember { mutableIntStateOf(0) }
    // 先用清單快取的方向，進入時以後端回傳為準
    var orientation by remember(code) { mutableIntStateOf(game?.orientation ?: 0) }

    // 每次進入都向後端取得新的遊戲網址（已上線遊戲含一次性 token）
    LaunchedEffect(code, retryKey) {
        error = null
        try {
            if (game == null) game = repo.loadGames().firstOrNull { it.code == code } // 例如 APP 被系統回收後重開
            val l = repo.launchGame(code)
            orientation = l.orientation
            url = l.url
        } catch (e: Throwable) {
            error = friendlyError(e) ?: tr("無法進入遊戲")
        }
    }

    // WebView 由這一層持有：直、橫向切換版面時沿用同一個實例，遊戲不會重新載入
    val webView = remember {
        WebView(context).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.mediaPlaybackRequiresUserGesture = false
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            settings.useWideViewPort = true
            settings.loadWithOverviewMode = true
            setBackgroundColor(android.graphics.Color.BLACK)
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    val scheme = request.url.scheme
                    return scheme != "http" && scheme != "https" // 其他 scheme（intent:、file: 等）一律阻擋
                }

                override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) { progress = 0 }
            }
            webChromeClient = object : WebChromeClient() {
                override fun onProgressChanged(view: WebView, newProgress: Int) { progress = newProgress }
            }
        }
    }
    LaunchedEffect(url) { url?.let { webView.loadUrl(it) } }

    // 依遊戲設定轉向；遊戲中保持螢幕常亮；離開遊戲時全部還原
    LaunchedEffect(orientation) { activity.requestedOrientation = screenOrientationOf(orientation) }
    DisposableEffect(Unit) {
        activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose {
            activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            activity.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            webView.stopLoading()
            webView.destroy()
            // 離開 TiGame 遊戲：把遊戲內點數轉回主帳戶
            if (game?.company == "tigame" || game?.online == 1) repo.recallAfterGame()
        }
    }

    // 橫向時全螢幕（隱藏狀態列／導覽列與上方工具列），從邊緣滑動可暫時叫出系統列
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    DisposableEffect(landscape) {
        val ctl = WindowCompat.getInsetsController(activity.window, activity.window.decorView)
        if (landscape) {
            ctl.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            ctl.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            ctl.show(WindowInsetsCompat.Type.systemBars())
        }
        onDispose { ctl.show(WindowInsetsCompat.Type.systemBars()) }
    }

    BackHandler { if (webView.canGoBack()) webView.goBack() else onBack() }

    if (landscape) {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            GameContent(webView, url, error, progress) { retryKey++ }
            // 左上角半透明返回鈕
            Surface(
                shape = CircleShape,
                color = Color.Black.copy(alpha = 0.35f),
                modifier = Modifier.padding(8.dp).size(36.dp).align(Alignment.TopStart).clickable(onClick = onBack)
            ) {
                Box(contentAlignment = Alignment.Center) { Text("‹", color = Color.White, fontSize = 22.sp) }
            }
        }
    } else {
        MainScaffold(
            title = game?.name ?: tr("遊戲"),
            current = null,
            onNavigate = {},
            onLogout = onLogout,
            onBack = onBack
        ) { pad ->
            Box(Modifier.padding(pad).fillMaxSize()) {
                GameContent(webView, url, error, progress) { retryKey++ }
            }
        }
    }
}

/** 遊戲內容：載入中 / 錯誤重試 / WebView */
@Composable
private fun BoxScope.GameContent(webView: WebView, url: String?, error: String?, progress: Int, onRetry: () -> Unit) {
    if (url == null) {
        CenterBox {
            if (error != null) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(24.dp)) {
                    ErrorText(error)
                    Spacer(Modifier.height(12.dp))
                    Button(onClick = onRetry) { Text(tr("重試")) }
                }
            } else {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    CircularProgressIndicator()
                    Spacer(Modifier.height(12.dp))
                    Text(tr("遊戲載入中…"), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        return
    }
    AndroidView(
        modifier = Modifier.fillMaxSize(),
        // 版面切換時先從舊的父容器移除，再掛到新位置
        factory = { (webView.parent as? ViewGroup)?.removeView(webView); webView }
    )
    if (progress in 0..99) {
        LinearProgressIndicator(progress = { progress / 100f }, modifier = Modifier.fillMaxWidth().align(Alignment.TopCenter))
    }
}
