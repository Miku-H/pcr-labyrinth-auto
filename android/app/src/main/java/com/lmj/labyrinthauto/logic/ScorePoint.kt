package com.lmj.labyrinthauto.logic

import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * **积分（P）判定内核** —— 把「当前局面」折成一个数，判断这局还有没有机会达到目标分。
 *
 * 2026-12-04 用户：**先只做判定内核 + 自检面板**（自动读、可手改、滑块口径），
 * 撤退点接入（进 2/3/4/5 区检查点 → [MazeRetreat]）留到下一步，所以这里**不碰任何设备/UI**，
 * 全是纯函数，方便单测钉死口径（见 `ScorePointTest`）。
 *
 * ## 口径
 *
 * 结算分（5 层结算页校准过，见 [com.lmj.labyrinthauto.reroll.RerollSettings.scoreBaseOf]）：
 * ```
 * 基础分 = 15200 + 100×角色数 + 200×遗物件数
 * 结算分 = 基础分 × 难度倍率（难度 5 = ×2.0）
 * ```
 * 因为 `100×角色 + 200×遗物 = 100×(角色 + 2×遗物)`，所以只需盯**一个量**：
 * ```
 * S = 角色数 + 2×遗物件数          ← 1 S = 100 基础分（难度 5 下 = 200 结算分）
 * 结算分 = 倍率 × (15200 + 100·S)
 * ```
 * 目标反解（难度 5）：51,000 → S=103 ／ 52,000 → S=108 ／ 53,000 → S=113。
 *
 * ## P 的含义
 * ```
 * P = 目标分 − 预期终局分 = 目标分 − 倍率 × (15200 + 100 × (S现 + Δ剩余))
 * ```
 * **P ≤ 0 = 达标**（按预期把剩下的路走完就够），P > 0 = 还差 P 分。
 * 用两套 Δ 判三档结论：
 *  · 期望 Δ 就够 → [Verdict.OK]（可继续）
 *  · 期望不够、乐观（上限）Δ 才够 → [Verdict.RISK]（偏紧：后面每一步都不能走差）
 *  · 乐观 Δ 也不够 → [Verdict.DEAD]（建议重开）
 *
 * ## Δ 剩余供给（S 单位）
 *
 * 两套来源，**同一口径**（进区实测值必须一致，否则就是摊法有问题）：
 *  · [supplyOf] —— 只按"进第几区"查表（10 局实测 `区间供给_实测10局.csv`；结构性依据：
 *    进 3 区 S 恒 = 32（9/9 局）、遗物节点恒给 3 件 = 6 S（2611 次）、地图固定 53 节点）。面板默认用它。
 *  · [supplyNow] —— **从整张地图现算**（Step3，`MazeLoop` 的进区检查点用）：按各区剩余节点权重
 *    摊 [AREA_SUPPLY]，刚进区时结果与查表**完全相同**，清掉节点后按比例变小。
 */
object ScorePoint {

    // ── 结算分公式 ────────────────────────────────────────────────────────────

    /** 5 层结算里与角色/遗物无关的固定分：踏破 5600 + 普通 600 + 极难 6000 + 首领 3000 */
    const val FIXED_BASE = 15_200

    /** 1 S（= 1 角色 或 半件遗物... 准确说 1 角色 = 1 S、1 遗物 = 2 S）值多少**基础分** */
    const val PER_S = 100
    const val PER_UNIT = 100
    const val PER_RELIC = 200

    /** 用户凹的三个档（分） */
    val TARGETS = intArrayOf(51_000, 52_000, 53_000)
    const val TARGET_DEFAULT = 52_000

    /** 难度倍率，与 [com.lmj.labyrinthauto.reroll.RerollSettings.diffMultiplier] 同值。
     *  ★这里抄一份是为了让内核不依赖 reroll 层（那边依赖 logic，反向依赖会绕圈）；
     *   两边都只有这 5 个数，单测里钉死一致性。 */
    private val DIFF_MULT = floatArrayOf(1f, 1.2f, 1.4f, 1.7f, 2f)

    fun multiplier(diff: Int): Float = DIFF_MULT[(diff - 1).coerceIn(0, DIFF_MULT.lastIndex)]

    /** 化简量 S = 角色数 + 2×遗物件数（遗物件数按**列表条数**算，不是 EffectedCount 求和） */
    fun s(units: Int, relics: Int): Int = units + 2 * relics

    /** 本局基础分（不乘倍率）= 15200 + 100×角色 + 200×遗物 */
    fun baseOf(units: Int, relics: Int): Int =
        FIXED_BASE + PER_UNIT * units + PER_RELIC * relics

