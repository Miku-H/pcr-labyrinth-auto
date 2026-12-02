package com.lmj.labyrinthauto.logic.relic

import org.json.JSONArray
import org.json.JSONObject

/**
 * 遗物顺序规则的**可编辑形态**（[RelicRules] 的"树状"版本）—— 给设置页用。
 *
 * ```
 * 条件选择   condPierce / condStar  = 一串 [RelicRules.Rule]
 * 固有顺序   high / star / low      = 一串 [Node]
 *                Node.Color   颜色 + 族内顺序（可折叠成一行的"颜色：削弱"）
 *                Node.Family  独立出来的单个系列
 * ```
 *
 * 引擎只认扁平的表（[RelicRules]），这里负责"折叠/展开"：
 * [toRules] 把颜色节点摊成 5 个系列行，[fromRules] 把连续的同色行收成一个颜色节点。
 *
 * ★不变式：固有三个区加起来**永远是 25 个系列**，一个不多一个不少。
 *   编辑器只允许移动/拆分/合并，不提供"新增/删除系列"，所以这条不会被破坏。
 *
 * ★"2星以上"留下的 1★ 残片（[RelicRules.Scope.ONE]）可以像普通行一样在星级优先区里挪，
 *   只禁止挪出这个区（它是"高优先只作用于 2★+"的 1★ 另一半）。
 */
