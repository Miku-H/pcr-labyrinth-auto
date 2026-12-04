package com.lmj.labyrinthauto

import com.lmj.labyrinthauto.logic.LogicRule
import com.lmj.labyrinthauto.logic.ScorePoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Step4：逻辑模式里的「积分 P」变量（2026-12-04）。
 *
 * 口径继承 [ScorePoint]：`P = 目标 − 预期终局`，两套 Δ 出两个数（期望 / 乐观上限）。
 * 这里只钉三件事：
 *  1. 条件真的按 P 判（两套口径各判各的）；
 *  2. **读不到局面（Ctx.judge = null）时，带 P 的原子一律不成立** —— 不知道分数就不许动手；
 *  3. 存档编解码能往返（老规则照旧读，新变量不丢）。
 */
class LogicPointTest {

    private val noEvents = emptyList<LogicRule.EventFact>()

    /** 进 4 区、35 角色 / 15 遗物（S=65）：51,000 → P=+200（期望不够、乐观够）；52,000 → 两套都 >0 */
    private val risk = ScorePoint.judge(4, 35, 15, 51_000, 5, 37.0, 40.0)
    private val dead = ScorePoint.judge(4, 35, 15, 52_000, 5, 37.0, 40.0)
    private val pass = ScorePoint.judge(2, 35, 15, 51_000, 5, 84.0, 96.0)

    private fun engine(v: LogicRule.Variable, op: LogicRule.Op, n: Int) = LogicRule.Engine(
        listOf(LogicRule.Rule(a = LogicRule.Atom.CompareAtom(v, op, n), act = LogicRule.Act.Retreat)),
    )

    // ── 前提：这组数确实是"偏紧"与"必死" ──
    @Test
    fun `测试用的局面本身符合预期档位`() {
        assertEquals(ScorePoint.Verdict.RISK, risk.verdict)
        assertTrue("期望 P 应该 > 0", risk.pExp > 0)
        assertTrue("乐观 P 应该 <= 0", risk.pBest <= 0)
        assertEquals(ScorePoint.Verdict.DEAD, dead.verdict)
        assertTrue("必死时两套都 > 0", dead.pExp > 0 && dead.pBest > 0)
        assertEquals(ScorePoint.Verdict.OK, pass.verdict)
    }

    // ── 期望口径 ──
    @Test
    fun `积分P按期望Δ判：偏紧就会命中`() {
        val e = engine(LogicRule.Variable.Points, LogicRule.Op.GT, 0)
        assertEquals(1, e.fire(LogicRule.Ctx(4, noEvents, judge = risk)).size)
        assertTrue("够分的局面不命中", e.fire(LogicRule.Ctx(2, noEvents, judge = pass)).isEmpty())
    }

    // 注意：Kotlin 的反引号函数名不允许出现 < >（JVM 方法名限制），所以这里用文字描述
    @Test
    fun `积分P 小于等于 0 表示够分`() {
        val e = engine(LogicRule.Variable.Points, LogicRule.Op.LE, 0)
        assertEquals(1, e.fire(LogicRule.Ctx(2, noEvents, judge = pass)).size)
        assertTrue(e.fire(LogicRule.Ctx(4, noEvents, judge = risk)).isEmpty())
    }

    // ── 上限口径 ──
    @Test
    fun `积分P上限只在乐观也不够时才命中`() {
        val e = engine(LogicRule.Variable.PointsBest, LogicRule.Op.GT, 0)
        assertTrue("偏紧时乐观 P 还 <=0 ⇒ 不该撤", e.fire(LogicRule.Ctx(4, noEvents, judge = risk)).isEmpty())
        assertEquals("必死时才命中", 1, e.fire(LogicRule.Ctx(4, noEvents, judge = dead)).size)
    }

