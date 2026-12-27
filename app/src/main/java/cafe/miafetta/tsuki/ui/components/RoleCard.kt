package cafe.miafetta.tsuki.ui.components

import cafe.miafetta.tsuki.ui.state.UiRole
import cafe.miafetta.tsuki.ui.state.accountNameKey
import cafe.miafetta.tsuki.ui.state.menuServer

import cafe.miafetta.tsuki.ui.theme.AppLogo

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.selection.selectable
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.basic.ArrowUpDown
import top.yukonga.miuix.kmp.icon.basic.Check
import top.yukonga.miuix.kmp.theme.MiuixTheme
import kotlin.math.abs

@Composable
internal fun RoleCard(roles: List<UiRole>, selected: UiRole, syncText: String, failed: Boolean, onSelect: (UiRole) -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Card(Modifier.fillMaxWidth().testTag("role-card")) {
        Row(Modifier.fillMaxWidth().padding(BasicComponentDefaults.InsideMargin), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            AppLogo(size = 40, game = selected.game)
            Layout(modifier = Modifier.weight(1f), content = {
                TsukiFieldMenu(menu, roles.map { role ->
                    val alias = role.accountName.takeIf { it.accountNameKey().isNotEmpty() }
                    val summary = listOfNotNull(alias, role.menuServer(roles, withAccount = true).takeIf { it.isNotBlank() })
                        .joinToString("，")
                    DropdownItem(role.name, summary = summary, selected = role.key == selected.key, onClick = { onSelect(role) })
                }, { menu = false }, Modifier.clickable(enabled = roles.size > 1, role = Role.DropdownList) { menu = true }
                    .testTag("role-selector"), rightAligned = false) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(selected.name, Modifier.weight(1f, fill = false), style = MiuixTheme.textStyles.headline1,
                            fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (roles.size > 1) Icon(MiuixIcons.Basic.ArrowUpDown, "切换角色",
                            Modifier.padding(start = 4.dp).size(10.dp, 16.dp))
                    }
                }
                Text("${selected.server} UID ${selected.displayId}", style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                SyncTag(syncText, failed = failed)
            }) { (selector, identity, status), constraints ->
                // Only the identity and sync status need their full width. The nickname can ellipsize.
                val loose = constraints.copy(minWidth = 0)
                val uid = identity.measure(loose)
                val tag = status.measure(loose)
                val available = constraints.maxWidth - tag.width - 12.dp.roundToPx()
                val stacked = uid.width > available
                val name = selector.measure(if (stacked) loose else loose.copy(maxWidth = available))
                val roleHeight = name.height + uid.height
                val height = if (stacked) roleHeight + 4.dp.roundToPx() + tag.height else maxOf(roleHeight, tag.height)
                layout(constraints.maxWidth, height) {
                    val top = if (stacked) 0 else (height - roleHeight) / 2
                    name.placeRelative(0, top)
                    uid.placeRelative(0, top + name.height)
                    if (stacked) tag.placeRelative(0, height - tag.height)
                    else tag.placeRelative(constraints.maxWidth - tag.width, (height - tag.height) / 2)
                }
            }
        }
    }
}

// ListPopupColumn owns its ScrollState. A scroll delta can be consumed before the row is placed again.
internal class RoleMenuScroll(private val spec: BringIntoViewSpec) : BringIntoViewSpec by spec, NestedScrollConnection {
    private var selectedBounds: (() -> Rect?)? = null
    private var top = 0f
    private var previousTop = 0f

    suspend fun reveal(row: LayoutCoordinates, requester: BringIntoViewRequester) {
        if (!row.isAttached) return
        val viewport = row.parentLayoutCoordinates?.parentLayoutCoordinates ?: return
        val bounds = viewport.localBoundingBoxOf(row, clipBounds = false)
        if (bounds.top >= 0f && bounds.bottom <= viewport.size.height) return
        if (bounds.height <= viewport.size.height) {
            top = bounds.top
            previousTop = top
            selectedBounds = { if (row.isAttached) viewport.localBoundingBoxOf(row, clipBounds = false) else null }
        }
        try {
            requester.bringIntoView()
        } finally {
            selectedBounds = null
        }
    }

    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
        if (selectedBounds != null) {
            previousTop = top
            top += consumed.y
        }
        return Offset.Zero
    }

    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float {
        val row = selectedBounds?.invoke()
        if (row?.top != offset || row.height != size) return spec.calculateScrollDistance(offset, size, containerSize)
        val current = spec.calculateScrollDistance(top, size, containerSize)
        val previous = spec.calculateScrollDistance(previousTop, size, containerSize)
        // Keep the usual one-step lag only while the row stays on the same side and cannot skip the visible interval.
        return if (previous * current > 0f && abs(previous - current) <= containerSize - size) previous else current
    }
}

@Composable
internal fun RoleMenuItem(item: DropdownItem, index: Int, count: Int, maxWidth: Dp, scroll: RoleMenuScroll?, onSelect: () -> Unit) =
    with(DropdownDefaults) {
        val modifier = if (scroll != null && item.selected) {
            val requester = remember { BringIntoViewRequester() }
            var placed by remember { mutableStateOf<LayoutCoordinates?>(null) }
            placed?.let { row -> LaunchedEffect(Unit) { scroll.reveal(row, requester) } }
            Modifier.bringIntoViewRequester(requester).onPlaced { placed = it }
        } else Modifier
        // Miuix samples eight rows. Only the overview has long account summaries that need the full width.
        val fullWidth = MaxItemTextWidth + InsideHorizontalPadding * 2 + CheckIconStartPadding + CheckIconSize
        val sized = if (item.summary != null && count > 8) modifier.width(minOf(maxWidth, fullWidth)) else modifier.widthIn(max = maxWidth)
        val colors = dropdownColors()
        Row(sized.background(if (item.selected) colors.selectedContainerColor else colors.containerColor)
            .selectable(item.selected, role = Role.RadioButton, onClick = onSelect)
            .padding(start = InsideHorizontalPadding, end = InsideHorizontalPadding,
                top = if (index == 0) FirstLastVerticalPadding else MiddleVerticalPadding,
                bottom = if (index == count - 1) FirstLastVerticalPadding else MiddleVerticalPadding),
            verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(item.text, fontSize = MiuixTheme.textStyles.body1.fontSize, fontWeight = FontWeight.Medium,
                    color = if (item.selected) colors.selectedContentColor else colors.contentColor)
                item.summary?.let {
                    Text(it, fontSize = MiuixTheme.textStyles.body2.fontSize,
                        color = if (item.selected) colors.selectedSummaryColor else colors.summaryColor)
                }
            }
            Icon(MiuixIcons.Basic.Check, null, Modifier.padding(start = CheckIconStartPadding).size(CheckIconSize),
                tint = if (item.selected) colors.selectedIndicatorColor else Color.Transparent)
        }
    }
