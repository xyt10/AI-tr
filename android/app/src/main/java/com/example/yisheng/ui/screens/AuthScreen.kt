package com.example.yisheng.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ConfirmationNumber
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.MailOutline
import androidx.compose.material.icons.rounded.Pin
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.example.yisheng.AppConfig
import com.example.yisheng.AppModel
import com.example.yisheng.R
import com.example.yisheng.core.ApiError
import com.example.yisheng.data.SettingsStore
import com.example.yisheng.ui.ErrorText
import com.example.yisheng.ui.UiText
import com.example.yisheng.ui.components.BrandMark
import com.example.yisheng.ui.components.ErrorBanner
import com.example.yisheng.ui.components.InputField
import com.example.yisheng.ui.components.PrimaryButton
import com.example.yisheng.ui.components.SectionFooter
import com.example.yisheng.ui.components.Sheet
import com.example.yisheng.ui.components.Type
import com.example.yisheng.ui.theme.Spacing
import com.example.yisheng.ui.theme.colors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** 登录 / 注册页。 */
@Composable
fun AuthScreen(app: AppModel) {
    var registering by rememberSaveable { mutableStateOf(false) }
    var email by rememberSaveable { mutableStateOf("") }
    var password by rememberSaveable { mutableStateOf("") }
    var inviteCode by rememberSaveable { mutableStateOf("") }
    // 服务器要求邀请码时才显示这一栏：第一次注册被拒后出现。
    var needsInvite by rememberSaveable { mutableStateOf(false) }
    var working by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<UiText?>(null) }
    var resetting by remember { mutableStateOf(false) }
    var editingServer by remember { mutableStateOf(false) }

    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val showsInvite = needsInvite && registering

    val trimmedEmail = email.trim()
    val canSubmit = trimmedEmail.contains("@") && trimmedEmail.contains(".") &&
        (if (registering) password.length >= 8 else password.isNotEmpty())

    fun submit() {
        if (!canSubmit || working) return
        // 只收起键盘，不清除焦点：用实体键盘按回车提交时，焦点一旦被清掉，
        // 回车键抬起的那一下会落到页面上第一个可点的控件（“登录”页签）上，把注册切回登录。
        keyboard?.hide()
        working = true
        error = null
        scope.launch {
            try {
                if (registering) {
                    app.register(trimmedEmail, password, inviteCode.trim().ifEmpty { null })
                } else {
                    app.signIn(trimmedEmail, password)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                val code = (failure as? ApiError)?.code
                if (code == "invite_required" || code == "invite_invalid") needsInvite = true
                error = ErrorText.of(failure)
            }
            working = false
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(colors.canvas)
            .systemBarsPadding()
            .imePadding(),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(
            Modifier
                .widthIn(max = 480.dp)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = Spacing.page, vertical = 40.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.height(24.dp))
            BrandMark()
            Spacer(Modifier.height(16.dp))
            Text(stringResource(R.string.app_name), style = Type.display, color = colors.textPrimary)
            Spacer(Modifier.height(6.dp))
            Text(stringResource(R.string.tagline), style = Type.subheadline, color = colors.textSecondary)

            Spacer(Modifier.height(Spacing.section))
            SegmentedPicker(
                options = listOf(stringResource(R.string.sign_in), stringResource(R.string.sign_up)),
                selectedIndex = if (registering) 1 else 0,
            ) { index ->
                // 用户自己切换登录/注册时清掉上一次的错误提示。
                registering = index == 1
                error = null
            }

            Spacer(Modifier.height(Spacing.section))
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.item)) {
                InputField(
                    icon = Icons.Rounded.MailOutline,
                    placeholder = stringResource(R.string.email),
                    value = email,
                    onValueChange = { email = it },
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Email, imeAction = ImeAction.Next,
                        capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false,
                    ),
                    keyboardActions = KeyboardActions(onNext = { focus.moveFocus(FocusDirection.Down) }),
                )
                InputField(
                    icon = Icons.Rounded.Lock,
                    placeholder = stringResource(if (registering) R.string.password_new_hint else R.string.password),
                    value = password,
                    onValueChange = { password = it },
                    isSecure = true,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Password,
                        imeAction = if (showsInvite) ImeAction.Next else ImeAction.Go,
                    ),
                    keyboardActions = KeyboardActions(
                        onNext = { focus.moveFocus(FocusDirection.Down) },
                        onGo = { submit() },
                    ),
                )
                AnimatedVisibility(showsInvite) {
                    InputField(
                        icon = Icons.Rounded.ConfirmationNumber,
                        placeholder = stringResource(R.string.invite_code),
                        value = inviteCode,
                        onValueChange = { inviteCode = it },
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Ascii, imeAction = ImeAction.Go,
                            capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false,
                        ),
                        keyboardActions = KeyboardActions(onGo = { submit() }),
                    )
                }
                error?.let { ErrorBanner(it.resolve()) }
            }

            Spacer(Modifier.height(Spacing.section))
            PrimaryButton(
                text = stringResource(if (registering) R.string.create_account else R.string.sign_in),
                onClick = ::submit,
                enabled = canSubmit,
                loading = working,
            )

            if (!registering) {
                Spacer(Modifier.height(4.dp))
                TextLink(stringResource(R.string.forgot_password)) { resetting = true }
            }

            if (AppConfig.allowsCustomServer) {
                Spacer(Modifier.height(16.dp))
                Row(
                    Modifier.clip(CircleShape).clickable { editingServer = true }.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Rounded.Dns, contentDescription = null, tint = colors.textSecondary, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.server_settings), style = Type.footnote, color = colors.textSecondary)
                }
            }
        }
    }

    if (resetting) ResetPasswordSheet(app, initialEmail = trimmedEmail) { resetting = false }
    if (editingServer) ServerSettingsSheet(app) { editingServer = false }
}

