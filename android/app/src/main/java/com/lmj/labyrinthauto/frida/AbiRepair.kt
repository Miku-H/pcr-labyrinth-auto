package com.lmj.labyrinthauto.frida

import android.os.Build
import android.os.SystemClock
import com.lmj.labyrinthauto.core.AppState
import kotlinx.coroutines.delay

/**
 * 游戏 ABI 异常修复（2026-10-29 实测定案）。
 *
 * ## 为什么需要它
 * 注入链路**硬依赖 x86_64**：所有 hook 脚本都按 x86_64 写（`libil2cpp.so` + 硬编码 RVA +
 * `xmm0` 传浮点），而且 Houdini 转译层下 x86_64 宿主进程的模块表里**根本没有** `libil2cpp.so`
 * （`/proc/<pid>/maps` 里也 grep 不到），`waitIl2CppMapped()` 必然超时、注入后也摸不到 il2cpp。
 *
 * ## 为什么会变成 arm64
 * MuMu 里有一张云端下发的「按包名指定 ABI」表
 * （`/system/etc/mumu-configs/abi-select-android12.config`，由 `file-update.config` 从
 * `mumu.nie.netease.com` 拉取）。读取它的是 **MuMu 魔改过的 system_server**（日志 tag `NativeHelper`），
 * 只在该包**安装/更新时**决策一次：
 * ```
 * D NativeHelper: com.bilibili.priconne found in abi White list config, value is: x86. The index in supportAbis:-1
 * W NativeHelper: com.bilibili.priconne in abi white list config but not in supportAbiList:[armeabi]
 * I NativeHelper: com.bilibili.priconne use max number of library use abi:armeabi-v7a index:0
 * ```
 * 表里给公主连结写的是 **x86（32 位）**，而现行 APK 早就没有 `lib/x86`（实测 `lib/x86` 条目数 = 0）
 * ⇒ 白名单命中但索引 -1 ⇒ 回退「库数量最多」策略 ⇒ `arm64-v8a`。渠道服（`*.yofun.mumu`）
 * 压根不在表里（整串匹配，`com\.bilibili\.priconne` 不匹配它）⇒ 同样 arm64。
 *
 * ## 修法：本地重装，零下载
 * Android 安装后 APK 一直留在 `/data/app/~~<hash>/<pkg>-<hash>/base.apk`（`pm path` 可取），
 * 那就是应用的运行实体，不是缓存。所以可以原地重装：
 * ```
 * pm install -r --abi x86_64 <base.apk>
 * ```
 * 实测（MuMu 12 / Android 12 / 官服 11.7.2，1.87GB 包）：
 *  * 耗时 **8 秒**，输出 `Success`；
 *  * `primaryCpuAbi` arm64-v8a → **x86_64**，`lib/` 解压目录 arm64 → x86_64（14 个 so）；
 *  * `firstInstallTime` 不变、`/data/data` 保留 ⇒ 是 update，**存档不丢**；
 *  * 不联网、不下载任何包（用的是设备上那份 base.apk）。
 *
 * 显式 `--abi` **优先级高于那张白名单表**（重装日志里白名单仍是 `x86`、仍报 `index:-1`，
 * 最终 ABI 依旧是 x86_64），所以**不需要改表**（`/system` 是只读块设备，改表反而要 remount，
 * 实测 `mount -o rw,remount /system` 会长时间阻塞）。
 *
 * ⚠️ 表不改的副作用：MuMu 商店下次**自动更新**游戏时会再按表选一次 ⇒ 又回 arm64
 * ⇒ 所以本模块是「每次启动前幂等检查一次」的设计，而不是一次性的。
 *
 * ⚠️ 不适用于 App Bundle 按 ABI 拆分的包（那种设备上只有 `split_config.arm64_v8a.apk`，
 * 没有 x86_64 那一份，`--abi` 会 `INSTALL_FAILED_NO_MATCHING_ABIS`）。
 * 现行 PCR 包是单 APK、三套 ABI 齐全，实测可用；本模块用 [x86LibCount] 预检兜住这种例外。
 */
object AbiRepair {

    const val TARGET_ABI = "x86_64"

    /** 设备/配置里合法出现的 ABI 值（用来把 root 命令的错误输出挡在外面）。 */
    private val KNOWN_ABIS = setOf("x86_64", "arm64-v8a", "armeabi-v7a", "x86")

