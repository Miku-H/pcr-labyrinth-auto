package com.lmj.labyrinthauto.logic.relic

/**
 * 遗物顺序求值器 —— 把 [RelicRules] 那张多级表用在一个候选卡上，算出它的档位。
 *
 * ## 求值
 *
 * 1. 卡 → [Cell]：**只看 id**，`[1-3][1-5]00[1-5]` ⇒ (星, 色, 系列)。
 *    26 件特殊遗物（`4xxxx/5xxxx` 公会专属、`3X006` 4 层专属、`30001`）**天然不匹配** ⇒ 垫底，
 *    不需要额外排除清单，也不会被效果文本误认成普通遗物。
 * 2. 从上往下找第一行命中（条件成立 且 目标命中 且 星级在 scope 内；`enabled=false` 的行整条跳过）：
 *    `condPierce` → `high` → `condStar` → `star` → `low`，都没命中 ⇒ [BAND_NONE] 垫底。
 * 3. 档位 = [Rank]：`band` 越小越优先；band 内 `pos` 越小越优先；
 *    **星级优先区（[BAND_STAR]）先比星级**，其它区先比 `pos` 再比星级。
 *
 * ## 为什么星级不在键里统一放第一
 *
 * 旧规则是"星级绝对优先"，但新结构允许"无视星级"（高/低优先、穿透）。所以星级只在
 * [BAND_STAR] 里当第一关键字；其它区里它只是同 `pos`（同一个条目）内部的细分。
 *
 * ## 两种口径
 *
 * · **三选一**（`starless = false`）：星级参与比较，`scope` 正常生效。
 * · **商店**（`starless = true`）：商店的 1★/2★/3★ 由外部桶严格分开、从不跨星比较，
 *   所以星级维度整个不参与 —— 比较时不看星级，`scope`（限2星以上/1★ 残片）也当成"全部"。
 *   条件（dot 件数、吸血星数、本局 Boss…）照旧生效。
 */
class RelicOrder(private val rules: RelicRules) {

    /** 遗物 id 拆出来的三要素。只有正常遗物能解析，见类注释。 */
    data class Cell(val star: Int, val color: Int, val family: Int)

    /**
     * 一张卡在表里的位置。
     *
     * · `band` 见 [BAND_*]
     * · `pos`  区内次序（条件行是规则序号，固有条目是行号）
     * · `sub`  组内次序 —— 同一条目/同一条条件命中一片族时，用它保持"族在表里的先后"
     *          （三区全局行号，见 [subOf]；旧实现里那个 `sub`，例如守备「持续回复 > 生命上限 > …」）
     * · `star` 星级，只在 [BAND_STAR] 里当第一关键字
     */
    data class Rank(val band: Int, val pos: Double, val sub: Double, val star: Int)

    // ────────────────────────── id → 格子 ──────────────────────────

    /** `11001` → (1★, 加速, 族1)；解析不了（特殊件/印记/未知）⇒ null */
    fun cellOf(rid: Any?): Cell? = parseCell(rid)

    // ────────────────────────── 求值 ──────────────────────────

    fun rankOf(rid: Any?, ctx: RelicPick.Ctx?, starless: Boolean = false): Rank {
        val cell = parseCell(rid) ?: return BLANK
        val star = cell.star
        val sub = subOf(cell)

        rules.condPierce.forEachIndexed { i, r ->
            if (!r.enabled) return@forEachIndexed
            if (r.hits(cell, ctx, starless)) return Rank(BAND_COND_PIERCE, i.toDouble(), sub, star)
        }
        rules.high.forEachIndexed { i, s ->
            if (s.hits(cell, starless)) return Rank(BAND_HIGH, i.toDouble(), sub, star)
        }
        rules.condStar.forEachIndexed { i, r ->
            if (!r.enabled) return@forEachIndexed
            if (r.hits(cell, ctx, starless)) return Rank(BAND_STAR, i.toDouble(), sub, star)
        }
        rules.star.forEachIndexed { i, s ->
            if (s.hits(cell, starless)) return Rank(BAND_STAR, STAR_POS_BASE + i, sub, star)
        }
        rules.low.forEachIndexed { i, s ->
            if (s.hits(cell, starless)) return Rank(BAND_LOW, i.toDouble(), sub, star)
        }
        return BLANK
    }

