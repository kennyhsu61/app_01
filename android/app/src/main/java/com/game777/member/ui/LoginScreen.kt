package com.game777.member.ui

import com.game777.member.i18n.*
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.game777.member.R
import com.game777.member.security.BiometricKeys
import kotlinx.coroutines.launch

private val accountPattern = Regex("^[a-zA-Z0-9_]{4,20}$")

@Composable
fun LoginScreen(
    onLoggedIn: () -> Unit,
    onRegister: () -> Unit,
    allowRegister: Boolean = true,
    allowPin: Boolean = true,
    title: String = tr("歡迎！"),
    notice: String? = null,
) {
    val repo = appRepo()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val remembered = remember { repo.rememberedAccount }
    var account by rememberSaveable { mutableStateOf(remembered.orEmpty()) }
    var password by remember { mutableStateOf("") }
    var showPw by remember { mutableStateOf(false) }
    var rememberMe by rememberSaveable { mutableStateOf(true) }
    var loading by remember { mutableStateOf(false) }
    var stage by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }

    val accountValid = accountPattern.matches(account)
    val canSubmit = accountValid && password.isNotEmpty() && !loading

    fun afterLogin(acct: String) {
        repo.rememberedAccount = if (rememberMe) acct else null
        onLoggedIn()
    }

    fun passwordLogin() {
        error = null
        loading = true
        scope.launch {
            try {
                val user = repo.login(account, password) { stage = it }
                afterLogin(user.account)
            } catch (e: Throwable) {
                error = friendlyError(e)
            } finally {
                loading = false
            }
        }
    }

    fun fingerprintLogin() {
        error = null
        BiometricKeys.unavailableReason(context)?.let { error = it; return }
        val cred = repo.preferredCredential(account)
        if (cred == null) {
            error = tr("此裝置尚未設定指紋登入，請先用帳號密碼登入後，到「指紋登入設定」建立")
            return
        }
        loading = true
        stage = tr("指紋驗證中…")
        scope.launch {
            try {
                val user = repo.biometricLogin(context.findActivity(), cred)
                afterLogin(user.account)
            } catch (e: Throwable) {
                error = friendlyError(e)
            } finally {
                loading = false
            }
        }
    }

    val pinState = remember { PinLoginState() }

    fun openPinLogin() {
        error = null
        if (repo.preferredPin(account) == null) {
            error = tr("此裝置尚未設定 PIN 登入，請先用帳號密碼登入後，到「PIN 登入設定」建立")
            return
        }
        pinState.error = null
        pinState.resetKey++
        pinState.show = true
    }

    fun submitPin(pin: String) {
        val p = repo.preferredPin(account) ?: return
        pinState.busy = true
        pinState.error = null
        scope.launch {
            try {
                val user = repo.pinLogin(p, pin)
                pinState.show = false
                afterLogin(user.account)
            } catch (e: Throwable) {
                if (isRetryablePinError(e)) {
                    pinState.error = friendlyError(e)
                    pinState.resetKey++
                } else {
                    pinState.show = false
                    error = friendlyError(e)
                }
            } finally {
                pinState.busy = false
            }
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        // 底部淡綠色漸層
        Box(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(140.dp)
                .background(Brush.verticalGradient(listOf(Color.Transparent, BrandLight)))
        )

        Column(
            Modifier.verticalScroll(rememberScrollState())
                .heightIn(min = maxHeight)
                .fillMaxWidth()
                .imePadding()
                .padding(horizontal = 24.dp, vertical = 32.dp),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Column {
                LanguageToggle(Modifier.align(Alignment.End))
                Spacer(Modifier.height(8.dp))
                Text(title, fontSize = 34.sp, fontWeight = FontWeight.Bold, color = TextStrong)
                Spacer(Modifier.height(12.dp))
                if (notice != null) Text(notice, color = MaterialTheme.colorScheme.error, fontSize = 15.sp)
                if (allowRegister) Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(tr("還沒有帳號嗎？"), fontSize = 17.sp, color = TextStrong)
                    Text(
                        tr("立即註冊"), fontSize = 17.sp, color = Brand, fontWeight = FontWeight.Medium,
                        textDecoration = TextDecoration.Underline,
                        modifier = Modifier.clickable(enabled = !loading, onClick = onRegister).padding(4.dp)
                    )
                }
                Spacer(Modifier.height(24.dp))

                Card(
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = Color.White),
                    elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(Modifier.padding(20.dp)) {
                        // 帳號 + 記住我
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(tr("帳號"), fontSize = 17.sp, color = TextStrong, modifier = Modifier.weight(1f))
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.clickable(
                                    interactionSource = remember { MutableInteractionSource() }, indication = null
                                ) { rememberMe = !rememberMe }
                            ) {
                                Checkbox(
                                    checked = rememberMe, onCheckedChange = { rememberMe = it },
                                    colors = CheckboxDefaults.colors(checkedColor = Brand),
                                    modifier = Modifier.size(32.dp)
                                )
                                Text(tr("記住我"), fontSize = 16.sp, color = TextStrong)
                            }
                        }
                        Spacer(Modifier.height(10.dp))
                        RoundField(
                            value = account, onValueChange = { account = it.take(20) },
                            placeholder = tr("請輸入帳號"), enabled = !loading,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii, imeAction = ImeAction.Next),
                            trailing = if (accountValid) {
                                { Icon(painterResource(R.drawable.ic_check_circle), tr("帳號格式正確"), tint = Brand, modifier = Modifier.size(28.dp)) }
                            } else null
                        )

                        Spacer(Modifier.height(20.dp))
                        Text(tr("密碼"), fontSize = 17.sp, color = TextStrong)
                        Spacer(Modifier.height(10.dp))
                        RoundField(
                            value = password, onValueChange = { password = it.take(64) },
                            placeholder = tr("8~64 位英數混合"), enabled = !loading,
                            visualTransformation = if (showPw) VisualTransformation.None else PasswordVisualTransformation(),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                            trailing = if (password.isNotEmpty()) {
                                {
                                    Text(
                                        if (showPw) tr("隱藏") else tr("顯示"), color = Brand, fontSize = 14.sp,
                                        modifier = Modifier.clickable { showPw = !showPw }.padding(8.dp)
                                    )
                                }
                            } else null
                        )

                        if (error != null) {
                            Spacer(Modifier.height(12.dp))
                            ErrorText(error)
                        }
                        Spacer(Modifier.height(24.dp))
                        Button(
                            onClick = ::passwordLogin,
                            enabled = canSubmit,
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = Brand, contentColor = Color.White,
                                disabledContainerColor = DisabledBg, disabledContentColor = Color.White
                            ),
                            modifier = Modifier.fillMaxWidth().height(54.dp)
                        ) {
                            if (loading) {
                                CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = Color.White)
                                Spacer(Modifier.width(10.dp))
                                Text(stage, fontSize = 17.sp)
                            } else Text(tr("登入"), fontSize = 18.sp)
                        }
                    }
                }
            }

            // 底部：指紋登入 / PIN 登入（自動使用此裝置的設定，不需選擇）
            Row(
                Modifier.fillMaxWidth().padding(top = 40.dp, bottom = 24.dp),
                horizontalArrangement = Arrangement.SpaceEvenly
            ) {
                QuickLoginButton(R.drawable.ic_fingerprint, tr("指紋登入"), !loading, ::fingerprintLogin)
                if (allowPin) QuickLoginButton(R.drawable.ic_pin, tr("PIN 登入"), !loading, ::openPinLogin)
            }
        }
    }

    if (pinState.show) {
        val p = repo.preferredPin(account)
        PinPadDialog(
            title = tr("PIN 登入"),
            subtitle = p?.account,
            error = pinState.error,
            busy = pinState.busy,
            resetKey = pinState.resetKey,
            onSubmit = ::submitPin,
            onDismiss = { pinState.show = false }
        )
    }
}