data class RelicLayout(
    /** 条件选择·穿透星级 */
    val condPierce: List<RelicRules.Rule> = emptyList(),
    /** 条件选择·星级优先 */
    val condStar: List<RelicRules.Rule> = emptyList(),
    /** 固有·高优先 */
    val high: List<Node> = emptyList(),
    /** 固有·星级优先 */
    val star: List<Node> = emptyList(),
    /** 固有·低优先 */
    val low: List<Node> = emptyList(),
) {

    /** 固有顺序里的一行 */
    sealed class Node {
        abstract val scope: RelicRules.Scope
        abstract val color: Int

        /** 整色：5 个系列（或其中剩下的几个）按 [families] 的顺序 */
        data class Color(
            override val color: Int,
            val families: List<Int> = (1..5).toList(),
            override val scope: RelicRules.Scope = RelicRules.Scope.ALL,
        ) : Node()

        /** 独立系列 */
        data class Family(
            override val color: Int,
            val family: Int,
            override val scope: RelicRules.Scope = RelicRules.Scope.ALL,
        ) : Node()
    }

    /** 摊平成引擎要的表 */
    fun toRules(): RelicRules = RelicRules(
        condPierce = condPierce,
        condStar = condStar,
        high = slotsOf(high),
        star = slotsOf(star),
        low = slotsOf(low),
    )

    /**
     * 固有顺序覆盖了多少个**不同**的"颜色×系列"（不变式要求 = 25）。
     *
     * ★按"不同格子"数而不是"条目"数：`限2星以上` 会让同一系列在前面占一条 [RelicRules.Scope.TWO_PLUS]、
     * 后面再留一条 [RelicRules.Scope.ONE] 残片，两条算一个格子。
     */
    fun familyCount(): Int {
        val set = HashSet<Int>()
        for (n in high + star + low) {
            when (n) {
                is Node.Color -> for (f in n.families) set.add(n.color * 10 + f)
                is Node.Family -> set.add(n.color * 10 + n.family)
            }
        }
        return set.size
    }

    // ────────────────────────── 编辑操作 ──────────────────────────
    // 设置页只负责画界面，所有"改动"都在这里做成纯函数（可单测、可 Undo）。
    // 一旦某个操作会让表变脏（比如把 1★ 残片挪出本颜色），就原样返回 this。

    /** 固有顺序的三个区；顺序即"高低流水线" */
    enum class Zone { HIGH, STAR, LOW }

    fun zoneNodes(zone: Zone): List<Node> = when (zone) {
        Zone.HIGH -> high
        Zone.STAR -> star
        Zone.LOW -> low
    }

    private fun withZone(zone: Zone, list: List<Node>): RelicLayout = when (zone) {
        Zone.HIGH -> copy(high = list)
        Zone.STAR -> copy(star = list)
        Zone.LOW -> copy(low = list)
    }

    /**
     * 整行上下移动一格。到区边界就跨区：高优先底 ↓ 进星级优先首，星级优先顶 ↑ 进高优先尾，
     * 星级优先底 ↓ 进低优先首，低优先顶 ↑ 进星级优先尾。
     */
    fun moveNode(zone: Zone, index: Int, delta: Int): RelicLayout {
        val list = zoneNodes(zone).toMutableList()
        val node = list.getOrNull(index) ?: return this
        val to = index + delta

        // 1★ 残片可以自由挪（它决定 1★ 卡的先后），只是不能挪出星级优先区
        if (node.scope == RelicRules.Scope.ONE && to !in list.indices) return this

        if (to in list.indices) {
            list.removeAt(index)
            list.add(to, node)
            return withZone(zone, list)
        }

        val target = if (delta < 0) {
            when (zone) {
                Zone.HIGH -> return this
                Zone.STAR -> Zone.HIGH
                Zone.LOW -> Zone.STAR
            }
        } else {
            when (zone) {
                Zone.HIGH -> Zone.STAR
                Zone.STAR -> Zone.LOW
                Zone.LOW -> return this
            }
        }

        list.removeAt(index)
        val targetList = zoneNodes(target).toMutableList()
        if (delta < 0) targetList.add(node) else targetList.add(0, node)
        return withZone(zone, list).withZone(target, targetList)
    }

    /** 颜色组内的系列上/下移一格 */
    fun moveFamily(zone: Zone, nodeIndex: Int, familyIndex: Int, delta: Int): RelicLayout {
        val list = zoneNodes(zone).toMutableList()
        val n = list.getOrNull(nodeIndex) as? Node.Color ?: return this
        val to = familyIndex + delta
        if (familyIndex !in n.families.indices || to !in n.families.indices) return this
        val fams = n.families.toMutableList()
        fams.add(to, fams.removeAt(familyIndex))
        list[nodeIndex] = n.copy(families = fams)
        return withZone(zone, list)
    }

    /** `←`：把一个系列从颜色组里拆出来，紧跟在颜色组后面变成独立一行 */
    fun detachFamily(zone: Zone, nodeIndex: Int, family: Int): RelicLayout {
        val list = zoneNodes(zone).toMutableList()
        val n = list.getOrNull(nodeIndex) as? Node.Color ?: return this
        if (family !in n.families) return this
        val left = n.families.filterNot { it == family }
        if (left.isEmpty()) {
            list.removeAt(nodeIndex)
            list.add(nodeIndex, Node.Family(n.color, family, n.scope))
        } else {
            list[nodeIndex] = n.copy(families = left)
            list.add(nodeIndex + 1, Node.Family(n.color, family, n.scope))
        }
        return withZone(zone, list)
    }

    /** `→`：把独立系列并回同色同 scope 的颜色组（优先并到上方最近的那个）；没有就原样返回 */
    fun attachFamily(zone: Zone, nodeIndex: Int): RelicLayout {
        val list = zoneNodes(zone).toMutableList()
        val n = list.getOrNull(nodeIndex) as? Node.Family ?: return this
        var ci = -1
        for (i in nodeIndex - 1 downTo 0) {
            val c = list[i]
            if (c is Node.Color && c.color == n.color && c.scope == n.scope && n.family !in c.families) {
                ci = i
                break
            }
        }
        if (ci < 0) for (i in nodeIndex + 1 until list.size) {
            val c = list[i]
            if (c is Node.Color && c.color == n.color && c.scope == n.scope && n.family !in c.families) {
                ci = i
                break
            }
        }
        if (ci < 0) return this
        val c = list[ci] as Node.Color
        list[ci] = c.copy(families = c.families + n.family)
        list.removeAt(nodeIndex)
        return withZone(zone, list)
    }

    /**
     * 高优先里的 `2星以上` 勾选/取消。
     *
     * 勾上：本条改成 [RelicRules.Scope.TWO_PLUS]，并在星级优先区留 1★ 残片
     * （同色已有整色组就并进那个组，否则放区首）。
     * 取消：本条改回 [RelicRules.Scope.ALL]，把残片收回来。
     */
    fun toggleTwoPlus(index: Int): RelicLayout {
        val list = high.toMutableList()
        val node = list.getOrNull(index) ?: return this
        val frag = fragmentOf(node)
        return if (node.scope == RelicRules.Scope.TWO_PLUS) {
            list[index] = withScope(node, RelicRules.Scope.ALL)
            copy(high = list, star = stripFragment(star, frag))
        } else {
            list[index] = withScope(node, RelicRules.Scope.TWO_PLUS)
            copy(high = list, star = placeFragment(star, frag))
        }
    }

    // 条件选择的增删改查 ────────────────────────────────────────

    fun moveRule(pierce: Boolean, index: Int, delta: Int): RelicLayout {
        val list = (if (pierce) condPierce else condStar).toMutableList()
        val to = index + delta
        if (index !in list.indices || to !in list.indices) return this
        list.add(to, list.removeAt(index))
        return if (pierce) copy(condPierce = list) else copy(condStar = list)
    }

    fun removeRule(index: Int, pierce: Boolean): RelicLayout =
        if (pierce) copy(condPierce = condPierce.filterIndexed { i, _ -> i != index })
        else copy(condStar = condStar.filterIndexed { i, _ -> i != index })

    fun addRule(rule: RelicRules.Rule, pierce: Boolean): RelicLayout =
        if (pierce) copy(condPierce = condPierce + rule) else copy(condStar = condStar + rule)

    fun replaceRule(index: Int, pierce: Boolean, rule: RelicRules.Rule): RelicLayout {
        val list = (if (pierce) condPierce else condStar).toMutableList()
        if (index !in list.indices) return this
        list[index] = rule
        return if (pierce) copy(condPierce = list) else copy(condStar = list)
    }

    /** 开关一条条件（关掉只是跳过，配置原样保留） */
    fun setRuleEnabled(index: Int, pierce: Boolean, enabled: Boolean): RelicLayout {
        val list = (if (pierce) condPierce else condStar).toMutableList()
        val r = list.getOrNull(index) ?: return this
        list[index] = r.copy(enabled = enabled)
        return if (pierce) copy(condPierce = list) else copy(condStar = list)
    }

    /** 就地改一条规则（设置页的行内编辑用：`copy` 完丢回来） */
    fun updateRule(
        index: Int,
        pierce: Boolean,
        f: (RelicRules.Rule) -> RelicRules.Rule,
    ): RelicLayout {
        val list = (if (pierce) condPierce else condStar).toMutableList()
        val r = list.getOrNull(index) ?: return this
        list[index] = f(r)
        return if (pierce) copy(condPierce = list) else copy(condStar = list)
    }

    // ────────────────────────── 残片内部实现 ──────────────────────────

    private fun withScope(n: Node, s: RelicRules.Scope): Node = when (n) {
        is Node.Color -> n.copy(scope = s)
        is Node.Family -> n.copy(scope = s)
    }

    private fun fragmentOf(n: Node): Node = withScope(n, RelicRules.Scope.ONE)

    /** 把 [frag] 的目标里"星级优先区还没有 1★ 归属"的部分塞进星级优先区 */
    private fun placeFragment(list: List<Node>, frag: Node): List<Node> {
        val covered = HashSet<Int>()
        for (n in list) {
            if (n.scope == RelicRules.Scope.TWO_PLUS) continue
            when (n) {
                is Node.Color -> if (n.color == frag.color) covered.addAll(n.families)
                is Node.Family -> if (n.color == frag.color) covered.add(n.family)
            }
        }
        val families = when (frag) {
            is Node.Color -> frag.families.filterNot { it in covered }
            is Node.Family -> if (frag.family in covered) emptyList() else listOf(frag.family)
        }
        if (families.isEmpty()) return list

        // ① 本颜色还有整色组留在星级优先区 ⇒ 并进那个组（"残片就在颜色组里"）
        val out = ArrayList<Node>(list.size + 1)
        var merged = false
        for (n in list) {
            if (!merged && n is Node.Color && n.color == frag.color && n.scope == RelicRules.Scope.ALL) {
                out.add(n.copy(families = n.families + families.filterNot { it in n.families }))
                merged = true
            } else {
                out.add(n)
            }
        }
        if (merged) return out

        // ② 本颜色整组都搬走了 ⇒ 按默认色序把它插回"原来的位置"（暴击 → 削弱 → 强化 → 加速 → 守备）
        val node = if (families.size == 1) {
            Node.Family(frag.color, families[0], RelicRules.Scope.ONE)
        } else {
            Node.Color(frag.color, families, RelicRules.Scope.ONE)
        }
        val at = out.indexOfFirst { colorRank(it.color) > colorRank(frag.color) }
        if (at < 0) out.add(node) else out.add(at, node)
        return out
    }

    /** 默认色序（内置默认 [RelicRules.BUILTIN] 的星级优先区）：越小越靠前 */
    private fun colorRank(color: Int): Int = when (color) {
        3 -> 0      // 暴击
        2 -> 1      // 削弱
        4 -> 2      // 强化
        1 -> 3      // 加速
        5 -> 4      // 守备
        else -> 9
    }

    /** 收回残片：只动 [RelicRules.Scope.ONE] 的条目，别把用户自己放的整色组拆了 */
    private fun stripFragment(list: List<Node>, frag: Node): List<Node> {
        val families = when (frag) {
            is Node.Color -> frag.families
            is Node.Family -> listOf(frag.family)
        }
        val out = ArrayList<Node>(list.size)
        for (n in list) {
            when {
                n.scope != RelicRules.Scope.ONE || n.color != frag.color -> out.add(n)
                n is Node.Family -> if (n.family !in families) out.add(n)
                n is Node.Color -> {
                    val left = n.families.filterNot { it in families }
                    if (left.isNotEmpty()) out.add(n.copy(families = left))
                }
            }
        }
        return out
    }

    // ────────────────────────── 序列化 ──────────────────────────

    fun encode(): String = JSONObject()
        .put("v", VERSION)
        .put("pierce", rulesToJson(condPierce))
        .put("starC", rulesToJson(condStar))
        .put("high", nodesToJson(high))
        .put("star", nodesToJson(star))
        .put("low", nodesToJson(low))
        .toString()

    companion object {
        const val VERSION = 1

        /** 默认 = 出厂预设 [RelicRules.BUILTIN] 的树状形态 */
        fun default(): RelicLayout = fromRules(RelicRules.BUILTIN)

        /** 脏数据一律返回 null，由调用方回落默认值（不保留半截配置） */
        fun decode(text: String?): RelicLayout? {
            if (text.isNullOrBlank()) return null
            return try {
                val o = JSONObject(text)
                if (o.optInt("v") != VERSION) return null
                val layout = RelicLayout(
                    condPierce = rulesFromJson(o.optJSONArray("pierce")),
                    condStar = rulesFromJson(o.optJSONArray("starC")),
                    high = nodesFromJson(o.optJSONArray("high")),
                    star = nodesFromJson(o.optJSONArray("star")),
                    low = nodesFromJson(o.optJSONArray("low")),
                )
                // 不变式：25 个系列必须齐全，否则当成脏数据
                if (layout.familyCount() != 25) null else layout
            } catch (_: Exception) {
                null
            }
        }

        /** 扁平表 → 树：连续的同色系列收成一个颜色节点（默认预设正好收成用户画的那张图） */
        fun fromRules(rules: RelicRules): RelicLayout = RelicLayout(
            condPierce = rules.condPierce,
            condStar = rules.condStar,
            high = nodesOf(rules.high),
            star = nodesOf(rules.star),
            low = nodesOf(rules.low),
        )

        private fun nodesOf(slots: List<RelicRules.Slot>): List<Node> {
            val out = ArrayList<Node>(slots.size)
            for (s in slots) {
                for (t in s.targets) {
                    val fams = if (t.family == null) (1..5).toList() else listOf(t.family)
                    val last = out.lastOrNull()
                    if (last == null || last.color != t.color || last.scope != s.scope) {
                        out.add(nodeOf(t.color, fams, s.scope))
                    } else {
                        // 连续的同色同 scope ⇒ 收成一个颜色组（单系列的那一行保持独立行）
                        out[out.size - 1] = nodeOf(t.color, (familiesOf(last) + fams).distinct(), s.scope)
                    }
                }
            }
            return out
        }

        /** 一个系列走独立行（[Node.Family]），多个系列收成颜色组（[Node.Color]） */
        private fun nodeOf(color: Int, families: List<Int>, scope: RelicRules.Scope): Node =
            if (families.size == 1) Node.Family(color, families[0], scope)
            else Node.Color(color, families, scope)

        private fun familiesOf(n: Node): List<Int> = when (n) {
            is Node.Color -> n.families
            is Node.Family -> listOf(n.family)
        }

        private fun slotsOf(nodes: List<Node>): List<RelicRules.Slot> = nodes.flatMap { n ->
            when (n) {
                is Node.Color -> n.families.map {
                    RelicRules.Slot(listOf(RelicRules.Target(n.color, it)), n.scope)
                }
                is Node.Family ->
                    listOf(RelicRules.Slot(listOf(RelicRules.Target(n.color, n.family)), n.scope))
            }
        }
    }
}

