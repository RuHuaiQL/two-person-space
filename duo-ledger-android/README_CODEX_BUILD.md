# DuoLedger Android 客户端 · 编译与模拟器调试指南（交予 Codex）

本工程为原生 Kotlin + Jetpack Compose Android 客户端，严格对接 `https://ledger.example.com`（OpenAPI v1.0.0），专为 **OPPO（ColorOS）** 与 **荣耀（MagicOS）** 打造。

## 已内置核心能力
1. **双渠道自动捕获**：
   - `LedgerNotificationListenerService`：监听微信支付、支付宝及农行/建行/招行/福建农信 App 推送通知（本地过滤普通聊天消息，不上传私聊）。
   - `SmsCaptureReceiver`：监听 95599（农行）、95533（建行）、95555（招行）、96336（福建农信）动账短信（本地拦截验证码短信，不上传验证码）。
2. **离线队列 + 自动补传**：本地 SQLite（`PendingEventStore`）持久化待上报事件，结合 WorkManager 联网自动批量补传（`POST /api/v1/ledger/events/batch`）。
3. **OPPO / 荣耀保活支持**：前台常驻服务（`KeepAliveForegroundService`）+ App 内置 4 项权限检测灯与 ColorOS / MagicOS 专属设置引导。
4. **双人账本管理**：本月概览、按成员筛选、流水列表、点选调整分类/备注/忽略、右下角 `+` 现金快速补录。

## 直接发给 Codex 的编译与调试提示词
把解压后的 `duo-ledger-android` 文件夹放到本地工作目录，复制下面这段话发给 Codex：

> 请检查并编译 `duo-ledger-android` Android 工程：
> 1. 如本地缺少 Gradle Wrapper（`gradlew`），请用本机已安装的 Gradle 或 Android Studio 工具链初始化 wrapper 并执行 `./gradlew assembleDebug`，如有依赖版本或编译告警请直接修复直至成功生成 `app/build/outputs/apk/debug/app-debug.apk`。
> 2. 启动本地 Android 模拟器，安装该 APK 并打开应用验证登录界面、账本页和自动记账权限页无崩溃。
> 3. 在模拟器中通过 `adb emu sms send 95555 "【招商银行】您账户4321于11月26日17:30在财付通快捷支付人民币18.80元，余额1000.00元。"` 测试短信自动捕获与上报链路。
> 4. 完成后把可安装到 OPPO 和荣耀真机的 APK 路径告诉我。