    fun baseOfS(s: Double): Int = (FIXED_BASE + PER_S * s).roundToInt()

    /** 结算分（基础分 × 倍率，四舍五入 —— 1.4f/1.7f 是二进制近似值，不能直接 toInt） */
    fun settleOf(diff: Int, units: Int, relics: Int): Int =
        (baseOf(units, relics) * multiplier(diff)).roundToInt()

    fun settleOfS(mult: Float, s: Double): Int = (baseOfS(s) * mult).roundToInt()

    /** 目标分还差多少 S（可以是小数；难度 5 下 52,000 → 108.0） */
    fun needS(target: Int, diff: Int = 5): Double =
        (target / multiplier(diff).toDouble() - FIXED_BASE) / PER_S

    // ── 剩余供给 Δ ───────────────────────────────────────────────────────────

    /** 剩余供给（S）：期望 / 乐观（上限） */
    data class Supply(val exp: Double, val max: Double)

    /**
     * **每一区自己**的实测供给（S）= 「进 a 区」到「进 a+1 区」之间的增量，
     * 来源同上（10 局实测，`区间供给_实测10局.csv`）：1 区 20、2 区 13、3 区 34、4 区 12、5 区 25，合计 104。
     *
     * 为什么按区存而不是只存"进区到终局"：[supplyNow] 要按**各区剩余节点比例**摊，
     * 摊完再逐区相加，这样「刚好进区（一个节点没走）」自然回到实测值，不会因为摊法引入偏差。
     */
    private val AREA_SUPPLY: Map<Int, Supply> = mapOf(
        1 to Supply(20.0, 24.0),
        2 to Supply(13.0, 17.0),
        3 to Supply(34.0, 39.0),
        4 to Supply(12.0, 12.0),
        5 to Supply(25.0, 28.0),
    )

    /** 进 [area] 区时，从这一刻到终局还能涨多少 S = 该区及之后各区 [AREA_SUPPLY] 之和 */
    private val SUPPLY: Map<Int, Supply> = (1..6).associateWith { a ->
        var e = 0.0
        var m = 0.0
        for (i in a..5) {
            val s = AREA_SUPPLY[i] ?: continue
            e += s.exp
            m += s.max
        }
        Supply(e, m)
    }

    /** 进 [area] 区时，从这一刻到终局还能涨多少 S（区号超范围按最近的一头取） */
    fun supplyOf(area: Int): Supply = SUPPLY[area.coerceIn(1, 6)] ?: Supply(0.0, 0.0)

    /**
     * 一个**遗物格**的实测供给：6 S（= 3 件遗物）。2611 次观测里恒为 3 件，是这套模型里最硬的一条。
     *
     * 计算时它**不参与摊**：每区先按 `6 × 遗物格数` 精确扣，剩下的（事件/商店/战斗）才按权重摊。
     */
    private const val RELIC_NODE_S = 6.0

    /**
     * **非遗物**节点的相对权重 —— 只决定「一个区扣掉遗物格之后，剩下的供给怎么摊到事件/商店/战斗上」。
     *
     * 事件 2.6 / 商店 1.6 / 战斗 0.5 是按「事件链期望（钓鱼 2.12 / 料理 1.43 / 老虎机 4.06 S）
     * + 商店金币折算（585 金 = 1 S）」排的相对比例；绝对值由 [AREA_SUPPLY] 减掉遗物部分后**反解**，
     * 所以这几个数只影响"清掉一个事件格 Δ 掉多少"，不影响进区那一刻的总量。
     * 类型 1（NONE）和 8（BOSS）权重 0：走了也不给 S。
     */
    private val NODE_WEIGHT: Map<Int, Double> = mapOf(
        2 to 0.5,   // NORMAL
        3 to 0.5,   // HARD
        4 to 0.5,   // TICKET
        5 to 2.6,   // EVENT
        7 to 1.6,   // SHOP
    )

    fun nodeWeight(blockType: Int?): Double = NODE_WEIGHT[blockType ?: 0] ?: 0.0

    /**
     * 节点是否已经走过。
     *
     * ★agent 的 `labMap` 里字段名是 **`isVisited`**（`acd-0x44`，0/1），不是 `visited`
     *   （`agent_base.js` 的 panels 构造里写死了 `isVisited`）；先读它，再兼容 `visited`
     *   （PC 时代的 fixture/`labyrinth_state.json` 里叫 `visited`）。两种都认，读不到当"没走过"。
     */
    private fun isVisited(n: JSONObject): Boolean {
        val v = n.opt("isVisited") ?: n.opt("visited")
        return when (v) {
            is Number -> v.toInt() != 0
            is Boolean -> v
            else -> false
        }
    }