// ────────────────────────── JSON 细节 ──────────────────────────

private fun scopeToJson(s: RelicRules.Scope): String = when (s) {
    RelicRules.Scope.ALL -> "all"
    RelicRules.Scope.TWO_PLUS -> "2+"
    RelicRules.Scope.ONE -> "1"
}

private fun scopeFromJson(s: String?): RelicRules.Scope = when (s) {
    "2+" -> RelicRules.Scope.TWO_PLUS
    "1" -> RelicRules.Scope.ONE
    else -> RelicRules.Scope.ALL
}

private fun opToJson(op: RelicRules.Op): String = op.symbol

private fun opFromJson(s: String?): RelicRules.Op =
    RelicRules.Op.entries.firstOrNull { it.symbol == s } ?: RelicRules.Op.EQ

private fun atomToJson(a: RelicRules.Atom): JSONObject = when (a) {
    is RelicRules.Atom.Count -> JSONObject()
        .put("t", "cnt").put("c", a.color).put("f", a.family ?: JSONObject.NULL)
        .put("op", opToJson(a.op)).put("n", a.n)

    is RelicRules.Atom.Stars -> JSONObject()
        .put("t", "stars").put("c", a.color).put("f", a.family ?: JSONObject.NULL)
        .put("op", opToJson(a.op)).put("n", a.n)

    is RelicRules.Atom.Value -> JSONObject()
        .put("t", "value").put("c", a.color).put("f", a.family)
        .put("op", opToJson(a.op)).put("m", a.mult)

    is RelicRules.Atom.Floor -> JSONObject()
        .put("t", "floor").put("op", opToJson(a.op)).put("n", a.n)

    is RelicRules.Atom.Boss -> JSONObject().put("t", "boss").put("unit", a.unitId)
}

