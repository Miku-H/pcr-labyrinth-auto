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

    // ── Step3：从整图现算 Δ ────────────────────────────────────────────────

    /** 一颗节点：类型 + 区 + 是否走过 */
    private fun node(area: Int, type: Int, visited: Boolean = false) = org.json.JSONObject()
        .put("area", area).put("blockType", type).put("isVisited", if (visited) 1 else 0)

    /** 每区「1 个遗物格 + 1 个普通战」的合成图（够让两段都非空） */
    private fun map1() = (1..5).flatMap { listOf(node(it, 6), node(it, 2)) }

    /**
     * **一致性**：整张图一个节点没走时，现算值必须等于「进区查表」的实测值 —— 否则摊法就是在自欺。
     * 遗物段是实打实的 6 S/格，其余段按 `(该区供给 − 6×遗物格数)` 反解，所以进区那一刻必然对得上。
     */
    @Test
    fun `现算供给在进区那一刻等于查表`() {
        for (a in 1..5) {
            val s = ScorePoint.supplyNow(map1(), a)
            assertEquals("进 $a 区期望", ScorePoint.supplyOf(a).exp, s.exp, 1e-9)
            assertEquals("进 $a 区上限", ScorePoint.supplyOf(a).max, s.max, 1e-9)
        }
    }

    /** 走掉一颗遗物格 ⇒ 该区**精确**少 6 S（不是按节点数摊成小数） */
    @Test
    fun `清掉一个遗物格少6S`() {
        val full = ScorePoint.supplyNow(map1(), 3).exp          // 71（进 3 区的查表值）
        // 3 区那颗遗物格已走：3 区 = 28（只剩普通战那段）+ 4 区 12 + 5 区 25
        val m2 = listOf(
            node(3, 6, visited = true), node(3, 2),
            node(4, 6), node(4, 2), node(5, 6), node(5, 2),
        )
        val s = ScorePoint.supplyNow(m2, 3).exp
        assertEquals(28.0 + 12.0 + 25.0, s, 1e-9)
        assertEquals(6.0, full - s, 1e-9)
    }

    /** 一区全清完 ⇒ 该区贡献 0，Δ 正好等于「进下一区」的查表值 */
    @Test
    fun `清完一个区等于进下一区`() {
        val map = map1().map {
            if ((it.opt("area") as Number).toInt() == 3) node(3, it.opt("blockType") as Int, visited = true) else it
        }
        val s = ScorePoint.supplyNow(map, 3)
        assertEquals(ScorePoint.supplyOf(4).exp, s.exp, 1e-9)
        assertEquals(ScorePoint.supplyOf(4).max, s.max, 1e-9)
    }

    /** 退化图（该区只有遗物格）⇒ 每颗仍按 6 S 算，不会因为"没有别的东西可摊"变成 0 */
    @Test
    fun `只有遗物格的区按每颗6S算`() {
        val map = listOf(node(3, 6), node(3, 6, visited = true))
        val s = ScorePoint.supplyNow(map, 3)
        assertEquals(6.0, s.exp, 1e-9)
        assertEquals(6.0, s.max, 1e-9)
    }

    /** 地图没读到（空）⇒ 退回查表，不猜 0 */
    @Test
    fun `地图为空时退回查表`() {
        assertEquals(ScorePoint.supplyOf(3).exp, ScorePoint.supplyNow(emptyList(), 3).exp, 1e-9)
    }

    /** 图里只有更早的区（比如刚进 4 区但地图还是 3 区那份）⇒ 也退回查表 */
    @Test
    fun `图里没有当前区及之后时退回查表`() {
        val map = listOf(node(1, 6), node(2, 6))
        assertEquals(ScorePoint.supplyOf(4).exp, ScorePoint.supplyNow(map, 4).exp, 1e-9)
    }

    /** 已打完（6 区）⇒ 0 */
    @Test
    fun `打完没有剩余供给`() {
        val s = ScorePoint.supplyNow(listOf(node(5, 6)), 6)
        assertEquals(0.0, s.exp, 1e-9)
        assertEquals(0.0, s.max, 1e-9)
    }

    /** 剩余遗物格数：只数「当前区及之后 + 类型 6 + 没走过」 */
    @Test
    fun `剩余遗物格只数当前区之后的未访问节点`() {
        val map = listOf(
            node(2, 6),                       // 更早的区，不算
            node(3, 6),                       // 算
            node(3, 6, visited = true),       // 走过，不算
            node(4, 5),                       // 事件，不算
            node(4, 6),                       // 算
            node(5, 6),                       // 算
        )
        assertEquals(3, ScorePoint.relicsLeft(map, 3))
        assertEquals(2, ScorePoint.relicsLeft(map, 4))
        assertEquals(0, ScorePoint.relicsLeft(map, 6))
    }
}
