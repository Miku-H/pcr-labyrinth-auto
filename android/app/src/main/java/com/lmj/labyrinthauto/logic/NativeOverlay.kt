package com.lmj.labyrinthauto.logic

import com.lmj.labyrinthauto.input.InputBackend

/**
 * 游戏自己的**原生页**（AutoLogin / Welcome / 公告…盖在 Unity 上面）的**轻量**处理。
 *
 * ★2026-11-28（用户）：**不要用重读取**。
 *   实测开销：`dumpsys input` 85~187ms、`uiautomator dump` **1.3~2.0s**；插进主循环不只是慢，
 *   还会给游戏添负载（用户明确提醒"可能导致游戏异常崩溃"）。而且缓存化的读法一旦读错更麻烦。
 *
 * 所以这里**不做任何读取**，只用"判据（轻）+ 动作（轻）"：
 *   · 判据：agent 的 `UnityEngine.Application.isFocused`（微秒级、进程内，见 [MazeLoop]/[Navigator] 调用点）；
 *     前台包名仍是游戏、但 Unity 失焦 ⇒ 上面盖了游戏自己的原生页。
 *   · 动作：①先点**弹窗以外**的地方（公告这类点外部即可关）；
 *           ②几轮之后仍关不掉 ⇒ 发 `BACK`（等价"取消"；两按钮框的取消语义一致）。
 *   两者都是一次 `input` 命令（与平时点击同一量级），**没有 dump、没有 dumpsys**。
 */
object NativeOverlay {

    /**
     * 轻量"关一下"这个原生页。
     * @param round 本轮是第几次处理（1 起）——前几轮点页面外，之后退化为 BACK。
     * @return 人话描述（写日志用）
     */
    suspend fun nudge(input: InputBackend, round: Int): String =
        if (round <= 2) {
            // 参考系 1920×1080（[InputBackend] 约定）：贴左边缘中部 ⇒ 落在居中弹窗之外
            input.tap(6, 540)
            "点了弹窗外 (6,540)"
        } else {
            input.back()
            "按返回（=取消）"
        }
}
