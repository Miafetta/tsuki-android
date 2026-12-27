package cafe.miafetta.tsuki.ui

import cafe.miafetta.tsuki.ui.theme.TsukiAppTheme
import cafe.miafetta.tsuki.ui.components.*
import android.app.Activity
import android.graphics.*
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.*
import cafe.miafetta.tsuki.MainActivity
import top.yukonga.miuix.kmp.basic.*
import java.io.File

internal fun AppUiVerification.verifyMenuMotion(host: Activity, phase: String) {
    val folder = File(targetContext.getExternalFilesDir(null), "redesign-v4/$phase").apply { mkdirs() }
    fun record(label: String, name: String) {
        val anchor = Rect().apply { checkNotNull(find(label, exact = true, clickable = true)).getBoundsInScreen(this) }
        capture(folder, "$name-before")
        val recording = uiAutomation.executeShellCommand(
            "screenrecord --bit-rate 16000000 --time-limit 4 ${folder.absolutePath}/$name.mp4")
        try {
            frames(host, 20)
            val downTime = android.os.SystemClock.uptimeMillis()
            fun touch(action: Int) {
                val event = android.view.MotionEvent.obtain(downTime, android.os.SystemClock.uptimeMillis(), action,
                    anchor.centerX().toFloat(), anchor.centerY().toFloat(), 0)
                    .apply { source = android.view.InputDevice.SOURCE_TOUCHSCREEN }
                try { check(uiAutomation.injectInputEvent(event, true)) } finally { event.recycle() }
            }
            touch(android.view.MotionEvent.ACTION_DOWN)
            frames(host, 8)
            touch(android.view.MotionEvent.ACTION_UP)
            frames(host)
            verifyMenuBounds()
            capture(folder, "$name-stable")
            shell("input keyevent BACK")
            frames(host)
            assertMenu(false)
            capture(folder, "$name-dismissed")
            android.os.ParcelFileDescriptor.AutoCloseInputStream(recording).use { it.readBytes() }
        } finally { recording.close() }
    }
    record("切换角色", "role")
    click("部件")
    framesUntil(host) { page.intValue == 1 }
    runOnMainSync { dialog.value = "widget" }
    frames(host)
    record("角色", "config-role")
    record("配色", "config-palette")
    click("关闭")
    frames(host)
    click("我的")
    framesUntil(host) { page.intValue == 2 }
    runOnMainSync {
        val list = composeNodes(host).single { it.config.getOrNull(SemanticsProperties.TestTag) == "page-list:2" }
        checkNotNull(list.config.getOrNull(SemanticsActions.ScrollToIndex)?.action).invoke(0)
    }
    frames(host)
    record("账号菜单", "account")
    scrollToTag(host, "settings-appearance", 2)
    record("深色模式", "theme")
}

private fun AppUiVerification.verifyRoleCheckSpace(host: MainActivity) {
    val items = (1..6).map { DropdownItem("测试博士", selected = it == 6, summary = "工作号，官服 UID 10000000$it") }
    // A 320dp window leaves 272dp after the popup's shadow padding.
    verifyRoleMenu(host, items, 272.dp, 520.dp, scrollable = true)
    verifyRoleMenu(host, items.takeLast(2), 272.dp, 520.dp, scrollable = false)
    val short = "春夏秋冬金木水火".map { DropdownItem("测试博士", summary = "$it，官服") }
    verifyRoleMenu(host, short + items.takeLast(2), 288.dp, 520.dp, scrollable = true)
    val longAlias = "甲".repeat(39)
    val landscape = (1..7).map { DropdownItem("测试博士", selected = it == 6, summary = "$longAlias，官服 UID 10000000$it") }
    verifyRoleMenu(host, landscape, 288.dp, 272.dp, scrollable = true)
    verifyRoleMenu(host, short + landscape.takeLast(2), 288.dp, 272.dp, scrollable = true)
    val widget = (1..8).map { DropdownItem("博士$it") } +
        listOf(DropdownItem("测试博士 官服 UID 100000006"), DropdownItem("测试博士 官服 UID 100000000", selected = true))
    verifyRoleMenu(host, widget, 200.dp, 520.dp, scrollable = true, widgetRoles = true)
}

