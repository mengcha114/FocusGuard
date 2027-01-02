package com.focusguard.app.util

import android.content.ComponentName
import android.content.Context
import android.util.Base64
import android.util.Log
import com.focusguard.app.MainActivity
import com.focusguard.app.access.GuardAccessibilityService
import com.focusguard.app.service.LockGuardService
import java.util.concurrent.TimeUnit

/**
 * 外置 shell 看门狗（仅在 Shizuku 或 Root 可用时部署）。
 *
 * 每 10 秒轮询一次：把**本应用**从被停用 / 被挂起 / 被隐藏的状态救回来，
 * 把无障碍**真正绑定**回来（名单里有 ≠ 已绑定），并拉起锁机守护服务。
 * 用来对抗「能拿 shell 的破解工具」（它们可能 `pm disable-user` / `pm suspend` /
 * `pm hide` 我们的应用，或删除脚本、按路径杀进程）。
 *
 * **包名/组件在运行时取**：general 版 applicationId 是 `com.focusguard.app.general`，
 * 写死 `com.focusguard.app` 会导致通用版完全无效（3.16.0 实测问题）。
 * 只操作本应用，不碰任何其他 App。
 *
 * 脚本 + 备份放 /data/local/tmp/focusguard_wd（shell 可写）：
 * - `wd.sh`（主）：原巡检逻辑 + 写心跳 `wd.hb`；检测备份存活/心跳，死了或心跳超时
 *   （被 SIGSTOP/冻结）就杀掉重拉。
 * - `.wd_bak`（隐藏备份）：只写心跳 `wd2.hb` 并盯着主脚本，主挂了自己拉起；
 *   pid 文件 `wd.pid` / `wd2.pid`。两者同一份脚本，按 `$0` 区分角色。
 * - root 可用时写 `/data/adb/service.d/focusguard_wd.sh` 开机自动拉起，stop 时清掉。
 * - 锁机结束用 stop 文件停止。
 */
object GuardShellWatchdog {

    private const val TAG = "GuardShellWD"
    private const val DIR = "/data/local/tmp/focusguard_wd"
    private const val BOOT_SCRIPT = "/data/adb/service.d/focusguard_wd.sh"

    /** 之前是否确实用 root 启动成功过（避免没有 Shizuku/Root 时每 30s 空跑一次 su）。 */
    @Volatile
    private var rootSeen = false

    /** root 探测只做一次（不存在 root 的手机不要反复起 su）。 */
    @Volatile
    private var rootProbed = false

    /** root 开机自启脚本是否已尝试安装（每进程一次，避免每 30s 起一次 su）。 */
    @Volatile
    private var rootBootTried = false