    private const val READ_TIMEOUT_MS = 8_000L
    private const val LIST_TIMEOUT_MS = 20_000L

    /** 1.9GB 的包在 MuMu 虚拟磁盘上实测 8s 装完，给足冗余（另加 su 授权框等待）。 */
    private const val INSTALL_TIMEOUT_MS = 180_000L

    /** 重装后等旧进程真正退出的上限（`pm install` 杀进程是异步的，见 [waitGone]）。 */
    private const val GONE_TIMEOUT_MS = 5_000L

    /**
     * ★这台**设备本身**支不支持 x86_64（2026-10-30 用户："如果是 arm 的设备装了 x64 版本会怎么样"）。
     *
     * 只有 x86/x86_64 模拟器（MuMu、雷电 x86 版…）支持；ARM 真机、ARM 云机都不支持 ——
     * Android 没有 x86-on-ARM 的转译层（Houdini 是反方向：在 x86 上跑 ARM）。
     *
     * 用途：在"要不要修游戏架构"之前先问这个 —— ARM 设备上把目标当成"该修成 x86_64"是错的，
     * 会白跑一次注定 `INSTALL_FAILED_NO_MATCHING_ABIS` 的重装（还会白杀游戏一次）。
     */
    fun deviceSupportsX86_64(): Boolean =
        Build.SUPPORTED_ABIS.any { it.equals(TARGET_ABI, ignoreCase = true) }

    /** 设备 ABI 列表的人话形式（日志用），如 `arm64-v8a/armeabi-v7a/armeabi`。 */
    fun deviceAbiText(): String = Build.SUPPORTED_ABIS.joinToString("/").ifBlank { "?" }

    /** ARM 设备上统一的结论句（两处复用，保证口径一致）。 */
    private fun unsupportedDeviceText(): String =
        "这台设备的 CPU 是 ${deviceAbiText()}，不支持 $TARGET_ABI：本工具目前只在 x86_64 模拟器" +
            "（MuMu / 雷电等 x86 版）上工作，ARM 真机暂不支持"

    data class Result(
        val ok: Boolean,
        /** 本次是否真的做了重装（false = 本来就对 / 没装成） */
        val changed: Boolean,
        val before: String,
        val after: String,
        /**
         * ★true = **确定性修不了**，再试也没用（包内没有 x86_64 库 / 游戏没装 / 没有 root）。
         * 上层应据此停手，别再走「等映射 120s → 注入失败 3 次 → 杀游戏 3 轮 → 暂停 2 分钟」
         * 那条白折腾的路（2026-10-30 审查补）。
         */
        val fatal: Boolean,
        /** 人话结论，直接进日志 */
        val detail: String,
    )

    /** 读已安装包的 primaryCpuAbi（空串 = 读不到：没装 / 没有 root）。 */
    suspend fun readAbi(pkg: String): String {
        val r = RootShell.exec("dumpsys package $pkg | grep -m1 primaryCpuAbi", READ_TIMEOUT_MS)
        return r.out.lineSequence()
            .firstOrNull { it.contains("primaryCpuAbi=") }
            ?.substringAfter("primaryCpuAbi=")
            ?.trim()
            .orEmpty()
    }

