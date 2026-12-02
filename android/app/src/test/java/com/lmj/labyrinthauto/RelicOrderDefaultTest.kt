package com.lmj.labyrinthauto

import com.lmj.labyrinthauto.data.RelicTables
import com.lmj.labyrinthauto.logic.relic.RelicLayout
import com.lmj.labyrinthauto.logic.relic.RelicOrder
import com.lmj.labyrinthauto.logic.relic.RelicPick
import com.lmj.labyrinthauto.logic.relic.RelicRules
import com.lmj.labyrinthauto.logic.relic.RelicRules.Atom
import com.lmj.labyrinthauto.logic.relic.RelicRules.Cond
import com.lmj.labyrinthauto.logic.relic.RelicRules.Op
import com.lmj.labyrinthauto.logic.relic.RelicRules.Rule
import com.lmj.labyrinthauto.logic.relic.RelicValue
import com.lmj.labyrinthauto.logic.relic.RelicRules.Scope
import com.lmj.labyrinthauto.logic.relic.RelicRules.Slot
import com.lmj.labyrinthauto.logic.relic.RelicRules.Target
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 「多级表」引擎（[RelicOrder]）的**默认预设**必须复现旧的写死规则（[RelicPick.rankSameStar]）。
 *
 * 对拍口径：**旧实现给出严格先后（非并列）的任意一对卡，新引擎必须给同向结论**。
 * 旧代码里 加速/削弱/强化 这 15 个系列没有小类序（一律 `sub = 0`）⇒ 那部分在旧实现里是并列，
 * 这里只查"旧实现能分出来的"，所以并列变成固定先后不会被判成回归。
 */
class RelicOrderDefaultTest {

    private val root = findRepoRoot()
    private val tables: RelicTables = RelicTables.load { name ->
        File(root, "android/app/src/main/assets/$name").readText()
    }

    /** 旧实现（规则写死在 [RelicPick.rankSameStar] 里） */
    private val legacy = RelicPick(tables)

    /** 新引擎（旧写死规则的对拍基线） */
    private val order = RelicOrder(RelicRules.DEFAULT)

    /** 旧基线的树状形态：编辑类用例拿它验"表的形状"，与出厂默认解耦 */
    private val legacyLayout = RelicLayout.fromRules(RelicRules.DEFAULT)

    /** 75 件正常遗物：`[1-3][1-5]00[1-5]` */
    private val normalIds: List<Int> = (1..3).flatMap { star ->
        (1..5).flatMap { color -> (1..5).map { family -> star * 10000 + color * 1000 + family } }
    }

    // ────────────────────────── ① 默认表覆盖 ──────────────────────────

    @Test
    fun defaultCoversEveryCellExactlyOnce() {
        assertEquals("固有顺序应恰好 25 行", 25, RelicRules.DEFAULT.star.size)

        val hit = HashMap<Triple<Int, Int, Int>, Int>()
        for (slot in RelicRules.DEFAULT.star) {
            for (t in slot.targets) {
                val families: List<Int> = if (t.family == null) (1..5).toList() else listOf(t.family!!)
                for (f in families) for (s in 1..3) {
                    val key = Triple(s, t.color, f)
                    hit[key] = (hit[key] ?: 0) + 1
                }
            }
        }
        assertEquals("应覆盖 75 个格子", 75, hit.size)
        assertTrue("每个格子必须恰好出现一次", hit.values.all { it == 1 })
    }

    // ────────────────────────── ② 与旧实现不矛盾 ──────────────────────────

    @Test
    fun defaultNeverContradictsLegacy() {
        val contexts = contexts()
        assertEquals("上下文组数", 4 * 3 * 2 * 2 * 2 * 2 * 2, contexts.size)

        for (c in contexts) {
            val old = normalIds.map { id -> legacyKey(id, c) }
            val new = normalIds.map { id -> order.rankOf(id, c) }

            for (i in normalIds.indices) for (j in i + 1 until normalIds.size) {
                val lc = cmp(old[i], old[j])
                if (lc >= 0) continue                    // 旧实现并列/更差 ⇒ 不约束
                val nc = order.compare(new[i], new[j])
                val msg = "旧实现认为 ${normalIds[i]} 优于 ${normalIds[j]}，" +
                    "新引擎结论相反（$c ｜ old=${old[i].toList()} vs ${old[j].toList()} " +
                    "｜ new=${new[i]} vs ${new[j]}）"
                assertTrue(msg, nc < 0)
            }
        }
    }

    /**
     * 商店口径（同星级桶内、无星）也不能和旧实现打对台。
     * 旧实现本来就是"同星级内"的规则，所以这里按星级分桶后两两比。
     */
    @Test
    fun defaultNeverContradictsLegacyInShopMode() {
        for (c in contexts()) {
            for (rarity in 1..3) {
                val ids = normalIds.filter { it / 10000 == rarity }
                val old = ids.map { id -> legacyKey(id, c) }
                val new = ids.map { id -> order.rankOf(id, c, starless = true) }
                for (i in ids.indices) for (j in i + 1 until ids.size) {
                    if (cmp(old[i], old[j]) >= 0) continue
                    val msg = "商店口径：旧实现认为 ${ids[i]} 优于 ${ids[j]}（$c）"
                    assertTrue(msg, order.compare(new[i], new[j], sameStar = true) < 0)
                }
            }
        }
    }

