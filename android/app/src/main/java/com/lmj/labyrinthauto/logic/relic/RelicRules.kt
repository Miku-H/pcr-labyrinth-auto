package com.lmj.labyrinthauto.logic.relic

/**
 * 遗物顺序规则（2026-12-01 用户拍板的「多级表」结构）。
 *
 * ```
 * 条件选择                       ← 只在条件成立时生效，覆盖下面的固有顺序
 *   ├ 穿透星级       [condPierce]  → 排到一切之前（连「高优先」也压）
 *   └ 星级优先       [condStar]    → 排到「星级优先」区最前（**同星级内**最前）
 *
 * 固有顺序                       ← 25 个系列的一个完整排布
 *   ├ 高优先         [high]        → 无视星级，排到星级优先区之前
 *   ├ 星级优先       [star]        → 先比星级（降序），同星再按本表顺序
 *   └ 低优先         [low]         → 无视星级，排到最后
 * ```
 *
 * ★这里**只有"表"，没有判定代码**：一张卡先按 id 解析成 [RelicOrder.Cell]（星/色/系列），
 * 再从上往下找第一行「条件成立 且 目标命中」的条目，位置就是它的档位 —— 求值见 [RelicOrder]。
 *
 * ★"限 2 星以上"：条目带上 [Scope.TWO_PLUS] 后只作用于 ★★ 以上，★★★ 的 1★ 部分必须由编辑层
 * 自动补一条 [Scope.ONE] 的**残片**留在原处（残片能留在颜色内调整顺序，但不脱离颜色）。
 * 引擎不做这件事，它只按每行的 scope 判 —— 表的完整性由编辑层保证。
 *
 * ★出厂默认是 [BUILTIN]（2026-12-02 用户自己调好的基线，设置页「还原初始」也回到它）。
 * [DEFAULT] 只是"2026-12 之前写死规则"的**对拍基线**，逐条等于 [RelicPick.rankSameStar]，
 * 不再作为出厂配置；旧实现也仍保留在 [RelicPick.rankSameStar] 里当参照。
 */