    /**
     * 只做「检测 + 说清楚」，**不动手重装**。
     *
     * 用在"用户可能正自己玩着游戏"的时刻（打开助手、服务启动）：重装会杀进程，所以这里只报结论，
     * 真正修复放到用户明确要求接管之后（一键黎明界 / 局内刷开局 / 进迷宫 / 抓凭证）。
     *
     * ★2026-10-30 实测定案：这段原来只挂在 `AutoForegroundService.onCreate` 里，
     *   而那个服务要等用户点「开始 / 一键黎明界」才启动 ⇒ 光打开助手它**从来不跑**
     *   （日志里连"服务已启动"都没有）。现在同时挂在 `MainActivity.onCreate`（与 root 自检并列）。
     */
    suspend fun report(where: String, pkg: String) {
        // 先落一行"进到这里了"：之前结论整行消失、又没有任何异常日志时无从判断到底跑没跑
        AppState.addLog("架构自检（$where）：读游戏 ABI…")
        // ★设备本身就不支持 x86_64（ARM 真机）⇒ 再看游戏是什么架构也没意义，一句话说完就返回
        if (!deviceSupportsX86_64()) {
            AppState.addLog("⚠ ${unsupportedDeviceText()}（$where）")
            return
        }
        val abi = readAbi(pkg)
        when {
            abi.isBlank() -> {
                // ★V4：别把"没 root 读不到"报成"没装"
                val noRoot = RootShell.detect() == null
                AppState.addLog(
                    if (noRoot) "⚠ 没有 root（$where）：读不到游戏架构，注入也做不了"
                    else "⚠ 读不到游戏架构（$where）：可能没装 $pkg",
                )
            }
            abi == TARGET_ABI -> {
                AppState.addLog("✓ 游戏架构 $abi（$where）")
                // ★2026-11-24：顺带**只读**看一眼 MuMu 的 abi-select 配置行 —— 它决定"以后安装/更新"选哪个 ABI。
                //   配置行不是 x86_64 时，商店自动更新一次游戏就会又变 arm64（以前只能靠每次重装纠）。
                //   这里只报告不动手：改配置只发生在"确实需要重装"的那一次，见 [pinConfig]。
                val cfg = runCatching { configLine(pkg) }.getOrNull()
                if (cfg != null && cfg.second != TARGET_ABI) {
                    AppState.addLog(
                        "· 架构配置行是 ${cfg.second}（${cfg.first.substringAfterLast('/')}）：商店自动更新后" +
                            "可能又变 arm64，届时本工具会重装并在同一次把配置顺手钉成 $TARGET_ABI",
                    )
                }
            }
            else -> AppState.addLog(
                "⚠ 游戏架构是 $abi（$where）：走 ARM 翻译层，注入摸不到 il2cpp ⇒ " +
                    "点「一键黎明界 / 抓凭证」时会自动本地重装修复为 $TARGET_ABI",
            )
        }
    }

    /** 取设备内那个 base.apk 的绝对路径（`pm path` 的输出）。 */
    suspend fun baseApk(pkg: String): String? {
        val r = RootShell.exec("pm path $pkg", READ_TIMEOUT_MS)
        return r.out.lineSequence()
            .map { it.trim() }
            .filter { it.startsWith("package:") }
            .map { it.removePrefix("package:") }
            .firstOrNull { it.endsWith("base.apk") }
    }

    /**
     * 数 APK 里 `lib/x86_64/` 的条目数。
     * @return -1 = 判不了（设备没有 `unzip`）；0 = 确实没有 x86_64 库（不能修）
     *
     * 这一步是「先问能不能修，再动手」，避免对着缺库的包白装一遍、再把
     * `INSTALL_FAILED_NO_MATCHING_ABIS` 误报成「重装没生效」。
     * （pcrtool 的 `C_ABI` 就缺这一道，报错只剩"重装后校验仍非 x86_64"。）
     */
    suspend fun x86LibCount(apk: String): Int {
        val r = RootShell.exec("unzip -l $apk | grep -c 'lib/x86_64/'", LIST_TIMEOUT_MS)
        val n = r.out.lineSequence()
            .map { it.trim() }
            .firstOrNull { it.matches(Regex("\\d+")) }
            ?.toIntOrNull()
        if (n == null) {
            AppState.addLog("ABI 预检：这台设备上用不了 unzip，跳过库检查（直接尝试重装）")
        }
        return n ?: -1
    }

    // ────────────────────────── abi-select 配置行（2026-11-24 抄自 PC 脚本 v1.2.0） ──────────────────────────