    // ────────────────────────── ③ 26 件特殊遗物垫底 ──────────────────────────

    @Test
    fun specialRelicsFallToBottom() {
        val c = ctx(dot = 0, steal = 0, mark2 = 0, mark3 = 0, mark5 = 0, special = true, regen = 0)
        // 公会专属 40001~40010 / 50001~50010、4 层专属 3X006、30001
        val specials = (1..10).map { 40000 + it } + (1..10).map { 50000 + it } +
            (1..5).map { 30000 + it * 1000 + 6 } + listOf(30001)
        for (id in specials) {
            assertEquals("$id 应垫底", RelicOrder.BAND_NONE, order.rankOf(id, c).band)
        }
        // 表外的未知 id（对拍用的合成遗物也是这种）同样垫底
        assertEquals(RelicOrder.BAND_NONE, order.rankOf(910003, c).band)

        // 垫底的卡排在所有正常遗物之后
        val blank = order.rankOf(40001, c)
        for (id in normalIds) assertTrue("$id 必须优于特殊件", order.compare(order.rankOf(id, c), blank) < 0)
    }

    // ────────────────────────── ④ "限 2 星以上" + 1★ 残片 ──────────────────────────

    @Test
    fun twoPlusScopeLeavesOneStarFragment() {
        // 削弱整色限 2 星以上 → 高优先；1★ 留一条残片在星级优先区首
        val rules = RelicRules(
            high = listOf(Slot(2, null, Scope.TWO_PLUS)),
            star = listOf(
                Slot(2, null, Scope.ONE),   // 残片
                Slot(1, 1),                 // 加速·族1
                Slot(3, 1),                 // 暴击·族1
            ),
        )
        val o = RelicOrder(rules)
        val c = ctx(dot = 0, steal = 0, mark2 = 0, mark3 = 0, mark5 = 0, special = false, regen = 0)

        val w2 = o.rankOf(22001, c)     // 削弱·族1 ★★
        val w3 = o.rankOf(32001, c)     // 削弱·族1 ★★★
        val w1 = o.rankOf(12001, c)     // 削弱·族1 ★（残片）
        val a1 = o.rankOf(11001, c)     // 加速·族1 ★
        val k1 = o.rankOf(13001, c)     // 暴击·族1 ★

        assertEquals(RelicOrder.BAND_HIGH, w2.band)
        assertEquals("同一行内 ★★★ 优于 ★★", -1, Integer.signum(o.compare(w3, w2)))
        assertTrue("穿透的两档要压过星级优先区", o.compare(w2, a1) < 0)
        assertEquals(RelicOrder.BAND_STAR, w1.band)
        assertTrue("1★ 残片排在区首", o.compare(w1, a1) < 0)
        assertTrue("残片之后按条目顺序", o.compare(a1, k1) < 0)
    }

    // ────────────────────────── ⑤ 条件·穿透压过高优先 ──────────────────────────

    @Test
    fun conditionalPierceBeatsHighBand() {
        val rules = RelicRules(
            condPierce = listOf(Rule(Cond(Atom.Count(2, 2, Op.EQ, 0)), Target(1, 1))),
            high = listOf(Slot(3, 1), Slot(1, null)),
            star = listOf(Slot(2, null)),
        )
        val o = RelicOrder(rules)
        val zero = ctx(dot = 0, steal = 0, mark2 = 0, mark3 = 0, mark5 = 0, special = false, regen = 0)
        val some = ctx(dot = 2, steal = 0, mark2 = 0, mark3 = 0, mark5 = 0, special = false, regen = 0)

        // 条件成立：加速·族1 的 1★ 压过高优先里的 3★
        assertTrue(o.compare(o.rankOf(11001, zero), o.rankOf(33001, zero)) < 0)
        // 条件不成立：回落到高优先区（暴击·族1 在上）
        assertTrue(o.compare(o.rankOf(33001, some), o.rankOf(11001, some)) < 0)
    }

    // ────────────────────────── ⑥ 商店口径：无星 ──────────────────────────
    @Test
    fun starlessIgnoresScope() {
        // 削弱整色限 2 星以上 → 高优先；1★ 残片留在星级优先区
        val o = RelicOrder(
            RelicRules(
                high = listOf(Slot(2, null, Scope.TWO_PLUS)),
                star = listOf(Slot(2, null, Scope.ONE), Slot(1, 1)),
            ),
        )
        val c = ctx(dot = 0, steal = 0, mark2 = 0, mark3 = 0, mark5 = 0, special = false, regen = 0)

        assertEquals("三选一口径：1★ 走残片", RelicOrder.BAND_STAR, o.rankOf(12001, c).band)
        assertEquals("商店口径：忽略 scope，1★ 也走高优先", RelicOrder.BAND_HIGH, o.rankOf(12001, c, starless = true).band)
        assertEquals(RelicOrder.BAND_HIGH, o.rankOf(22001, c).band)
    }