private fun AppUiVerification.verifyRoleMenu(host: MainActivity, items: List<DropdownItem>, panelWidth: Dp,
    panelHeight: Dp, scrollable: Boolean, widgetRoles: Boolean = false) {
    val open = mutableStateOf(true)
    val density = Density(host.resources.displayMetrics.density, 1.6f)
    runOnMainSync { host.setContent {
        CompositionLocalProvider(LocalDensity provides density) {
            TsukiAppTheme("DARK") {
                // MainActivity reuses its MATCH_PARENT ComposeView. Only the child can shrink to the test viewport.
                Box(Modifier.fillMaxSize()) {
                    Box(Modifier.requiredWidth(panelWidth).heightIn(max = panelHeight)) {
                        if (open.value) TsukiMenuContent(items, widgetRoles = widgetRoles)
                    }
                }
            }
        }
    } }
    // RoleMenuItem measures the three fixed slots separately before giving the rest to the label.
    val padding = with(density) { DropdownDefaults.InsideHorizontalPadding.roundToPx() }
    val size = with(density) { DropdownDefaults.CheckIconSize.roundToPx() }
    fun checkUnselected(nodes: List<SemanticsNode>) = nodes
        .filter { it.config.getOrNull(SemanticsProperties.Selected) == false && !it.boundsInRoot.isEmpty }
        .forEach { verifyCheckInk(host, it.boundsInRoot, padding, size, selected = false) }
    fun list() = composeNodes(host).single { it.config.contains(SemanticsProperties.VerticalScrollAxisRange) }
    fun scrollBy(offset: (SemanticsNode) -> Float) {
        runOnMainSync { with(list()) {
            check(config[SemanticsActions.ScrollBy].action?.invoke(0f, offset(this)) == true)
        } }
        frames(host)
        runOnMainSync { checkUnselected(composeNodes(host)) }
    }
    fun awaitMenu() {
        frames(host)
        if (!widgetRoles) return
        // Only the overview automatically reveals its selection.
        runOnMainSync { checkUnselected(composeNodes(host)) }
        scrollBy { it.config[SemanticsProperties.VerticalScrollAxisRange].maxValue() }
    }
    var pages = 0
    fun checkSelection() = runOnMainSync {
        val nodes = composeNodes(host)
        val row = nodes.single { it.config.getOrNull(SemanticsProperties.Selected) == true }
        check(row.config.getOrNull(SemanticsProperties.Role) == Role.RadioButton)
        check(row.size.width == with(density) { panelWidth.roundToPx() })
        check(row.boundsInRoot.height == row.size.height.toFloat()) { "Selected role is clipped" }
        val selected = items.single { it.selected }
        val label = nodes.single { it.text == (if (widgetRoles) selected.text else selected.summary) }
        val space = padding + with(density) { DropdownDefaults.CheckIconStartPadding.roundToPx() } + size
        check(row.boundsInRoot.right - label.boundsInRoot.right >= space) { "Role summary squeezed the selection check" }
        verifyCheckInk(host, row.boundsInRoot, padding, size)
        checkUnselected(nodes)
        val menu = list()
        check(menu.size.height <= with(density) { panelHeight.roundToPx() })
        val scroll = menu.config[SemanticsProperties.VerticalScrollAxisRange]
        if (scrollable) {
            check(scroll.maxValue() > 0f)
            check(scroll.value() > 0f)
            pages = 1 + (scroll.maxValue().toInt() - 1) / menu.size.height
        } else check(scroll.maxValue() == 0f && scroll.value() == 0f)
    }
    awaitMenu()
    checkSelection()
    if (!scrollable) return
    scrollBy { -it.config[SemanticsProperties.VerticalScrollAxisRange].maxValue() }
    runOnMainSync {
        check(list().config[SemanticsProperties.VerticalScrollAxisRange].value() == 0f) { "Manual scroll was reset" }
        open.value = false
    }
    frames(host)
    runOnMainSync { open.value = true }
    awaitMenu()
    checkSelection()
    repeat(pages + 1) { page ->
        scrollBy { if (page == 0) it.config[SemanticsProperties.VerticalScrollAxisRange].maxValue() else -it.size.height.toFloat() }
    }
}

private fun verifyCheckInk(host: MainActivity, row: androidx.compose.ui.geometry.Rect, padding: Int, size: Int, selected: Boolean = true) {
    // The first and last rows have asymmetric vertical padding. Inspect the whole check column.
    val icon = Bitmap.createBitmap(size, row.height.toInt(), Bitmap.Config.ARGB_8888)
    host.findViewById<View>(android.R.id.content).draw(Canvas(icon).apply { translate(padding + size - row.right, -row.top) })
    val background = icon.getPixel(0, 0)
    val ink = Rect()
    var coverage = 0f
    for (y in 0 until icon.height) for (x in 0 until size) {
        val pixel = icon.getPixel(x, y)
        if (pixel != background) ink.union(x, y, x + 1, y + 1)
        coverage += Color(pixel).run { blue - red }
    }
    if (!selected) return check(ink.isEmpty) { "Unexpected ink in unselected role check slot: $row, ink=$ink" }
    // Blue minus red weights antialiased pixels on neutral gray. The Miuix check fills about 12% of its slot.
    val area = top.yukonga.miuix.kmp.theme.darkColorScheme().primary.run { coverage / ((blue - red) * size * size) }
    check(ink.width() * 3 >= size * 2 && ink.height() * 2 >= size && ink.height() <= size && area >= 0.115f) {
        "Missing or incorrectly sized selection check: $ink, coverage=$area"
    }
}

