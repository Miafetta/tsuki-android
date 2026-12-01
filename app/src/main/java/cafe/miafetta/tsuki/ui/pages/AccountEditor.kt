package cafe.miafetta.tsuki.ui.pages

import cafe.miafetta.tsuki.ui.components.MutedText
import cafe.miafetta.tsuki.ui.state.AccountDraft
import cafe.miafetta.tsuki.ui.state.rememberAccountDraft
import cafe.miafetta.tsuki.ui.theme.AppLogo
import cafe.miafetta.tsuki.ui.theme.Branding

import cafe.miafetta.tsuki.ui.components.TsukiSmallTitle
import cafe.miafetta.tsuki.ui.glass.GlassIconButton

import android.app.Activity
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.*
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.basic.ArrowRight
import top.yukonga.miuix.kmp.icon.extended.*
import top.yukonga.miuix.kmp.preference.*
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.nav.gesture.PredictiveBackHandler
import kotlinx.coroutines.delay

private const val NAME_LIMIT = AccountDraft.NAME_LIMIT
private val CredPattern = AccountDraft.CRED_PATTERN
// The form's spacing, which its section titles count in above them.
private val FormSpacing = 8.dp
// Typing restarts the wait, so the nickname is read only for a Cred left unchanged this long.
private const val NAME_LOOKUP_DELAY_MILLIS = 800L
// How to obtain a Cred by hand; the key and page follow SklandWebLogin, which reads the same entry.
private val CredSummary = "Cred 是${Branding.PLATFORM}的登录凭据，推荐使用网页登录自动获取。请仅填写 Cred，不要填写密码或完整 Cookie。"
private val ManualCredGuide = "在电脑浏览器中登录${Branding.PLATFORM}网页版（www.skland.com），按 F12 打开开发者工具，" +
    "在“应用（Application）”下的“本地存储（Local Storage）”中复制 SK_OAUTH_CRED_KEY 的值。"

@Composable
@OptIn(ExperimentalLayoutApi::class)
internal fun AccountEditor(activity: Activity, busy: Boolean, error: String,
    onDismiss: () -> Unit, onSave: (String, String) -> Unit, show: Boolean = true, pageProgress: Float = 1f,
    draft: AccountDraft = rememberAccountDraft(), blurEnabled: Boolean = true, onPlatform: () -> Unit = {},
    onWebLogin: () -> Unit = {}, onMessage: (String) -> Unit = {}, lookupName: suspend (String) -> String? = { null }) {
    val keyboard = LocalSoftwareKeyboardController.current
    // A Cred from the web login, the clipboard or the keyboard offers the Skland nickname while the name is blank. The
    // read runs in :widgetProvider; when it fails the name simply stays blank and adding is not affected.
    LaunchedEffect(draft.cred, show) {
        val cred = draft.nameLookupCred()
        if (!show || cred == null) return@LaunchedEffect
        delay(NAME_LOOKUP_DELAY_MILLIS)
        draft.offerName(cred, lookupName(cred))
    }
    val focus = LocalFocusManager.current
    val imeVisible = WindowInsets.isImeVisible
    // Callbacks are created before the navigation entry becomes interactive, so actions check ready. Controls only look
    // disabled while busy: during the slide-in NavDisplay blocks input, and a gray flash would read as loading.
    val ready by rememberUpdatedState(show && !busy && pageProgress >= .999f)
    val enabled = show && !busy
    val currentBusy by rememberUpdatedState(busy)
    fun dismiss() {
        if (currentBusy) return
        keyboard?.hide()
        draft.clear()
        onDismiss()
    }
    val updating = draft.accountId != null
    // Local checks are reported as a system toast; a failed platform verification stays inline below the form. The Cred
    // stays in the in-memory draft until the account is added, so a failed attempt can be corrected instead of retyped.
    // When updating an account, a blank Cred keeps the stored one.
    fun save() {
        if (!ready) return
        val name = draft.name.trim()
        val cred = draft.cred.trim()
        val problem = when {
            name.length > NAME_LIMIT -> "账号名称最多 $NAME_LIMIT 个字"
            cred.isEmpty() && updating -> null
            !cred.matches(CredPattern) -> "Cred 格式无效，请检查后重试"
            else -> null
        }
        if (problem != null) {
            onMessage(problem)
            return
        }
        keyboard?.hide()
        onSave(name, cred)
    }
    fun paste() {
        if (!ready) return
        val text = clipboardText(activity)?.trim()
        if (text.isNullOrEmpty()) onMessage("剪贴板为空") else draft.cred = text
    }
    fun leave(target: () -> Unit) {
        if (!ready) return
        focus.clearFocus()
        keyboard?.hide()
        target()
    }
    PredictiveBackHandler(enabled = show && (busy || imeVisible), onProgress = { events -> events.collect {} },
        onCommit = { if (!busy) keyboard?.hide() }, onCancel = {})
    SecondaryScaffold(if (updating) "更新账号" else "添加账号", blurEnabled, show && pageProgress >= .999f, ::dismiss,
        backEnabled = enabled, modifier = Modifier.imePadding().testTag("account-editor-page"), spacing = FormSpacing,
        actions = { progress ->
            GlassIconButton(onClick = ::save, enabled = enabled, progress = progress) { Icon(MiuixIcons.Ok, "保存") }
        }) {
        AccountForm(draft, enabled, error, ::save, onPlatform = { leave(onPlatform) },
            onWebLogin = { leave(onWebLogin) }, onPaste = ::paste)
    }
}

