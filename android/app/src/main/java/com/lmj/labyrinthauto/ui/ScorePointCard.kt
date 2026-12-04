package com.lmj.labyrinthauto.ui

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.lmj.labyrinthauto.core.AppState
import com.lmj.labyrinthauto.frida.AgentApi
import com.lmj.labyrinthauto.logic.ScorePoint
import com.lmj.labyrinthauto.reroll.RerollSettings
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * **积分自检面板**（2026-12-04 用户：Step2 —— 判定内核 + 自动读/可手改的自检面板）。
 *
 * Step2 时**只做"让人看"**；Step3 起底下多了一个「进区撤退」开关（默认关），打开后
 * 由 `MazeLoop.scorePointCheckOnEnter` 在进 2/3/4/5 区时判一次、不够才撤 —— 面板本身仍然只**显示**，
 * 不参与任何判定（开关只是把这个值写进 [RerollSettings]）。
 *  · 「读取」按钮直接从游戏读**区 / 角色数 / 遗物件数**（`labStatus.area`、`labUnits.unitIds`、
 *    `labOwnRelics.relics` 的条数 —— 和凹分检测同一套读法，见 `MazeLoop.labSnap`）；
 *  · 读不到（服务没起 / 不在迷宫里）也能用：三个滑块直接手拖；
 *  · 「剩余 Δ」默认按区查 [ScorePoint.supplyOf]（10 局实测），要现算就打开自定义自己拖
 *    （真正跑起来时用的是 [ScorePoint.supplyNow] 的整图现算值）。
 *
 * 面板只做**显示**，所有算术都在 [ScorePoint]（纯函数，单测钉过）；这里连"±1 分"都不许自己算。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ScorePointCard(context: Context) {
    val snap = remember { RerollSettings.loadScorePointSnap(context) }
    var open by remember { mutableStateOf(false) }
    var area by remember { mutableIntStateOf(snap[0]) }
    var units by remember { mutableIntStateOf(snap[1]) }
    var relics by remember { mutableIntStateOf(snap[2]) }
    var target by remember { mutableIntStateOf(RerollSettings.loadScorePointTarget(context)) }
    // 剩余 Δ：默认跟区走（关掉自定义就每次按区重置），打开才用手拖的值
    var customDelta by remember { mutableStateOf(false) }
    var deltaExp by remember { mutableFloatStateOf(ScorePoint.supplyOf(snap[0]).exp.toFloat()) }
    var deltaMax by remember { mutableFloatStateOf(ScorePoint.supplyOf(snap[0]).max.toFloat()) }

    var reading by remember { mutableStateOf(false) }
    var autoRead by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf("还没读取：展开或点「读取」会从游戏读一次") }
    // ★Step3：进区撤退开关（默认关 —— 它会真作废本局，和面板试算不是一回事）
    var retreatOn by remember { mutableStateOf(RerollSettings.loadScorePointOn(context)) }
    val scope = rememberCoroutineScope()
    // 难度跟着「刷开局」页走（和凹分模式同一口径，两处各存一份只会打架）
    val diff = remember { RerollSettings.loadConfig(context).difficulty.coerceIn(1, 5) }

    fun persist() = RerollSettings.saveScorePointSnap(context, area, units, relics)

    /**
     * 读一次当前局面。读不到的字段保持原值（不清零）—— 面板是给人看数的，
     * 读失败把上次的数清成 0 反而误导。
     */
    suspend fun readNow() {
        if (reading) return
        // 服务没起来就别调了：labUnits/labOwnRelics 各 8s 超时，最坏白等 24s
        if (!AgentApi.connected) {
            note = "自动服务没连上：先跑一次「一键黎明界」，或直接拖滑块"
            return
        }
        reading = true
        note = "读取中…"
        try {
            val st = runCatching { AgentApi.labStatus() }.getOrNull()
            val u = runCatching { AgentApi.labUnits() }.getOrNull()
            val r = runCatching { AgentApi.labOwnRelics() }.getOrNull()
            val a = (st?.opt("area") as? Number)?.toInt()
            val uc = u?.optJSONArray("unitIds")?.length() ?: -1
            val rc = r?.optJSONArray("relics")?.length() ?: -1
            if (a == null && uc < 0 && rc < 0) {
                note = "读不到：当前不在迷宫里（可以手拖滑块）"
                return
            }
            if (a != null) area = a.coerceIn(1, 6)
            if (uc >= 0) units = uc.coerceIn(0, 99)
            if (rc >= 0) relics = rc.coerceIn(0, 60)
            if (!customDelta) {
                val sp = ScorePoint.supplyOf(area)
                deltaExp = sp.exp.toFloat()
                deltaMax = sp.max.toFloat()
            }
            note = "已读取：区 ${a ?: "-"} · 角色 $uc · 遗物 $rc"
            persist()
            AppState.addLog("积分自检读取：区=${a ?: "-"} 角色=$uc 遗物=$rc")
        } finally {
            reading = false
        }
    }

    // 展开卡片时自动读一次（用户："自动读、可手改"）—— 只自动一次，之后靠按钮
    LaunchedEffect(open) {
        if (open && !autoRead) {
            autoRead = true
            readNow()
        }
    }

    val supply = ScorePoint.supplyOf(area)
    val dExp = if (customDelta) deltaExp.toDouble() else supply.exp
    val dMax = if (customDelta) deltaMax.toDouble() else supply.max
    val judges = ScorePoint.judgeAll(area, units, relics, diff, dExp, dMax)
    val picked = judges.firstOrNull { it.target == target } ?: judges[1]

    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable { open = !open },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SectionTitle("积分自检", Modifier.weight(1f))
                // 收起时也能一眼看到结论（省得每次都要展开）
                Text(
                    picked.verdict.cn,
                    style = MaterialTheme.typography.bodyMedium,
                    color = verdictColor(picked.verdict),
                    fontWeight = FontWeight.Medium,
                )
                Text(if (open) "  收起" else "  展开")
            }
            if (open) {
                Text(
                    "结算分 = 倍率 × (15200 + 100×S)，S = 角色 + 2×遗物；" +
                        "P = 目标分 − 预期终局分，P ≤ 0 即达标。难度 $diff 时三档目标分别需要 " +
                        "S = ${fmtNeed(51_000, diff)} / ${fmtNeed(52_000, diff)} / ${fmtNeed(53_000, diff)}。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                Row(verticalAlignment = Alignment.CenterVertically) {
                    FilledTonalButton(
                        onClick = { scope.launch { readNow() } },
                        enabled = !reading,
                    ) { Text(if (reading) "读取中…" else "读取当前局面") }
                    Spacer(Modifier.width(10.dp))
                    Text(
                        note,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                }

                HorizontalDivider(Modifier.padding(vertical = 2.dp))

                // ── 局面（自动读 + 可手改）──
                Text("所在区", style = MaterialTheme.typography.bodyMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    (1..6).forEach { a ->
                        FilterChip(
                            selected = area == a,
                            onClick = {
                                area = a
                                if (!customDelta) {
                                    val sp = ScorePoint.supplyOf(a)
                                    deltaExp = sp.exp.toFloat()
                                    deltaMax = sp.max.toFloat()
                                }
                                persist()
                            },
                            label = { Text(if (a == 6) "已打完" else "${a}区") },
                        )
                    }
                }

                IntSlider(
                    label = "角色数",
                    value = units,
                    range = 0..99,
                    onChange = { units = it },
                    onDone = { persist() },
                )
                IntSlider(
                    label = "遗物件数",
                    value = relics,
                    range = 0..60,
                    onChange = { relics = it },
                    onDone = { persist() },
                )
                Text(
                    "S = $units + 2×$relics = ${ScorePoint.s(units, relics)}" +
                        "　现在就收 ≈ ${fmtScore(ScorePoint.settleOf(diff, units, relics))} 分",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                // ── 剩余 Δ ──
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text("自定义剩余 Δ", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            if (customDelta) {
                                "期望 ${deltaExp.roundToInt()} ~ 上限 ${deltaMax.roundToInt()} S"
                            } else {
                                "${area} 区查表（刚进区时）：期望 ${fmt1(supply.exp)} ~ 上限 ${fmt1(supply.max)} S"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = customDelta,
                        onCheckedChange = { customDelta = it },
                    )
                }
                if (customDelta) {
                    FloatSlider(
                        label = "期望 Δ",
                        value = deltaExp,
                        range = 0f..130f,
                        onChange = { deltaExp = it },
                    )
                    FloatSlider(
                        label = "上限 Δ",
                        value = deltaMax,
                        range = 0f..130f,
                        onChange = { deltaMax = it },
                    )
                    Text(
                        "参考：一个遗物节点 = 3 件 = 6 S；进 3/4/5 区到终局的实测增量是 71 / 37 / 25 S，" +
                            "地图上剩下的遗物格数 ×6 就是这局部的地板。表是按「刚进区」算的，" +
                            "走到区中段再看会偏乐观 —— 这时把期望/上限往下拖到剩下的格数。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                HorizontalDivider(Modifier.padding(vertical = 2.dp))

                // ── 目标 + 三档结论 ──
                Text("目标分", style = MaterialTheme.typography.bodyMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    ScorePoint.TARGETS.forEach { t ->
                        FilterChip(
                            selected = target == t,
                            onClick = {
                                target = t
                                RerollSettings.saveScorePointTarget(context, t)
                            },
                            label = { Text(fmtScore(t)) },
                        )
                    }
                }

                // 表头
                Row(Modifier.fillMaxWidth()) {
                    HeadText("目标", 1.1f)
                    HeadText("需S", 0.8f)
                    HeadText("终局≈", 1.1f)
                    HeadText("P", 0.9f)
                    HeadText("结论", 1f)
                }
                judges.forEach { j ->
                    val on = j.target == target
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        BodyText(fmtScore(j.target), 1.1f, on)
                        BodyText(fmt1(j.needS), 0.8f, on)
                        BodyText(fmtScore(j.finalExp), 1.1f, on)
                        BodyText(
                            (if (j.pExp > 0) "+" else "") + fmtScore(j.pExp),
                            0.9f,
                            on,
                            color = if (j.pExp > 0) verdictColor(j.verdict) else null,
                        )
                        Text(
                            j.verdict.cn,
                            style = MaterialTheme.typography.bodySmall,
                            color = verdictColor(j.verdict),
                            fontWeight = if (on) FontWeight.Bold else FontWeight.Normal,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }

                Text(
                    "P 用「期望 Δ」算；还有没有余地看上限：期望够 = 可继续，" +
                        "期望不够但上限够 = 偏紧（后面每一步都不能走差），上限也不够 = 建议重开。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    "上限终局 ≈ ${fmtScore(picked.finalBest)}（P ${if (picked.pBest > 0) "+" else ""}${fmtScore(picked.pBest)}）",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                HorizontalDivider(Modifier.padding(vertical = 2.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("进区撤退（2/3/4/5 区）", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "开着时每进一个区读一次角色/遗物、用整图现算剩余 Δ，" +
                                "只有「上限 Δ 也不够」才真撤退（作废本局）；偏紧只记日志。" +
                                "日志里会有「[积分] 进N区：…」一行，带 Δ 来源和剩余遗物格数。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Switch(
                        checked = retreatOn,
                        onCheckedChange = {
                            retreatOn = it
                            RerollSettings.saveScorePointOn(context, it)
                            AppState.addLog(if (it) "积分撤退：开（进 2/3/4/5 区各判一次）" else "积分撤退：关")
                        },
                    )
                }
            }
        }
    }
}

/** 标题行小字（列头）—— RowScope 扩展：`Modifier.weight` 只有在 Row 的作用域里才拿得到 */
@Composable
private fun RowScope.HeadText(text: String, weight: Float) {
    Text(
        text,
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.weight(weight),
    )
}

@Composable
private fun RowScope.BodyText(
    text: String,
    weight: Float,
    highlight: Boolean,
    color: Color? = null,
) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = color ?: if (highlight) MaterialTheme.colorScheme.primary
        else MaterialTheme.colorScheme.onSurface,
        fontWeight = if (highlight) FontWeight.Medium else FontWeight.Normal,
        modifier = Modifier.weight(weight),
    )
}

