package com.focusguard.app.guardian

import android.content.Context
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * 守护端「检测更新」。
 *
 * 版本来源：
 * - 正式版（默认）：GitHub Release 的 releases.atom（免 API 限流）→ GitHub API 兜底；
 *   GitHub 全部不可用时回退 Gitee 的 update.json（可选/备用）。
 * - 测试版（开关开启）：GitHub 固定 tag `ci-latest` 发布页 → GitHub API 兜底。
 * 下载地址：若 Gitee update.json 的 tag 与远端版本一致且带 `assets.guardian`，
 * 优先用 Gitee 下载地址；否则用 GitHub 的固定资产名 `guardian-release.apk`。
 *
 * 仅提示更新（弹窗 → 打开下载链接或复制链接），绝不自动下载/安装/覆盖自身。
 */
object GuardianUpdateChecker {

    data class UpdateInfo(
        val tag: String,
        val notes: String,
        val downloadUrl: String,
        val pageUrl: String,
    )

    private data class Probe(val ok: Boolean, val info: UpdateInfo?)

    private const val REPO = "https://github.com/mengcha114/FocusGuard"
    private const val FEED = "$REPO/releases.atom"
    private const val CI_PAGE = "$REPO/releases/tag/ci-latest"
    private const val DL = "$REPO/releases/download"
    private const val API_LATEST = "https://api.github.com/repos/mengcha114/FocusGuard/releases/latest"
    private const val API_BETA = "https://api.github.com/repos/mengcha114/FocusGuard/releases/tags/ci-latest"

    /** Gitee 镜像（可选/备用；update.json 可加 assets.guardian 作为首选下载地址）。 */
    private const val GITEE_REPO = "https://gitee.com/autumiao/FocusGuard"
    private const val GITEE_MANIFEST = "https://gitee.com/autumiao/FocusGuard/raw/master/update.json"
    private const val GITEE_DL = "$GITEE_REPO/releases/download"

    private const val ASSET = "guardian-release.apk"
    private const val MAX_BODY_CHARS = 2 * 1024 * 1024
    private const val DAILY_MS = 24 * 60 * 60 * 1000L

    private val client = OkHttpClient.Builder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    fun currentVersion(): String = BuildConfig.VERSION_NAME

    fun shouldAutoCheck(context: Context): Boolean =
        System.currentTimeMillis() - GuardianPrefs.lastUpdateCheckAt(context) >= DAILY_MS