    /**
     * 两个档位比较（同 [Comparator] 语义：负数 = a 优）。
     * @param sameStar true ⇒ 不比较星级（商店已按星级分桶，三选一里才需要比星级）
     */
    fun compare(a: Rank, b: Rank, sameStar: Boolean = false): Int {
        if (a.band != b.band) return a.band.compareTo(b.band)
        // 星级优先区：★ 降序 → 区内次序 → 组内次序；其它区：次序 → 组内次序 → ★ 降序
        return if (a.band == BAND_STAR) {
            var c = if (sameStar) 0 else b.star.compareTo(a.star)
            if (c == 0) c = a.pos.compareTo(b.pos)
            if (c == 0) c = a.sub.compareTo(b.sub)
            c
        } else {
            var c = a.pos.compareTo(b.pos)
            if (c == 0) c = a.sub.compareTo(b.sub)
            if (c == 0 && !sameStar) c = b.star.compareTo(a.star)
            c
        }
    }

    /**
     * 组内次序 = 这个族在「固有顺序」三个区（高优先 → 星级优先 → 低优先）里的**全局行号**。
     *
     * ★三个区都要查：整色条件把一族从低优先提回条件行时，同一条规则内 5 个族 `pos` 相同，
     *   靠 `sub` 保持用户排的先后。只查 `star` 的话，低优先里的族查不到 ⇒ 退化成族号顺序，
     *   用户排的「持续回复 > 生命上限 > …」就丢了。
     * 表里找不到（族被整段挪走/只配了整色行）⇒ 退化成 `族号`，仍然稳定。
     */
    private fun subOf(cell: Cell): Double {
        var base = 0
        for (zone in arrayOf(rules.high, rules.star, rules.low)) {
            zone.forEachIndexed { i, s -> if (s.targets.any { it.hits(cell) }) return (base + i).toDouble() }
            base += zone.size
        }
        return STAR_POS_BASE + cell.family
    }

    // ────────────────────────── 内部：命中判定 ──────────────────────────

    private fun RelicRules.Slot.hits(cell: Cell, starless: Boolean): Boolean =
        scope.allows(cell.star, starless) && targets.any { it.hits(cell) }

    private fun RelicRules.Rule.hits(cell: Cell, ctx: RelicPick.Ctx?, starless: Boolean): Boolean {
        if (!scope.allows(cell.star, starless)) return false
        if (targets.none { it.hits(cell) }) return false
        if (conds.isEmpty()) return true            // 无条件覆盖行
        if (ctx == null) return false               // 没有本局状态 ⇒ 条件一律不成立
        return conds.any { it.hits(ctx) }
    }

    private fun RelicRules.Target.hits(cell: Cell): Boolean =
        cell.color == color && (family == null || family == cell.family)

    private fun RelicRules.Cond.hits(ctx: RelicPick.Ctx): Boolean = atoms.all { it.hits(ctx) }

    private fun RelicRules.Atom.hits(ctx: RelicPick.Ctx): Boolean = when (this) {
        is RelicRules.Atom.Count -> op.test(countOf(ctx, color, family), n)
        is RelicRules.Atom.Stars -> op.test(starsOf(ctx, color, family), n)
        is RelicRules.Atom.Value -> {
            val base = RelicValue.baseOf(color, family)
            base != null && op.test(base * starsOf(ctx, color, family), base * mult)
        }
        // 层数取不到（还没读出来）时条件不成立，避免 0 < 3 之类的误命中
        is RelicRules.Atom.Floor -> ctx.area?.let { op.test(it, n) } ?: false
        is RelicRules.Atom.Boss -> unitId in ctx.bosses
    }