/** 整数滑块（0..N），拖动中只改界面，松手才落盘 —— 同悬浮窗透明度/阈值滑块的做法 */
@Composable
private fun IntSlider(
    label: String,
    value: Int,
    range: IntRange,
    onChange: (Int) -> Unit,
    onDone: () -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.width(84.dp))
        Slider(
            value = value.toFloat(),
            onValueChange = { v -> onChange(v.roundToInt().coerceIn(range)) },
            onValueChangeFinished = onDone,
            valueRange = range.first.toFloat()..range.last.toFloat(),
            steps = (range.last - range.first - 1).coerceAtLeast(0),
            modifier = Modifier.weight(1f),
        )
        Text(
            value.toString(),
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.width(40.dp),
        )
    }
}

@Composable
private fun FloatSlider(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onChange: (Float) -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.width(84.dp))
        Slider(
            value = value.coerceIn(range),
            onValueChange = { v -> onChange(v.roundToInt().toFloat().coerceIn(range)) },
            valueRange = range,
            steps = (range.endInclusive - range.start).roundToInt() - 1,
            modifier = Modifier.weight(1f),
        )
        Text(
            value.roundToInt().toString(),
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.width(40.dp),
        )
    }
}

private fun verdictColor(v: ScorePoint.Verdict): Color = when (v) {
    ScorePoint.Verdict.OK -> Color(0xFF2E9E5B)
    ScorePoint.Verdict.RISK -> Color(0xFFC98A00)
    ScorePoint.Verdict.DEAD -> Color(0xFFD3453F)
}

private fun fmtNeed(target: Int, diff: Int): String = fmt1(ScorePoint.needS(target, diff))

private fun fmtScore(n: Int): String = "%,d".format(n)

private fun fmt1(v: Double): String {
    val r = (v * 10).roundToInt() / 10.0
    return if (r == r.toInt().toDouble()) r.toInt().toString() else "%.1f".format(r)
}