    private fun httpGet(url: String): String? = runCatching {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "FocusGuardGuardian/" + currentVersion())
            .header("Accept", "*/*")
            .header("Cache-Control", "no-cache")
            .build()
        client.newCall(req).execute().use { r ->
            if (!r.isSuccessful) null else r.body?.let { body ->
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(64 * 1024)
                var total = 0
                body.byteStream().use { input ->
                    while (total < MAX_BODY_CHARS) {
                        val read = input.read(buf, 0, minOf(buf.size, MAX_BODY_CHARS - total))
                        if (read <= 0) break
                        out.write(buf, 0, read)
                        total += read
                    }
                }
                String(out.toByteArray(), Charsets.UTF_8)
            }
        }
    }.getOrNull()

    private fun plain(html: String?): String {
        if (html.isNullOrBlank()) return ""
        var s = html
            .replace("&lt;", "<").replace("&gt;", ">")
            .replace("&quot;", "\"").replace("&#39;", "'").replace("&amp;", "&")
        s = s.replace(Regex("<br\\s*/?>", RegexOption.IGNORE_CASE), "\n")
        s = s.replace(Regex("<[^>]+>"), "")
        s = s.replace(Regex("\n{3,}"), "\n\n")
        return s.trim()
    }

    /** 正式版：GitHub releases.atom（跳过测试版/CI 预发布）。 */
    private fun probeGitHubStable(): Probe {
        val feed = httpGet(FEED) ?: return Probe(false, null)
        val entries = Regex("<entry>(.*?)</entry>", RegexOption.DOT_MATCHES_ALL)
            .findAll(feed).map { it.groupValues[1] }.toList()
        for (e in entries) {
            val title = Regex("<title>([^<]*)</title>").find(e)?.groupValues?.get(1).orEmpty()
            if (title.contains("测试版") || title.contains("CI")) continue
            val tag = Regex("v\\d+(?:\\.\\d+)+").find(title)?.value ?: continue
            val notes = plain(
                Regex("<content[^>]*>(.*?)</content>", RegexOption.DOT_MATCHES_ALL)
                    .find(e)?.groupValues?.get(1)
            ).take(1200)
            if (compareVersions(currentVersion(), tag) >= 0) return Probe(true, null)
            return Probe(true, UpdateInfo(
                tag = tag,
                notes = notes.ifBlank { "修复了已知问题" },
                downloadUrl = "$DL/$tag/$ASSET",
                pageUrl = "$REPO/releases/tag/$tag"
            ))
        }
        return Probe(false, null)
    }

    /** 正式版兜底：GitHub API（可能被限流 403）。 */
    private fun probeGitHubApiLatest(): Probe {
        val json = httpGet(API_LATEST) ?: return Probe(false, null)
        val obj = runCatching { JSONObject(json) }.getOrNull() ?: return Probe(false, null)
        val tag = obj.optString("tag_name").trim().ifBlank { return Probe(true, null) }
        if (compareVersions(currentVersion(), tag) >= 0) return Probe(true, null)
        return Probe(true, UpdateInfo(
            tag = tag,
            notes = obj.optString("body").trim().take(1200).ifBlank { "修复了已知问题" },
            downloadUrl = "$DL/$tag/$ASSET",
            pageUrl = obj.optString("html_url").ifBlank { "$REPO/releases/tag/$tag" }
        ))
    }

    /** Gitee update.json（可选/备用）：格式同主软件，assets 里加 "guardian"。 */
    private fun probeGiteeStable(): Probe {
        val json = httpGet(GITEE_MANIFEST) ?: return Probe(false, null)
        val obj = runCatching { JSONObject(json) }.getOrNull() ?: return Probe(false, null)
        val tag = obj.optString("tag").trim().ifBlank { return Probe(false, null) }
        val notes = obj.optString("notes").trim().take(1200)
        if (compareVersions(currentVersion(), tag) >= 0) return Probe(true, null)
        val url = obj.optJSONObject("assets")?.optString("guardian")?.trim().orEmpty()
        return Probe(true, UpdateInfo(
            tag = tag,
            notes = notes.ifBlank { "修复了已知问题" },
            downloadUrl = url.ifBlank { "$GITEE_DL/$tag/$ASSET" },
            pageUrl = "$GITEE_REPO/releases/tag/$tag"
        ))
    }

    /** 远端发现的版本若与 Gitee manifest 的 tag 一致且带 assets.guardian，下载优先走 Gitee。 */
    private fun preferGiteeDownload(info: UpdateInfo): UpdateInfo {
        val json = httpGet(GITEE_MANIFEST) ?: return info
        val obj = runCatching { JSONObject(json) }.getOrNull() ?: return info
        val mtag = obj.optString("tag").trim()
        if (mtag != info.tag) return info
        val url = obj.optJSONObject("assets")?.optString("guardian")?.trim().orEmpty()
        if (url.isBlank()) return info
        return info.copy(downloadUrl = url, pageUrl = "$GITEE_REPO/releases/tag/${info.tag}")
    }

    /** 测试版：固定 tag `ci-latest` 发布页，版本号取自 <title>（标题含版本号，不按发布时间）。 */
    private fun probeBeta(): Probe {
        val rawPage = httpGet(CI_PAGE) ?: return Probe(false, null)
        val title = Regex("<title>(.*?)</title>", RegexOption.DOT_MATCHES_ALL)
            .find(rawPage)?.groupValues?.get(1).orEmpty()
        val titleVer = Regex("v\\d+(?:\\.\\d+)+").find(title)?.value
            ?: return Probe(false, null)
        if (compareVersions(currentVersion(), titleVer) >= 0) return Probe(true, null)
        val bodyAt = rawPage.indexOf("markdown-body")
        val page = if (bodyAt >= 0) rawPage.substring(bodyAt, minOf(rawPage.length, bodyAt + 200_000))
        else rawPage
        val notes = plain(
            Regex("markdown-body[^>]*>(.*?)</div>", RegexOption.DOT_MATCHES_ALL)
                .find(page)?.groupValues?.get(1)
        ).take(1200)
        return Probe(true, UpdateInfo(
            tag = "$titleVer 测试版",
            notes = notes.ifBlank { "这是每次构建自动覆盖的测试版，点「去下载」安装。" },
            downloadUrl = "$DL/ci-latest/$ASSET",
            pageUrl = CI_PAGE
        ))
    }

    private fun probeBetaApi(): Probe {
        val json = httpGet(API_BETA) ?: return Probe(false, null)
        val obj = runCatching { JSONObject(json) }.getOrNull() ?: return Probe(false, null)
        val nameVer = Regex("v\\d+(?:\\.\\d+)+").find(obj.optString("name"))?.value
            ?: return Probe(false, null)
        if (compareVersions(currentVersion(), nameVer) >= 0) return Probe(true, null)
        return Probe(true, UpdateInfo(
            tag = "$nameVer 测试版",
            notes = obj.optString("body").trim().take(1200).ifBlank { "测试版更新" },
            downloadUrl = "$DL/ci-latest/$ASSET",
            pageUrl = obj.optString("html_url").ifBlank { CI_PAGE }
        ))
    }

    /**
     * 有新版返回 [UpdateInfo]；已是最新返回 null；连不上时抛异常（由界面提示）。
     * 只在后台线程调用（会做网络请求）。
     */
    fun check(beta: Boolean): UpdateInfo? {
        if (beta) {
            val p = runCatching { probeBeta() }.getOrNull()
            if (p != null && p.ok) return p.info
            val api = runCatching { probeBetaApi() }.getOrNull()
            if (api != null && api.ok) return api.info
            throw IllegalStateException("查不到更新（网络不通或接口限流，请稍后再试）")
        }
        // 正式版：GitHub 为主（CI 一直更新它）
        val gh = runCatching { probeGitHubStable() }.getOrNull()
        if (gh != null && gh.ok) {
            val info = gh.info ?: return null
            return runCatching { preferGiteeDownload(info) }.getOrDefault(info)
        }
        val api = runCatching { probeGitHubApiLatest() }.getOrNull()
        if (api != null && api.ok) {
            val info = api.info ?: return null
            return runCatching { preferGiteeDownload(info) }.getOrDefault(info)
        }
        // GitHub 全失败：Gitee manifest 作为可选备用
        val gitee = runCatching { probeGiteeStable() }.getOrNull()
        if (gitee != null && gitee.ok) return gitee.info
        throw IllegalStateException("查不到更新（网络不通或接口限流，请稍后再试）")
    }

    /** 版本比较：返回 >0 表示 local 更新；只比较数字段（v3.18.16 / 3.18.16-preview → 3,18,16）。 */
    fun compareVersions(local: String, remote: String): Int {
        fun parts(s: String): List<Int> = s.trim()
            .removePrefix("v").removePrefix("V")
            .split('.', '-', '+')
            .map { seg -> seg.takeWhile { it.isDigit() }.toIntOrNull() ?: 0 }
        val a = parts(local)
        val b = parts(remote)
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }
            val y = b.getOrElse(i) { 0 }
            if (x != y) return x - y
        }
        return 0
    }
}
