package com.lmj.labyrinthauto

import com.lmj.labyrinthauto.logic.ScorePoint
import com.lmj.labyrinthauto.reroll.RerollSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 积分（P）判定内核（2026-12-04 用户：Step2 —— 判定内核 + 自检面板）。
 *
 * 钉死三件事：
 *  ① 结算分 → S 的换算与三个目标的反解（51,000/52,000/53,000 → S=103/108/113）；
 *  ② 三档结论的边界（P≤0 达标 / 期望不够但上限够 = 偏紧 / 上限也不够 = 建议重开）；
 *  ③ 难度倍率与 [RerollSettings] 同步（内核抄了一份 5 个数，不能各走各的）。
 *
 * 基准数字来自实测：进 3 区 S 恒 = 32（9/9 局），3 区剩余供给 71~79 S。
 */
class ScorePointTest {

    @Test
    fun `结算页校准：51 角色 25 遗物`() {
        assertEquals(101, ScorePoint.s(51, 25))
        assertEquals(25_300, ScorePoint.baseOf(51, 25))
        assertEquals(50_600, ScorePoint.settleOf(5, 51, 25))
        // 同一套数走 reroll 层的历史实现，必须逐分一致
        assertEquals(RerollSettings.scoreBaseOf(51, 25), ScorePoint.baseOf(51, 25))
    }

    @Test
    fun `三个目标反解成 S：103 ／ 108 ／ 113`() {
        assertEquals(103.0, ScorePoint.needS(51_000, 5), 1e-9)
        assertEquals(108.0, ScorePoint.needS(52_000, 5), 1e-9)
        assertEquals(113.0, ScorePoint.needS(53_000, 5), 1e-9)
    }

    @Test
    fun `刚好卡在 51000 的 S 就是 103`() {
        assertEquals(51_000, ScorePoint.settleOfS(2f, 103.0))
        assertEquals(51_800, ScorePoint.settleOfS(2f, 107.0)) // 107 还差 1 S
        assertEquals(52_000, ScorePoint.settleOfS(2f, 108.0))
    }

    @Test
    fun `难度倍率与 RerollSettings 同值`() {
        for (d in 1..5) {
            assertEquals(RerollSettings.diffMultiplier(d), ScorePoint.multiplier(d), 1e-6f)
            assertEquals(
                RerollSettings.scoreThreshold(d, RerollSettings.scoreBaseOf(51, 25)),
                ScorePoint.settleOf(d, 51, 25),
            )
        }
    }

    @Test
    fun `进 3 区 S=32：期望正好 51000（达标）、52000 偏紧、53000 建议重开`() {
        val ok = ScorePoint.judge(3, 32, 0, 51_000)
        assertEquals(51_000, ok.finalExp)
        assertEquals(52_600, ok.finalBest)
        assertEquals(0, ok.pExp)
        assertTrue(ok.pass)
        assertEquals(ScorePoint.Verdict.OK, ok.verdict)

        val risk = ScorePoint.judge(3, 32, 0, 52_000)
        assertEquals(1_000, risk.pExp)   // 期望差 1,000
        assertEquals(-600, risk.pBest)   // 上限反而够
        assertEquals(ScorePoint.Verdict.RISK, risk.verdict)

        val dead = ScorePoint.judge(3, 32, 0, 53_000)
        assertEquals(2_000, dead.pExp)
        assertEquals(400, dead.pBest)    // 上限也差 400 ⇒ 这局不可能
        assertEquals(ScorePoint.Verdict.DEAD, dead.verdict)
    }

    @Test
    fun `进 4 区 35 角色 15 遗物：51000 偏紧、52000 已死`() {
        val j51 = ScorePoint.judge(4, 35, 15, 51_000)
        assertEquals(65, j51.sNow)
        assertEquals(50_800, j51.finalExp)   // 65 + 37 = 102 S
        assertEquals(51_400, j51.finalBest)  // 65 + 40 = 105 S
        assertEquals(200, j51.pExp)
        assertEquals(-400, j51.pBest)
        assertEquals(ScorePoint.Verdict.RISK, j51.verdict)

        val j52 = ScorePoint.judge(4, 35, 15, 52_000)
        assertEquals(1_200, j52.pExp)
        assertEquals(600, j52.pBest)
        assertEquals(ScorePoint.Verdict.DEAD, j52.verdict)
    }

    @Test
    fun `Δ 拖反了按大小归位，不影响结论`() {
        val j = ScorePoint.judge(4, 35, 15, 51_000, deltaExp = 40.0, deltaMax = 37.0)
        assertEquals(37.0, j.deltaExp, 1e-9)
        assertEquals(40.0, j.deltaMax, 1e-9)
        assertEquals(ScorePoint.Verdict.RISK, j.verdict)
    }

    @Test
    fun `区号越界取最近的一头`() {
        assertEquals(ScorePoint.supplyOf(1), ScorePoint.supplyOf(0))
        assertEquals(ScorePoint.Supply(0.0, 0.0), ScorePoint.supplyOf(9))
        assertEquals(ScorePoint.Supply(37.0, 40.0), ScorePoint.supplyOf(4))
    }

    @Test
    fun `三档一次判完，目标顺序固定`() {
        val all = ScorePoint.judgeAll(3, 32, 0)
        assertEquals(listOf(51_000, 52_000, 53_000), all.map { it.target })
        assertEquals(
            listOf(ScorePoint.Verdict.OK, ScorePoint.Verdict.RISK, ScorePoint.Verdict.DEAD),
            all.map { it.verdict },
        )
    }

    @Test
    fun `日志一行带齐复盘要的字段`() {
        val s = ScorePoint.judge(4, 35, 15, 52_000).summary
        assertTrue(s.contains("区=4"))
        assertTrue(s.contains("S=65"))
        assertTrue(s.contains("需S=108"))
        assertTrue(s.contains("建议重开"))
    }
}
