package cafe.miafetta.tsuki.ui

import android.app.Activity
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.core.content.edit
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import cafe.miafetta.tsuki.BuildConfig
import cafe.miafetta.tsuki.MainActivity
import cafe.miafetta.tsuki.StorageContract as Storage
import cafe.miafetta.tsuki.WidgetConfigActivity
import cafe.miafetta.tsuki.core.SnapshotJson
import cafe.miafetta.tsuki.storageCall
import cafe.miafetta.tsuki.ui.state.AppState
import cafe.miafetta.tsuki.ui.state.UiNotifier
import cafe.miafetta.tsuki.ui.state.UiPreferences
import cafe.miafetta.tsuki.widget.WidgetRenderInstrumentation
import cafe.miafetta.tsuki.widgetConfigId
import java.util.concurrent.atomic.AtomicInteger

// Install before onCreate: the first composition starts reads immediately. Recreated activities keep their ViewModel.
internal class UiTestEnvironment(private val runner: WidgetRenderInstrumentation) {
    lateinit var session: SessionRestoreVerification
    lateinit var reminders: RemindersVerification
    val accountRequests = AtomicInteger()

    fun install(activity: Activity, scenario: String?) {
        if (activity !is ComponentActivity) return
        if (activity is MainActivity) activity.offlineUiFixture = true
        else if (activity !is WidgetConfigActivity) return
        val model = ViewModelProvider(activity, viewModelFactory {
            initializer {
                when {
                    activity is MainActivity && scenario == "session-restore" ->
                        SessionRestoreVerification(runner, activity).also { session = it }.fixture
                    activity is MainActivity && scenario == "reminders" ->
                        RemindersVerification(runner, activity).also { reminders = it }.fixture
                    activity is WidgetConfigActivity && scenario in listOf("widget-editor-save", "widget-editor-change") ->
                        editorState(activity)
                    else -> offlineState(activity)
                }
            }
        })[AppState::class.java]
        check(model.selections.preferences == null) { "Test activity acquired production role preferences" }
    }

    // Only explicit editor write scenarios use stored bindings. No dashboard reads (those can download portraits).
    private fun editorState(host: WidgetConfigActivity): AppState {
        val id = widgetConfigId(host.intent)
        val context = host.applicationContext
        return AppState(context, UiNotifier {}) { method, extras ->
            when {
                method == Storage.OVERVIEW -> context.storageCall(method, extras)
                method == Storage.CONFIGURE && id > 0 && extras.getInt(Storage.WIDGET_ID, -1) == id -> synchronized(this) {
                    if (host.isFinishing || host.isDestroyed) Bundle().apply { putBoolean(Storage.ERROR, true) }
                    else context.storageCall(method, extras)
                }
                method == Storage.CHARACTERS || method == Storage.DASHBOARD -> Bundle()
                else -> Bundle().apply { putBoolean(Storage.ERROR, true) }
            }
        }
    }

    private fun offlineState(host: Activity) = AppState(host.applicationContext, UiNotifier {}) { method, _ ->
        if (method in listOf(Storage.PLATFORM_NAME, Storage.LOGIN, Storage.REVERIFY, Storage.LOGOUT, Storage.RESET_ACCOUNTS)) {
            accountRequests.incrementAndGet()
        }
        Bundle().apply {
            when (method) {
                Storage.OVERVIEW -> putString(Storage.JSON, OVERVIEW)
                Storage.DASHBOARD -> putString(Storage.SNAPSHOT, SnapshotJson.write(fixtureSnapshot()).toString())
                Storage.CHARACTERS -> Unit
                else -> putBoolean(Storage.ERROR, true)
            }
        }
    }

    // Never freeze the display. Freezing and then unfreezing can change the user's stored lock angle.
    private fun rotation() = listOf(Settings.System.ACCELEROMETER_ROTATION, Settings.System.USER_ROTATION).map {
        Settings.System.getString(runner.targetContext.contentResolver, it)
    }

    fun run(test: () -> Pair<Boolean, String>): Pair<Boolean, String> {
        if (!BuildConfig.DEBUG) return false to "UI fixtures require the debug app"
        val preferences = runner.targetContext.getSharedPreferences(UiPreferences.FILE, 0)
        val keys = UiPreferences.roleKeys + Storage.THEME + UiPreferences.BLUR
        fun snapshot() = preferences.all.filterKeys { it in keys }
        val saved = snapshot()
        val orientation = rotation()
        val failures = mutableListOf<String>()
        fun attempt(step: String, action: () -> Unit) {
            try { action() }
            catch (failure: Throwable) { failures += "$step failed: ${failure.stackTraceToString()}" }
        }
        var result = false to "Test did not complete"
        try {
            attempt("UI scenario") { result = test() }
        } finally {
            attempt("Activity teardown") { finishActivities() }
            attempt("Preference restoration") {
                if (snapshot() != saved) preferences.edit(commit = true) {
                    for (key in keys) when (val value = saved[key]) {
                        null -> remove(key)
                        is String -> putString(key, value)
                        is Boolean -> putBoolean(key, value)
                        else -> error("Unexpected preference type for $key")
                    }
                }
                check(snapshot() == saved) { "UI preferences did not return to their original state" }
            }
            attempt("Rotation check") { check(orientation == rotation()) { "Rotation settings changed" } }
        }
        if (failures.isEmpty()) return result
        if (!result.first) failures.add(0, result.second)
        return false to failures.joinToString("\n")
    }

    private fun finishActivities() {
        runner.uiContentOnCreate = null
        runner.runOnMainSync {
            runner.widgetEditorActivity?.takeUnless { it.isDestroyed }?.finish()
            runner.uiActivity?.takeUnless { it.isDestroyed }?.finish()
        }
        val deadline = android.os.SystemClock.uptimeMillis() + 5000
        while (runner.uiActivity?.isDestroyed == false || runner.widgetEditorActivity?.isDestroyed == false) {
            check(android.os.SystemClock.uptimeMillis() < deadline) { "Test activity did not finish" }
            Thread.sleep(50)
        }
    }

    private companion object {
        const val OVERVIEW = """{"accounts":[{"id":"ui-fixture","name":"测试账号","roles":[{"id":"1","label":"测试博士"}]}],"widgets":[]}"""
    }
}