private fun atomFromJson(o: JSONObject): RelicRules.Atom? = when (o.optString("t")) {
    "cnt" -> RelicRules.Atom.Count(
        o.optInt("c"),
        if (o.isNull("f")) null else o.optInt("f"),
        opFromJson(o.optString("op")),
        o.optInt("n"),
    )
    "stars" -> RelicRules.Atom.Stars(
        o.optInt("c"),
        if (o.isNull("f")) null else o.optInt("f"),
        opFromJson(o.optString("op")),
        o.optInt("n"),
    )
    "value" -> RelicRules.Atom.Value(
        o.optInt("c"),
        o.optInt("f").takeIf { it in 1..5 } ?: 1,
        opFromJson(o.optString("op")),
        o.optInt("m").coerceIn(1, 5),
    )
    "floor" -> RelicRules.Atom.Floor(opFromJson(o.optString("op")), o.optInt("n"))
    // 老版本（2026-12-01 之前）的「毒/诅咒件数」是两族合计 ⇒ 退化成「削弱·诅咒件数」
    "dot" -> RelicRules.Atom.Count(2, 2, opFromJson(o.optString("op")), o.optInt("n"))
    "boss" -> RelicRules.Atom.Boss(
        o.optInt("unit").takeIf { it > 0 } ?: LabBosses.VENOM_SALAMANDER,
    )
    // 老版本存的是「特殊局」（当前区 ≤ 3 且 3 区 Boss = 毒液沙罗曼蛇）⇒ 迁移成「本局boss包含毒液沙罗曼蛇」
    "special" -> RelicRules.Atom.Boss(LabBosses.VENOM_SALAMANDER)
    else -> null
}