    /**
     * MuMu「按包名指定 ABI」的配置：Android 12 是 `abi-select-android12.config`，15 是 `abi-select-v2.config`。
     *
     * 设备上**两份都存在**（2026-11-24 本机实测）：
     *  * `/system/etc/mumu-configs/…`：出厂基线，**只读**，官服写的是 `x86`（32 位）——
     *    正是"白名单命中 x86、但现行包没有 lib/x86 ⇒ 索引 -1 ⇒ 回退「库数量最多」⇒ arm64"的来源；
     *  * `/data/system/etc/mumu-configs/…`：**file-update 从云端下发的覆盖版**，可写、时间戳更新
     *    （实测 /data 版 11-12、/system 版 06-15；同目录就有 file-update.config）。
     * ⇒ 之前"改表不可行（/system 只读、remount 会卡住）"这个结论**只对 /system 成立**；
     *   /data 那份是能改的，改完 MuMu 后续安装/更新就一直按 x86_64 选（不用再靠每次重装纠）。
     *
     * ⚠ 生效时机：只在"安装/更新"时被 system_server（NativeHelper）读，⇒ 改完要**重启模拟器**
     *   才影响以后的安装决策；对当前已装的包没有任何作用（那是 [ensure] 里 `pm install` 的事）。
     * ⚠ 行号会变（云端换版会插行），所以每次都现查行号，不缓存。
     */
    private const val CFG_GLOB =
        "/data/system/etc/mumu-configs/abi-select*.config /system/etc/mumu-configs/abi-select*.config"

    /**
     * 模板里的 `%D%` 换成 `$`（Kotlin 字符串里 `$VAR` 会被当模板，写脚本时全用它更不容易踩坑）。
     * 其余占位都用 Kotlin 侧直接插值，跑在设备上的脚本本身保持"无引号歧义"。
     */
    private fun sh(s: String): String = s.replace("%D%", "\$")

    /** 可用的配置文件名（/data 版在前；两个都没有 = 不是 MuMu / 版本不匹配）。 */
    private suspend fun configFiles(): List<String> {
        val r = RootShell.exec(
            sh("for f in $CFG_GLOB; do [ -f \"%D%f\" ] && echo \"%D%f\"; done"),
            8_000L,
            direct = true,
        )
        return r.out.lineSequence().map { it.trim() }
            .filter { it.startsWith("/data/") || it.startsWith("/system/") }
            .filter { it.endsWith(".config") }
            .distinct()
            .toList()
    }

    /**
     * 只读：某配置文件里本包的 ABI 值（null = 该文件没有这个包）。
     *
     * 配置里的包名是转义形式（`com\.bilibili\.priconne`），而 **awk 的 `-v` 会吃掉一层反斜杠**
     * （2026-11-24 实测：`-v p='com\.bilibili\.priconne'` 到手变成 `com.bilibili.priconne` ⇒ 永不相等）。
     * ⇒ 一律"取第一列 → 去掉反斜杠 → 与裸包名比较"，绕开转义问题。
     */
    private suspend fun configAbi(file: String, pkg: String): String? {
        val r = RootShell.exec(
            sh("awk -v q='$pkg' '{f=%D%1; gsub(/\\\\/,\"\",f); if(f==q){print %D%2; exit}}' '$file'"),
            8_000L,
            direct = true,
        )
        // 只认合法 ABI 值：没有 root / awk 不存在时这里会拿到错误文本，不能当"配置值"用
        return r.text.lineSequence().map { it.trim() }.firstOrNull { it in KNOWN_ABIS }
    }

    /** 本包里第一个含有本包条目的配置文件 + 当前 ABI（只读，日志/自检用）。 */
    private suspend fun configLine(pkg: String): Pair<String, String>? {
        for (f in configFiles()) {
            val abi = configAbi(f, pkg) ?: continue
            return f to abi
        }
        return null
    }

    /** /system 当前是不是可写挂载（只读基线上不做任何尝试；remount 实测会长时间阻塞）。 */
    private suspend fun systemRw(): Boolean =
        RootShell.exec("grep ' /system ' /proc/mounts | grep -q ' rw,' && echo LMJ_RW", 8_000L)
            .text.contains("LMJ_RW")