class RelicRules(
    /** 条件选择·穿透星级（按本表顺序，命中即压过一切） */
    val condPierce: List<Rule> = emptyList(),
    /** 条件选择·星级优先（按本表顺序，排在「星级优先」区最前；**同星级内**最前） */
    val condStar: List<Rule> = emptyList(),
    /** 固有·高优先（无视星级，排到「星级优先」区之前） */
    val high: List<Slot> = emptyList(),
    /** 固有·星级优先（★降序 → 本表顺序） */
    val star: List<Slot> = emptyList(),
    /** 固有·低优先（无视星级，排到最后） */
    val low: List<Slot> = emptyList(),
) {

    /** 一行只在哪些星级上生效。`限2星以上` 拆成 [TWO_PLUS] + 一条 [ONE] 残片。 */
    enum class Scope { ALL, TWO_PLUS, ONE }

    /** 目标：整色（[family] = null，5 个系列）或某一系列（1..5，见 [RelicOrder.Cell]） */
    data class Target(val color: Int, val family: Int? = null)

    /** 固有顺序里的一行 */
    data class Slot(val targets: List<Target>, val scope: Scope = Scope.ALL) {
        constructor(color: Int, family: Int? = null, scope: Scope = Scope.ALL) :
            this(listOf(Target(color, family)), scope)
    }

    /**
     * 条件选择里的一行：`conds` **任一成立**即算命中（[Cond] 内部是"且"）。
     * `conds` 为空 = 无条件（= 一条显式覆盖行，用于把某一格单独挪到别处）。
     *
     * `enabled = false` ⇒ 这条**整条跳过**（设置页的开关，像「凹分模式」的子条件一样可以关掉但保留配置）。
     */
    data class Rule(
        val conds: List<Cond>,
        val targets: List<Target>,
        val scope: Scope = Scope.ALL,
        val enabled: Boolean = true,
    ) {
        constructor(cond: Cond, vararg targets: Target) : this(listOf(cond), targets.toList())
    }

    /** 一组"且"条件 */
    data class Cond(val atoms: List<Atom>) {
        constructor(vararg atoms: Atom) : this(atoms.toList())
    }

    /** 比较符，语义是「实际值 op n」 */
    enum class Op(val symbol: String) {
        LT("<"), LE("≤"), EQ("="), GE("≥"), GT(">")
    }

    /**
     * 条件原子（2026-12-01 用户重排：第一级 = 总件数 / 总星数 / 总数值 / 当前层数 / boss包含）。
     *
     * 件数、星数、数值的 `family` 都可以是 null（= 整色合计）；[Value] 除外 —— 它必须落到
     * 具体系列（每系列 1★ 数值不同，见 [RelicValue]）。
     */
    sealed class Atom {
        /** 已持有某色（[family] = null）或某系列的**件数**（按唯一 id 数） */
        data class Count(val color: Int, val family: Int?, val op: Op, val n: Int) : Atom()

        /** 已持有某色（[family] = null）或某系列的**总星数** */
        data class Stars(val color: Int, val family: Int?, val op: Op, val n: Int) : Atom()

        /**
         * 某系列的**总数值**（[RelicValue] 口径）：阈值 = 1★ 数值 × [mult]（1~5 倍）。
         * ★毒/诅咒没有数值，[RelicValue.baseOf] 返回 null ⇒ 这类条件永远不成立。
         */
        data class Value(val color: Int, val family: Int, val op: Op, val mult: Int) : Atom()

        /** 当前层数（`Ctx.area`，1~5；取不到时条件不成立） */
        data class Floor(val op: Op, val n: Int) : Atom()

        /**
         * 本局 Boss 里**包含**这一只（[LabBosses.ALL] 的 10 个之一）。
         * 旧的「特殊局」就是 [LabBosses.VENOM_SALAMANDER] 这一条的别名。
         */
        data class Boss(val unitId: Int) : Atom()
    }

    companion object {

        /** 整色总星数：`Stars(2, null, ...)` = 削弱总星数 */
        fun colorStars(color: Int, op: Op, n: Int) = Atom.Stars(color, null, op, n)

        /** 单系列总星数（口径受限，见 [Atom.Stars]） */
        fun familyStars(color: Int, family: Int, op: Op, n: Int) = Atom.Stars(color, family, op, n)

        /**
         * **旧写死规则的对拍基线**（不是出厂默认，出厂默认见 [BUILTIN]）。
         *
         * 逐条等于 2026-12 之前写死在 [RelicPick.rankSameStar] 里的规则：
         * | 旧写死的东西（都是**同星级内**） | 这里的写法 |
         * |---|---|
         * | 暴击 > 削弱 > 加速 > 守备 > 强化 | [star] 里 5 个颜色的先后 |
         * | 暴击内：吸血 > 敌受暴伤 > 暴伤 > 暴击＋ | 暴击颜色内的系列序 |
         * | 守备内：持续回复 > 生命上限 > 魔盾 > 物盾 > 回复强化 | 守备颜色内的系列序 |
         * | 暴击·普攻强化 → 排到加速之后 | 独立成行，插在加速与守备之间 |
         * | dot 零持有 → 同星级最前 | [condStar] 第 1 条 |
         * | 吸血总星 < 20 → 同星级最前 | 第 2 条 |
         * | 守备·持续回复（本局 Boss 含毒液沙罗曼蛇且一件都没有）→ 同星级最前 | 第 3 条 |
         * | 守备总星 < 4（且 本局 Boss 含毒液 / 暴击≥4 / 削弱≥4）→ 同星级最前 | 第 4~6 条（三条"且"；旧实现的"或"在这里拆成多条） |
         * | dot 持有 > 2 件 → 削弱内部垫底 | dot 两族默认就放削弱组末尾 |
         *
         * ★"或"一律**拆成多条规则**（前面命中就用前面的，位置就是条目序号）；规则内部只有"且"。
         * 所以编辑界面里一条规则 = 一组「且」条件，不需要嵌套。
         *
         * ★**唯一与旧实现不同的地方**：旧代码里 加速/削弱/强化 这 15 个系列没有小类序
         *（`relicSubOrder` 一律返回 0）⇒ 同星同色多张卡时**并列**、由卡在屏幕上的先后
         *（`choiceNum`）决定。这里必须给定一个固定族序（下面用的是族号 1..5），所以那种并列
         * 会变成固定先后。只有"同星、同色、多张卡同时出现在候选里"时才能看出来。
         */
        val DEFAULT = RelicRules(
            condPierce = emptyList(),
            condStar = listOf(
                // ① 毒/诅咒本局一件都没有 → 同星级最前（两条"且"= 毒 0 件 且 诅咒 0 件）
                Rule(
                    Cond(Atom.Count(2, 2, Op.EQ, 0), Atom.Count(2, 3, Op.EQ, 0)),
                    Target(2, 2),
                    Target(2, 3),
                ),
                // ② 吸血总星数 < 20 → 同星级最前（次于①）
                Rule(Cond(Atom.Stars(3, 5, Op.LT, 20)), Target(3, 5)),
                // ③ 本局 Boss 含毒液沙罗曼蛇且尚无持续回复 → 同星级最前（次于②）
                Rule(Cond(Atom.Boss(LabBosses.VENOM_SALAMANDER), Atom.Stars(5, 5, Op.EQ, 0)), Target(5, 5)),
                // ④~⑥ 守备总星 < 4 且（毒液沙罗曼蛇 / 暴击≥4 / 削弱≥4）→ 同星级最前（次于③）
                //    ★旧的"三选一或"拆成三条独立规则（顺序相邻，效果一样）
                Rule(
                    Cond(Atom.Stars(5, null, Op.LT, 4), Atom.Boss(LabBosses.VENOM_SALAMANDER)),
                    Target(5, null),
                ),
                Rule(
                    Cond(Atom.Stars(5, null, Op.LT, 4), Atom.Stars(3, null, Op.GE, 4)),
                    Target(5, null),
                ),
                Rule(
                    Cond(Atom.Stars(5, null, Op.LT, 4), Atom.Stars(2, null, Op.GE, 4)),
                    Target(5, null),
                ),
            ),
            high = emptyList(),
            star = listOf(
                // 暴击：吸血 > 敌受暴伤 > 暴伤 > 暴击＋（普攻强化独立成行，见下）
                Slot(3, 5), Slot(3, 1), Slot(3, 2), Slot(3, 4),
                // 削弱：非 dot 三族在前，dot 两族在末尾（旧规则「>2 件垫底」⇒ 默认就垫底）
                Slot(2, 1), Slot(2, 4), Slot(2, 5), Slot(2, 2), Slot(2, 3),
                // 加速：族号顺序（旧代码这里没有小类序，见 ★）
                Slot(1, 1), Slot(1, 2), Slot(1, 3), Slot(1, 4), Slot(1, 5),
                // 暴击·普攻强化：旧规则 index(加速)+0.5 ⇒ 插在加速与守备之间
                Slot(3, 3),
                // 守备：持续回复 > 生命上限 > 魔盾 > 物盾 > 回复强化
                Slot(5, 5), Slot(5, 2), Slot(5, 4), Slot(5, 3), Slot(5, 1),
                // 强化：族号顺序（同 ★）
                Slot(4, 1), Slot(4, 2), Slot(4, 3), Slot(4, 4), Slot(4, 5),
            ),
            low = emptyList(),
        )

        /**
         * **出厂默认**（2026-12-02 用户逐条调好的基线；设置页「还原初始」= 回到这里）。
         *
         * 与 [DEFAULT]（旧写死规则）的差别：
         *  · 毒/诅咒不再合成一条"两族都 0 件"，而是**各自一条**（两件中毒只生效一件）；
         *  · 守备整色沉到低优先（无视星级排最后）；
         *  · 加速·开场技能值、暴击·普攻强化 都改成"垫底"行（前者在低优先，后者在星级优先区末）；
         *  · 星级优先区的颜色先后变成 暴击 → 削弱 → 强化 → 加速（旧版是 暴击 → 削弱 → 加速 → 守备 → 强化）；
         *  · 穿透星级加一条：毒液沙罗曼蛇局、3 层以内、守备·持续回复 一件都没有 ⇒ 直接置顶。
         *
         * 条件里的件数/星数/总值/层数都看**本局状态**（[RelicOrder] 求值），不是候选集合统计。
         */
        val BUILTIN = RelicRules(
            condPierce = listOf(
                // 毒液局前 3 层、还没有持续回复 ⇒ 守备·持续回复 连星级都不看，置顶
                Rule(
                    Cond(
                        Atom.Boss(LabBosses.VENOM_SALAMANDER),
                        Atom.Floor(Op.LE, 3),
                        Atom.Count(5, 5, Op.EQ, 0),
                    ),
                    Target(5, 5),
                ),
            ),
            condStar = listOf(
                // ① 诅咒一件都没有 → 同星级最前
                Rule(Cond(Atom.Count(2, 2, Op.EQ, 0)), Target(2, 2)),
                // ② 中毒一件都没有 → 同星级最前（次于①）
                Rule(Cond(Atom.Count(2, 3, Op.EQ, 0)), Target(2, 3)),
                // ③ 守备总星 < 4 且 毒液局且 3 层以内 → 守备整色 同星级最前
                Rule(
                    Cond(Atom.Stars(5, null, Op.LT, 4), Atom.Boss(LabBosses.VENOM_SALAMANDER), Atom.Floor(Op.LE, 3)),
                    Target(5, null),
                ),
                // ④ 生命吸收总值 < 2 件 → 同星级最前
                Rule(Cond(Atom.Value(3, 5, Op.LT, 2)), Target(3, 5)),
                // ⑤ 加速总星 < 4 → 同星级最前
                Rule(Cond(Atom.Stars(1, null, Op.LT, 4)), Target(1, null)),
                // ⑥ 暴击总星 < 4 → 同星级最前
                Rule(Cond(Atom.Stars(3, null, Op.LT, 4)), Target(3, null)),
                // ⑦ 守备总星 < 4 → 同星级最前
                Rule(Cond(Atom.Stars(5, null, Op.LT, 4)), Target(5, null)),
                // ⑧ 强化总星 < 4 → 同星级最前
                Rule(Cond(Atom.Stars(4, null, Op.LT, 4)), Target(4, null)),
                // ⑨ 削弱·降攻 总值 < 3 件 → 同星级最前
                Rule(Cond(Atom.Value(2, 4, Op.LT, 3)), Target(2, 4)),
            ),
            high = emptyList(),
            star = listOf(
                // 暴击：生命吸收 > 暴击易伤 > 暴伤 > 暴击
                Slot(3, 5), Slot(3, 1), Slot(3, 2), Slot(3, 4),
                // 削弱：降攻 > 降防 > 异常命中 > 诅咒 > 中毒
                Slot(2, 4), Slot(2, 5), Slot(2, 1), Slot(2, 2), Slot(2, 3),
                // 强化：增益强化 > 攻击力 > 双攻(物防) > 双攻(魔防) > 防御力
                Slot(4, 1), Slot(4, 4), Slot(4, 2), Slot(4, 3), Slot(4, 5),
                // 加速：技能值上升 > 技能消耗减轻 > 受击回技 > 行动速度（开场技能值在低优先）
                Slot(1, 1), Slot(1, 4), Slot(1, 2), Slot(1, 5),
                // 暴击·普攻强化：垫在整个星级优先区最后
                Slot(3, 3),
            ),
            low = listOf(
                // 加速·开场技能值：无视星级垫底
                Slot(1, 3),
                // 守备：持续回复 > 生命上限 > 魔法屏障 > 物理屏障 > 回复强化
                Slot(5, 5), Slot(5, 2), Slot(5, 4), Slot(5, 3), Slot(5, 1),
            ),
        )
    }
}