    /**
     * **从整张地图现算**「从 [fromArea] 区（含）到终局」的剩余供给（Step3 用这个，不再只按进区查表）。
     *
     * 每区两段算，再逐区相加：
     * ```
     * 遗物格   = 6 S × 该区剩余遗物格数                        ← 实测硬值，不摊
     * 其余节点 = (该区供给 − 6×遗物格总数) × (剩余权重/总权重)   ← 事件/商店/战斗按比例
     * ```
     * 于是：
     *   · 刚进区（一个没走）⇒ 两段相加 **正好等于** [AREA_SUPPLY] 的实测值（口径不漂，单测钉死）
     *   · 清掉一个遗物格 ⇒ 该区 **精确** 少 6 S（不是按节点数摊成小数）
     *   · 该区没有非遗物节点（退化图）⇒ 只剩遗物那段，每颗仍算 6 S
     *   · 地图没读到 / 拿到的不是这批节点（没有 fromArea 及之后的区块）⇒ **退回查表**，不猜
     *
     * @param panels 整张地图的节点（`labMap().panels`，含 `area`/`blockType`/`isVisited`）
     */
    fun supplyNow(panels: List<JSONObject>, fromArea: Int): Supply {
        val from = fromArea.coerceIn(1, 6)
        if (from >= 6) return Supply(0.0, 0.0)
        // 每区：遗物格总数/剩余数、非遗物权重总数/剩余数
        val relicTot = HashMap<Int, Double>()
        val relicLeft = HashMap<Int, Double>()
        val otherTot = HashMap<Int, Double>()
        val otherLeft = HashMap<Int, Double>()
        for (p in panels) {
            val a = (p.opt("area") as? Number)?.toInt() ?: continue
            if (a < from || a > 5) continue
            val bt = (p.opt("blockType") as? Number)?.toInt()
            val done = isVisited(p)
            if (bt == 6) {
                relicTot[a] = (relicTot[a] ?: 0.0) + RELIC_NODE_S
                if (!done) relicLeft[a] = (relicLeft[a] ?: 0.0) + RELIC_NODE_S
            } else {
                val w = nodeWeight(bt)
                if (w <= 0.0) continue
                otherTot[a] = (otherTot[a] ?: 0.0) + w
                if (!done) otherLeft[a] = (otherLeft[a] ?: 0.0) + w
            }
        }
        var exp = 0.0
        var max = 0.0
        var got = false
        for (a in from..5) {
            val sup = AREA_SUPPLY[a] ?: continue
            val rTot = relicTot[a] ?: 0.0
            val oTot = otherTot[a] ?: 0.0
            if (rTot <= 0.0 && oTot <= 0.0) continue
            got = true
            exp += areaLeft(sup.exp, rTot, relicLeft[a] ?: 0.0, oTot, otherLeft[a] ?: 0.0)
            max += areaLeft(sup.max, rTot, relicLeft[a] ?: 0.0, oTot, otherLeft[a] ?: 0.0)
        }
        return if (got) Supply(exp, max) else supplyOf(from)
    }

    /** 一区剩余供给：遗物段精确 + 其余段按权重摊（[supV] 用期望或上限那一份） */
    private fun areaLeft(supV: Double, rTot: Double, rLeft: Double, oTot: Double, oLeft: Double): Double {
        val relic = if (rTot > 0.0) rLeft else 0.0
        // 遗物吃掉之后剩给事件/商店/战斗的那部分；遗物比整区还多时按 0 处理（夹具/异常图）
        val rest = (supV - rTot).coerceAtLeast(0.0)
        val other = if (oTot > 0.0) rest * (oLeft / oTot).coerceIn(0.0, 1.0) else 0.0
        return relic + other
    }

    /** 该区还剩多少个遗物格（RELIC=6，日志/面板用来解释 Δ 是怎么来的） */
    fun relicsLeft(panels: List<JSONObject>, fromArea: Int): Int {
        val from = fromArea.coerceIn(1, 6)
        return panels.count { p ->
            val a = (p.opt("area") as? Number)?.toInt() ?: return@count false
            a >= from && a <= 5 &&
                (p.opt("blockType") as? Number)?.toInt() == 6 && !isVisited(p)
        }
    }

    // ── 判定 ─────────────────────────────────────────────────────────────────