    @Test
    fun starlessIgnoresStar() {
        val c = ctx(dot = 0, steal = 0, mark2 = 0, mark3 = 0, mark5 = 0, special = false, regen = 0)
        val w1 = order.rankOf(11001, c)                 // 加速·族1 ★
        val w3 = order.rankOf(31001, c)                 // 加速·族1 ★★★

        assertTrue("三选一口径：★★★ 优于 ★", order.compare(w3, w1) < 0)

        val s1 = order.rankOf(11001, c, starless = true)
        val s3 = order.rankOf(31001, c, starless = true)
        assertEquals("商店口径：同族不同星完全并列（由外部桶决定星级）", 0, order.compare(s3, s1, sameStar = true))
    }

    @Test
    fun starlessKeepsOtherConditions() {
        val c = ctx(dot = 0, steal = 0, mark2 = 0, mark3 = 0, mark5 = 0, special = false, regen = 0)
        val dot = order.rankOf(12003, c, starless = true)   // 削弱·中毒 ★
        val acc = order.rankOf(11001, c, starless = true)   // 加速·族1 ★
        assertTrue("dot 零持有这条条件在无星口径下仍然生效", order.compare(dot, acc, sameStar = true) < 0)
    }

    // ────────────────────────── ⑦ 设置页的树状形态：持久化 ──────────────────────────

    @Test
    fun layoutRoundTrips() {
        val layout = RelicLayout.default()
        assertEquals("树状默认应覆盖 25 个系列", 25, layout.familyCount())
        assertEquals("星级优先区 = 4 个颜色组 + 普攻强化 1 个独立行", 5, layout.star.size)
        assertEquals("高优先为空", 0, layout.high.size)
        assertEquals("低优先 = 开场技能值 1 行 + 守备颜色组", 2, layout.low.size)

        val back = RelicLayout.decode(layout.encode())
        assertNotNull("默认预设必须能读回", back)
        assertEquals(layout.encode(), back!!.encode())

        val r = back.toRules()
        assertEquals(RelicRules.BUILTIN.condPierce, r.condPierce)
        assertEquals(RelicRules.BUILTIN.condStar, r.condStar)
        assertEquals(RelicRules.BUILTIN.high, r.high)
        assertEquals(RelicRules.BUILTIN.star, r.star)
        assertEquals(RelicRules.BUILTIN.low, r.low)
    }

    @Test
    fun layoutKeepsScopeAndSplit() {
        // 削弱整色提到高优先（只作用于 2★+），1★ 残片留在星级优先区首
        val d = RelicLayout.default()
        val layout = RelicLayout(
            condPierce = d.condPierce,
            condStar = d.condStar,
            high = listOf(RelicLayout.Node.Color(2, (1..5).toList(), Scope.TWO_PLUS)),
            star = listOf(RelicLayout.Node.Color(2, (1..5).toList(), Scope.ONE)) +
                d.star.filterNot { it.color == 2 },
            low = d.low,
        )
        assertEquals("同一系列的两条（2★+/1★残片）算一个格子", 25, layout.familyCount())

        val back = RelicLayout.decode(layout.encode())
        assertNotNull("带 scope 的树必须能读回", back)
        val high = back!!.high.single()
        assertEquals(Scope.TWO_PLUS, high.scope)
        assertEquals(listOf(1, 2, 3, 4, 5), (high as RelicLayout.Node.Color).families)
        assertEquals(Scope.ONE, back.star.first().scope)

        // 摊平后引擎口径不变：2★ 走高优先，1★ 走残片
        val o = RelicOrder(back.toRules())
        val c = ctx(dot = 0, steal = 0, mark2 = 0, mark3 = 0, mark5 = 0, special = false, regen = 0)
        assertEquals(RelicOrder.BAND_HIGH, o.rankOf(22001, c).band)
        assertEquals(RelicOrder.BAND_STAR, o.rankOf(12001, c).band)
    }

    @Test
    fun dirtyLayoutFallsBackToNull() {
        assertEquals(null, RelicLayout.decode(null))
        assertEquals(null, RelicLayout.decode("   "))
        assertEquals(null, RelicLayout.decode("不是 json"))
        assertEquals(null, RelicLayout.decode("{}"))

        // 少一个系列 ⇒ 当成脏数据（不保留半截配置）
        val o = JSONObject(RelicLayout.default().encode())
        val star = o.getJSONArray("star")
        val trimmed = JSONArray()
        for (i in 0 until star.length() - 1) trimmed.put(star.get(i))
        o.put("star", trimmed)
        assertEquals(null, RelicLayout.decode(o.toString()))
    }

    // ────────────────────────── ⑧ 编辑操作（设置页按钮的纯函数）──────────────────────────

    @Test
    fun moveNodeCrossesZones() {
        val l = RelicLayout(
            high = listOf(RelicLayout.Node.Family(1, 1)),
            star = listOf(RelicLayout.Node.Family(2, 1), RelicLayout.Node.Family(3, 1)),
            low = listOf(RelicLayout.Node.Family(4, 1)),
        )
        // 星级优先首 ↑ → 高优先尾
        val up = l.moveNode(RelicLayout.Zone.STAR, 0, -1)
        assertEquals(listOf(1, 2), up.high.map { it.color })
        assertEquals(1, up.star.size)
        // 星级优先底 ↓ → 低优先首
        val down = l.moveNode(RelicLayout.Zone.STAR, 1, +1)
        assertEquals(listOf(3, 4), down.low.map { it.color })
        // 高优先底 ↓ → 星级优先首
        val drop = l.moveNode(RelicLayout.Zone.HIGH, 0, +1)
        assertEquals(1, drop.star.first().color)
        // 两端到头就不动
        assertEquals(l, l.moveNode(RelicLayout.Zone.HIGH, 0, -1))
        assertEquals(l, l.moveNode(RelicLayout.Zone.LOW, 0, +1))
    }