    /**
     * ★**无星口径**（[starless] = true）：星级维度整个不参与 ——
     * 不仅比较时跳过星级，[RelicRules.Scope]（"限 2 星以上" / "1★ 残片"）也一律当成"全部"。
     *
     * 给商店用：商店的 1★/2★/3★ 由外部桶严格分开，永远不做跨星比较，所以"限 2 星"在这种
     * 场合没有约束对象 —— 它原本只是防止 1★ 在跨星比较里越级。忽略它之后，一个"限2星"的
     * 高优先条目对同星桶里的所有件都生效，与用户的意图一致。
     */
    private fun RelicRules.Scope.allows(star: Int, starless: Boolean): Boolean {
        if (starless) return true
        return when (this) {
            RelicRules.Scope.ALL -> true
            RelicRules.Scope.TWO_PLUS -> star >= 2
            RelicRules.Scope.ONE -> star == 1
        }
    }

    companion object {
        /** 条件·穿透：压过一切 */
        const val BAND_COND_PIERCE = 0
        /** 固有·高优先 */
        const val BAND_HIGH = 1
        /** 固有·星级优先（条件·星级优先也落在这里，排在区首） */
        const val BAND_STAR = 2
        /** 固有·低优先 */
        const val BAND_LOW = 3
        /** 表里没有它（特殊件/未知 id） */
        const val BAND_NONE = 9

        /** 星级优先区里"条件行"与"固有条目"的分界，条件行恒在前 */
        const val STAR_POS_BASE = 1000.0

        val BLANK = Rank(BAND_NONE, 0.0, 0.0, 0)

        /**
         * id → 格子。只认 `[1-3][1-5]00[1-5]`（75 件正常遗物）。
         * ★26 件特殊遗物（`4xxxx/5xxxx`、`3X006`、`30001`）不在其中 ⇒ 永远垫底。
         */
        fun parseCell(rid: Any?): Cell? {
            val id = when (rid) {
                is Number -> rid.toInt()
                is String -> rid.trim().toIntOrNull()
                else -> null
            } ?: return null
            if (id < 10000) return null
            val star = id / 10000
            val color = (id / 1000) % 10
            val family = id % 1000
            return if (star in 1..3 && color in 1..5 && family in 1..5) Cell(star, color, family) else null
        }

        /**
         * 某色/某系列已持有的**总星数**。
         *
         * 整色走旧 `relic_ctx` 的 `markN`（PC 对拍口径），单系列走 [RelicPick.Ctx.familyStars]；
         * 老口径里的 `steal` / `regen` 仍然兜底（万一没填 familyStars）。
         */
        fun starsOf(ctx: RelicPick.Ctx, color: Int, family: Int?): Int = when {
            family == null -> ctx.star["mark$color"] ?: 0
            else -> ctx.familyStars[color * 10 + family]
                ?: when {
                    color == 3 && family == 5 -> ctx.star["steal"] ?: 0
                    color == 5 && family == 5 -> ctx.star["regen"] ?: 0
                    else -> 0
                }
        }

        /** 某色（[family] = null 时合计 5 个系列）已持有的**件数** */
        fun countOf(ctx: RelicPick.Ctx, color: Int, family: Int?): Int =
            if (family != null) ctx.familyCount[color * 10 + family] ?: 0
            else (1..5).sumOf { ctx.familyCount[color * 10 + it] ?: 0 }

        private fun RelicRules.Op.test(actual: Int, n: Int): Boolean = when (this) {
            RelicRules.Op.LT -> actual < n
            RelicRules.Op.LE -> actual <= n
            RelicRules.Op.EQ -> actual == n
            RelicRules.Op.GE -> actual >= n
            RelicRules.Op.GT -> actual > n
        }
    }
}
