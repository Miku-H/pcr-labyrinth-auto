package com.lmj.labyrinthauto

import com.lmj.labyrinthauto.logic.Route
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * `pick_node` 的**屏内口径**回归（2026-12-04）。
 *
 * 由来：11-22 为了修设备上「H 取了 pixelHeight ⇒ 恒判屏外」，把坐标检查整段删了 ——
 * 修对了设备，但 PC 对拍从 140/140 掉到 98/140（`RoutePortTest > 选项节点与PC版一致`）。
 * 现在拆成两颗函数：
 *   · [Route.pickNode]        = 严格屏内（PC 口径，对拍基线，140 条全中）
 *   · [Route.pickNodeAnywhere] = 不看坐标（设备兜底，PC 没有这个分支）
 * 本类只钉边界行为，逐条对拍仍在 `RoutePortTest`。
 */
class RoutePickTest {

    private fun node(id: Int, type: Int?, state: Int = 4, x: Any?, y: Any?): JSONObject {
        val o = JSONObject().put("blockId", id).put("panelState", state)
        if (type != null) o.put("blockType", type)
        o.put("x", x ?: JSONObject.NULL)
        o.put("y", y ?: JSONObject.NULL)
        return o
    }

    private fun idOf(n: JSONObject?): Int? = (n?.opt("blockId") as? Number)?.toInt()

    /** 屏内判定含端点：x=1920 / y=1080 属于屏内（PC 用的就是 `0..W`） */
    @Test
    fun 坐标端点算屏内() {
        val edge = node(10101, 6, x = 1920, y = 1080)
        assertEquals(10101, idOf(Route.pickNode(listOf(edge), emptyList(), 1920, 1080)))
        // 越界一格就不该选了
        assertNull(Route.pickNode(listOf(node(10101, 6, x = 1921, y = 1080)), emptyList(), 1920, 1080))
        assertNull(Route.pickNode(listOf(node(10101, 6, x = 0, y = 1081)), emptyList(), 1920, 1080))
    }

    /** 优先类型在屏外、次优在屏内 ⇒ 选屏内的那个（这是 11-22 之后丢掉的行为） */
    @Test
    fun 屏外优先类型让位给屏内次优() {
        val nodes = listOf(
            node(10201, 6, x = 2000, y = 0),      // 类型最优，但 x 出屏
            node(10301, 4, x = 100, y = 540),     // 其次，屏内
        )
        assertEquals(10301, idOf(Route.pickNode(nodes, emptyList(), 1920, 1080)))
        // 宽松版仍按类型优先级拿那个出屏的（设备上会横向拖动把它拉进来）
        assertEquals(10201, idOf(Route.pickNodeAnywhere(nodes, emptyList())))
    }

    /** 一颗都不在屏内 ⇒ 严格版 null，宽松版照选（调用方据此走 drag 兜底） */
    @Test
    fun 全在屏外时严格版返回null() {
        val nodes = listOf(
            node(10201, 6, x = -10, y = 540),
            node(10301, 4, x = 2400, y = 540),
        )
        assertNull(Route.pickNode(nodes, emptyList(), 1920, 1080))
        assertNotNull(Route.pickNodeAnywhere(nodes, emptyList()))
        assertEquals(10201, idOf(Route.pickNodeAnywhere(nodes, emptyList())))
    }

    /** 没有 x/y 字段（或为 null）一律当"屏内不可知" ⇒ 严格版不选，温和地说：不猜 */
    @Test
    fun 缺坐标当屏外() {
        val nodes = listOf(node(10101, 7, x = null, y = -5))
        assertNull(Route.pickNode(nodes, emptyList(), 1920, 1080))
        assertEquals(10101, idOf(Route.pickNodeAnywhere(nodes, emptyList())))
    }

    /** `nxt` 非空时必须落在后继里；空的 `nxt` 不做过滤（PC 口径） */
    @Test
    fun next过滤() {
        val nodes = listOf(
            node(10201, 6, x = 100, y = 540),
            node(10202, 1, x = 200, y = 540),
        )
        assertEquals(10202, idOf(Route.pickNode(nodes, listOf(10202), 1920, 1080)))
        assertEquals(10201, idOf(Route.pickNode(nodes, emptyList(), 1920, 1080)))
    }

    /** 类型优先级取 [Route.MAZE_TARGET_PREFER] 里靠前的；同类型再比 blockId 小者 */
    @Test
    fun 类型优先级与平局() {
        val nodes = listOf(
            node(10101, 1, x = 100, y = 540),
            node(10201, 7, x = 100, y = 540),
            node(10301, 6, x = 100, y = 540),
            node(10401, 6, x = 100, y = 540),
        )
        // 优先级表 6,7,5,2,4,3,8,1 ⇒ 两颗 6 里取 blockId 小的
        assertEquals(10301, idOf(Route.pickNode(nodes, emptyList(), 1920, 1080)))
        assertEquals(0, Route.MAZE_TARGET_PREFER.indexOf(6))
        assertEquals(1, Route.MAZE_TARGET_PREFER.indexOf(7))
    }

    /** panelState≠4 的节点（暗的）不参与，哪怕它在屏内且类型最优 */
    @Test
    fun 未点亮的不选() {
        val nodes = listOf(
            node(10201, 6, state = 3, x = 100, y = 540),
            node(10301, 4, state = 4, x = 100, y = 540),
        )
        assertEquals(10301, idOf(Route.pickNode(nodes, emptyList(), 1920, 1080)))
    }
}