    /**
     * 把配置文件里本包那行钉成 [TARGET_ABI]（**best-effort，失败不影响本次重装结果**）。
     *
     * 护栏全部照抄 PC 脚本那套设备端事务（它是逐字节证明"只改了一个 token"）：
     * 备份 + sha256 复核 → awk 只改该行 → **反变换 cmp**（把新值换回旧值应与原文件逐字节相同）
     * → 复制模板保留 owner/mode，写内容，复核 meta/ctx → `mv` 原子替换 → `sync`
     * → 终态复核（行值 / 哈希 / meta），任一步不过就 `cp -p` 备份回滚。
     *
     * @return 一句人话结论（直接进日志）
     */
    suspend fun pinConfig(pkg: String): String {
        val files = configFiles()
        if (files.isEmpty()) return "没有 abi-select 配置（非 MuMu / 版本不同），跳过"
        var sawLine = false
        for (f in files) {
            val abi = configAbi(f, pkg) ?: continue
            sawLine = true
            if (abi == TARGET_ABI) return "${f.substringAfterLast('/')} 已是 $TARGET_ABI"
            if (f.startsWith("/system/") && !systemRw()) continue   // 只读基线，跳过
            val bk = "/data/local/tmp/lm_abi_cfg_${System.currentTimeMillis()}.bak"
            val out = RootShell.exec(cfgTxn(f, pkg, abi, bk), 120_000L, direct = true).text
            val last = out.lineSequence().lastOrNull { it.isNotBlank() }?.take(72).orEmpty()
            when {
                out.contains("RESULT=SUCCESS") ->
                    return "${f.substringAfterLast('/')} 已钉成 $TARGET_ABI（重启模拟器后对后续安装生效）"
                out.contains("RESULT=ALREADY") || out.contains("RESULT=NO_CHANGE") ->
                    return "${f.substringAfterLast('/')} 已是 $TARGET_ABI"
                out.contains("RESULT=NO_LINE") -> continue
                out.contains("RESULT=ROLLED_BACK") -> return "改配置失败，已回滚（$last）"
                else -> return "改配置失败（$last），仍按「重装」兜底"
            }
        }
        return if (sawLine) "本包条目只在只读的 /system 配置里，跳过"
        else "配置里没有本包条目（渠道服常见），商店更新后仍可能回退 → 每次接管靠重装纠"
    }