    @Test
    fun detachAndAttachKeepsTheTable() {
        val l = RelicLayout.default()
        val i = l.star.indexOfFirst { it is RelicLayout.Node.Color && it.color == 2 }

        // 削弱末位系列（中毒）拆出来
        val d = l.detachFamily(RelicLayout.Zone.STAR, i, 3)
        assertEquals(25, d.familyCount())
        val color = d.star[i] as RelicLayout.Node.Color
        assertEquals(listOf(4, 5, 1, 2), color.families)
        assertEquals(RelicLayout.Node.Family(2, 3), d.star[i + 1])

        // 再并回去（并到末尾，正好还原）
        val back = d.attachFamily(RelicLayout.Zone.STAR, i + 1)
        assertEquals(l.encode(), back.encode())
    }

    @Test
    fun familyOrderMovesInsideColor() {
        val l = RelicLayout.default()
        val i = l.star.indexOfFirst { it is RelicLayout.Node.Color && it.color == 2 }
        val m = l.moveFamily(RelicLayout.Zone.STAR, i, 0, +1)
        assertEquals(listOf(5, 4, 1, 2, 3), (m.star[i] as RelicLayout.Node.Color).families)
        assertEquals(25, m.familyCount())
        // 首/尾再挪不动
        assertEquals(m, m.moveFamily(RelicLayout.Zone.STAR, i, 0, -1))
        assertEquals(m, m.moveFamily(RelicLayout.Zone.STAR, i, 4, +1))
    }

    @Test
    fun twoPlusToggleLeavesFragment() {
        val l = RelicLayout.default()
        val ci = l.star.indexOfFirst { it is RelicLayout.Node.Color && it.color == 2 }
        val moved = l.copy(high = listOf(l.star[ci]), star = l.star.filterIndexed { i, _ -> i != ci })

        val on = moved.toggleTwoPlus(0)
        assertEquals(25, on.familyCount())
        assertEquals(Scope.TWO_PLUS, on.high.single().scope)
        // 残片回到"原处"：暴击之后（内置默认的色序）
        assertEquals(3, on.star[0].color)
        val frag = on.star[1] as RelicLayout.Node.Color
        assertEquals(Scope.ONE, frag.scope)
        assertEquals(listOf(4, 5, 1, 2, 3), frag.families)
        assertEquals(4, on.star[2].color)

        val o = RelicOrder(on.toRules())
        val c = ctx(dot = 0, steal = 0, mark2 = 0, mark3 = 0, mark5 = 0, special = false, regen = 0)
        assertEquals("2★ 走高优先", RelicOrder.BAND_HIGH, o.rankOf(22002, c).band)   // 诅咒 ★★
        assertEquals("1★ 走残片", RelicOrder.BAND_STAR, o.rankOf(12002, c).band)

        // 残片就是普通行：能在星级优先区里上下挪，但不能挪出这个区
        assertTrue("残片下移应与下一行换位", on.moveNode(RelicLayout.Zone.STAR, 1, +1) != on)
        val down = on.moveNode(RelicLayout.Zone.STAR, 1, +1)
        assertEquals(4, down.star[1].color)   // 强化顶上来
        assertEquals(2, down.star[2].color)   // 残片退到强化之后
        val up = on.moveNode(RelicLayout.Zone.STAR, 1, -1)
        assertEquals(2, up.star[0].color)
        assertEquals(up, up.moveNode(RelicLayout.Zone.STAR, 0, -1))   // 区首 ↑ 出不去

        // 残片位置直接决定 1★ 卡的先后（dot=1 ⇒ 条件①②「一件都没有」不命中，纯看表序）
        // ★加速给到 4 星，免得「加速总星 < 4」那条条件把加速提前（那是另一条语义）
        val c1 = RelicPick.Ctx(
            ownDot = 1, nRelics = 10,
            star = linkedMapOf(
                "mark1" to 4, "mark2" to 0, "mark3" to 0, "mark4" to 0, "mark5" to 0,
                "steal" to 0, "regen" to 0, "dot" to 0, "n" to 10,
            ),
            area = 5, special = false, bosses = setOf(319604),
            familyStars = mapOf(35 to 0, 55 to 0),
            familyCount = mapOf(22 to 1, 23 to 1),
        )
        // 再下移一格越过加速组：残片排在 1★ 加速之后
        val farDown = down.moveNode(RelicLayout.Zone.STAR, 2, +1)
        assertEquals(1, farDown.star[2].color)   // 加速顶到残片前
        assertEquals(2, farDown.star[3].color)   // 残片退到加速之后
        val o2 = RelicOrder(farDown.toRules())
        assertTrue(
            "残片下移到加速之后 ⇒ 1★ 加速 优于 1★ 削弱",
            o2.compare(o2.rankOf(11001, c1), o2.rankOf(12002, c1)) < 0,
        )
        assertTrue(
            "默认位置 ⇒ 1★ 削弱 优于 1★ 加速",
            o.compare(o.rankOf(12002, c1), o.rankOf(11001, c1)) < 0,
        )

        // 取消：残片收回，条目回到 ALL
        val off = on.toggleTwoPlus(0)
        assertEquals(25, off.familyCount())
        assertEquals(Scope.ALL, off.high.single().scope)
        assertTrue(off.star.none { it.scope == Scope.ONE })
    }