@Composable
private fun TextLink(text: String, onClick: () -> Unit) {
    Text(
        text, style = Type.footnote, color = colors.textSecondary,
        modifier = Modifier.clip(CircleShape).clickable(role = Role.Button, onClick = onClick).padding(horizontal = 12.dp, vertical = 10.dp),
    )
}

/** 两段式切换（登录 / 注册）。 */
@Composable
private fun SegmentedPicker(options: List<String>, selectedIndex: Int, onSelect: (Int) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .height(40.dp)
            .clip(CircleShape)
            .background(colors.hairline)
            .padding(3.dp)
    ) {
        options.forEachIndexed { index, label ->
            val selected = index == selectedIndex
            Box(
                Modifier
                    .weight(1f)
                    .fillMaxSize()
                    .clip(CircleShape)
                    .background(if (selected) colors.surface else androidx.compose.ui.graphics.Color.Transparent)
                    .clickable(role = Role.Tab) { onSelect(index) },
                contentAlignment = Alignment.Center,
            ) {
                Text(label, style = Type.footnoteMedium, color = colors.textPrimary)
            }
        }
    }
}

/** 找回密码：先发验证码，再用验证码设置新密码并登录。 */
@Composable
fun ResetPasswordSheet(app: AppModel, initialEmail: String, onDismiss: () -> Unit) {
    var email by rememberSaveable { mutableStateOf(initialEmail) }
    var code by rememberSaveable { mutableStateOf("") }
    var newPassword by rememberSaveable { mutableStateOf("") }
    var codeSent by rememberSaveable { mutableStateOf(false) }
    var working by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<UiText?>(null) }
    val scope = rememberCoroutineScope()

    val trimmedEmail = email.trim()
    val emailValid = trimmedEmail.contains("@") && trimmedEmail.contains(".")

    fun run(block: suspend () -> Unit) {
        if (working) return
        working = true
        error = null
        scope.launch {
            try {
                block()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                error = ErrorText.of(failure)
            }
            working = false
        }
    }

    Sheet(title = stringResource(R.string.reset_password), onDismiss = onDismiss) {
        Column(Modifier.imePadding(), verticalArrangement = Arrangement.spacedBy(Spacing.item)) {
            Text(
                stringResource(if (codeSent) R.string.code_sent else R.string.reset_intro),
                style = Type.subheadline, color = colors.textSecondary,
            )
            InputField(
                icon = Icons.Rounded.MailOutline,
                placeholder = stringResource(R.string.email),
                value = email,
                onValueChange = { email = it },
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Email, capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false,
                ),
            )
            if (codeSent) {
                InputField(
                    icon = Icons.Rounded.Pin,
                    placeholder = stringResource(R.string.code_hint),
                    value = code,
                    onValueChange = { input -> code = input.filter(Char::isDigit).take(6) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                )
                InputField(
                    icon = Icons.Rounded.Lock,
                    placeholder = stringResource(R.string.new_password_hint),
                    value = newPassword,
                    onValueChange = { newPassword = it },
                    isSecure = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                )
            }
            error?.let { ErrorBanner(it.resolve()) }

            Spacer(Modifier.height(4.dp))
            if (codeSent) {
                PrimaryButton(
                    text = stringResource(R.string.reset_and_sign_in),
                    onClick = { run { app.resetPassword(trimmedEmail, code, newPassword) } },
                    enabled = emailValid && code.length == 6 && newPassword.length >= 8,
                    loading = working,
                )
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    TextLink(stringResource(R.string.send_again)) { run { app.requestPasswordReset(trimmedEmail) } }
                }
            } else {
                PrimaryButton(
                    text = stringResource(R.string.send_code),
                    onClick = {
                        run {
                            app.requestPasswordReset(trimmedEmail)
                            codeSent = true
                        }
                    },
                    enabled = emailValid,
                    loading = working,
                )
            }
        }
    }
}

/** 仅调试版：修改后端地址。 */
@Composable
fun ServerSettingsSheet(app: AppModel, onDismiss: () -> Unit) {
    var address by rememberSaveable { mutableStateOf(app.settings.serverAddress) }
    var saving by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    val trimmed = address.trim()
    val valid = trimmed.isEmpty() || SettingsStore.parseServerAddress(trimmed) != null

    Sheet(title = stringResource(R.string.server_settings), onDismiss = onDismiss) {
        Column(Modifier.imePadding(), verticalArrangement = Arrangement.spacedBy(Spacing.item)) {
            InputField(
                icon = Icons.Rounded.Dns,
                placeholder = AppConfig.defaultServerUrl,
                value = address,
                onValueChange = { address = it },
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Uri, capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false,
                ),
            )
            SectionFooter(stringResource(R.string.server_address_hint))
            if (!valid) ErrorBanner(stringResource(R.string.server_address_invalid))

            PrimaryButton(
                text = stringResource(R.string.save),
                onClick = {
                    saving = true
                    scope.launch {
                        app.changeServer(trimmed)
                        saving = false
                        onDismiss()
                    }
                },
                enabled = valid && trimmed != app.settings.serverAddress,
                loading = saving,
            )
            if (app.settings.serverAddress.isNotEmpty()) {
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    TextLink(stringResource(R.string.restore_default_address)) { address = "" }
                }
            }
        }
    }
}
