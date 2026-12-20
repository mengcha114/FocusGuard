package com.focusguard.app.util

import android.content.ComponentName
import android.content.Context
import android.util.Base64
import android.util.Log
import com.focusguard.app.MainActivity
import com.focusguard.app.access.GuardAccessibilityService
import com.focusguard.app.service.LockGuardService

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
 * 脚本 + 备份放 /data/local/tmp/focusguard_wd（shell 可写），带 pid 文件，锁机结束用 stop 文件停止。
 */
object GuardShellWatchdog {

    private const val TAG = "GuardShellWD"
    private const val DIR = "/data/local/tmp/focusguard_wd"

    /** 之前是否确实用 root 启动成功过（避免没有 Shizuku/Root 时每 30s 空跑一次 su）。 */
    @Volatile
    private var rootSeen = false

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
            // 先写两份（wd.sh + 隐藏备份 .wd_bak）；若已有存活进程则不重复起
            val cmd = "mkdir -p $DIR; echo $b64 | base64 -d > $DIR/wd.sh; " +
                "cp $DIR/wd.sh $DIR/.wd_bak; chmod 700 $DIR/wd.sh $DIR/.wd_bak; rm -f $DIR/stop; " +
                "if [ -f $DIR/wd.pid ] && [ -r /proc/\$(cat $DIR/wd.pid)/cmdline ] && " +
                "tr '\\0' ' ' < /proc/\$(cat $DIR/wd.pid)/cmdline | grep -q 'focusguard_wd/wd.sh'; then " +
                "echo __FGWD_OK__; exit 0; fi; " +
                "(setsid sh $DIR/wd.sh >/dev/null 2>&1 &); echo __FGWD_OK__"
            if (!exec(cmd)) {
                Log.w(TAG, "外置看门狗启动失败（Shizuku/Root 均不可用）")
                false
            } else {
                Log.d(TAG, "外置看门狗已部署/校验（10s 轮询，包名 $pkg）")
                true
            }
        }.getOrDefault(false)
    }

    /** 锁机巡检里每 30s 调一次：脚本被删/进程被杀时重建（幂等）。 */
    fun ensure(context: Context): Boolean {
        if (com.focusguard.app.enhance.ShizukuEnhancer.isReady()) return start(context)
        return if (rootSeen) start(context) else false
    }

    /** 停止：写 stop、杀 pid、删脚本与备份。返回是否成功发出了停止命令。 */
    fun stop(context: Context): Boolean {
        return runCatching {
            exec(
                "touch $DIR/stop; " +
                    "if [ -f $DIR/wd.pid ]; then kill \$(cat $DIR/wd.pid) 2>/dev/null; fi; " +
                    "pkill -f 'focusguard_wd/wd[.]sh' 2>/dev/null; " +
                    "rm -f $DIR/wd.sh $DIR/.wd_bak $DIR/wd.pid $DIR/stop; " +
                    "echo __FGWD_OK__"
            )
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
        return runCatching {
            val p = ProcessBuilder("su", "-c", cmd).redirectErrorStream(true).start()
            val done = p.waitFor(4, java.util.concurrent.TimeUnit.SECONDS)
            val ok = if (!done) { p.destroy(); false } else p.exitValue() == 0
            if (ok) rootSeen = true
            ok
        }.getOrDefault(false)
    }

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
        "echo \$\$ > \"\$DIR/wd.pid\"",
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
        "  if ! pidof \$PKG >/dev/null 2>&1; then",
        "    # 进程不在：立刻救（停用/挂起/隐藏 → 恢复；补无障碍；拉起服务；仍失败则开界面）",
        "    pm enable \$PKG >/dev/null 2>&1",
        "    pm unsuspend --user 0 \$PKG >/dev/null 2>&1",
        "    pm unhide \$PKG >/dev/null 2>&1",
        "    fix_a11y",
        "    am start-foreground-service -n \$SVC >/dev/null 2>&1",
        "    sleep 1",
        "    if ! pidof \$PKG >/dev/null 2>&1; then",
        "      now=\$(date +%s)",
        "      last=\$(cat \"\$DIR/last_start\" 2>/dev/null || echo 0)",
        "      if [ \$((now - last)) -gt 15 ]; then",
        "        echo \$now > \"\$DIR/last_start\"",
        "        am start -n \$MAIN >/dev/null 2>&1",
        "      fi",
        "    fi",
        "  elif [ \$((n % 10)) -eq 1 ]; then",
        "    # 进程在：每 ~10 秒做一次轻量修复（无障碍掉线等），不每 1 秒折腾",
        "    pm enable \$PKG >/dev/null 2>&1",
        "    pm unsuspend --user 0 \$PKG >/dev/null 2>&1",
        "    pm unhide \$PKG >/dev/null 2>&1",
        "    fix_a11y",
        "    # 进程还在但守护服务被单独杀掉（或进程被 ROM 冻结）时补拉一次",
        "    if ! dumpsys activity services \$PKG 2>/dev/null | grep -qE 'LockGuardService|MonitorService'; then",
        "      am start-foreground-service -n \$SVC >/dev/null 2>&1",
        "    fi",
        "  fi",
        "  sleep 1",
        "done"
    ).joinToString("\n")
}