    /** 启动或校验重建。返回是否成功执行了 shell 命令（Shizuku/Root 均不可用时 false）。 */
    fun start(context: Context): Boolean {
        return runCatching {
            val app = context.applicationContext
            val pkg = app.packageName
            val a11y = ComponentName(app, GuardAccessibilityService::class.java)
            val script = buildScript(
                pkg = pkg,
                a11yShort = a11y.flattenToShortString(),
                a11yFull = a11y.flattenToString(),
                serviceComp = ComponentName(app, LockGuardService::class.java).flattenToString(),
                mainComp = ComponentName(app, MainActivity::class.java).flattenToString()
            )
            val b64 = Base64.encodeToString(script.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
            // 写两份（wd.sh + 隐藏备份 .wd_bak）；主/备份各自检查对方 pid+cmdline，缺谁起谁。
            // 运行中的脚本用 mv 原子替换，避免原地截断已有 shell 正在读的文件。
            val cmd = "mkdir -p $DIR; echo $b64 | base64 -d > $DIR/wd.new && mv $DIR/wd.new $DIR/wd.sh; " +
                "echo $b64 | base64 -d > $DIR/.wd_bak.new && mv $DIR/.wd_bak.new $DIR/.wd_bak; " +
                "chmod 700 $DIR/wd.sh $DIR/.wd_bak; rm -f $DIR/stop; " +
                "alive() { [ -f \"\$1\" ] && [ -r /proc/\$(cat \"\$1\" 2>/dev/null)/cmdline ] && " +
                "tr '\\0' ' ' < /proc/\$(cat \"\$1\" 2>/dev/null)/cmdline | grep -q \"\$2\"; }; " +
                "if ! alive $DIR/wd.pid 'focusguard_wd/wd[.]sh'; then " +
                "(setsid sh $DIR/wd.sh >/dev/null 2>&1 &); fi; " +
                "if ! alive $DIR/wd2.pid 'focusguard_wd/[.]wd_bak'; then " +
                "(setsid sh $DIR/.wd_bak >/dev/null 2>&1 &); fi; " +
                "echo __FGWD_OK__"
            if (!exec(cmd)) {
                Log.w(TAG, "外置看门狗启动失败（Shizuku/Root 均不可用）")
                false
            } else {
                maybeInstallRootBoot()
                Log.d(TAG, "外置看门狗已部署/校验（主+备份互盯，10s 轮询，包名 $pkg）")
                true
            }
        }.getOrDefault(false)
    }

    /** 锁机巡检里每 30s 调一次：脚本被删/进程被杀时重建（幂等）。 */
    fun ensure(context: Context): Boolean {
        if (com.focusguard.app.enhance.ShizukuEnhancer.isReady()) return start(context)
        // 进程重启后 rootSeen 会丢；每进程最多探测一次 root，避免无 root 手机反复起 su。
        if (rootSeen || (!rootProbed && probeRootOnce())) return start(context)
        return false
    }

    /** 停止：写 stop、杀主/备份 pid、删脚本与备份、清掉 root 开机脚本。返回是否成功发出了停止命令。 */
    fun stop(context: Context): Boolean {
        return runCatching {
            val ok = exec(
                "touch $DIR/stop; " +
                    "for f in wd.pid wd2.pid; do " +
                    "[ -f $DIR/\$f ] && kill \$(cat $DIR/\$f) 2>/dev/null; done; " +
                    "pkill -f 'focusguard_wd/wd[.]sh' 2>/dev/null; " +
                    "pkill -f 'focusguard_wd/[.]wd_bak' 2>/dev/null; " +
                    "rm -f $DIR/wd.sh $DIR/.wd_bak $DIR/wd.pid $DIR/wd2.pid " +
                    "$DIR/wd.hb $DIR/wd2.hb $DIR/stop; " +
                    "echo __FGWD_OK__"
            )
            // root 开机脚本同步清掉（无 root 的手机只探测一次就跳过）
            if (rootSeen || probeRootOnce()) {
                rootExec("rm -f $BOOT_SCRIPT; echo __FGWD_OK__")
            }
            // 允许本轮守护再次启动时重新安装开机脚本。
            rootBootTried = false
            ok
        }.getOrDefault(false)
    }

    private fun exec(cmd: String): Boolean {
        if (com.focusguard.app.enhance.ShizukuEnhancer.isReady()) {
            // 必须用 runForOutput：runCommand 只是发起进程就走，进程对象被回收/被杀时
            // 命令可能还没跑完（部署/停止看门狗、写 settings 都会静默失败）。
            // 命令末尾 echo 标记，读到标记才算真正执行成功。
            val out = com.focusguard.app.enhance.ShizukuEnhancer.runForOutput(
                "sh", "-c", cmd, timeoutMs = 6_000L
            )
            val ok = out != null && out.contains("__FGWD_OK__")
            if (!ok) Log.w(TAG, "看门狗 shell 命令未确认：${(out ?: "null").take(160)}")
            return ok
        }
        // Root 兜底
        return rootExec(cmd)
    }

    private fun rootExec(cmd: String): Boolean = runCatching {
        val p = ProcessBuilder("su", "-c", cmd).redirectErrorStream(true).start()
        val done = p.waitFor(4, TimeUnit.SECONDS)
        if (!done) {
            p.destroy()
            return@runCatching false
        }
        val out = runCatching { p.inputStream.bufferedReader().readText() }.getOrDefault("")
        val ok = p.exitValue() == 0 && (out.contains("__FGWD_OK__") || out.contains("uid=0"))
        if (ok) rootSeen = true
        ok
    }.getOrDefault(false)

    private fun rootOutput(cmd: String): String? = runCatching {
        val p = ProcessBuilder("su", "-c", cmd).redirectErrorStream(true).start()
        val done = p.waitFor(3, TimeUnit.SECONDS)
        if (!done) {
            p.destroy()
            return@runCatching null
        }
        p.inputStream.bufferedReader().readText().trim()
    }.getOrNull()

    /** 只在确认有 root 时写入 /data/adb/service.d 开机脚本；无 root 的手机探测一次即缓存。 */
    private fun probeRootOnce(): Boolean {
        if (rootProbed) return rootSeen
        rootProbed = true
        val out = rootOutput("id")
        rootSeen = out != null && out.contains("uid=0")
        return rootSeen
    }

    private fun maybeInstallRootBoot() {
        if (rootBootTried) return
        if (!(rootSeen || probeRootOnce())) return
        rootBootTried = true
        val boot = buildBootScript()
        val b64 = Base64.encodeToString(boot.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        val ok = rootExec(
            "mkdir -p /data/adb/service.d; echo $b64 | base64 -d > $BOOT_SCRIPT; " +
                "chmod 700 $BOOT_SCRIPT; echo __FGWD_OK__"
        )
        if (ok) Log.d(TAG, "已写入 root 开机自启脚本 $BOOT_SCRIPT")
        else Log.w(TAG, "写入 root 开机自启脚本失败（无 root 权限）")
    }

    private fun buildBootScript(): String = listOf(
        "#!/system/bin/sh",
        "# FocusGuard 外置看门狗开机自启（root，Magisk/KernelSU service.d）",
        "DIR=$DIR",
        "[ -f \"\$DIR/wd.sh\" ] || exit 0",
        "[ -f \"\$DIR/stop\" ] && exit 0",
        "sleep 15",
        "alive() { [ -f \"\$1\" ] && [ -r /proc/\$(cat \"\$1\" 2>/dev/null)/cmdline ] && " +
            "tr '\\0' ' ' < /proc/\$(cat \"\$1\" 2>/dev/null)/cmdline | grep -q \"\$2\"; };",
        "alive \"\$DIR/wd.pid\" 'focusguard_wd/wd[.]sh' || " +
            "(setsid sh \"\$DIR/wd.sh\" >/dev/null 2>&1 &)",
        "alive \"\$DIR/wd2.pid\" 'focusguard_wd/[.]wd_bak' || " +
            "(setsid sh \"\$DIR/.wd_bak\" >/dev/null 2>&1 &)"
    ).joinToString("\n")

    private fun buildScript(
        pkg: String,
        a11yShort: String,
        a11yFull: String,
        serviceComp: String,
        mainComp: String
    ): String = listOf(
        "#!/system/bin/sh",
        "DIR=$DIR",
        "PKG=$pkg",
        "SHORT=$a11yShort",
        "FULL=$a11yFull",
        "SVC=$serviceComp",
        "MAIN=$mainComp",
        "# 主脚本 wd.sh 与隐藏备份 .wd_bak 是同一份内容，按 \$0 区分角色",
        "case \"\$0\" in",
        "  *wd.sh)",
        "    ROLE=main; PIDF=\"\$DIR/wd.pid\"; HBF=\"\$DIR/wd.hb\";",
        "    PEER_PID=\"\$DIR/wd2.pid\"; PEER_HB=\"\$DIR/wd2.hb\";",
        "    PEER=\"\$DIR/.wd_bak\"; PEER_PAT=\"focusguard_wd/[.]wd_bak\"",
        "    ;;",
        "  *)",
        "    ROLE=bak; PIDF=\"\$DIR/wd2.pid\"; HBF=\"\$DIR/wd2.hb\";",
        "    PEER_PID=\"\$DIR/wd.pid\"; PEER_HB=\"\$DIR/wd.hb\";",
        "    PEER=\"\$DIR/wd.sh\"; PEER_PAT=\"focusguard_wd/wd[.]sh\"",
        "    ;;",
        "esac",
        "echo \$\$ > \"\$PIDF\"",
        "peer_alive() {",
        "  [ -f \"\$PEER_PID\" ] || return 1",
        "  p=\$(cat \"\$PEER_PID\" 2>/dev/null)",
        "  [ -n \"\$p\" ] || return 1",
        "  [ -r \"/proc/\$p/cmdline\" ] || return 1",
        "  tr '\\0' ' ' < \"/proc/\$p/cmdline\" 2>/dev/null | grep -q \"\$PEER_PAT\"",
        "}",
        "peer_miss=0",
        "ensure_peer() {",
        "  if peer_alive; then",
        "    if [ -f \"\$PEER_HB\" ]; then",
        "      peer_miss=0",
        "      now=\$(date +%s)",
        "      hb=\$(cat \"\$PEER_HB\" 2>/dev/null || echo 0)",
        "      case \"\$hb\" in ''|*[!0-9]*) hb=0;; esac",
        "      if [ \$((now - hb)) -gt 30 ]; then",
        "        # 进程在但心跳停了（被冻结/卡死）：杀掉重拉",
        "        kill -9 \$(cat \"\$PEER_PID\" 2>/dev/null) 2>/dev/null",
        "        rm -f \"\$PEER_HB\"",
        "        (setsid sh \"\$PEER\" >/dev/null 2>&1 &)",
        "      fi",
        "    else",
        "      # 刚起的伙伴还没写心跳，宽限 6 拍（约 30s）；旧版没心跳脚本也会被替换",
        "      peer_miss=\$((peer_miss + 1))",
        "      if [ \$peer_miss -ge 6 ]; then",
        "        kill -9 \$(cat \"\$PEER_PID\" 2>/dev/null) 2>/dev/null",
        "        peer_miss=0",
        "        (setsid sh \"\$PEER\" >/dev/null 2>&1 &)",
        "      fi",
        "    fi",
        "  else",
        "    peer_miss=0",
        "    rm -f \"\$PEER_HB\"",
        "    (setsid sh \"\$PEER\" >/dev/null 2>&1 &)",
        "  fi",
        "}",
        "fix_a11y() {",
        "  cur=\$(settings get secure enabled_accessibility_services 2>/dev/null)",
        "  if echo \"\$cur\" | grep -q GuardAccessibilityService; then",
        "    if dumpsys accessibility 2>/dev/null | grep -q 'Bound services'; then",
        "      if ! dumpsys accessibility 2>/dev/null | sed -n '/Bound services/,\$p' | grep -q GuardAccessibilityService; then",
        "        new=\$(echo \"\$cur\" | sed \"s#:\$SHORT##g; s#\$SHORT:##g; s#^\$SHORT\$##g; s#:\$FULL##g; s#\$FULL:##g; s#^\$FULL\$##g; s#::#:#g; s#^:##; s#:\$##\")",
        "        [ -z \"\$new\" ] && new=\"null\"",
        "        settings put secure enabled_accessibility_services \"\$new\" >/dev/null 2>&1",
        "        sleep 1",
        "        cur=\$(settings get secure enabled_accessibility_services 2>/dev/null)",
        "        if [ \"\$cur\" = \"null\" ] || [ -z \"\$cur\" ]; then cur=\"\$SHORT\"; else cur=\"\$cur:\$SHORT\"; fi",
        "        settings put secure enabled_accessibility_services \"\$cur\" >/dev/null 2>&1",
        "        settings put secure accessibility_enabled 1 >/dev/null 2>&1",
        "      fi",
        "    fi",
        "  else",
        "    if [ \"\$cur\" = \"null\" ] || [ -z \"\$cur\" ]; then cur=\"\$SHORT\"; else cur=\"\$cur:\$SHORT\"; fi",
        "    settings put secure enabled_accessibility_services \"\$cur\" >/dev/null 2>&1",
        "    settings put secure accessibility_enabled 1 >/dev/null 2>&1",
        "  fi",
        "}",
        "n=0",
        "while [ ! -f \"\$DIR/stop\" ]; do",
        "  n=\$((n + 1))",
        "  # 心跳 / 互盯都在每 5 拍（约 5-10s）做一次，不加到 1s 高频路径里",
        "  if [ \$((n % 5)) -eq 1 ]; then",
        "    date +%s > \"\$HBF\" 2>/dev/null",
        "  elif [ \$((n % 5)) -eq 0 ]; then",
        "    ensure_peer",
        "  fi",
        "  if [ \"\$ROLE\" = \"main\" ]; then",
        "    if ! pidof \$PKG >/dev/null 2>&1; then",
        "      # 进程不在：立刻救（停用/挂起/隐藏 → 恢复；补无障碍；拉起服务；仍失败则开界面）",
        "      pm enable \$PKG >/dev/null 2>&1",
        "      pm unsuspend --user 0 \$PKG >/dev/null 2>&1",
        "      pm unhide \$PKG >/dev/null 2>&1",
        "      fix_a11y",
        "      am start-foreground-service -n \$SVC >/dev/null 2>&1",
        "      sleep 1",
        "      if ! pidof \$PKG >/dev/null 2>&1; then",
        "        now=\$(date +%s)",
        "        last=\$(cat \"\$DIR/last_start\" 2>/dev/null || echo 0)",
        "        if [ \$((now - last)) -gt 15 ]; then",
        "          echo \$now > \"\$DIR/last_start\"",
        "          am start -n \$MAIN >/dev/null 2>&1",
        "        fi",
        "      fi",
        "    elif [ \$((n % 10)) -eq 1 ]; then",
        "      # 进程在：每 ~10 秒做一次轻量修复（无障碍掉线等），不每 1 秒折腾",
        "      pm enable \$PKG >/dev/null 2>&1",
        "      pm unsuspend --user 0 \$PKG >/dev/null 2>&1",
        "      pm unhide \$PKG >/dev/null 2>&1",
        "      fix_a11y",
        "      # 进程还在但守护服务被单独杀掉（或进程被 ROM 冻结）时补拉一次",
        "      if ! dumpsys activity services \$PKG 2>/dev/null | grep -qE 'LockGuardService|MonitorService'; then",
        "        am start-foreground-service -n \$SVC >/dev/null 2>&1",
        "      fi",
        "    fi",
        "  fi",
        "  sleep 1",
        "done"
    ).joinToString("\n")
}
