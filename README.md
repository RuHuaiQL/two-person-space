# DuoLedger — 双人自托管自动记账系统

**DuoLedger** 是一套面向双人/家庭场景的自托管自动记账方案，包含 **Android 原生无感捕获客户端**、**FastAPI + PostgreSQL 后端服务** 与 **零构建 Web PWA 桌面看板**，围绕单一 OpenAPI 3.1 契约协作构建。

## 核心特性

- **双渠道无感捕获**：Android 客户端通过系统通知监听（微信支付、支付宝及主流银行 App 推送）与动账短信接收器自动记录消费与收入；本地严格过滤普通聊天消息与短信验证码，只上报动账事件。
- **国产机型后台保活**：采用主界面与独立 `:monitor` 监听进程隔离、SQLite WAL 跨进程状态同步、`specialUse` 前台常驻通知与 Android 11+ 进程退出原因取证，针对 OPPO（ColorOS）与荣耀（MagicOS）深度适配。
- **双人账本与跨渠道去重**：双人固定账号默认互相可见，支持按成员/时间段筛选；同一笔消费同时触发微信/支付宝通知与银行短信时，后端自动合并去重，同时保留商户名与银行卡信息。
- **规则优先 + 脱敏 AI 分类**：本地关键词规则优先归类；可选配置 OpenAI 兼容接口对未命中商户兜底分类，严格脱敏（仅传商户名与金额，不传原始短信、卡号或余额）。
- **零构建 Web PWA 看板**：纯静态 HTML / CSS / ES Module 实现，可直接通过 Edge / Chrome 安装为 Windows/macOS 独立桌面应用，内置收支趋势折线图、分类占比环形图、手动记一笔、流水检索编辑与 UTF-8 CSV 导出。
- **远程规则热更新与 OTA**：支持从服务端同步 `capture-rules.json` 动态调整捕获规则，以及客户端内检查版本、校验 SHA-256 并下载安装更新包。

## 项目结构

```text
.
├── duo-ledger-m1-spec/     # OpenAPI 3.1 接口契约、PostgreSQL 建表脚本与测试样本
├── backend/                # Python 3.12 + FastAPI + SQLAlchemy 2.0 + PostgreSQL 16 + Caddy 2
├── duo-ledger-android/     # Kotlin + Jetpack Compose 原生 Android 客户端
└── duo-ledger-web-pwa/     # 零构建静态 Web PWA 展示看板与默认捕获规则配置
```

## 快速开始

### 1. 部署后端与 Web 看板（Docker Compose）

1. 进入 `backend/` 目录，复制环境变量模板并填写配置：

```bash
cd backend
cp .env.example .env
```

在 `.env` 中配置你的域名（`APP_DOMAIN`、`ROOT_DOMAIN`）、数据库密码、`JWT_SECRET`（至少 32 位随机字符）以及两位成员的账号与初始密码（至少 12 位）。

2. 将 `duo-ledger-web-pwa/` 中的静态文件复制到 `backend/web/`（或通过 `WEB_ROOT` 指向该目录）。

3. 启动服务：

```bash
docker compose up -d --build
curl --fail https://ledger.example.com/api/v1/health
```

> 若宿主机 443 端口已被现有 Nginx / Caddy 占用，请参考 [backend/README.md](backend/README.md) 使用 `docker-compose.host-proxy.yml` 与 `deploy/nginx-ledger.conf`。

### 2. 构建 Android 客户端

1. 在 `duo-ledger-android/local.properties`（已加入 `.gitignore`）中指定默认服务端地址（不配置时默认 `https://ledger.example.com`，也可在登录页手动修改）：

```properties
duoledger.baseUrl=https://your-ledger-domain.example.com
```

2. （可选）如需正式签名包，可在 `duo-ledger-android/signing/` 放置你的 `.jks` 证书并创建 `keystore.properties`（均已加入 `.gitignore`）：

```properties
storeFile=signing/your-release.jks
storePassword=your-store-password
keyAlias=your-key-alias
keyPassword=your-key-password
```

3. 使用 Gradle 编译 APK：

```bash
cd duo-ledger-android
./gradlew :app:assembleRelease
```

#### Android 手机防杀后台建议（OPPO / 荣耀）
1. 在 App 的「自动记账」页开启**通知使用权**、**短信权限**、**通知发送权限**与**忽略电池优化**。
2. 在系统应用耗电管理中为 DuoLedger 开启**允许完全后台行为**、**允许自启动**、**允许关联启动**。
3. **OPPO ColorOS 推荐技巧**：先在多任务界面将 DuoLedger 卡片**手动加锁**（进入系统后台白名单），再回到 App 内开启「从多任务界面隐藏卡片」，即可兼顾防系统清理与防手滑误划。

## 开发与测试

- **接口契约**：以 [duo-ledger-m1-spec/docs/openapi.yaml](duo-ledger-m1-spec/docs/openapi.yaml) 作为前后端唯一契约。
- **后端集成测试**：需准备 PostgreSQL 16 实例，详见 [backend/README.md](backend/README.md) 中的 `pytest` 运行步骤。

## 隐私与安全说明

- 全链路自托管，账单数据仅存于你自己的 PostgreSQL 数据库。
- Android 端本地拦截微信/QQ 普通聊天通知与银行短信验证码，不上传无关消息。
- 所有敏感凭据（`.env`、Android 签名证书、`local.properties`、本地部署脚本等）均通过 `.gitignore` 隔离，不纳入版本控制。
