@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.lmj.labyrinthauto.ui

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.lmj.labyrinthauto.logic.relic.LabBosses
import com.lmj.labyrinthauto.logic.relic.RelicLayout
import com.lmj.labyrinthauto.logic.relic.RelicLayout.Node
import com.lmj.labyrinthauto.logic.relic.RelicLayout.Zone
import com.lmj.labyrinthauto.logic.relic.RelicNames
import com.lmj.labyrinthauto.logic.relic.RelicRules
import com.lmj.labyrinthauto.logic.relic.RelicRules.Atom
import com.lmj.labyrinthauto.logic.relic.RelicRules.Op
import com.lmj.labyrinthauto.logic.relic.RelicRules.Scope
import com.lmj.labyrinthauto.logic.relic.RelicValue
import com.lmj.labyrinthauto.reroll.RerollSettings

/**
 * 「遗物选择」设置卡（2026-12-01 用户拍板：多级表 + **结构树** + 全行内下拉 + 默认全折叠）。
 *
 * 只有最外层是卡片；里面是 chm 那样的缩进树，每一层都要手动点开：
 *
 * ```
 * ▸ 条件选择
 *   ▸ 穿透星级（0 条）
 *   ▸ 星级优先（6 条）
 *       #1 [毒/诅咒件数▼] [=▼] [0] 件 [＋] [↑] [↓] [×]
 *          → [削弱▼] [诅咒▼]      ← 颜色/系列是条件下一层的节点
 *          → [削弱▼] [中毒▼] [＋]
 * ▸ 固有顺序
 *   ▸ 高优先（0 个系列）
 *   ▸ 星级优先（25 个系列）
 *       ▸ 暴击
 *           生命吸收 [←] [↑] [↓]
 * ```
 *
 * 改动即时保存；编辑算法在 [RelicLayout] 里（纯函数、有单测）。
 */

private val COLORS = (1..5).toList()

/** 树的每一级缩进 */
private val INDENT = 14.dp

private fun colorName(c: Int): String = RelicNames.color(c)

private fun familyName(c: Int, f: Int): String = RelicNames.family(c, f)

private fun nodeTitle(n: Node): String = when (n) {
    is Node.Color -> colorName(n.color)
    is Node.Family -> "${colorName(n.color)}·${familyName(n.color, n.family)}"
}

private fun opText(op: Op): String = op.symbol

/** 卡片本体：持有布局状态 + 标题行的「还原初始」 */
@Composable
fun RelicRuleCard(ctx: Context) {
    var layout by remember { mutableStateOf(RerollSettings.loadRelicLayout(ctx)) }
    var confirmReset by remember { mutableStateOf(false) }
    val save: (RelicLayout) -> Unit = {
        layout = it
        RerollSettings.saveRelicLayout(ctx, it)
    }

    StrategyCard(
        "遗物选择",
        trailing = {
            TextButton(
                onClick = { confirmReset = true },
                modifier = Modifier.height(30.dp),
                contentPadding = PaddingValues(horizontal = 8.dp),
            ) { Text("还原初始", style = MaterialTheme.typography.labelMedium) }
        },
    ) {
        RelicRuleEditor(layout, save)
    }

    if (confirmReset) {
        AlertDialog(
            onDismissRequest = { confirmReset = false },
            title = { Text("还原初始？") },
            text = { Text("会把条件选择与三个区的顺序都换回内置的默认表，当前改动不再保留。") },
            confirmButton = {
                TextButton(onClick = {
                    confirmReset = false
                    save(RelicLayout.default())
                }) { Text("还原初始") }
            },
            dismissButton = { TextButton(onClick = { confirmReset = false }) { Text("取消") } },
        )
    }
}

