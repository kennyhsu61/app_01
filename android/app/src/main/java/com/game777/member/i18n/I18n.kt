package com.game777.member.i18n

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.util.Locale

// ======================================================================
// 多國語言：繁體中文（預設）／English，可隨時切換，選擇會記住。
// 程式中的文字一律以中文撰寫，顯示時用 tr("中文") / trf("中文 {0}", 值) 轉成目前語言。
// 英文翻譯在 I18nEn.kt（找不到翻譯時顯示中文）。
// Lang.current 是 Compose 狀態：切換後畫面會自動重繪成新語言。
// ======================================================================

enum class AppLanguage(val code: String, val label: String, val locale: Locale) {
    ZH("zh", "中", Locale.TAIWAN),
    EN("en", "EN", Locale.ENGLISH)
}

object Lang {
    private const val PREFS = "app_settings"
    private const val KEY = "language"
    private var appContext: Context? = null

    var current by mutableStateOf(AppLanguage.ZH)
        private set

    val isEnglish: Boolean get() = current == AppLanguage.EN

    /** App 啟動時呼叫：讀取上次選的語言；第一次使用時依手機語言（中文手機用中文，其餘用英文） */
    fun init(context: Context) {
        appContext = context.applicationContext
        val saved = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null)
        current = AppLanguage.entries.firstOrNull { it.code == saved }
            ?: if (Locale.getDefault().language == "zh") AppLanguage.ZH else AppLanguage.EN
    }

    fun set(lang: AppLanguage) {
        current = lang
        appContext?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)?.edit()?.putString(KEY, lang.code)?.apply()
    }

    fun toggle() = set(if (isEnglish) AppLanguage.ZH else AppLanguage.EN)
}

/** 翻譯一段文字（以中文原文為 key） */
fun tr(zh: String): String = if (Lang.current == AppLanguage.EN) EN_STRINGS[zh] ?: zh else zh

/** 翻譯含變數的文字：trf("儲值 {0} 點", 500) */
fun trf(zh: String, vararg args: Any?): String {
    var s = tr(zh)
    args.forEachIndexed { i, a -> s = s.replace("{$i}", a.toString()) }
    return s
}

private val digitsRe = Regex("\\d+")

/**
 * 翻譯伺服器回傳的錯誤訊息。訊息內的數字（例如次數、天數）會先換成 {0}、{1}… 再查表，
 * 所以同一句不同數字都能翻譯；查不到時顯示原文。
 */
fun trServer(msg: String): String {
    if (Lang.current != AppLanguage.EN) return msg
    EN_STRINGS[msg]?.let { return it }
    EN_SERVER[msg]?.let { return it }
    val nums = digitsRe.findAll(msg).map { it.value }.toList()
    if (nums.isEmpty()) return msg
    var i = 0
    val key = digitsRe.replace(msg) { "{${i++}}" }
    val t = EN_SERVER[key] ?: return msg
    var s = t
    nums.forEachIndexed { idx, n -> s = s.replace("{$idx}", n) }
    return s
}