    @Test
    fun rulesCanSwitchSections() {
        val l = RelicLayout.default()
        // ① 诅咒 ② 中毒 ③ 守备(毒液局) ④ 生命吸收 ⑤ 加速 ⑥ 暴击 ⑦ 守备 ⑧ 强化 ⑨ 降攻
        assertEquals(9, l.condStar.size)
        assertEquals(1, l.condPierce.size)

        // 删除后条目顺序余下的前移
        val removed = l.removeRule(0, pierce = false)
        assertEquals(8, removed.condStar.size)
        assertEquals(l.condStar[1], removed.condStar[0])
    }

    @Test
    fun ruleThresholdCanBeEdited() {
        val l = legacyLayout
        val c = ctx(dot = 0, steal = 12, mark2 = 0, mark3 = 0, mark5 = 0, special = false, regen = 0)

        // 默认「吸血 < 20」在 12 星时命中 ⇒ 条件行第 2 条
        assertEquals(1.0, RelicOrder(l.toRules()).rankOf(13005, c).pos, 1e-9)

        // 阈值改成 < 10 之后不再命中 ⇒ 回落到固有星级优先区（吸血是暴击组首行）
        val edited = l.replaceRule(
            1, pierce = false,
            rule = l.condStar[1].copy(conds = listOf(Cond(Atom.Stars(3, 5, Op.LT, 10)))),
        )
        assertEquals(6, edited.condStar.size)
        val r = RelicOrder(edited.toRules()).rankOf(13005, c)
        assertEquals(RelicOrder.BAND_STAR, r.band)
        assertEquals(RelicOrder.STAR_POS_BASE, r.pos, 1e-9)
    }

    /** 旧的"或"拆成多条规则后，各分支自己独立命中（位置 = 条目序号） */
    @Test
    fun orBranchesAreSeparateRules() {
        val o = RelicOrder(legacyLayout.toRules())
        val guard = 15001     // 守备·回复强化 ★（不吃 ②③ 那两条条件）
        fun pos(special: Boolean, mark3: Int, mark2: Int, mark5: Int) =
            o.rankOf(guard, ctx(dot = 0, steal = 0, mark2 = mark2, mark3 = mark3, mark5 = mark5, special = special, regen = 0)).pos

        assertEquals("特殊局分支 = 第 4 条", 3.0, pos(special = true, mark3 = 0, mark2 = 0, mark5 = 0), 1e-9)
        assertEquals("暴击≥4 分支 = 第 5 条", 4.0, pos(special = false, mark3 = 4, mark2 = 0, mark5 = 0), 1e-9)
        assertEquals("削弱≥4 分支 = 第 6 条", 5.0, pos(special = false, mark3 = 0, mark2 = 4, mark5 = 0), 1e-9)
        assertEquals("都不满足 ⇒ 回落到固有表", true, pos(false, 0, 0, 0) >= RelicOrder.STAR_POS_BASE)
        assertEquals("守备已经够 4 星 ⇒ 不提升", true, pos(false, 4, 4, 4) >= RelicOrder.STAR_POS_BASE)
    }

    /** 条件可以单独关掉（像凹分模式的子条件）：关掉=整条跳过，配置还能读回来 */
    @Test
    fun disabledRuleIsSkippedAndPersists() {
        val l = legacyLayout
        val c = ctx(dot = 0, steal = 0, mark2 = 0, mark3 = 0, mark5 = 0, special = false, regen = 0)

        // ① dot=0 → 削弱·诅咒 命中条件行（pos 0）
        assertEquals(0.0, RelicOrder(l.toRules()).rankOf(12002, c).pos, 1e-9)

        val off = l.setRuleEnabled(0, pierce = false, enabled = false)
        val r = RelicOrder(off.toRules()).rankOf(12002, c)
        assertEquals(
            "关掉后回落到固有表（削弱·诅咒是星级优先区的第 8 行 ⇒ 行号 7）",
            RelicOrder.STAR_POS_BASE + 7,
            r.pos,
            1e-9,
        )
        assertEquals(RelicOrder.BAND_STAR, r.band)

        // 存盘再读回来，开关状态还在
        val back = RelicLayout.decode(off.encode())
        assertNotNull(back)
        assertTrue("关闭状态应能持久化", !back!!.condStar[0].enabled)
        assertEquals(off.encode(), back.encode())
        // 其它规则照旧
        assertTrue(back.condStar.drop(1).all { it.enabled })
    }

