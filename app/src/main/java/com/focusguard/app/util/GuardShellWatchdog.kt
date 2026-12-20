package com.focusguard.app.util

import android.content.Context
import android.util.Base64
import android.util.Log

/**
 * 外置 shell 看门狗（仅在 Shizuku 或 Root 可用时部署）。
 *
 * 每 10 秒轮询一次：把**本应用**从被停用 / 被挂起 / 被隐藏的状态救回来，
 * 并把无障碍组件补回、拉起锁机守护服务。用来对抗「能拿 shell 的破解工具」
 * （它们可能 `pm disable-user` / `pm suspend` / `pm hide` 我们的应用）。
 *
 * 只操作本应用（pm enable/unsuspend/unhide com.focusguard.app），不碰任何其他 App。
 * 脚本放 /data/local/tmp/focusguard_wd（shell 可写），锁机结束时用 stop 文件停止。
 */
object GuardShellWatchdog {

    private const val TAG = "GuardShellWD"
    private const val DIR = "/data/local/tmp/focusguard_wd"
    private const val PKG = "com.focusguard.app"
    private const val COMP = "com.focusguard.app/.access.GuardAccessibilityService"

    fun start(context: Context) {
        runCatching {
            val script = buildScript()
            val b64 = Base64.encodeToString(script.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
            val cmd = "mkdir -p $DIR; echo $b64 | base64 -d > $DIR/wd.sh; chmod 700 $DIR/wd.sh; " +
                "rm -f $DIR/stop; (setsid sh $DIR/wd.sh >/dev/null 2>&1 &)"
            if (!exec(cmd)) Log.w(TAG, "外置看门狗启动失败（Shizuku/Root 均不可用）")
            else Log.d(TAG, "外置看门狗已启动（10s 轮询）")
        }
    }

    fun stop(context: Context) {
        runCatching {
            exec("touch $DIR/stop; pkill -f focusguard_wd/wd[.]sh 2>/dev/null; rm -f $DIR/wd.sh")
        }
    }

    private fun exec(cmd: String): Boolean {
        if (com.focusguard.app.enhance.ShizukuEnhancer.isReady()) {
            return com.focusguard.app.enhance.ShizukuEnhancer.runCommand("sh", "-c", cmd)
        }
        // Root 兜底
        return runCatching {
            val p = ProcessBuilder("su", "-c", cmd).redirectErrorStream(true).start()
            val done = p.waitFor(4, java.util.concurrent.TimeUnit.SECONDS)
            if (!done) { p.destroy(); false } else p.exitValue() == 0
        }.getOrDefault(false)
    }

    private fun buildScript(): String = listOf(
        "#!/system/bin/sh",
        "DIR=$DIR",
        "while [ ! -f \"\$DIR/stop\" ]; do",
        "  pm enable $PKG >/dev/null 2>&1",
        "  pm unsuspend --user 0 $PKG >/dev/null 2>&1",
        "  pm unhide $PKG >/dev/null 2>&1",
        "  cur=\$(settings get secure enabled_accessibility_services 2>/dev/null)",
        "  case \"\$cur\" in",
        "    *\"$COMP\"*) ;;",
        "    *) if [ \"\$cur\" = \"null\" ] || [ -z \"\$cur\" ]; then settings put secure enabled_accessibility_services \"$COMP\"; else settings put secure enabled_accessibility_services \"\$cur:$COMP\"; fi; settings put secure accessibility_enabled 1 ;;",
        "  esac",
        "  am start-foreground-service -n $PKG/.service.LockGuardService >/dev/null 2>&1",
        "  sleep 10",
        "done"
    ).joinToString("\n")
}