    /** 设备端单行事务（见 [pinConfig] 的护栏说明）。`%D%` = `$`。 */
    private fun cfgTxn(file: String, pkg: String, from: String, bk: String): String = sh(
        "mkdir -p /data/local/tmp; " +
            "CFG='$file'; PK2='$pkg'; TO='$TARGET_ABI'; FROM='$from'; " +
            "BK='$bk'; CAND='$bk.cand'; REV='$bk.rev'; TMP=\"$file.lmabi.tmp\"; " +
            // ★行号查找不能用 `awk -v p='com\\.bilibili\\.priconne'`：awk 的 -v 会吃掉一层反斜杠
            //   （实测 2026-11-24：p 变成 com.bilibili.priconne ⇒ 与配置里的转义形式永不相等 ⇒ NO_LINE）。
            //   改成"取第一列、去掉反斜杠、再和裸包名比"，就绕开了所有转义问题。
            "LN=%D%(awk -v q=\"%D%PK2\" '{f=%D%1; gsub(/\\\\/,\"\",f); if(f==q){print NR; exit}}' \"%D%CFG\"); " +
            "[ -n \"%D%LN\" ] || { echo RESULT=NO_LINE; exit 0; }; " +
            // ★必须先看这一行当前是什么（不然"已经是目标值"时正向不替换、反向却会把目标值改回去 ⇒
            //   UNEXPECTED_DIFF，2026-11-24 冒烟测试踩到）。顺序与 PC 脚本一致：已目标 → 缺原值 → 才改。
            "L=%D%(awk -v n=\"%D%LN\" 'NR==n' \"%D%CFG\"); " +
            "case \"%D%L\" in *\"%D%TO\"*) echo RESULT=ALREADY; exit 0;; esac; " +
            "case \"%D%L\" in *\"%D%FROM\"*) ;; *) echo RESULT=FROM_TOKEN_MISSING; exit 20;; esac; " +
            "H0=%D%(sha256sum \"%D%CFG\" | cut -d' ' -f1) || { echo RESULT=HASH_READ_FAILED; exit 20; }; " +
            "M0=%D%(stat -c '%u:%g:%a' \"%D%CFG\") || { echo RESULT=META_READ_FAILED; exit 20; }; " +
            "C0=%D%(ls -Z \"%D%CFG\" 2>/dev/null | awk '{print %D%1}'); " +
            "cp -p \"%D%CFG\" \"%D%BK\" || { echo RESULT=BACKUP_FAILED; exit 20; }; " +
            "[ \"%D%(sha256sum \"%D%BK\" | cut -d' ' -f1)\" = \"%D%H0\" ] || { echo RESULT=BACKUP_VERIFY_FAILED; exit 20; }; " +
            "awk -v n=\"%D%LN\" -v r=\"%D%TO\" 'NR==n{sub(/$from/,r)} {print}' \"%D%CFG\" > \"%D%CAND\" || { echo RESULT=TRANSFORM_FAILED; exit 20; }; " +
            "awk -v n=\"%D%LN\" -v r=\"%D%FROM\" 'NR==n{sub(/$TARGET_ABI/,r)} {print}' \"%D%CAND\" > \"%D%REV\" || { echo RESULT=REVERSE_FAILED; exit 20; }; " +
            "cmp -s \"%D%REV\" \"%D%CFG\" || { echo RESULT=UNEXPECTED_DIFF; rm -f \"%D%CAND\" \"%D%REV\"; exit 20; }; " +
            "cmp -s \"%D%CFG\" \"%D%CAND\" && { echo RESULT=NO_CHANGE; rm -f \"%D%CAND\" \"%D%REV\"; exit 0; }; " +
            "cp -p \"%D%CFG\" \"%D%TMP\" && cat \"%D%CAND\" > \"%D%TMP\" || { echo RESULT=TEMP_WRITE_FAILED; rm -f \"%D%CAND\" \"%D%REV\" \"%D%TMP\"; exit 20; }; " +
            "[ \"%D%(stat -c '%u:%g:%a' \"%D%TMP\")\" = \"%D%M0\" ] || { echo RESULT=TEMP_META_MISMATCH; rm -f \"%D%CAND\" \"%D%REV\" \"%D%TMP\"; exit 20; }; " +
            "[ -z \"%D%C0\" ] || chcon \"%D%C0\" \"%D%TMP\" 2>/dev/null; " +
            "mv -f \"%D%TMP\" \"%D%CFG\" || { echo RESULT=REPLACE_FAILED; exit 20; }; sync; " +
            "NH=%D%(sha256sum \"%D%CFG\" | cut -d' ' -f1); NM=%D%(stat -c '%u:%g:%a' \"%D%CFG\"); " +
            "NEW=%D%(awk -v n=\"%D%LN\" 'NR==n{print %D%2}' \"%D%CFG\"); " +
            "if [ \"%D%NEW\" = \"%D%TO\" ] && [ \"%D%NH\" = \"%D%(sha256sum \"%D%CAND\" | cut -d' ' -f1)\" ] && [ \"%D%NM\" = \"%D%M0\" ]; then " +
            "echo RESULT=SUCCESS; rm -f \"%D%CAND\" \"%D%REV\"; exit 0; " +
            "else cp -p \"%D%BK\" \"%D%CFG.roll\" && mv -f \"%D%CFG.roll\" \"%D%CFG\" && sync; " +
            "echo RESULT=ROLLED_BACK; rm -f \"%D%CAND\" \"%D%REV\"; exit 22; fi",
    )