private fun rulesToJson(list: List<RelicRules.Rule>): JSONArray {
    val arr = JSONArray()
    for (r in list) {
        val conds = JSONArray()
        for (c in r.conds) {
            val atoms = JSONArray()
            for (a in c.atoms) atoms.put(atomToJson(a))
            conds.put(atoms)
        }
        val targets = JSONArray()
        for (t in r.targets) {
            targets.put(JSONArray().put(t.color).put(t.family ?: JSONObject.NULL))
        }
        arr.put(
            JSONObject()
                .put("conds", conds)
                .put("targets", targets)
                .put("scope", scopeToJson(r.scope))
                .put("on", r.enabled),
        )
    }
    return arr
}

private fun rulesFromJson(arr: JSONArray?): List<RelicRules.Rule> {
    if (arr == null) return emptyList()
    val out = ArrayList<RelicRules.Rule>(arr.length())
    for (i in 0 until arr.length()) {
        val o = arr.optJSONObject(i) ?: continue
        val conds = ArrayList<RelicRules.Cond>()
        val cs = o.optJSONArray("conds")
        if (cs != null) for (j in 0 until cs.length()) {
            val atomsArr = cs.optJSONArray(j) ?: continue
            val atoms = ArrayList<RelicRules.Atom>(atomsArr.length())
            for (k in 0 until atomsArr.length()) {
                atomFromJson(atomsArr.optJSONObject(k) ?: continue)?.let { atoms.add(it) }
            }
            if (atoms.isNotEmpty()) conds.add(RelicRules.Cond(atoms))
        }
        val targets = ArrayList<RelicRules.Target>()
        val ts = o.optJSONArray("targets")
        if (ts != null) for (j in 0 until ts.length()) {
            val t = ts.optJSONArray(j) ?: continue
            val color = t.optInt(0)
            val family = if (t.isNull(1)) null else t.optInt(1)
            targets.add(RelicRules.Target(color, family))
        }
        if (targets.isEmpty()) continue
        out.add(
            RelicRules.Rule(
                conds,
                targets,
                scopeFromJson(o.optString("scope")),
                // 老版本的 JSON 没有 "on" 字段 ⇒ 默认开启
                enabled = if (o.has("on")) o.optBoolean("on") else true,
            ),
        )
    }
    return out
}