    /**
     * 低优先 ≠ 资格取消：条件·星级优先命中时，这一格会被**提回星级优先区**（同星级最前），
     * 而不是被忽略、继续留在低优先。
     */
    @Test
    fun condStarPullsLowPriorityCellBackIntoStarBand() {
        val o = RelicOrder(RelicRules.BUILTIN)
        // mark1 = 4 避开「加速总星 < 4」那条，只让「守备总星 < 4」按 mark5 决定
        fun c(mark5: Int) = RelicPick.Ctx(
            ownDot = 0, nRelics = 10,
            star = linkedMapOf(
                "mark1" to 4, "mark2" to 0, "mark3" to 0, "mark4" to 0, "mark5" to mark5,
                "steal" to 0, "regen" to 0, "dot" to 0, "n" to 10,
            ),
            area = 5, special = false, bosses = setOf(319604),
            familyStars = mapOf(35 to 0, 55 to 0),
        )

        // 命中「守备总星 < 4」：1★ 守备从低优先提到星级优先区，同星级内最前
        val hit = o.rankOf(15001, c(mark5 = 0))   // 守备·回复强化 ★
        assertEquals(RelicOrder.BAND_STAR, hit.band)
        assertTrue("同星级里排在普通行之前", o.compare(hit, o.rankOf(11005, c(0))) < 0)
        // 组内先后仍按用户在低优先里排的顺序（持续回复在回复强化之前）
        val regen = o.rankOf(15005, c(0))         // 守备·持续回复 ★
        assertEquals(RelicOrder.BAND_STAR, regen.band)
        assertTrue("整色条件提升后仍保留组内顺序", o.compare(regen, hit) < 0)
        // 但只是"同星级内"提前：2★ 的普通卡照样压过它
        assertTrue("跨星级仍按星级", o.compare(o.rankOf(21005, c(0)), hit) < 0)

        // 不命中（守备已经够 4 星）：老老实实呆在低优先
        val low = o.rankOf(15001, c(mark5 = 4))
        assertEquals(RelicOrder.BAND_LOW, low.band)
        assertTrue(o.compare(o.rankOf(11005, c(4)), low) < 0)
    }

    /** 运行日志要能直接对账：卡名用设置页那套称呼，档位序号与表里行号一致 */
    @Test
    fun pickLogLabelsMatchTheEditorWording() {
        val pick = RelicPick(tables, RelicRules.BUILTIN)
        fun card(rid: Int) = JSONObject().put("rewardId", rid)
        val ctx = RelicPick.Ctx(
            ownDot = 0, nRelics = 6,
            star = linkedMapOf(
                "mark1" to 4, "mark2" to 5, "mark3" to 4, "mark4" to 4, "mark5" to 0,
                "steal" to 2, "regen" to 0, "dot" to 0, "n" to 6,
            ),
            area = 5, special = false, bosses = setOf(319604),
            familyStars = mapOf(35 to 2, 24 to 0),
            familyCount = mapOf(22 to 0, 23 to 1),
        )

        assertEquals("2★削弱·降攻(22004)", pick.cardLabel(card(22004)))
        assertEquals("1★守备·持续回复(15005)", pick.cardLabel(card(15005)))

        // 22004 命中「削弱·降攻总值 < 3 倍」(条件⑨)；15005 命中「守备总星 < 4」(条件⑦)
        assertEquals("条件·星#9", pick.rankLabel(22004, ctx))
        assertEquals("条件·星#7", pick.rankLabel(15005, ctx))

        val trace = pick.choiceTrace(listOf(card(22004), card(15005), card(12003)), 1, ctx)
        assertTrue(trace.contains("★1★守备·持续回复(15005)=条件·星#7"))
        assertTrue(trace.contains("2★削弱·降攻(22004)=条件·星#9"))
        assertTrue(trace.contains("1★削弱·中毒(12003)=星表#9"))

        val tieTrace = pick.choiceTrace(listOf(card(15005), card(15001)), 0, ctx)
        assertTrue(tieTrace.contains("★1★守备·持续回复(15005)=条件·星#7·子20"))
        assertTrue(tieTrace.contains("1★守备·回复强化(15001)=条件·星#7·子24"))

        val ctxText = pick.ctxLabel(ctx)
        assertTrue(ctxText.contains("层5 dot0 共6件"))
        assertTrue(ctxText.contains("boss[319604]"))
        assertTrue(ctxText.contains("星{速4 削5 暴4 强4 守0}"))
        assertTrue(ctxText.contains("系列星{35=2}"))   // 值为 0 的不列
    }

    // ────────────────────────── 「本局boss包含」──────────────────────────

    @Test
    fun bossConditionUsesRunBosses() {
        val o = RelicOrder(legacyLayout.toRules())
        // 1★ 守备·持续回复（regen = 0）
        val withVenom = ctx(dot = 0, steal = 0, mark2 = 0, mark3 = 0, mark5 = 0, special = true, regen = 0)
        val without = ctx(dot = 0, steal = 0, mark2 = 0, mark3 = 0, mark5 = 0, special = false, regen = 0)

        assertEquals("Boss 含毒液且没有持续回复 ⇒ 条件③（序号 2）", 2.0, o.rankOf(15005, withVenom).pos, 1e-9)
        assertEquals(RelicOrder.BAND_STAR, o.rankOf(15005, withVenom).band)

        assertEquals(
            "Boss 不含毒液 ⇒ 回落到固有星级优先区（守备·持续回复是第 16 行）",
            RelicOrder.STAR_POS_BASE + 15,
            o.rankOf(15005, without).pos,
            1e-9,
        )

        // 换成 5 区的 Boss 时条件不成立
        val otherBoss = RelicPick.Ctx(
            ownDot = 0, nRelics = 0, star = emptyMap(), area = 3, special = false,
            bosses = setOf(319401),
        )
        assertEquals(RelicOrder.STAR_POS_BASE + 15, o.rankOf(15005, otherBoss).pos, 1e-9)
    }