    /**
     * 幂等保证 [pkg] 跑在 x86_64 上；不是就在本地重装一次。
     *
     * 调用时机：**用户明确要求接管游戏之后**（一键黎明界 / 局内刷开局 / 进迷宫 / 抓凭证）。
     * 服务启动自检只读不修 —— 那一刻用户可能正自己玩着游戏。
     */
    suspend fun ensure(pkg: String): Result {
        // ★先问设备本身：ARM 真机没有 x86_64 支持 ⇒ 这不是"游戏装错架构"，是**根本跑不了**。
        //   直接 fatal 停手，既不去 `pm install`（那边必然 INSTALL_FAILED_NO_MATCHING_ABIS，
        //   还会白杀一次游戏），也不让上层继续等映射/重试。
        if (!deviceSupportsX86_64()) {
            return Result(false, false, "", "", true, unsupportedDeviceText())
        }
        val before = readAbi(pkg)
        if (before == TARGET_ABI) {
            return Result(true, false, before, before, false, "已是 $TARGET_ABI")
        }
        if (before.isBlank()) {
            // ★V4（2026-10-30）：区分"没 root 读不到"和"没装"，别一律报成"可能没装"
            val noRoot = RootShell.detect() == null
            return Result(
                false, false, "", "", true,
                if (noRoot) "没有 root，读不到 $pkg 的架构（先在设备上允许本应用的 root 授权）"
                else "读不到 $pkg 的 primaryCpuAbi（这台设备/用户空间里没装这个包？）",
            )
        }

        val apk = baseApk(pkg)
            ?: return Result(false, false, before, before, true, "拿不到 base.apk 路径（pm path 无输出）")

        when (val n = x86LibCount(apk)) {
            0 -> return Result(
                false, false, before, before, true,
                "这个安装包内没有 lib/x86_64（只有 ARM 库），换不了架构，需要换全 ABI 的安装包",
            )
            -1 -> AppState.addLog("ABI 预检跳过，直接尝试重装")
            else -> AppState.addLog("ABI 预检：包内含 $n 个 lib/x86_64 库")
        }

        AppState.addLog("游戏架构是 $before（ARM 翻译层，注入摸不到 il2cpp）→ 本地重装修复为 $TARGET_ABI…")
        AppState.addLog("  · 用设备内已有的包（不下载、不联网）：$apk")

        // ★路径里含 ~~ 和 == 但无空格，不加引号也能安全传给 sh
        val inst = RootShell.exec("pm install -r --abi $TARGET_ABI $apk", INSTALL_TIMEOUT_MS)
        val success = inst.out.lineSequence().any { it.trim().equals("Success", ignoreCase = true) }

        if (!success) {
            // ★V2（2026-10-30）：`su` 侧超时（exit=-1）时设备上的 `pm install` 往往仍在跑并已成功，
            //   只按输出判会把"其实修好了"报成失败（上层还会据此停手）⇒ 先复查一次 ABI 再下结论。
            val after = readAbi(pkg)
            if (after == TARGET_ABI) {
                AppState.addLog("安装输出里没抓到 Success，但复核 ABI 已是 $TARGET_ABI → 按成功处理")
                waitGone(pkg)
                pinQuietly(pkg)
                return Result(true, true, before, after, false, "已切到 $TARGET_ABI（输出缺失，已复核）")
            }
            return Result(
                false, false, before, after, false,
                "本地重装没成功：${inst.text.takeLast(240).ifBlank { "（无输出，可能 su 授权超时）" }}",
            )
        }

        val after = readAbi(pkg)
        if (after != TARGET_ABI) {
            return Result(
                false, false, before, after, false,
                "重装成功但复核 primaryCpuAbi=$after（期望 $TARGET_ABI）",
            )
        }

        // ★V3（2026-10-30）：`pm install` 杀进程是异步的 —— 不等它退干净，上层紧接着 `gamePid()`
        //   可能拿到"将死的旧 pid"，于是多走一轮「等映射 → 读到 No such process → 杀游戏重开」。
        waitGone(pkg)

        // ★2026-11-24（用户「可以抄」PC 脚本 v1.2.0）：**只在确实修了一次的时候**顺手把 MuMu 的
        //   abi-select 配置行钉成 x86_64 —— 否则商店下次自动更新会按配置再选一次（实测会回 arm64）。
        //   健康机器上根本走不到这里 ⇒ 零副作用；配置里没有本包（渠道服）时只记一行结论。
        pinQuietly(pkg)

        AppState.addLog("架构修复完成：$before → $after（本地重装，存档保留）")
        return Result(true, true, before, after, false, "已切到 $TARGET_ABI")
    }

    /** [pinConfig] 的无异常包装（改配置是加分项，失败绝不影响"重装成功"这个结论）。 */
    private suspend fun pinQuietly(pkg: String) {
        val msg = runCatching { pinConfig(pkg) }
            .getOrElse { "跳过（${it.javaClass.simpleName}: ${it.message}）" }
        AppState.addLog("架构配置：$msg")
    }

    /** 等目标包真的没有进程了（最多 [GONE_TIMEOUT_MS]；等不到也往下走）。 */
    private suspend fun waitGone(pkg: String) {
        val t0 = SystemClock.elapsedRealtime()
        while (SystemClock.elapsedRealtime() - t0 < GONE_TIMEOUT_MS) {
            val r = RootShell.exec("pidof $pkg", 4_000L)
            if (r.out.trim().isEmpty()) return
            delay(300)
        }
        AppState.addLog("重装后 ${GONE_TIMEOUT_MS / 1000}s 仍有 $pkg 进程残留（继续往下走）")
    }
}