@Composable
private fun QuickLoginButton(icon: Int, label: String, enabled: Boolean, onClick: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Surface(
            shape = CircleShape,
            color = Color.White,
            shadowElevation = 6.dp,
            modifier = Modifier.size(88.dp).clickable(enabled = enabled, onClick = onClick)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(painterResource(icon), label, tint = Brand, modifier = Modifier.size(52.dp))
            }
        }
        Spacer(Modifier.height(12.dp))
        Text(label, fontSize = 17.sp, color = TextStrong)
    }
}

@Composable
private fun RoundField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    enabled: Boolean,
    keyboardOptions: KeyboardOptions,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    trailing: (@Composable () -> Unit)? = null
) {
    TextField(
        value = value,
        onValueChange = onValueChange,
        placeholder = { Text(placeholder, color = Color(0xFF8A928E), fontSize = 16.sp) },
        singleLine = true,
        enabled = enabled,
        keyboardOptions = keyboardOptions,
        visualTransformation = visualTransformation,
        trailingIcon = trailing,
        shape = RoundedCornerShape(12.dp),
        textStyle = LocalTextStyle.current.copy(fontSize = 17.sp, color = TextStrong),
        colors = TextFieldDefaults.colors(
            focusedContainerColor = FieldBg,
            unfocusedContainerColor = FieldBg,
            disabledContainerColor = FieldBg,
            focusedIndicatorColor = Color.Transparent,
            unfocusedIndicatorColor = Color.Transparent,
            disabledIndicatorColor = Color.Transparent,
            cursorColor = Brand
        ),
        modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)
    )
}

@Composable
fun InfoCard(text: String) {
    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
    ) {
        Column(Modifier.padding(20.dp).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(painterResource(R.drawable.ic_fingerprint), null, Modifier.size(48.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(12.dp))
            Text(text, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