/** 树本体（无卡片外壳，方便放到 [StrategyCard] 里） */
@Composable
fun RelicRuleEditor(layout: RelicLayout, onEdit: (RelicLayout) -> Unit) {
    // 折叠状态只活在界面里，不落盘。★默认**全部折叠**，只记"哪些被点开了"（key 见下面几个 *Tree）
    var expanded by remember { mutableStateOf(emptySet<String>()) }
    val toggle: (String) -> Unit = { k -> expanded = if (k in expanded) expanded - k else expanded + k }

    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            "一般直接用初始规则就好 —— 自选实现模式比较复杂，看不懂没关系，点右上角「还原初始」就能回到内置规则。\n" +
                "想自己调的话：点 ▸ 展开。条件命中时，它下面的颜色/系列会被提前：" +
                "「穿透星级」里连星级都不看；「星级优先」里只在同星级内提前，且仍让位于「高优先」。" +
                "没命中就按下面「固有顺序」的先后。",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        // ── 条件选择 ──
        TreeHeader("条件选择", "SEC:COND", expanded, toggle)
        if ("SEC:COND" in expanded) {
            Column(Modifier.padding(start = INDENT), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    "为了实现某些条件下某些特定遗物高优先级设计。例如，想要抓4蓝凑100加速，" +
                        "或抓4绿凑33减伤，但又不想抓多，就可以使用条件选择。",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    "条件按上下顺序生效",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                BinTree(
                    "穿透星级",
                    "BIN:pierce",
                    "此列表内：颜色/系列效果优先于星级，且先于「星级优先」的规则生效。",
                    true, layout, onEdit, expanded, toggle,
                )
                BinTree(
                    "星级优先",
                    "BIN:star",
                    "此列表在「穿透星级」和「固有·高优先」之后生效；" +
                        "星级优先于颜色/系列效果（同星级内才比这里的先后）。",
                    false, layout, onEdit, expanded, toggle,
                )
            }
        }

        // ── 固有顺序 ──
        TreeHeader("固有顺序", "SEC:ORDER", expanded, toggle)
        if ("SEC:ORDER" in expanded) {
            Column(Modifier.padding(start = INDENT), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    "「←」把系列单独拆出来，「→」并回本颜色；「↑↓」移动一行，在「星级优先」两端会移进高/低优先。" +
                        "「2星以上」只对 2★ 以上生效，1★ 会留一条「1★残片」在原处。",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                ZoneTree(
                    Zone.HIGH,
                    "高优先",
                    "此列表内：颜色/系列效果优先于星级，且在「条件·星级优先」和「固有·星级优先」之前生效" +
                        "（但在「穿透星级」之后）。",
                    layout, expanded, toggle, onEdit,
                )
                ZoneTree(Zone.STAR, "星级优先", "先比星级（★多在前），同星级再按这里的先后", layout, expanded, toggle, onEdit)
                ZoneTree(
                    Zone.LOW,
                    "低优先",
                    "无视星级，排到最后（条件·星级优先命中时仍会被提到同星级最前）",
                    layout, expanded, toggle, onEdit,
                )
            }
        }

        Text(
            "系列数 ${layout.familyCount()} / 25",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

// ────────────────────────── 树的零件 ──────────────────────────

/** 可折叠的树节点标题（▸/▾ + 标题 + 右侧计数/提示） */
@Composable
private fun TreeHeader(
    title: String,
    key: String,
    expanded: Set<String>,
    onToggle: (String) -> Unit,
    suffix: String = "",
    level: Int = 1,
) {
    val open = key in expanded
    Row(
        Modifier
            .fillMaxWidth()
            .clickable { onToggle(key) }
            .padding(vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            if (open) "▾" else "▸",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            " $title",
            style = if (level == 1) MaterialTheme.typography.titleSmall else MaterialTheme.typography.bodyMedium,
            fontWeight = if (level == 1) FontWeight.SemiBold else FontWeight.Medium,
        )
        if (suffix.isNotEmpty()) {
            Text(
                " $suffix",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** 条件里的一个区：穿透星级 / 星级优先 */
@Composable
private fun BinTree(
    title: String,
    key: String,
    hint: String,
    pierce: Boolean,
    layout: RelicLayout,
    onEdit: (RelicLayout) -> Unit,
    expanded: Set<String>,
    onToggle: (String) -> Unit,
) {
    val rules = if (pierce) layout.condPierce else layout.condStar
    TreeHeader("$title（${rules.size} 条）", key, expanded, onToggle, level = 2)
    if (key !in expanded) return
    Column(Modifier.padding(start = INDENT), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(hint, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (rules.isEmpty()) {
            Text("（空）", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        rules.forEachIndexed { i, r ->
            ConditionRow(
                index = i,
                pierce = pierce,
                rule = r,
                count = rules.size,
                layout = layout,
                onEdit = onEdit,
            )
        }
        MiniBtn("＋ 条件") {
            onEdit(
                layout.addRule(
                    RelicRules.Rule(
                        conds = listOf(RelicRules.Cond(Atom.Count(2, 2, Op.EQ, 0))),
                        targets = listOf(RelicRules.Target(2, 2)),
                    ),
                    pierce,
                ),
            )
        }
    }
}

// ────────────────────────── 一条条件（+ 它下面的颜色/系列）──────────────────────────

@Composable
private fun ConditionRow(
    index: Int,
    pierce: Boolean,
    rule: RelicRules.Rule,
    count: Int,
    layout: RelicLayout,
    onEdit: (RelicLayout) -> Unit,
) {
    fun update(f: (RelicRules.Rule) -> RelicRules.Rule) = onEdit(layout.updateRule(index, pierce, f))

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(1.dp)) {
        // 一行：序号 + 条件句（行内下拉）+ 操作
        Row(
            Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "#${index + 1}",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.width(4.dp))
            val atoms = rule.conds.firstOrNull()?.atoms ?: emptyList()
            if (rule.conds.size > 1) {
                Text(
                    "多分支规则（删了重加）：" + ruleText(rule),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else if (atoms.isEmpty()) {
                Text("无条件（永远生效）", style = MaterialTheme.typography.bodySmall)
            } else {
                atoms.forEachIndexed { ai, atom ->
                    if (ai > 0) Text(
                        " 且 ",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    AtomRow(
                        atom = atom,
                        canRemove = atoms.size > 1,
                        onChange = { a ->
                            update { r ->
                                r.copy(conds = listOf(RelicRules.Cond(atoms.toMutableList().also { it[ai] = a })))
                            }
                        },
                        onRemove = {
                            update { r ->
                                r.copy(conds = listOf(RelicRules.Cond(atoms.filterIndexed { k, _ -> k != ai })))
                            }
                        },
                    )
                }
                MiniCircle(plus = true, desc = "加一个「且」条件") {
                    update { r -> r.copy(conds = listOf(RelicRules.Cond(atoms + Atom.Count(2, 2, Op.EQ, 0)))) }
                }
            }
            Spacer(Modifier.width(4.dp))
            MiniBtn("↑", enabled = index > 0) { onEdit(layout.moveRule(pierce, index, -1)) }
            MiniBtn("↓", enabled = index < count - 1) { onEdit(layout.moveRule(pierce, index, +1)) }
            MiniBtn("×") { onEdit(layout.removeRule(index, pierce)) }
        }

        // 颜色/系列：条件下一层的节点（每行一个）
        rule.targets.forEachIndexed { ti, t ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(start = INDENT),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "→",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(end = 4.dp),
                )
                RelicColorChip(t.color)
                InlineDropdown(
                    items = COLORS.map { DropItem(colorName(it), color = it) },
                    selected = t.color - 1,
                    onPick = { k ->
                        update { r ->
                            r.copy(targets = r.targets.toMutableList().also { it[ti] = RelicRules.Target(COLORS[k], t.family) })
                        }
                    },
                    maxWidth = 56.dp,
                    textStyle = MaterialTheme.typography.bodySmall,
                )
                InlineDropdown(
                    items = listOf(DropItem("整色", color = t.color)) +
                        (1..5).map { DropItem(familyName(t.color, it), color = t.color) },
                    selected = t.family ?: 0,
                    onPick = { k ->
                        update { r ->
                            r.copy(targets = r.targets.toMutableList().also { it[ti] = RelicRules.Target(t.color, if (k == 0) null else k) })
                        }
                    },
                    maxWidth = 100.dp,
                    textStyle = MaterialTheme.typography.bodySmall,
                )
                if (rule.targets.size > 1) {
                    MiniBtn("×") {
                        update { r -> r.copy(targets = r.targets.filterIndexed { k, _ -> k != ti }) }
                    }
                }
                if (ti == rule.targets.lastIndex) {
                    MiniCircle(plus = true, desc = "再加一个颜色/系列") {
                        update { r -> r.copy(targets = r.targets + RelicRules.Target(t.color, null)) }
                    }
                }
            }
        }
    }
}

/** 一个「且」条件：类型 → 颜色/系列 → 比较 → 数值，全部行内 */
@Composable
private fun AtomRow(
    atom: Atom,
    canRemove: Boolean,
    onChange: (Atom) -> Unit,
    onRemove: () -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        InlineDropdown(
            items = ATOM_KINDS.map { DropItem(it) },
            selected = kindOf(atom),
            onPick = { onChange(atomOfKind(it, atom)) },
            maxWidth = 84.dp,
            textStyle = MaterialTheme.typography.bodySmall,
        )
        when (atom) {
            is Atom.Count -> {
                ColorFamily(atom.color, atom.family, withWholeColor = true) { c, f ->
                    onChange(atom.copy(color = c, family = f))
                }
                opDropdown(atom.op) { onChange(atom.copy(op = it)) }
                TinyNum(atom.n) { onChange(atom.copy(n = it)) }
                Text("件", style = MaterialTheme.typography.labelSmall)
            }
            is Atom.Stars -> {
                ColorFamily(atom.color, atom.family, withWholeColor = true) { c, f ->
                    onChange(atom.copy(color = c, family = f))
                }
                Text("总星", style = MaterialTheme.typography.labelSmall)
                opDropdown(atom.op) { onChange(atom.copy(op = it)) }
                TinyNum(atom.n) { onChange(atom.copy(n = it)) }
            }
            is Atom.Value -> {
                ColorFamily(atom.color, atom.family, withWholeColor = false) { c, f ->
                    onChange(atom.copy(color = c, family = f ?: RelicValue.familiesOf(c).first()))
                }
                opDropdown(atom.op) { onChange(atom.copy(op = it)) }
                InlineDropdown(
                    items = RelicValue.MULTIPLIERS.map {
                        DropItem(RelicValue.label(atom.color, atom.family, it))
                    },
                    selected = (atom.mult - 1).coerceIn(0, RelicValue.MULTIPLIERS.size - 1),
                    onPick = { onChange(atom.copy(mult = RelicValue.MULTIPLIERS[it])) },
                    maxWidth = 76.dp,
                    textStyle = MaterialTheme.typography.bodySmall,
                )
            }
            is Atom.Floor -> {
                opDropdown(atom.op) { onChange(atom.copy(op = it)) }
                TinyNum(atom.n) { onChange(atom.copy(n = it)) }
                Text("层", style = MaterialTheme.typography.labelSmall)
            }
            is Atom.Boss -> InlineDropdown(
                items = LabBosses.ALL.map { DropItem(it.name) },
                selected = LabBosses.indexOf(atom.unitId),
                onPick = { k -> onChange(atom.copy(unitId = LabBosses.ALL[k].unitId)) },
                maxWidth = 110.dp,
                textStyle = MaterialTheme.typography.bodySmall,
            )
        }
        if (canRemove) MiniBtn("×") { onRemove() }
    }
}

/** 颜色图标 + 颜色下拉 + 系列下拉（`withWholeColor` = 允许选「整色」，总数值不允许） */
@Composable
private fun ColorFamily(
    color: Int,
    family: Int?,
    withWholeColor: Boolean,
    onChange: (Int, Int?) -> Unit,
) {
    RelicColorChip(color)
    InlineDropdown(
        items = COLORS.map { DropItem(colorName(it), color = it) },
        selected = color - 1,
        onPick = { k ->
            val c = COLORS[k]
            // 换颜色后系列要仍然合法：总数值不能落到毒/诅咒上
            val keep = family?.takeIf { withWholeColor || RelicValue.baseOf(c, it) != null }
            onChange(c, keep ?: if (withWholeColor) null else RelicValue.familiesOf(c).first())
        },
        maxWidth = 52.dp,
        textStyle = MaterialTheme.typography.bodySmall,
    )
    val fams = if (withWholeColor) (1..5).toList() else RelicValue.familiesOf(color)
    val items = if (withWholeColor) listOf(DropItem("整色", color = color)) else emptyList()
    InlineDropdown(
        items = items + fams.map { DropItem(familyName(color, it), color = color) },
        selected = if (withWholeColor) (family ?: 0) else fams.indexOf(family).coerceAtLeast(0),
        onPick = { k ->
            if (withWholeColor) onChange(color, if (k == 0) null else k) else onChange(color, fams[k])
        },
        maxWidth = 100.dp,
        textStyle = MaterialTheme.typography.bodySmall,
    )
}

@Composable
private fun opDropdown(op: Op, onPick: (Op) -> Unit) {
    InlineDropdown(
        items = Op.entries.map { DropItem(opText(it)) },
        selected = Op.entries.indexOf(op),
        onPick = { onPick(Op.entries[it]) },
        maxWidth = 32.dp,
        textStyle = MaterialTheme.typography.bodySmall,
    )
}

private val ATOM_KINDS = listOf("总件数", "总星数", "总数值", "当前层数", "boss包含")

private fun kindOf(a: Atom): Int = when (a) {
    is Atom.Count -> 0
    is Atom.Stars -> 1
    is Atom.Value -> 2
    is Atom.Floor -> 3
    is Atom.Boss -> 4
}

/** 换条件类型时尽量保留已有的比较符/数值/颜色 */
private fun atomOfKind(kind: Int, old: Atom): Atom {
    val op = when (old) {
        is Atom.Count -> old.op
        is Atom.Stars -> old.op
        is Atom.Value -> old.op
        is Atom.Floor -> old.op
        is Atom.Boss -> Op.EQ
    }
    val n = when (old) {
        is Atom.Count -> old.n
        is Atom.Stars -> old.n
        is Atom.Floor -> old.n
        else -> 0
    }
    val color = when (old) {
        is Atom.Count -> old.color
        is Atom.Stars -> old.color
        is Atom.Value -> old.color
        else -> 2
    }
    val family = when (old) {
        is Atom.Count -> old.family
        is Atom.Stars -> old.family
        is Atom.Value -> old.family
        else -> null
    }
    return when (kind) {
        0 -> Atom.Count(color, family, op, n)
        1 -> Atom.Stars(color, family, op, n)
        2 -> Atom.Value(
            color,
            family?.takeIf { RelicValue.baseOf(color, it) != null } ?: RelicValue.familiesOf(color).first(),
            op,
            (old as? Atom.Value)?.mult ?: 1,
        )
        3 -> Atom.Floor(op, n)
        else -> Atom.Boss((old as? Atom.Boss)?.unitId ?: LabBosses.ALL.first().unitId)
    }
}

/** 行内小整数输入（与 [InlineDropdown] 同款下划线小字） */
@Composable
private fun TinyNum(value: Int, onValue: (Int) -> Unit) {
    val lineColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)
    var draft by remember { mutableStateOf<String?>(null) }
    BasicTextField(
        value = draft ?: value.toString(),
        onValueChange = { s ->
            val f = s.filter { it.isDigit() }.take(2)
            draft = f
            onValue(f.toIntOrNull() ?: 0)
        },
        singleLine = true,
        textStyle = MaterialTheme.typography.bodySmall.copy(color = MaterialTheme.colorScheme.primary),
        modifier = Modifier
            .width(26.dp)
            .onFocusChanged { fs ->
                if (fs.isFocused) {
                    if (draft == null) draft = value.toString()
                } else if (draft != null) {
                    draft = null
                }
            }
            .drawBehind {
                val y = size.height - 1.dp.toPx()
                drawLine(lineColor, Offset(0f, y), Offset(size.width, y), 1.dp.toPx())
            },
    )
}

private fun ruleText(r: RelicRules.Rule): String {
    val cond = if (r.conds.isEmpty()) "始终" else r.conds.joinToString(" 或 ") { c ->
        c.atoms.joinToString(" 且 ") { atomText(it) }
    }
    val targets = r.targets.joinToString("、") { t ->
        if (t.family == null) colorName(t.color) else "${colorName(t.color)}·${familyName(t.color, t.family)}"
    }
    return "$cond → $targets"
}

private fun atomText(a: Atom): String {
    fun what(color: Int, family: Int?): String =
        if (family == null) colorName(color) else "${colorName(color)}·${familyName(color, family)}"
    return when (a) {
        is Atom.Count -> "持有${what(a.color, a.family)} ${opText(a.op)} ${a.n} 件"
        is Atom.Stars -> "持有${what(a.color, a.family)}总星 ${opText(a.op)} ${a.n}"
        is Atom.Value -> "${what(a.color, a.family)}总值 ${opText(a.op)} " +
            RelicValue.label(a.color, a.family, a.mult)
        is Atom.Floor -> "当前层数 ${opText(a.op)} ${a.n}"
        is Atom.Boss -> "本局 Boss 含${LabBosses.nameOf(a.unitId)}"
    }
}

// ────────────────────────── 固有顺序（树）──────────────────────────

@Composable
private fun ZoneTree(
    zone: Zone,
    title: String,
    hint: String,
    layout: RelicLayout,
    expanded: Set<String>,
    onToggle: (String) -> Unit,
    onEdit: (RelicLayout) -> Unit,
) {
    val nodes = layout.zoneNodes(zone)
    val count = nodes.sumOf {
        when (it) {
            is Node.Color -> it.families.size
            is Node.Family -> 1
        }
    }
    val key = "ZONE:${zone.name}"
    TreeHeader("$title（$count 个系列）", key, expanded, onToggle, level = 2)
    if (key !in expanded) return
    Column(Modifier.padding(start = INDENT), verticalArrangement = Arrangement.spacedBy(1.dp)) {
        Text(hint, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (nodes.isEmpty()) {
            Text("（空）", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        nodes.forEachIndexed { i, node ->
            // ★折叠 key 只认"这一行是谁"，不认组内系列的顺序/成员：
            //   否则点系列 ↑/↓ 或 ← 拆出来后 key 变了，这一组会自己收起。
            val nk = when (node) {
                is Node.Color -> "${zone.name}-c${node.color}-${node.scope}"
                is Node.Family -> "${zone.name}-f${node.color}-${node.family}-${node.scope}"
            }
            val open = nk in expanded
            // 1★ 残片能像普通行一样挪，只是不能挪出星级优先区
            val canUp = if (node.scope == Scope.ONE) i > 0 else i > 0 || zone != Zone.HIGH
            val canDown = if (node.scope == Scope.ONE) i < nodes.size - 1 else i < nodes.size - 1 || zone != Zone.LOW

            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                RelicColorChip(node.color)
                if (node is Node.Color) {
                    Text(
                        (if (open) "▾ " else "▸ ") + nodeTitle(node),
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier
                            .clickable { onToggle(nk) }
                            .padding(vertical = 2.dp),
                    )
                } else {
                    Text(
                        nodeTitle(node),
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(vertical = 2.dp),
                    )
                }
                if (node.scope == Scope.ONE) {
                    Text(
                        " 1★残片",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.weight(1f))
                if (zone == Zone.HIGH) {
                    MiniToggle("2星以上", node.scope == Scope.TWO_PLUS) { onEdit(layout.toggleTwoPlus(i)) }
                }
                if (node is Node.Family) MiniBtn("→") { onEdit(layout.attachFamily(zone, i)) }
                MiniBtn("↑", enabled = canUp) { onEdit(layout.moveNode(zone, i, -1)) }
                MiniBtn("↓", enabled = canDown) { onEdit(layout.moveNode(zone, i, +1)) }
            }

            if (node is Node.Color && open) {
                Column(Modifier.padding(start = INDENT)) {
                    node.families.forEachIndexed { fi, f ->
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            RelicColorChip(node.color, size = 8.dp)
                            Text(
                                familyName(node.color, f),
                                style = MaterialTheme.typography.labelSmall,
                                modifier = Modifier.weight(1f).padding(vertical = 2.dp),
                            )
                            MiniBtn("←") { onEdit(layout.detachFamily(zone, i, f)) }
                            MiniBtn("↑", enabled = fi > 0) { onEdit(layout.moveFamily(zone, i, fi, -1)) }
                            MiniBtn("↓", enabled = fi < node.families.size - 1) {
                                onEdit(layout.moveFamily(zone, i, fi, +1))
                            }
                        }
                    }
                }
            }
        }
    }
}

// ────────────────────────── 小控件 ──────────────────────────

/** 紧凑的文字按钮（高度对齐逻辑模式的一行） */
@Composable
private fun MiniBtn(text: String, enabled: Boolean = true, onClick: () -> Unit) {
    Text(
        text,
        style = MaterialTheme.typography.labelMedium,
        color = if (enabled) MaterialTheme.colorScheme.primary
        else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f),
        modifier = Modifier
            .clickable(enabled = enabled) { onClick() }
            .padding(horizontal = 5.dp, vertical = 3.dp),
    )
}

/** 开关型小标签（替代 Switch：「2星以上」这种） */
@Composable
private fun MiniToggle(text: String, on: Boolean, onClick: () -> Unit) {
    Text(
        text,
        style = MaterialTheme.typography.labelSmall,
        color = if (on) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier
            .clip(RoundedCornerShape(4.dp))
            .background(if (on) MaterialTheme.colorScheme.primaryContainer else Color.Transparent)
            .clickable { onClick() }
            .padding(horizontal = 5.dp, vertical = 3.dp),
    )
}

/** 圆形的小「＋」（不占宽度，和逻辑模式的加号同款） */
@Composable
private fun MiniCircle(plus: Boolean, desc: String, onClick: () -> Unit) {
    Text(
        if (plus) "＋" else "−",
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier
            .padding(start = 2.dp)
            .clip(RoundedCornerShape(50))
            .background(MaterialTheme.colorScheme.primaryContainer)
            .clickable { onClick() }
            .padding(horizontal = 5.dp, vertical = 1.dp),
    )
}