private fun clipboardText(context: Context): String? {
    val clip = context.getSystemService(ClipboardManager::class.java)?.primaryClip ?: return null
    if (clip.itemCount == 0) return null
    return clip.getItemAt(0).coerceToText(context)?.toString()
}

@Composable
private fun AccountForm(draft: AccountDraft, enabled: Boolean, error: String,
    onSave: () -> Unit, onPlatform: () -> Unit, onWebLogin: () -> Unit, onPaste: () -> Unit) {
    val updating = draft.accountId != null
    Column(Modifier.padding(horizontal = 12.dp)) {
        Card {
            ArrowPreference(title = "平台", startAction = { AppLogo(platform = true, size = 40) },
                endActions = { MutedText(Branding.PLATFORM) }, enabled = enabled,
                onClick = onPlatform)
        }
    }
    Column(Modifier.padding(horizontal = 12.dp)) {
        TsukiSmallTitle("账号信息", spacingAbove = FormSpacing)
        TextField(draft.name, { draft.name = it.take(NAME_LIMIT) }, colors = fieldColors(), label = "账号名称（可选）",
            singleLine = true, enabled = enabled)
    }
    CredField(draft, enabled, onWebLogin, onPaste)
    MutedText(CredSummary, Modifier.padding(horizontal = 28.dp))
    ManualCredDisclosure(enabled)
    Button(onClick = onSave, enabled = enabled, colors = ButtonDefaults.buttonColorsPrimary(),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 16.dp)) {
        Text(if (updating) "验证并保存" else "验证并添加")
    }
    if (error.isNotEmpty()) Text(error, Modifier.padding(horizontal = 28.dp),
        style = MiuixTheme.textStyles.footnote1, color = MiuixTheme.colorScheme.error)
}

@Composable
private fun ManualCredDisclosure(enabled: Boolean) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val rotation by animateFloatAsState(if (expanded) 90f else 0f, label = "cred-guide-arrow")
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp)
            .clickable(enabled = enabled, role = Role.Button) { expanded = !expanded }
            .padding(horizontal = 16.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("如何手动获取 Cred", style = MiuixTheme.textStyles.footnote1, color = MiuixTheme.colorScheme.primary)
            Icon(MiuixIcons.Basic.ArrowRight, null,
                Modifier.size(8.dp, 13.dp).graphicsLayer { rotationZ = rotation },
                tint = MiuixTheme.colorScheme.primary)
        }
        AnimatedVisibility(expanded, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
            MutedText(ManualCredGuide, Modifier.padding(horizontal = 28.dp, vertical = 4.dp))
        }
    }
}

// The Cred is hidden by default; the trailing buttons paste from the clipboard and toggle visibility (C9). When updating,
// the stored Cred is never shown: the field starts empty and its helper text says that blank keeps it.
@Composable
private fun CredField(draft: AccountDraft, enabled: Boolean, onWebLogin: () -> Unit, onPaste: () -> Unit) {
    var visible by rememberSaveable { mutableStateOf(false) }
    val updating = draft.accountId != null
    Column(Modifier.padding(horizontal = 12.dp)) {
        TsukiSmallTitle("授权信息", spacingAbove = FormSpacing)
        Card(Modifier.padding(bottom = 8.dp)) {
            ArrowPreference(title = "在${Branding.PLATFORM}网页登录", enabled = enabled, onClick = onWebLogin,
                modifier = Modifier.testTag("account-web-login"))
        }
        TextField(draft.cred, { draft.cred = it }, Modifier.testTag("account-cred"), colors = fieldColors(),
            label = "Cred", useLabelAsPlaceholder = false,
            singleLine = true, enabled = enabled,
            visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            trailingIcon = {
                Row(Modifier.padding(end = 6.dp)) {
                    IconButton(onPaste, enabled = enabled) { Icon(MiuixIcons.Paste, "粘贴 Cred") }
                    IconButton({ visible = !visible }, enabled = enabled) {
                        Icon(if (visible) MiuixIcons.Hide else MiuixIcons.Show, if (visible) "隐藏 Cred" else "显示 Cred")
                    }
                }
            })
        if (updating) MutedText("留空则保留当前 Cred 不变", Modifier.padding(start = 16.dp, end = 16.dp, top = 6.dp))
    }
}

@Composable
private fun fieldColors() = TextFieldDefaults.textFieldColors(backgroundColor = MiuixTheme.colorScheme.surfaceContainer)
