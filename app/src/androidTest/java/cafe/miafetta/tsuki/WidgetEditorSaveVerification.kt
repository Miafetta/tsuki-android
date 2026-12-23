package cafe.miafetta.tsuki

import cafe.miafetta.tsuki.ui.shell
import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.Intent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.result.ActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import cafe.miafetta.tsuki.core.FileWidgetRepository
import cafe.miafetta.tsuki.ui.AppUiVerification
import cafe.miafetta.tsuki.widget.WidgetRenderInstrumentation
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

// Launches the editor for a result like a launcher does; saving keeps the instance's existing role and theme.
internal fun widgetEditorSaveVerification(runner: WidgetRenderInstrumentation, host: MainActivity): String {
    return withConfiguredWidget(runner) { before ->
        val id = before.widgetId
        val saved = editorResult(runner, host, id) {
            editorRoles(runner, before)
            clickLabel(runner, ApplyLabel)
        }
        check(saved.resultCode == Activity.RESULT_OK) { "Save returned ${saved.resultCode}" }
        check(saved.data?.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, -1) == id) { "Save did not return the widget id" }
        check(readConfig(runner, id) == before) { "Saving an unchanged editor changed the stored configuration" }
        val closed = editorResult(runner, host, id) { clickLabel(runner, "关闭") }
        check(closed.resultCode == Activity.RESULT_CANCELED) { "Close returned ${closed.resultCode}" }
        check(readConfig(runner, id) == before) { "Closing changed the stored configuration" }
        val back = editorResult(runner, host, id) { shell(runner, "input keyevent BACK") }
        check(back.resultCode == Activity.RESULT_CANCELED) { "Back returned ${back.resultCode}" }
        check(readConfig(runner, id) == before) { "Cancelling changed the stored configuration" }
        "PASS: unchanged save returns RESULT_OK with the widget id and keeps the config; close and Back return RESULT_CANCELED"
    }
}

// readConfig, editorResult, clickLabel and ApplyLabel are shared with WidgetEditorChangeVerification.
// The edit sheet's main button, which saves the instance's configuration.
internal const val ApplyLabel = "应用"

internal fun readConfig(runner: WidgetRenderInstrumentation, id: Int) = try {
    FileWidgetRepository(File(runner.targetContext.noBackupFilesDir, "widgets")).read(id)?.config
} catch (failure: Exception) {
    error("Cannot read widget configuration (${failure.javaClass.simpleName})")
}

internal fun editorResult(runner: WidgetRenderInstrumentation, host: MainActivity, id: Int, action: () -> Unit): ActivityResult {
    val done = CountDownLatch(1)
    var result: ActivityResult? = null
    val editorMonitor = runner.addMonitor(WidgetConfigActivity::class.java.name, null, false)
    val mainMonitor = runner.addMonitor(MainActivity::class.java.name, null, false)
    var launcher: androidx.activity.result.ActivityResultLauncher<Intent>? = null
    try {
        runner.runOnMainSync {
            launcher = host.activityResultRegistry.register("widget-editor-save", ActivityResultContracts.StartActivityForResult()) {
                result = it
                done.countDown()
            }
            checkNotNull(launcher).launch(Intent(host, WidgetConfigActivity::class.java)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id))
        }
        val editor = runner.waitForMonitorWithTimeout(editorMonitor, 10_000)
        checkNotNull(editor) { "Editor did not open" }
        awaitLabel(runner, ApplyLabel)
        action()
        check(done.await(10, TimeUnit.SECONDS)) { "Editor returned no result" }
        val deadline = android.os.SystemClock.uptimeMillis() + 5000
        while (!editor.isDestroyed && android.os.SystemClock.uptimeMillis() < deadline) Thread.sleep(50)
        check(editor.isDestroyed && mainMonitor.hits == 0) { "Editor left an extra navigation hop" }
        return checkNotNull(result)
    } finally {
        runner.runOnMainSync {
            runner.widgetEditorActivity?.takeUnless { it.isDestroyed }?.finish()
            launcher?.unregister()
        }
        runner.removeMonitor(editorMonitor)
        runner.removeMonitor(mainMonitor)
    }
}

private fun findLabel(node: AccessibilityNodeInfo?, label: String): AccessibilityNodeInfo? {
    if (node == null || !node.isVisibleToUser) return null
    if (node.text?.toString() == label || node.contentDescription?.toString() == label) {
        var target: AccessibilityNodeInfo? = node
        while (target != null && !target.isClickable) target = target.parent
        if (target != null && target.isEnabled) return target
    }
    for (index in 0 until node.childCount) findLabel(node.getChild(index), label)?.let { return it }
    return null
}

private fun awaitLabel(runner: WidgetRenderInstrumentation, label: String): AccessibilityNodeInfo {
    val deadline = android.os.SystemClock.uptimeMillis() + 10_000
    while (android.os.SystemClock.uptimeMillis() < deadline) {
        runner.uiAutomation.clearCache()
        findLabel(runner.uiAutomation.rootInActiveWindow, label)?.let { return it }
        Thread.sleep(100)
    }
    error("Missing enabled $label")
}

internal fun clickLabel(runner: WidgetRenderInstrumentation, label: String) {
    // Let the sheet finish opening so the click reaches a settled action.
    Thread.sleep(1200)
    check(awaitLabel(runner, label).performAction(AccessibilityNodeInfo.ACTION_CLICK)) { "Cannot click $label" }
}

// Restrict a selection to the popup and keep role names out of diagnostics.
internal fun clickMenuChoice(runner: WidgetRenderInstrumentation, label: String) {
    Thread.sleep(700)
    runner.uiAutomation.clearCache()
    val menu = checkNotNull(AppUiVerification(runner).menuNode()) { "Editor menu did not open" }
    val item = checkNotNull(findLabel(menu, label)) { "Editor menu option is missing or disabled" }
    check(item.performAction(AccessibilityNodeInfo.ACTION_CLICK)) { "Editor menu option could not be selected" }
}

private fun shell(runner: WidgetRenderInstrumentation, command: String) {
    Thread.sleep(1200)
    runner.uiAutomation.shell(command)
}
