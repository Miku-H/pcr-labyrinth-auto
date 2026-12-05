package com.lmj.labyrinthauto

import com.lmj.labyrinthauto.logic.LogicRule
import com.lmj.labyrinthauto.reroll.RerollSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 凹分模式的两个纯计算（2026-11-01 用户需求）：基础分公式 + 难度倍率换算。
 *
 * 基准来自 5 层结算页截图：51 角色 + 25 遗物，难度 5，总分 50,600，明细
 * 踏破 5600 / 角色 5100 / 遗物 5000 / 普通 600 / 极难 6000 / 首领 3000。
 */
class ScoreChaseTest {

    @Test
    fun `结算页校准：51 角色 25 遗物 → 基础分 25300`() {
        assertEquals(25_300, RerollSettings.scoreBaseOf(51, 25))
    }

    @Test
    fun `难度 5 的 2_0 倍率 → 与截图总分 50600 一致`() {
        val base = RerollSettings.scoreBaseOf(51, 25)
        assertEquals(50_600, RerollSettings.scoreThreshold(5, base))
    }

    @Test
    fun `不同难度的倍率换算不丢一分`() {
        // 1.4f/1.7f 是二进制近似值，直接 toInt() 会少 1 —— 这里钉死四舍五入
        assertEquals(23_000, RerollSettings.scoreThreshold(1, 23_000))
        assertEquals(27_600, RerollSettings.scoreThreshold(2, 23_000))
        assertEquals(32_200, RerollSettings.scoreThreshold(3, 23_000))
        assertEquals(39_100, RerollSettings.scoreThreshold(4, 23_000))
        assertEquals(54_000, RerollSettings.scoreThreshold(5, 27_000))
    }

    @Test
    fun `空局的最低基础分`() {
        // 一个角色都没有也有固定分（踏破 + 三个 Boss）
        assertEquals(15_200, RerollSettings.scoreBaseOf(0, 0))
    }

    @Test
    fun `EX敌人条件：预览页命中撤退，节点结束不命中`() {
        val rule = LogicRule.Rule(
            a = LogicRule.Atom.ExEnemyAtom(listOf(304404, 304809)),   // 岛鲸 / 幽灵领主
            act = LogicRule.Act.Retreat,
        )
        val eng = LogicRule.Engine(listOf(rule))
        // 节点结束（exEnemy=0）：EX 条件恒不成立
        assertTrue(eng.fire(LogicRule.Ctx(3, emptyList(), 0)).isEmpty())
        // 预览页命中其中一个敌人 ⇒ 撤退
        val hit = eng.fire(LogicRule.Ctx(3, emptyList(), 304404))
        assertEquals(1, hit.size)
        assertTrue(hit[0].act is LogicRule.Act.Retreat)
        // 别的敌人不命中
        assertTrue(eng.fire(LogicRule.Ctx(3, emptyList(), 999999)).isEmpty())
    }

    @Test
    fun `EX敌人条件：编解码往返`() {
        val rules = listOf(
            LogicRule.Rule(a = LogicRule.Atom.ExEnemyAtom(listOf(304404, 310707))),
        )
        val raw = LogicRule.encode(rules)
        val back = LogicRule.decode(raw)
        assertEquals(1, back.size)
        assertTrue(back[0].a is LogicRule.Atom.ExEnemyAtom)
        assertEquals(listOf(304404, 310707), (back[0].a as LogicRule.Atom.ExEnemyAtom).exIds)
    }

    // ── ★2026-12-05：3 层提前判的 S 口径 ─────────────────────────────────────
    //   S = 角色数 + 2×遗物数；与基础分是同一个量的两种写法：基础分 = 15200 + 100×S。

    @Test
    fun `S 与基础分是同一个量：108 ↔ 26000`() {
        assertEquals(26_000, RerollSettings.baseScoreOfS(108))
        assertEquals(25_300, RerollSettings.baseScoreOfS(101))   // 51 角色 + 25 遗物
        assertEquals(15_200, RerollSettings.baseScoreOfS(0))
    }

