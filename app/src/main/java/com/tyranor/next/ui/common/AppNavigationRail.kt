package com.tyranor.next.ui.common

import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.tyranor.next.theme.AppComponentShape
import com.tyranor.next.theme.AppThemeColors
import com.tyranor.next.theme.GlassNavSurface
import com.tyranor.next.theme.NavRailSelectedSurface
import com.tyranor.next.theme.NavWhite
import com.tyranor.next.theme.TextColor
import com.tyranor.next.theme.UnselectedGrey
import com.tyranor.next.theme.glassBorder

/** 侧栏固定宽度；二级页在平板横屏下的左右留白按它的一半取（合计 = 侧栏宽）。 */
internal val SideRailWidth = 200.dp

/**
 * 平板侧栏：贴合窗口起始侧的全高面板，条目自上而下左对齐，末项（设置）固定在底部。
 * 选中行为中性圆角填充（不随主题色），图标填充动画与底栏共用 [NavigationTabIcon]。
 * 面板底色延伸到屏幕边缘，内容避开状态栏、导航栏与同侧系统栏。
 */
@Composable
internal fun AppNavigationRail(
    selectedIndex: Int,
    items: List<LiquidGlassNavItem>,
    onItemClick: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    // 约定主标签最后一项为「设置」，固定在面板底部。
    val pinnedIndex = items.lastIndex
    Surface(
        modifier = modifier
            .fillMaxHeight()
            .width(SideRailWidth),
        shape = RectangleShape,
        color = if (AppThemeColors.isGlass) GlassNavSurface else NavWhite,
    ) {
        Column(
            modifier = Modifier
                .fillMaxHeight()
                // 仅复古玻璃绘制发丝描边（组件内部按外观风格判断）。
                .glassBorder(RectangleShape)
                // 横屏三键导航可能位于侧面，顶部与底部避开系统栏。
                .windowInsetsPadding(
                    WindowInsets.systemBars.only(
                        WindowInsetsSides.Start + WindowInsetsSides.Vertical,
                    ),
                )
                .padding(horizontal = 8.dp)
                .selectableGroup()
                .semantics { isTraversalGroup = true },
        ) {
            Spacer(Modifier.height(12.dp))
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                items.forEachIndexed { index, item ->
                    if (index == pinnedIndex) return@forEachIndexed
                    RailItem(
                        item = item,
                        selected = index == selectedIndex,
                        onClick = { onItemClick(index) },
                    )
                }
            }
            Spacer(Modifier.weight(1f))
            items.getOrNull(pinnedIndex)?.let { item ->
                RailItem(
                    item = item,
                    selected = pinnedIndex == selectedIndex,
                    onClick = { onItemClick(pinnedIndex) },
                )
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}

@Composable
private fun RailItem(
    item: LiquidGlassNavItem,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(48.dp)
            .background(
                color = if (selected) NavRailSelectedSurface else Color.Transparent,
                shape = AppComponentShape,
            )
            .selectable(
                selected = selected,
                interactionSource = interactionSource,
                indication = null,
                role = Role.Tab,
                onClick = onClick,
            )
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        NavigationTabIcon(
            iconRes = item.iconRes,
            contentDescription = null,
            selected = selected,
            unselectedColor = UnselectedGrey,
            selectedColor = TextColor,
            size = 20.dp,
            animationLabel = "railIconFill${item.label}",
        )
        Spacer(Modifier.width(10.dp))
        Text(
            text = item.label,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
            color = if (selected) TextColor else UnselectedGrey,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        item.trailingText?.let { trailing ->
            Spacer(Modifier.width(8.dp))
            Text(
                text = trailing,
                style = MaterialTheme.typography.bodySmall,
                color = UnselectedGrey,
                maxLines = 1,
            )
        }
    }
}