    @Test
    fun `两个口径可以组合成一条规则`() {
        // 如果 积分P(上限) > 0 且 当前层数 >= 4 → 撤退
        val e = LogicRule.Engine(
            listOf(
                LogicRule.Rule(
                    a = LogicRule.Atom.CompareAtom(LogicRule.Variable.PointsBest, LogicRule.Op.GT, 0),
                    b = LogicRule.Atom.CompareAtom(LogicRule.Variable.Area, LogicRule.Op.GE, 4),
                    act = LogicRule.Act.Retreat,
                ),
            ),
        )
        assertEquals(1, e.fire(LogicRule.Ctx(4, noEvents, judge = dead)).size)
        assertTrue("层数不够不命中", e.fire(LogicRule.Ctx(3, noEvents, judge = dead)).isEmpty())
    }

    // ── 没有局面 ──
    @Test
    fun `读不到局面时积分P恒不成立`() {
        for (op in LogicRule.Op.entries) {
            for (n in listOf(-9999, 0, 9999)) {
                for (v in listOf(LogicRule.Variable.Points, LogicRule.Variable.PointsBest)) {
                    assertTrue(
                        "judge=null 时 $v $op $n 不该成立",
                        engine(v, op, n).fire(LogicRule.Ctx(4, noEvents)).isEmpty(),
                    )
                }
            }
        }
    }

    @Test
    fun `没有积分规则时不用去读局面`() {
        val areaOnly = LogicRule.Engine(
            listOf(LogicRule.Rule(a = LogicRule.Atom.CompareAtom(LogicRule.Variable.Area, LogicRule.Op.GE, 1))),
        )
        assertFalse(areaOnly.usesPoints)

        val withPoints = LogicRule.Engine(
            listOf(
                LogicRule.Rule(
                    a = LogicRule.Atom.CompareAtom(LogicRule.Variable.Area, LogicRule.Op.GE, 4),
                    b = LogicRule.Atom.CompareAtom(LogicRule.Variable.Points, LogicRule.Op.GT, 0),
                ),
            ),
        )
        assertTrue("第二条件里写了也算", withPoints.usesPoints)

        val inSecond = LogicRule.Engine(
            listOf(LogicRule.Rule(a = LogicRule.Atom.CompareAtom(LogicRule.Variable.PointsBest, LogicRule.Op.GT, 0))),
        )
        assertTrue(inSecond.usesPoints)

        assertFalse(LogicRule.Engine(emptyList()).usesPoints)
    }

    // ── 存档/文字 ──
    @Test
    fun `编解码往返保留积分P两种口径`() {
        val rules = listOf(
            LogicRule.Rule(
                a = LogicRule.Atom.CompareAtom(LogicRule.Variable.Points, LogicRule.Op.GT, 0),
                act = LogicRule.Act.Retreat,
            ),
            LogicRule.Rule(
                a = LogicRule.Atom.CompareAtom(LogicRule.Variable.PointsBest, LogicRule.Op.GT, 1200),
                act = LogicRule.Act.Retreat,
            ),
            // 老规则（层数 / 标记）混在里面，读回来不能串
            LogicRule.Rule(a = LogicRule.Atom.CompareAtom(LogicRule.Variable.Area, LogicRule.Op.GE, 4)),
            LogicRule.Rule(a = LogicRule.Atom.CompareAtom(LogicRule.Variable.Tok(2), LogicRule.Op.EQ, 1)),
        )
        val back = LogicRule.decode(LogicRule.encode(rules))
        assertEquals(rules, back)
    }

    @Test
    fun `规则文字能读出积分P`() {
        val r = LogicRule.Rule(a = LogicRule.Atom.CompareAtom(LogicRule.Variable.Points, LogicRule.Op.GT, 0))
        assertEquals("如果 积分P > 0 → 撤退", LogicRule.ruleText(r))

        val r2 = LogicRule.Rule(a = LogicRule.Atom.CompareAtom(LogicRule.Variable.PointsBest, LogicRule.Op.GT, 0))
        assertEquals("如果 积分P(上限) > 0 → 撤退", LogicRule.ruleText(r2))
    }
}