    @Test
    fun `3 层阈值默认 70，折算终局约 107`() {
        // ★108 是 5 层的目标，3 层根本到不了（实测 10 局：进 4 区 S 中位只有 66）
        assertEquals(70, RerollSettings.SCORE_CHASE_S_DEFAULT)
        // 「3 层 → 终局」中位增量 37 ⇒ 3 层 70 折算终局 107（52k 档要 108，差一点点）
        assertEquals(107, RerollSettings.SCORE_CHASE_S_DEFAULT + RerollSettings.SCORE_CHASE_S_REMAIN)
        // 范围必须装得下实测波动（50~70），且不能把 108 这种 5 层目标混进来
        assertTrue(RerollSettings.SCORE_CHASE_S_MIN <= 50)
        assertTrue(RerollSettings.SCORE_CHASE_S_MAX >= 70)
    }

    @Test
    fun `S 与 5 层结算分仍是同一套换算`() {
        // 103/108/113 ↔ 51k/52k/53k（难度 5 倍率 2.0）—— 5 层检查点用的还是这套
        assertEquals(52_000, RerollSettings.scoreThreshold(5, RerollSettings.baseScoreOfS(108)))
    }

    @Test
    fun `当前S 变量：低于阈值命中撤退`() {
        val rule = LogicRule.Rule(
            a = LogicRule.Atom.CompareAtom(LogicRule.Variable.S, LogicRule.Op.LT, 70),
            act = LogicRule.Act.Retreat,
        )
        val eng = LogicRule.Engine(listOf(rule))
        // 真机实测值（2026-12-05 15:50 那局 3 层商店后：26 角色 + 14 遗物）
        val hit = eng.fire(LogicRule.Ctx(3, emptyList(), s = 54))
        assertEquals(1, hit.size)
        assertTrue(hit[0].act is LogicRule.Act.Retreat)
        // 正好等于阈值 ⇒ 够分，不命中
        assertTrue(eng.fire(LogicRule.Ctx(3, emptyList(), s = 70)).isEmpty())
        // 实测中位 66（3 层）仍低于 70 ⇒ 应当命中
        assertFalse(eng.fire(LogicRule.Ctx(3, emptyList(), s = 66)).isEmpty())
        assertTrue(eng.fire(LogicRule.Ctx(3, emptyList(), s = 80)).isEmpty())
    }

    @Test
    fun `当前S 变量：本局还没算过时一律不成立`() {
        val rule = LogicRule.Rule(
            a = LogicRule.Atom.CompareAtom(LogicRule.Variable.S, LogicRule.Op.LT, 70),
        )
        val eng = LogicRule.Engine(listOf(rule))
        // s = null（没到 3 层商店）⇒ 不猜、不乱撤
        assertTrue(eng.fire(LogicRule.Ctx(2, emptyList(), s = null)).isEmpty())
    }

    @Test
    fun `当前S 变量：编解码往返`() {
        val rules = listOf(
            LogicRule.Rule(
                a = LogicRule.Atom.CompareAtom(LogicRule.Variable.S, LogicRule.Op.LT, 70),
                combine = LogicRule.Combine.AND,
                b = LogicRule.Atom.CompareAtom(LogicRule.Variable.Area, LogicRule.Op.GE, 3),
                act = LogicRule.Act.RunEnd,
            ),
        )
        val back = LogicRule.decode(LogicRule.encode(rules))
        assertEquals(1, back.size)
        val a = back[0].a as LogicRule.Atom.CompareAtom
        assertTrue(a.v is LogicRule.Variable.S)
        assertEquals(LogicRule.Op.LT, a.op)
        assertEquals(70, a.n)
        assertTrue(back[0].act is LogicRule.Act.RunEnd)
        // 文案要能认出来
        assertEquals("当前S < 70", LogicRule.atomText(back[0].a))
    }

    @Test
    fun `当前S 不触发读局面（usesPoints 仍只认积分P）`() {
        val e = LogicRule.Engine(
            listOf(LogicRule.Rule(a = LogicRule.Atom.CompareAtom(LogicRule.Variable.S, LogicRule.Op.LT, 70))),
        )
        // S 走的是凹分检测那一次读到的缓存值 ⇒ 不需要额外读角色/遗物
        assertFalse(e.usesPoints)
    }
}