    @Test
    fun bossAtomRoundTripAndOldSpecialMigrates() {
        val l = RelicLayout.default()
        assertEquals("boss 原子能原样存读", l.encode(), RelicLayout.decode(l.encode())!!.encode())

        // 老配置（2026-12 之前）存的是 {"t":"special"} ⇒ 迁移成「本局boss包含毒液沙罗曼蛇」
        val o = JSONObject(l.encode())
        var n = 0
        for (key in listOf("pierce", "starC")) {
            val rules = o.getJSONArray(key)
            for (i in 0 until rules.length()) {
                val conds = rules.getJSONObject(i).getJSONArray("conds")
                for (j in 0 until conds.length()) {
                    val atoms = conds.getJSONArray(j)
                    for (k in 0 until atoms.length()) {
                        val a = atoms.getJSONObject(k)
                        if (a.optString("t") == "boss") {
                            a.remove("unit")
                            a.put("t", "special")
                            n++
                        }
                    }
                }
            }
        }
        assertEquals("前提：默认表里正好两条毒液 Boss 的条件", 2, n)

        val migrated = RelicLayout.decode(o.toString())
        assertNotNull(migrated)
        assertEquals(l.encode(), migrated!!.encode())
    }

    // ────────────────────────── 总数值 / 当前层数 ──────────────────────────

    @Test
    fun valueConditionUsesFamilyTotal() {
        // 生命吸收（暴击·5）1★ = 10 ⇒ 3 倍阈值 = 30
        val rules = RelicRules(
            condStar = listOf(Rule(Cond(Atom.Value(3, 5, Op.GE, 3)), Target(3, 5))),
            star = listOf(Slot(2, null), Slot(3, 5)),
        )
        val o = RelicOrder(rules)
        fun c(stars35: Int) = RelicPick.Ctx(
            ownDot = 0, nRelics = 1, star = emptyMap(), area = 1, special = false,
            familyStars = mapOf(35 to stars35),
        )
        assertEquals("3★ 吸血 = 30 ≥ 30 ⇒ 命中条件行", 0.0, o.rankOf(13005, c(3)).pos, 1e-9)
        assertEquals(
            "2★ 吸血 = 20 < 30 ⇒ 回落固有表第 2 行",
            RelicOrder.STAR_POS_BASE + 1,
            o.rankOf(13005, c(2)).pos,
            1e-9,
        )

        // 毒/诅咒没有数值 ⇒ 这种条件永远不成立
        val dot = RelicOrder(
            RelicRules(
                condStar = listOf(Rule(Cond(Atom.Value(2, 2, Op.GE, 1)), Target(2, 2))),
                star = listOf(Slot(1, null)),
            ),
        )
        assertEquals(
            "毒/诅咒的值条件不成立 ⇒ 这张卡在表里没位置",
            RelicOrder.BAND_NONE,
            dot.rankOf(12002, c(0)).band,
        )
    }

    @Test
    fun floorConditionUsesCurrentArea() {
        val o = RelicOrder(
            RelicRules(
                condStar = listOf(Rule(Cond(Atom.Floor(Op.LE, 3)), Target(1, 1))),
                star = listOf(Slot(2, null), Slot(1, 1)),
            ),
        )
        fun c(area: Int?) = RelicPick.Ctx(0, 0, emptyMap(), area, false)
        assertEquals("3 层 ≤ 3 ⇒ 命中条件行", 0.0, o.rankOf(11001, c(3)).pos, 1e-9)
        assertEquals(
            "5 层不满足 ⇒ 回落固有表第 2 行",
            RelicOrder.STAR_POS_BASE + 1,
            o.rankOf(11001, c(5)).pos,
            1e-9,
        )
        assertEquals(
            "层数未知 ⇒ 条件不成立",
            RelicOrder.STAR_POS_BASE + 1,
            o.rankOf(11001, c(null)).pos,
            1e-9,
        )
    }

    @Test
    fun valueLabelsFollowTheGameText() {
        // 受击回技：星级加的是次数（1★ 1 次 / 3★ 3 次），不是每次的量
        assertEquals("1次", RelicValue.label(1, 2, 1))
        assertEquals("3次", RelicValue.label(1, 2, 3))
        // 百分比系列
        assertEquals("30%", RelicValue.label(1, 5, 3))   // 行动速度 3 倍
        assertEquals("50%", RelicValue.label(5, 2, 5))   // 生命上限 5 倍
        // 无单位
        assertEquals("30", RelicValue.label(3, 5, 3))    // 生命吸收 3 倍
        assertEquals("500", RelicValue.label(5, 5, 1))   // 持续回复 1 倍
        // 毒/诅咒没有数值 ⇒ 也就没有可选项
        assertEquals(null, RelicValue.baseOf(2, 2))
        assertEquals(null, RelicValue.baseOf(2, 3))
        assertTrue(RelicValue.familiesOf(2).none { it == 2 || it == 3 })
    }

    // ────────────────────────── 两个条件区的语义 ──────────────────────────