    enum class Verdict(val cn: String) {
        /** 按期望供给就够 —— 继续 */
        OK("可继续"),

        /** 期望不够、乐观才够 —— 后面每一步都不能走差 */
        RISK("偏紧"),

        /** 乐观也不够 —— 建议重开 */
        DEAD("建议重开"),
    }

    /**
     * 一次判定的全部中间量（面板原样显示，不二次加工；[summary] 是给日志的一行字）。
     */
    data class Judge(
        val target: Int,
        val area: Int,
        val units: Int,
        val relics: Int,
        /** 当前 S = 角色 + 2×遗物 */
        val sNow: Int,
        val deltaExp: Double,
        val deltaMax: Double,
        /** 目标分需要的 S（小数） */
        val needS: Double,
        /** 预期终局结算分（用期望 Δ） */
        val finalExp: Int,
        /** 乐观终局结算分（用上限 Δ） */
        val finalBest: Int,
        /** P（分）：目标 − 预期终局；≤ 0 = 达标 */
        val pExp: Int,
        /** P（分）：目标 − 乐观终局 */
        val pBest: Int,
        val verdict: Verdict,
    ) {
        val pass: Boolean get() = pExp <= 0

        /** 日志一行（Step3 接检查点时直接写这行） */
        val summary: String
            get() = "积分自检 区=$area 角色=$units 遗物=$relics S=$sNow " +
                "Δ=${fmt1(deltaExp)}~${fmt1(deltaMax)} 需S=${fmt1(needS)} " +
                "目标=${fmtInt(target)} 终局≈${fmtInt(finalExp)} " +
                "P=${if (pExp > 0) "+" else ""}${fmtInt(pExp)} → ${verdict.cn}"
    }

    /**
     * 判一局。
     *
     * @param area 当前在第几区（1~5；6 = 已打完）
     * @param units 当前角色数
     * @param relics 当前遗物件数（**列表条数**）
     * @param target 目标分（[TARGETS] 之一）
     * @param diff 难度 1~5（用哪个倍率）
     * @param deltaExp 剩余供给期望（默认按 [area] 查表）
     * @param deltaMax 剩余供给上限（默认按 [area] 查表；Step3 可传现算值）
     */
    fun judge(
        area: Int,
        units: Int,
        relics: Int,
        target: Int = TARGET_DEFAULT,
        diff: Int = 5,
        deltaExp: Double = supplyOf(area).exp,
        deltaMax: Double = supplyOf(area).max,
    ): Judge {
        // 手改滑块时两个值可能被拖反，这里不纠正方向、只按大小归位（乐观恒 ≥ 期望）
        val dExp = minOf(deltaExp, deltaMax)
        val dMax = maxOf(deltaExp, deltaMax)
        val mult = multiplier(diff)
        val sNow = s(units, relics)
        val finalExp = settleOfS(mult, sNow + dExp)
        val finalBest = settleOfS(mult, sNow + dMax)
        val pExp = target - finalExp
        val pBest = target - finalBest
        val verdict = when {
            pExp <= 0 -> Verdict.OK
            pBest <= 0 -> Verdict.RISK
            else -> Verdict.DEAD
        }
        return Judge(
            target = target,
            area = area,
            units = units,
            relics = relics,
            sNow = sNow,
            deltaExp = dExp,
            deltaMax = dMax,
            needS = needS(target, diff),
            finalExp = finalExp,
            finalBest = finalBest,
            pExp = pExp,
            pBest = pBest,
            verdict = verdict,
        )
    }

    /** 三个目标各判一次（面板那张小表就是它） */
    fun judgeAll(
        area: Int,
        units: Int,
        relics: Int,
        diff: Int = 5,
        deltaExp: Double = supplyOf(area).exp,
        deltaMax: Double = supplyOf(area).max,
    ): List<Judge> = TARGETS.map { judge(area, units, relics, it, diff, deltaExp, deltaMax) }

    /** 千分位整数（固定 Locale.ROOT，日志在任何语言环境下都是 `52,000`） */
    private fun fmtInt(n: Int): String = "%,d".format(java.util.Locale.ROOT, n)

    /** 整数 / 一位小数 的展示（不引 java.text；固定 Locale.ROOT，日志在哪种语言环境下都一样） */
    private fun fmt1(v: Double): String {
        val r = (v * 10).roundToInt() / 10.0
        return if (abs(r - r.toInt()) < 1e-9) r.toInt().toString()
        else "%.1f".format(java.util.Locale.ROOT, r)
    }
}
