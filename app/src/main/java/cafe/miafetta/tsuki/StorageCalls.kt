package cafe.miafetta.tsuki

import cafe.miafetta.tsuki.StorageContract as Storage

import android.content.Context
import android.os.Bundle
import cafe.miafetta.tsuki.core.AccountProblem
import cafe.miafetta.tsuki.providers.FileAccountRepository
import cafe.miafetta.tsuki.ui.theme.Branding
import cafe.miafetta.tsuki.widget.WidgetStorageProvider

internal fun Context.storageCall(method: String, extras: Bundle = Bundle()): Bundle = try {
    contentResolver.call(WidgetStorageProvider.URI, method, null, extras)
        ?: Bundle().apply { putBoolean(Storage.ERROR, true) }
} catch (_: RuntimeException) { Bundle().apply { putBoolean(Storage.ERROR, true) } }

internal fun failureMessage(failure: String?): Int = when (failure) {
    "AUTH_EXPIRED" -> R.string.error_auth
    "RATE_LIMIT" -> R.string.error_rate
    "CLOCK_SKEW" -> R.string.error_clock
    "INVALID_DATA" -> R.string.error_data
    "NETWORK" -> R.string.error_network
    "SERVER" -> R.string.error_server
    else -> R.string.status_storage_error
}

// The account editor's words for an account rule that refused the account (AccountProblem); null for any other
// failure, which keeps failureMessage. App texts stay in Kotlin (docs/PROJECT_STRUCTURE.md §3).
internal fun accountProblemText(failure: String?): String? = when (failure) {
    AccountProblem.ACCOUNT_LIMIT.name -> "最多添加 ${FileAccountRepository.MAX_ACCOUNTS} 个账号，请先删除不再使用的账号"
    AccountProblem.ACCOUNT_MISMATCH.name -> "该 Cred 属于其他${Branding.PLATFORM}账号，不能用于更新当前账号"
    AccountProblem.ACCOUNT_CONFLICT.name -> "该 Cred 对应的账号已添加"
    AccountProblem.ACCOUNT_GONE.name -> "该账号已被删除，请返回后重新添加"
    else -> null
}

// Short status labels for overview SyncTag chips and widget gallery error lines.
internal fun shortFailureText(failure: String?): String = when (failure) {
    "AUTH_EXPIRED" -> "授权已失效"
    "RATE_LIMIT" -> ""
    "CLOCK_SKEW" -> "系统时间异常"
    "INVALID_DATA" -> "数据不完整"
    "NETWORK" -> "网络连接失败"
    "SERVER" -> "服务器异常"
    else -> "数据读取失败"
}

// Toast messages for overview reads and manual refreshes.
internal fun appFailureText(failure: String?): String = when (failure) {
    "AUTH_EXPIRED" -> "授权已失效，请在“我的”中更新 Cred"
    "RATE_LIMIT" -> ""
    "CLOCK_SKEW" -> "系统时间异常，请校准设备时间后重试"
    "INVALID_DATA" -> "获取的数据不完整，请稍后重试"
    "NETWORK" -> "网络连接失败，请检查网络后重试"
    "SERVER" -> "${Branding.PLATFORM}服务异常，请稍后重试"
    else -> "读取本地数据失败，请重试"
}

// Inline errors for forms and confirmation dialogs triggered by StorageContract actions.
internal fun actionFailureText(method: String, failure: String?): String = accountProblemText(failure) ?: when (failure) {
    "AUTH_EXPIRED" -> when (method) {
        Storage.LOGIN -> "Cred 无效或已过期，请重新登录或核对后重试"
        Storage.REVERIFY -> "当前授权已失效，请重新登录或填写新的 Cred"
        else -> "授权已失效，请更新 Cred 后重试"
    }
    "RATE_LIMIT" -> "请求过于频繁，请稍后重试"
    "CLOCK_SKEW" -> "系统时间异常，请校准设备时间后重试"
    "INVALID_DATA" -> "${Branding.PLATFORM}返回的数据异常，请稍后重试"
    "NETWORK" -> "网络连接失败，请检查网络后重试"
    "SERVER" -> "${Branding.PLATFORM}服务暂时不可用，请稍后重试"
    else -> when (method) {
        Storage.LOGIN, Storage.REVERIFY -> "保存账号失败，请重试"
        Storage.CONFIGURE -> "保存小部件配置失败，请重试"
        else -> "操作失败，请重试"
    }
}
