# FocusGuard（专注卫士）

> ⚠️ FocusGuard 仍在持续迭代中，功能和界面可能调整，偶发问题欢迎通过 Issue 反馈。正式版请从 Releases 下载；想尝鲜可以使用 CI 测试版。

FocusGuard 是一款 Android 自律辅助应用。它会定期看一眼屏幕，通过 AI 判断你是在学习还是在玩，如果发现你在娱乐，就会把手机锁起来，让你专心做事。

---

## 两个版本怎么选（下载哪个）

功能完全一样，只有**答题内容**不同。两个包名不同，可以同时安装、互不影响：

| 安装包 | 答题方式 | 适合谁 |
| --- | --- | --- |
| **学段版** `app-edu-release.apk`（约 8.8 MB） | 内置真实题库，按**年级 + 学科**出题，高中会按**选科**筛选；含选择、多选、填空 | 学生自用：和课本知识挂钩 |
| **通用版** `app-general-release.apk`（约 6.2 MB） | 不装题库，出**繁琐的高强度计算题**（纯算术推导，越答越费劲） | 通用场景：不依赖学段 |

- 题库来自 TAL-SCQ5K、GAOKAO-Bench、AGIEval、C-Eval、CMMLU 等开放数据集；部分数据集仅限非商业使用，完整来源与许可见 [题库许可声明](app/src/edu/assets/question_bank_LICENSE.txt)
- 学段版首次打开会强制选择年级（之后只能调高），通用版不需要选年级
- 包名：学段版 `com.focusguard.app`，通用版 `com.focusguard.app.general`；同一签名，同包可覆盖安装升级
- 正式版：[Releases](https://github.com/mengcha114/FocusGuard/releases/latest)（每个正式版都附这两个 APK）
- 测试版（CI 测试版，自动覆盖，可能不稳定）：[ci-latest 测试通道](https://github.com/mengcha114/FocusGuard/releases/tag/ci-latest)

---

## 主要功能

1. **AI 判断你在干什么**
   - 支持多种 AI 服务（OpenAI 兼容接口、Claude、Gemini 等）
   - 判断分三级：先看应用名 → 再看屏幕文字 → 最后交给 AI 看图
   - 判断到娱乐行为会提醒你，多次提醒无效就会锁机

2. **锁机保护**
   - 支持**系统锁机**和**悬浮窗锁机**两种模式；锁机界面会跟随当前界面主题
   - 锁机时全屏挡住屏幕，退出不了，只能答题解锁
   - 支持答对一题解锁 / 连续答对多题解锁 / 找朋友帮忙解锁
   - 可以设置中途暂停（也要答题）、换一题（次数有限）
   - 条件允许时可启用 Dhizuku 锁机模式（系统 Lock Task，锁机期间禁用 Home/最近任务）；另有 Shizuku 增强可用
   - 可逐项开启锁机加固，例如拦住盖在锁机页上的悬浮窗、语音助手

3. **界面主题**
   - 内置 **原生**（默认）、**Mochi**、**Miuix** 三套界面主题，入口：**设置 → 外观与习惯 → 界面主题**
   - 三套主题各自独立保存外观设置；Mochi 和 Miuix 支持分别调整字体大小
   - 卡片、按钮、输入框、弹窗、底栏等主要组件随主题切换；锁机页（系统锁机与悬浮窗锁机）也跟随当前主题
   - Mochi 和 Miuix 使用对应组件库的卡片、交互与动效

4. **AI 对话与检测日志**
   - 内置聊天面板，可以跟 AI 聊天，让它帮你加待办、提醒你自律，在设置页面还可以自定义聊天角色喵
   - 在聊天里说“锁我 X 分钟”也能真的触发锁机
   - 检测结果与异常日志可在“检测日志”里查看

5. **待办、备忘录与错题本**
   - 简单的待办清单，可以设优先级和截止时间
   - 独立的备忘录页面，支持分组、改外观；到期会发通知提醒
   - 错题本会自动记录做错的题，支持重做、批量选择、删除和清空确认
   - 支持从其他备忘录 App 导入内容

---

## 构建

```bash
# 需要 JDK 17 + Android SDK
./gradlew assembleRelease
# 产物：app/build/outputs/apk/edu/release/app-edu-release.apk      （学段版）
#       app/build/outputs/apk/general/release/app-general-release.apk（通用版）
```

CI：GitHub Actions 自动构建，APK 可从 Actions 产物或 Releases 页面下载。

- 推送到 `main`、`feat/**`、`fix/**`：自动构建并更新 `ci-latest` 测试版（允许录屏/截屏，方便演示）
- 推送 `v*` 标签：自动构建并发布正式 Release（禁用录屏/截屏）

---

## 免责声明与隐私说明

- 本软件仍在持续迭代中，可能有稳定性问题或误判，请理性使用
- **屏幕检测会把截屏画面上传到您配置的 AI 服务**进行识别——请使用可信的服务商，注意画面中可能包含的个人隐私
- 检测到银行、支付、密码管理、相册等敏感应用时，会自动跳过截屏（可在设置中关闭或自定义）
- API 密钥会加密保存在手机本地，不会明文存储，也不参与云备份
- 锁机只是自我约束工具，无法阻止关机、拔电池等物理手段
- 因使用本软件造成的任何后果，由使用者自行承担

---

## 贡献

欢迎提交 Issue 与 Pull Request。

- 技术栈：Kotlin + Jetpack Compose
- 主要目录：
  - `app/src/main/java/com/focusguard/app/ui/kit/` — 原生 / Mochi / Miuix 主题与统一组件
  - `app/src/main/java/com/focusguard/app/ui/screens/` — 设置、主页、AI 对话、备忘录、错题本等页面
  - `app/src/main/java/com/focusguard/app/enforce/` — 锁机 / 悬浮窗 / 答题
  - `app/src/main/java/com/focusguard/app/detection/` — 检测（分类 → 文字 → AI）
  - `app/src/main/java/com/focusguard/app/ai/` — AI 客户端
  - `app/src/main/java/com/focusguard/app/service/` — 后台守护

---

## 开源组件与数据来源

本项目使用了以下第三方开源组件，完整版权与许可文本见 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)：

| 组件 | 用途 | 许可证 |
| --- | --- | --- |
| [Mochi Compose](https://github.com/feice11/mochi-compose) | Mochi 界面组件库 | Apache-2.0 |
| [Miuix](https://github.com/compose-miuix-ui/miuix) | Miuix 界面组件库 | Apache-2.0 |
| [Backdrop / AndroidLiquidGlass](https://github.com/Kyant0/AndroidLiquidGlass) | 液态玻璃背景与底栏交互 | Apache-2.0 |
| Jetpack Compose / Material 3 / AndroidX | UI 与基础库 | Apache-2.0 |
| OkHttp | 网络请求 | Apache-2.0 |
| Kotlin Coroutines | 协程 | Apache-2.0 |
| [Shizuku API](https://github.com/RikkaApps/Shizuku-API) | 可选系统级增强 | MIT |
| [Dhizuku API](https://github.com/iamr0s/Dhizuku-API) | 可选系统级增强 | MIT |
| [AndroidHiddenApiBypass](https://github.com/LSPosed/AndroidHiddenApiBypass) | 非 SDK 接口调用 | Apache-2.0 |
| [compose-markdown](https://github.com/jeziellago/compose-markdown) | Markdown 渲染 | MIT |

内置题库的数据来源与许可各不相同：C-Eval、CMMLU、cn-math-taxonomy 仅限非商业使用。完整来源、署名与条款见 [题库许可声明](app/src/edu/assets/question_bank_LICENSE.txt)。

---

## 许可证

[MIT License](LICENSE) © 2026 mengcha114

本软件代码按“现状”提供，不附带任何担保，详见 [LICENSE](LICENSE)。内置题库数据适用各自的许可条款，详见 [题库许可声明](app/src/edu/assets/question_bank_LICENSE.txt)。