internal fun AppUiVerification.verifyMenuInterruptions(host: MainActivity) {
    verifyRoleCheckSpace(host)
    val expanded = mutableStateOf(false)
    var selections = 0
    val folder = File(targetContext.getExternalFilesDir(null), "menu-interruptions").apply { mkdirs() }
    runOnMainSync { host.setContent {
        TsukiAppTheme("LIGHT") {
            Box(Modifier.fillMaxSize().background(Color(0xFFF2F2F2)).statusBarsPadding().padding(12.dp)) {
                Box(Modifier.align(Alignment.TopEnd)) {
                    Button(onClick = { expanded.value = true }) { Text("菜单样本") }
                    TsukiMenu(expanded.value, listOf(DropdownItem("作息管理", onClick = { selections++ }),
                        DropdownItem("设置", onClick = { selections++ })), { expanded.value = false })
                }
            }
        }
    } }
    frames(host)
    val recording = uiAutomation.executeShellCommand(
        "screenrecord --bit-rate 16000000 --time-limit 6 ${folder.absolutePath}/motion.mp4")
    try {
        frames(host, 24)
        click("菜单样本")
        frames(host)
        assertMenu(true)
        capture(folder, "open")
        shell("input keyevent BACK")
        frames(host)
        assertMenu(false)
        runOnMainSync { expanded.value = true }
        frames(host, 2)
        runOnMainSync { expanded.value = false }
        frames(host)
        assertMenu(false)
        runOnMainSync { expanded.value = true }
        frames(host, 8)
        runOnMainSync { expanded.value = false }
        frames(host, 2)
        runOnMainSync { expanded.value = true }
        frames(host)
        assertMenu(true)
        val option = checkNotNull(find("作息管理", exact = true, clickable = true))
        check(option.performAction(AccessibilityNodeInfo.ACTION_CLICK))
        option.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        frames(host)
        assertMenu(false)
        check(selections == 1) { "Selection fired $selections times" }
        click("菜单样本")
        frames(host)
        assertMenu(true)
        shell("input tap 5 ${host.window.decorView.height / 2}")
        frames(host)
        assertMenu(false)
        check(selections == 1)
        File(folder, "result.txt").writeText("PASS: early close removes popup; interrupted exit reopens; " +
            "duplicate click commits once; outside tap and Back dismiss without selection")
    } finally { android.os.ParcelFileDescriptor.AutoCloseInputStream(recording).use { it.readBytes() } }
}

internal fun AppUiVerification.verifyMenuBounds() {
    fun visit(node: AccessibilityNodeInfo): List<AccessibilityNodeInfo> = listOf(node) +
        (0 until node.childCount).flatMap { node.getChild(it)?.let(::visit).orEmpty() }
    val root = requireNotNull(uiAutomation.rootInActiveWindow)
    val window = Rect().apply { root.getBoundsInScreen(this) }
    visit(root).filter { it.isVisibleToUser && it.isClickable }.forEach { node ->
        val rect = Rect().apply { node.getBoundsInScreen(this) }
        check(window.contains(rect)) { "Menu item leaves the window: $rect / $window" }
    }
}

private fun AppUiVerification.chipBounds(host: Activity): androidx.compose.ui.geometry.Rect {
    var rect = androidx.compose.ui.geometry.Rect.Zero
    runOnMainSync {
        rect = composeNodes(host).single {
            it.config.getOrNull(SemanticsProperties.TestTag) == "game-chip:arknights"
        }.boundsInRoot
    }
    return rect
}

internal fun AppUiVerification.verifyTopRefresh(host: Activity) {
    val expandedTop = chipBounds(host).top
    runOnMainSync {
        val list = composeNodes(host).single { it.config.getOrNull(SemanticsProperties.TestTag) == "page-list:0" }
        checkNotNull(list.config.getOrNull(SemanticsActions.ScrollToIndex)?.action).invoke(4)
    }
    frames(host)
    val width = host.window.decorView.width
    val height = host.window.decorView.height
    shell("input swipe ${width / 2} ${height / 2} ${width / 2} ${height / 3} 400")
    frames(host)
    check(chipBounds(host).top < expandedTop) { "Fixture did not collapse the title" }
    runOnMainSync {
        val button = composeNodes(host).single { it.config.getOrNull(SemanticsProperties.TestTag) == "top-refresh" }
        val click = checkNotNull(composeNodes(host).firstOrNull {
            it.config.getOrNull(SemanticsActions.OnClick) != null &&
                button.boundsInRoot.contains(it.boundsInRoot.center)
        }?.config?.getOrNull(SemanticsActions.OnClick)?.action)
        click()
        click()
    }
    framesUntil(host) { refreshClicks == 1 }
    frames(host)
    check(kotlin.math.abs(chipBounds(host).top - expandedTop) < 2f) { "Title did not expand before refresh" }
    capture(File(targetContext.getExternalFilesDir(null), "redesign-v4"), "top-refresh-visible")
    runOnMainSync {
        check(composeNodes(host).any { node ->
            node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == "正在刷新" } == true &&
                node.boundsInRoot.width > 0f && node.boundsInRoot.height > 0f
        }) { "Pull-to-refresh indicator did not appear" }
    }
    check(refreshClicks == 1) { "Repeated click launched duplicate refreshes" }
    runOnMainSync {
        refreshing.value = false
        canRefresh.value = true
    }
    frames(host, 180)
}
