package com.game777.member.ui

import com.game777.member.i18n.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

private val accountRegex = Regex("^[a-zA-Z0-9_]{4,20}$")

private fun passwordProblem(account: String, pw: String): String? = when {
    pw.length < 8 -> tr("密碼至少 8 碼")
    pw.none { it.isDigit() } || pw.none { it.isLetter() } -> tr("密碼需同時包含英文字母與數字")
    account.isNotBlank() && pw.lowercase().contains(account.lowercase()) -> tr("密碼不可包含帳號")
    else -> null
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RegisterScreen(onBack: () -> Unit, onRegistered: () -> Unit) {
    val repo = appRepo()
    val scope = rememberCoroutineScope()
    var account by rememberSaveable { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(false) }
    var stage by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }

    val accountErr = if (account.isNotEmpty() && !accountRegex.matches(account)) tr("帳號需為 4~20 碼英文、數字或底線") else null
    val pwErr = if (password.isNotEmpty()) passwordProblem(account, password) else null
    val confirmErr = if (confirm.isNotEmpty() && confirm != password) tr("兩次輸入的密碼不一致") else null
    val canSubmit = account.isNotEmpty() && password.isNotEmpty() && confirm.isNotEmpty() &&
        accountErr == null && pwErr == null && confirmErr == null

    Scaffold(topBar = {
        TopAppBar(
            title = { Text(tr("註冊帳號"), fontWeight = FontWeight.Bold) },
            navigationIcon = { TextButton(onClick = onBack, enabled = !loading) { Text(tr("〈 返回")) } }
        )
    }) { pad ->
        Column(
            Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).imePadding().padding(24.dp)
        ) {
            OutlinedTextField(
                value = account, onValueChange = { account = it.take(20) },
                label = { Text(tr("帳號")) }, singleLine = true, enabled = !loading,
                isError = accountErr != null,
                supportingText = { Text(accountErr ?: tr("4~20 碼英文、數字或底線（不分大小寫）")) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii, imeAction = ImeAction.Next),
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = password, onValueChange = { password = it.take(64) },
                label = { Text(tr("密碼")) }, singleLine = true, enabled = !loading,
                isError = pwErr != null,
                supportingText = { Text(pwErr ?: tr("8~64 碼，需同時包含英文字母與數字")) },
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Next),
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = confirm, onValueChange = { confirm = it.take(64) },
                label = { Text(tr("確認密碼")) }, singleLine = true, enabled = !loading,
                isError = confirmErr != null,
                supportingText = { confirmErr?.let { Text(it) } },
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(16.dp))
            ErrorText(error)
            Spacer(Modifier.height(16.dp))
            LoadingButton(tr("建立帳號"), loading, stage, enabled = canSubmit) {
                error = null
                loading = true
                scope.launch {
                    try {
                        repo.register(account, password) { stage = it }
                        onRegistered()
                    } catch (e: Throwable) {
                        error = friendlyError(e)
                    } finally {
                        loading = false
                    }
                }
            }
        }
    }
}
