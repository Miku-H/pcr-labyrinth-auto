package com.lmj.labyrinthauto.logic.relic

/**
 * 迷宫里会出现 Boss 的只有 **3 区**和 **5 区**，各 5 个 —— 共 10 个（2026-12-01 用户口径：
 * 「本局boss包含」这个条件就是从这里选一个名字）。
 *
 * `unitId` 取自 `assets/lab_boss_quests.json`（实战编号，和刷开局白名单
 * [com.lmj.labyrinthauto.reroll.RerollConfig.bossArea3] / `bossArea5` 是同一套 id）。
 */
data class LabBoss(val unitId: Int, val name: String, val region: Int)

object LabBosses {
    /** 毒液沙罗曼蛇：旧的「特殊局」条件（3 区这个 Boss 才适用的遗物规则） */
    const val VENOM_SALAMANDER = 306604

    val ALL: List<LabBoss> = listOf(
        // 3 区
        LabBoss(301206, "巨型魔像", 3),
        LabBoss(303306, "暗黑滴水嘴兽", 3),
        LabBoss(VENOM_SALAMANDER, "毒液沙罗曼蛇", 3),
        LabBoss(312505, "厄勒克特拉夫人", 3),
        LabBoss(319604, "冰霜魔狼", 3),
        // 5 区
        LabBoss(301701, "炸脖龙", 5),
        LabBoss(302501, "奇美拉", 5),
        LabBoss(310103, "愤怒巨龙", 5),
        LabBoss(315004, "领主哥布林", 5),
        LabBoss(319401, "究极守护者", 5),
    )

    fun nameOf(unitId: Int): String = ALL.firstOrNull { it.unitId == unitId }?.name ?: "Boss$unitId"

    fun indexOf(unitId: Int): Int = ALL.indexOfFirst { it.unitId == unitId }.coerceAtLeast(0)
}