private fun nodesToJson(nodes: List<RelicLayout.Node>): JSONArray {
    val arr = JSONArray()
    for (n in nodes) {
        val o = JSONObject().put("scope", scopeToJson(n.scope)).put("color", n.color)
        when (n) {
            is RelicLayout.Node.Color -> o.put("k", "c").put("families", JSONArray(n.families))
            is RelicLayout.Node.Family -> o.put("k", "f").put("family", n.family)
        }
        arr.put(o)
    }
    return arr
}

private fun nodesFromJson(arr: JSONArray?): List<RelicLayout.Node> {
    if (arr == null) return emptyList()
    val out = ArrayList<RelicLayout.Node>(arr.length())
    for (i in 0 until arr.length()) {
        val o = arr.optJSONObject(i) ?: continue
        val color = o.optInt("color")
        val scope = scopeFromJson(o.optString("scope"))
        if (o.optString("k") == "c") {
            val fa = o.optJSONArray("families") ?: continue
            val families = ArrayList<Int>(fa.length())
            for (j in 0 until fa.length()) {
                val f = fa.optInt(j)
                if (f in 1..5 && f !in families) families.add(f)
            }
            if (families.isNotEmpty()) out.add(RelicLayout.Node.Color(color, families, scope))
        } else {
            val f = o.optInt("family")
            if (f in 1..5) out.add(RelicLayout.Node.Family(color, f, scope))
        }
    }
    return out
}