    @Test
    fun condStarOnlyReordersInsideTheSameStar() {
        val o = RelicOrder(RelicLayout.default().toRules())
        // dot = 0 ⇒ 条件①（削弱·诅咒/中毒）命中
        val c = ctx(dot = 0, steal = 0, mark2 = 0, mark3 = 0, mark5 = 0, special = false, regen = 0)

        val threeStarAccel = o.rankOf(31005, c)   // 3★ 加速（条件没提到）
        val twoStarCurse = o.rankOf(22002, c)     // 2★ 削弱·诅咒（条件①命中）
        assertEquals(RelicOrder.BAND_STAR, twoStarCurse.band)
        assertTrue(
            "条件命中只排到**同星级**最前 ⇒ 3★ 仍然压过 2★",
            o.compare(threeStarAccel, twoStarCurse) < 0,
        )

        // 同星级（都 2★）时才靠条件：命中的诅咒在前
        val twoStarAccel = o.rankOf(21005, c)
        assertTrue("同星级内，条件命中的颜色/系列在前", o.compare(twoStarCurse, twoStarAccel) < 0)

        // 穿透星级则相反：命中的 1★ 也能压过 3★（连星级都不看）
        val pierced = RelicOrder(
            RelicRules(
                condPierce = listOf(Rule(Cond(Atom.Count(2, 2, Op.EQ, 0)), Target(1, 5))),
                star = RelicLayout.default().toRules().star,
            ),
        )
        assertTrue(
            "穿透：1★ 加速命中后压过 3★ 暴击",
            pierced.compare(pierced.rankOf(11005, c), pierced.rankOf(33004, c)) < 0,
        )

        // 低优先也是"无视星级"：3★ 被放进去，照样输给命中条件的 2★
        val withLow = RelicOrder(
            RelicRules(
                condStar = listOf(Rule(Cond(Atom.Count(2, 2, Op.EQ, 0)), Target(2, 2))),
                star = listOf(Slot(3, 5)),
                low = listOf(Slot(1, 5)),
            ),
        )
        val threeInLow = withLow.rankOf(31005, c)    // 3★ 加速·行动速度（在低优先）
        val twoCond = withLow.rankOf(22002, c)       // 2★ 削弱·诅咒（条件命中）
        assertEquals(RelicOrder.BAND_LOW, threeInLow.band)
        assertTrue("低优先无条件让位 ⇒ 2★ 条件命中胜 3★ 低优先", withLow.compare(twoCond, threeInLow) < 0)

        // 反过来：3★ 在高优先里，连条件命中的 2★ 也压过（band 1 < band 2）
        val highOrder = RelicOrder(
            RelicRules(
                condStar = listOf(Rule(Cond(Atom.Count(2, 2, Op.EQ, 0)), Target(2, 2))),
                high = listOf(Slot(1, 5)),
                star = listOf(Slot(3, 5)),
            ),
        )
        assertTrue(
            "高优先先于条件·星级优先 ⇒ 3★ 高优先胜 2★ 条件",
            highOrder.compare(highOrder.rankOf(31005, c), highOrder.rankOf(22002, c)) < 0,
        )
    }

    // ────────────────────────── 工具 ──────────────────────────

    private fun contexts(): List<RelicPick.Ctx> = buildList {
        for (dot in 0..3) for (steal in listOf(0, 19, 20)) for (mark5 in listOf(0, 4))
            for (mark3 in listOf(0, 4)) for (mark2 in listOf(0, 4))
                for (special in listOf(false, true)) for (regen in listOf(0, 2))
                    add(ctx(dot, steal, mark2, mark3, mark5, special, regen))
    }

    private fun ctx(
        dot: Int, steal: Int, mark2: Int, mark3: Int, mark5: Int, special: Boolean, regen: Int,
    ): RelicPick.Ctx = RelicPick.Ctx(
        ownDot = dot,
        nRelics = 10,
        star = linkedMapOf(
            "mark1" to 0, "mark2" to mark2, "mark3" to mark3, "mark4" to 0, "mark5" to mark5,
            "steal" to steal, "regen" to regen, "dot" to 0, "n" to 10,
        ),
        area = if (special) 3 else 5,
        special = special,
        // 「特殊局」= 本局 Boss 含毒液沙罗曼蛇；不特殊时给另一只 3 区 Boss
        bosses = if (special) setOf(RelicPick.BOSS_VENOM_SALAMANDER) else setOf(319604),
        // 单系列口径（总星数/总数值）：只有被统计过的那两个族有值
        familyStars = mapOf(35 to steal, 55 to regen),
        // 总件数：dot 是毒+诅咒合计，两个族都给同一个数，规则①的"两族都为 0"才等价于旧口径
        familyCount = mapOf(22 to dot, 23 to dot),
    )

    /** 旧实现的排序键：`(-星级, 大类序, 小类序)` —— 与 `RelicPick.sortChoices` 同口径 */
    private fun legacyKey(id: Int, c: RelicPick.Ctx): DoubleArray {
        val info: JSONObject? = tables.rk(id)
        val rarity = info?.optInt("rarity") ?: 0
        val (big, sub) = legacy.rankSameStar(info, id, c)
        return doubleArrayOf(-rarity.toDouble(), big, sub.toDouble())
    }

    private fun cmp(a: DoubleArray, b: DoubleArray): Int {
        for (i in a.indices) {
            val c = a[i].compareTo(b[i])
            if (c != 0) return c
        }
        return 0
    }
}
