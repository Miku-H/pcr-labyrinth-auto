package com.lmj.labyrinthauto.logic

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
 * [SUPPLY] 是 10 局实测的**进区 → 终局**增量（`区间供给_实测10局.csv`，检查点取该区首个事件前值），
 * 结构性依据：进 3 区 S 恒 = 32（9/9 局）、遗物节点恒给 3 件 = 6 S（2611 次）、地图固定 53 节点。
 * **只按"进第几区"给**，不看剩余节点 —— 剩余节点数要等 Step3 接进 `MazeLoop` 的地图状态才能现算，
 * 那时再给 [judge] 传精确的 `deltaExp/deltaMax` 即可（这两个参数本来就是留的注入口）。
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

    private val SUPPLY: Map<Int, Supply> = mapOf(
        1 to Supply(104.0, 120.0),
        2 to Supply(84.0, 96.0),
        3 to Supply(71.0, 79.0),
        4 to Supply(37.0, 40.0),
        5 to Supply(25.0, 28.0),
        6 to Supply(0.0, 0.0),
    )

    /** 进 [area] 区时，从这一刻到终局还能涨多少 S（区号超范围按最近的一头取） */
    fun supplyOf(area: Int): Supply = SUPPLY[area.coerceIn(1, 6)] ?: Supply(0.0, 0.0)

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
