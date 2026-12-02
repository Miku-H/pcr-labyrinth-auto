package com.lmj.labyrinthauto.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * 遗物大类（颜色）的小图标底色 —— 取自游戏遗物卡左下角那枚图标（2026-12-01 用户按截图指定）：
 * 加速 青蓝 / 削弱 紫 / 暴击 黄 / 强化 红 / 守备 绿。
 */
internal val RELIC_COLOR_ICON: Map<Int, Color> = mapOf(
    1 to Color(0xFF30B8C8), // 加速
    2 to Color(0xFF9850B8), // 削弱
    3 to Color(0xFFF0C93C), // 暴击
    4 to Color(0xFFC2472A), // 强化
    5 to Color(0xFF4AA838), // 守备
)

/** 纯色圆角小方块：颜色即语义（下拉菜单里也用它，方便一眼认颜色） */
@Composable
fun RelicColorChip(color: Int, size: Dp = 10.dp) {
    Box(
        Modifier
            .padding(end = 4.dp)
            .size(size)
            .clip(RoundedCornerShape(2.dp))
            .background(RELIC_COLOR_ICON[color] ?: Color.Transparent),
    )
}
